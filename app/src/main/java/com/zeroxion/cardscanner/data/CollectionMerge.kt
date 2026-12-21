package com.zeroxion.cardscanner.data

import java.io.File

/** Die ganze Sammlung samt Kategorien und Bindern zu einem Zeitpunkt. */
data class CollectionData(
    val items: List<CollectionItem>,
    val groups: List<CardGroup>,
    val binders: List<Binder>,
) {
    val isEmpty: Boolean get() = items.isEmpty() && groups.isEmpty() && binders.isEmpty()

    /** Pfade aller Fotos: Karten und Cover. */
    val photoPaths: Set<String>
        get() = (items.mapNotNull { it.photoPath } + binders.mapNotNull { it.coverPath }).toSet()
}

/**
 * Was ein Import ändern würde.
 *
 * @param changedCards Karten, die es schon gibt, die in der Datei aber anders sind
 * @param changedBinders dasselbe für Binder
 * @param missingPhotos Fotos vorhandener Karten und Binder, die auf dem Gerät fehlen und in der Datei liegen
 */
data class ImportPreview(
    val newCards: Int,
    val sameCards: Int,
    val changedCards: Int,
    val newGroups: Int,
    val newBinders: Int,
    val changedBinders: Int,
    val missingPhotos: Int = 0,
) {
    val hasNew: Boolean get() = newCards > 0 || newGroups > 0 || newBinders > 0 || missingPhotos > 0

    /** Vorhandenes ist in der Datei anders – ersetzt wird es nur nach Rückfrage. */
    val hasConflicts: Boolean get() = changedCards > 0 || changedBinders > 0
}

/** Führt eine importierte Sammlung mit der vorhandenen zusammen. Karten und Binder werden an ihrer Kennung erkannt. */
internal object CollectionMerge {
    class Result(val data: CollectionData, val preview: ImportPreview)

    /**
     * Neues aus [incoming] kommt hinzu, gelöscht wird nichts. Karten und Binder, die in beiden stecken und
     * sich unterscheiden, bleiben wie in [current] – außer mit [replace], dann gilt die Fassung der Datei.
     */
    fun merge(current: CollectionData, incoming: CollectionData, replace: Boolean): Result {
        // Kategorien: gleiche Kennung oder gleicher Name gilt als dieselbe; der Name auf dem Gerät bleibt.
        val groups = current.groups.toMutableList()
        val groupIds = HashMap<String, String>()
        incoming.groups.forEach { group ->
            val known = groups.firstOrNull { it.id == group.id }
                ?: groups.firstOrNull { it.name.equals(group.name.trim(), ignoreCase = true) }
                ?: group.also { groups += it }
            groupIds[group.id] = known.id
        }

        val fileItems = incoming.items.distinctBy { it.uid }
            .map { item -> item.copy(groupId = item.groupId?.let { groupIds[it] }) }
            .associateBy { it.uid }
        val currentUids = current.items.mapTo(HashSet()) { it.uid }
        val newItems = fileItems.values.filterNot { it.uid in currentUids }
        val changedItems = current.items.filter { old -> fileItems[old.uid]?.let { differs(old, it) } == true }
            .mapTo(HashSet()) { it.uid }
        val items = newItems + current.items.map { old ->
            if (replace && old.uid in changedItems) replaced(old, fileItems.getValue(old.uid)) else old
        }

        // Taschen, deren Karte es nirgends gibt, bleiben leer.
        val known = items.mapTo(HashSet()) { it.uid }
        val fileBinders = incoming.binders.distinctBy { it.id }
            .map { b -> b.copy(slots = b.slots.filterValues { it in known }) }
            .associateBy { it.id }
        val currentBinderIds = current.binders.mapTo(HashSet()) { it.id }
        val newBinders = fileBinders.values.filterNot { it.id in currentBinderIds }
        val changedBinders = current.binders.filter { old -> fileBinders[old.id]?.let { differs(old, it) } == true }
            .mapTo(HashSet()) { it.id }
        val binders = current.binders.map { old ->
            if (replace && old.id in changedBinders) {
                val new = fileBinders.getValue(old.id)
                new.copy(coverPath = new.coverPath ?: old.coverPath)
            } else {
                old
            }
        } + newBinders

        return Result(
            data = CollectionData(items, groups, binders),
            preview = ImportPreview(
                newCards = newItems.size,
                sameCards = fileItems.size - newItems.size - changedItems.size,
                changedCards = changedItems.size,
                newGroups = groups.size - current.groups.size,
                newBinders = newBinders.size,
                changedBinders = changedBinders.size,
            ),
        )
    }

    /** Nur was der Nutzer selbst einstellt, zählt als Unterschied; Preise ändern sich täglich. */
    private fun differs(old: CollectionItem, new: CollectionItem): Boolean =
        old.card.id != new.card.id || old.card.lang != new.card.lang || old.variant != new.variant ||
            old.quantity != new.quantity || old.groupId != new.groupId || otherPhoto(old.photoPath, new.photoPath)

    private fun differs(old: Binder, new: Binder): Boolean =
        old.name != new.name || old.layout != new.layout || old.pageCount != new.pageCount ||
            old.slots != new.slots || otherPhoto(old.coverPath, new.coverPath)

    /** Fehlt das Foto in der Datei, bleibt das vorhandene – das ist kein Unterschied. */
    private fun otherPhoto(old: String?, new: String?): Boolean =
        new != null && (old == null || File(old).name != File(new).name)

    /** Die Fassung der Datei, aber mit den neueren Preisen von beiden. */
    private fun replaced(old: CollectionItem, new: CollectionItem): CollectionItem {
        val keepPrices = old.card.id == new.card.id && old.card.lang == new.card.lang && old.refreshedAt > new.refreshedAt
        return new.copy(
            card = if (keepPrices) old.card else new.card,
            refreshedAt = if (keepPrices) old.refreshedAt else new.refreshedAt,
            photoPath = new.photoPath ?: old.photoPath,
        )
    }
}
