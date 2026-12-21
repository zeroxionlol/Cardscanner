package com.zeroxion.cardscanner.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Wie das Lesen der gespeicherten Daten ausging. */
enum class LoadResult {
    OK,

    /** Mindestens eine Datei war beschädigt; ihre Sicherung wurde genommen. */
    RESTORED,

    /** Mindestens eine Datei war beschädigt und es gab keine lesbare Sicherung. */
    LOST,
}

/**
 * Die Sammlung liegt als JSON-Datei im privaten App-Speicher, die Fotos daneben im Ordner "photos".
 * Alle Änderungen laufen nacheinander; eine java.io.IOException heißt, dass nicht gespeichert wurde.
 */
class CollectionStore(context: Context) {
    private val mutex = Mutex()

    /** null, solange noch nichts gelesen wurde. */
    private var loadResult: LoadResult? = null

    private val itemFile = SafeFile(File(context.filesDir, "collection.json"))
    private val _items = MutableStateFlow<List<CollectionItem>>(emptyList())
    val items: StateFlow<List<CollectionItem>> = _items

    /** Eigene Sets des Nutzers, in der Reihenfolge, in der sie angelegt wurden. */
    private val groupFile = SafeFile(File(context.filesDir, "sets.json"))
    private val _groups = MutableStateFlow<List<CardGroup>>(emptyList())
    val groups: StateFlow<List<CardGroup>> = _groups

    /** Binder (Sammelalben) mit Coverfoto und belegten Taschen. */
    private val binderFile = SafeFile(File(context.filesDir, "binders.json"))
    private val _binders = MutableStateFlow<List<Binder>>(emptyList())
    val binders: StateFlow<List<Binder>> = _binders

    // ---------- Laden und Speichern ----------

    /** Liest die gespeicherten Daten, falls noch nicht geschehen. */
    suspend fun load(): LoadResult = locked { checkNotNull(loadResult) }

    /**
     * Führt [block] allein und erst nach dem Laden aus. Eine Änderung direkt nach dem Start würde
     * sonst auf der leeren Liste aufbauen und die gespeicherte Sammlung überschreiben.
     */
    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (loadResult == null) loadResult = readAll()
            block()
        }
    }

    private fun readAll(): LoadResult {
        val groups = groupFile.read(CollectionJson::decodeGroups)
        val items = itemFile.read(CollectionJson::decodeItems)
        val binders = binderFile.read(CollectionJson::decodeBinders)
        val itemsLost = items.damaged && items.value == null

        _groups.value = groups.value.orEmpty()
        _items.value = items.value.orEmpty()
        val known = _items.value.mapTo(HashSet()) { it.uid }
        _binders.value = binders.value.orEmpty().map { b ->
            // Taschen, deren Karte es nicht mehr gibt, werden wieder frei – aber nicht,
            // wenn nur die Sammlung gerade unlesbar ist.
            if (itemsLost) b else b.copy(slots = b.slots.filterValues { it in known })
        }

        val files = listOf(groups, items, binders)
        return when {
            files.any { it.damaged && it.value == null } -> LoadResult.LOST
            files.any { it.damaged } -> LoadResult.RESTORED
            else -> LoadResult.OK
        }
    }

    // Erst speichern, dann anzeigen: Was die App zeigt, liegt auch auf der Platte.

    private fun saveItems(next: List<CollectionItem>) {
        if (next == _items.value) return
        itemFile.write(CollectionJson.encodeItems(next))
        _items.value = next
    }

    private fun saveGroups(next: List<CardGroup>) {
        if (next == _groups.value) return
        groupFile.write(CollectionJson.encodeGroups(next))
        _groups.value = next
    }

    private fun saveBinders(next: List<Binder>) {
        if (next == _binders.value) return
        binderFile.write(CollectionJson.encodeBinders(next))
        _binders.value = next
    }

    private fun deleteFile(path: String) {
        runCatching { File(path).delete() }
    }

    // ---------- Binder ----------

    suspend fun addBinder(
        name: String,
        coverPath: String?,
        layout: BinderLayout,
        now: Long = System.currentTimeMillis(),
    ): Binder = locked {
        val binder = Binder(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            coverPath = coverPath,
            layout = layout,
            pageCount = 1,
            slots = emptyMap(),
            createdAt = now,
        )
        saveBinders(_binders.value + binder)
        binder
    }

    suspend fun renameBinder(id: String, name: String) = mutateBinder(id) { it.copy(name = name.trim()) }

    /** Neues Coverfoto (null = keines). Das alte Foto wird gelöscht. */
    suspend fun setBinderCover(id: String, coverPath: String?) = locked {
        val old = _binders.value.firstOrNull { it.id == id }?.coverPath
        saveBinders(_binders.value.map { if (it.id == id) it.copy(coverPath = coverPath) else it })
        if (old != null && old != coverPath) deleteFile(old)
    }

    /**
     * Andere Seitenaufteilung. Die Karten behalten ihre Reihenfolge; es gibt so viele Seiten,
     * dass alle hineinpassen.
     */
    suspend fun setBinderLayout(id: String, layout: BinderLayout) = mutateBinder(id) { b ->
        b.copy(layout = layout, pageCount = maxOf(1, b.pageCount, layout.pagesFor(b.slots.keys)))
    }

    suspend fun addBinderPage(id: String) = mutateBinder(id) { it.copy(pageCount = it.pageCount + 1) }

    /** Entfernt eine Seite samt ihrer Taschen; die folgenden Seiten rücken nach. */
    suspend fun removeBinderPage(id: String, page: Int) = mutateBinder(id) { b ->
        if (b.pageCount <= 1 || page !in 0 until b.pageCount) return@mutateBinder b
        val size = b.layout.pageSize
        val first = page * size
        val slots = b.slots.mapNotNull { (index, uid) ->
            when {
                index < first -> index to uid
                index < first + size -> null
                else -> (index - size) to uid
            }
        }.toMap()
        b.copy(pageCount = b.pageCount - 1, slots = slots)
    }

    /** Karte in eine Tasche stecken (uid = null leert die Tasche). */
    suspend fun setBinderSlot(id: String, index: Int, uid: String?) = mutateBinder(id) { b ->
        if (index < 0) return@mutateBinder b
        val slots = if (uid == null) b.slots - index else b.slots + (index to uid)
        val needed = index / b.layout.pageSize + 1
        b.copy(slots = slots, pageCount = maxOf(b.pageCount, needed))
    }

    /** Zwei Taschen tauschen (auch mit einer leeren). */
    suspend fun swapBinderSlots(id: String, from: Int, to: Int) = mutateBinder(id) { b ->
        if (from == to || from < 0 || to < 0) return@mutateBinder b
        val slots = b.slots.toMutableMap()
        val a = slots.remove(from)
        val c = slots.remove(to)
        if (a != null) slots[to] = a
        if (c != null) slots[from] = c
        b.copy(slots = slots)
    }

    /** Löscht einen Binder samt Coverfoto. Die Karten bleiben in der Sammlung. */
    suspend fun removeBinder(id: String) = locked {
        val cover = _binders.value.firstOrNull { it.id == id }?.coverPath
        saveBinders(_binders.value.filterNot { it.id == id })
        if (cover != null) deleteFile(cover)
    }

    private suspend fun mutateBinder(id: String, change: (Binder) -> Binder) = locked {
        saveBinders(_binders.value.map { if (it.id == id) change(it) else it })
    }

    // ---------- Eigene Sets ----------

    /** Legt ein Set an; gibt es den Namen schon, wird das vorhandene zurückgegeben. */
    suspend fun addGroup(name: String): CardGroup = locked {
        val clean = name.trim()
        _groups.value.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: CardGroup(UUID.randomUUID().toString(), clean).also { saveGroups(_groups.value + it) }
    }

    suspend fun renameGroup(id: String, name: String) = locked {
        saveGroups(_groups.value.map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    /** Löscht ein Set. Die Karten bleiben in der Sammlung, nur ohne Set. */
    suspend fun removeGroup(id: String) = locked {
        saveGroups(_groups.value.filterNot { it.id == id })
        saveItems(_items.value.map { if (it.groupId == id) it.copy(groupId = null) else it })
    }

    // ---------- Karten ----------

    suspend fun add(item: CollectionItem) = locked { saveItems(listOf(item) + _items.value) }

    /** Löscht eine Karte samt Foto; ihre Tasche im Binder wird wieder frei. */
    suspend fun remove(uid: String) = locked {
        val photo = _items.value.firstOrNull { it.uid == uid }?.photoPath
        val rest = _items.value.filterNot { it.uid == uid }
        saveItems(rest)
        saveBinders(_binders.value.map { b -> b.copy(slots = b.slots.filterValues { it != uid }) })
        // Doppelt gespeicherte Karten aus älteren Versionen teilen sich ein Foto.
        if (photo != null && rest.none { it.photoPath == photo }) deleteFile(photo)
    }

    suspend fun update(uid: String, change: (CollectionItem) -> CollectionItem) = locked {
        saveItems(_items.value.map { if (it.uid == uid) change(it) else it })
    }

    /** Frische Kartendaten in alle Einträge dieser Karten übernehmen. */
    suspend fun applyFresh(cards: List<CardInfo>, now: Long) = locked {
        val byId = cards.associateBy { it.id }
        saveItems(_items.value.map { item -> byId[item.card.id]?.let { item.withFresh(it, now) } ?: item })
    }

    private fun CollectionItem.withFresh(fresh: CardInfo, now: Long): CollectionItem {
        val keepOld = !(fresh.hasNormal || fresh.hasHolo)
        return copy(
            card = card.copy(
                normal = if (keepOld) card.normal else fresh.normal,
                holo = if (keepOld) card.holo else fresh.holo,
                priceUpdated = if (keepOld) card.priceUpdated else fresh.priceUpdated,
                idProduct = fresh.idProduct ?: card.idProduct,
                imageBase = card.imageBase ?: fresh.imageBase,
            ),
            refreshedAt = now,
        )
    }

    /**
     * Preise aus dem Cardmarket-Preisführer übernehmen, zugeordnet über die Produktnummer.
     * [updated] ist der Stand der Preisliste.
     */
    suspend fun applyPrices(prices: Map<Long, CardmarketPriceGuide.Entry>, updated: String?, now: Long) = locked {
        saveItems(
            _items.value.map { item ->
                val entry = item.card.idProduct?.let { prices[it] }?.takeIf { it.hasAny } ?: return@map item
                item.copy(
                    card = item.card.copy(
                        normal = entry.normal,
                        holo = entry.holo,
                        priceUpdated = updated ?: item.card.priceUpdated,
                    ),
                    refreshedAt = now,
                )
            },
        )
    }

    // ---------- Export und Import ----------

    /** Die ganze Sammlung zu einem Zeitpunkt, für den Export. */
    suspend fun snapshot(): CollectionData = locked { current() }

    private fun current() = CollectionData(_items.value, _groups.value, _binders.value)

    /** Was der Import von [file] ändern würde. Ändert selbst nichts. */
    suspend fun previewImport(file: ImportFile): ImportPreview = locked {
        val current = current()
        val missing = current.photoPaths.count { it in file.staged && !File(it).exists() }
        CollectionMerge.merge(current, file.data, replace = false).preview.copy(missingPhotos = missing)
    }

    /**
     * Übernimmt [file]. Neues kommt hinzu; Karten und Binder, die auf dem Gerät anders sind als in der Datei,
     * werden nur mit [replace] ersetzt.
     */
    suspend fun applyImport(file: ImportFile, replace: Boolean): ImportPreview = locked {
        val before = current()
        val merged = CollectionMerge.merge(before, file.data, replace)
        val moved = ArrayList<String>()
        try {
            // Erst die Fotos, dann die Einträge: So zeigt kein Eintrag auf ein Foto, das noch fehlt.
            for (path in merged.data.photoPaths) {
                val source = file.staged[path] ?: continue
                val target = File(path)
                if (target.exists()) continue
                target.parentFile?.mkdirs()
                if (!source.renameTo(target)) throw IOException("Foto konnte nicht gespeichert werden")
                moved += path
            }
            saveGroups(merged.data.groups)
            saveItems(merged.data.items)
            saveBinders(merged.data.binders)
        } catch (e: IOException) {
            val used = current().photoPaths
            moved.filterNot { it in used }.forEach(::deleteFile)
            throw e
        }
        (before.photoPaths - merged.data.photoPaths).forEach(::deleteFile)
        merged.preview
    }
}
