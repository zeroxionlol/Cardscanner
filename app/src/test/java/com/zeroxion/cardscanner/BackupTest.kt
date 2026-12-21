package com.zeroxion.cardscanner

import android.net.Uri
import android.os.Looper
import com.zeroxion.cardscanner.data.BinderLayout
import com.zeroxion.cardscanner.data.CardInfo
import com.zeroxion.cardscanner.data.CollectionArchive
import com.zeroxion.cardscanner.data.CollectionItem
import com.zeroxion.cardscanner.data.CollectionStore
import com.zeroxion.cardscanner.data.ImportException
import com.zeroxion.cardscanner.data.ImportFile
import com.zeroxion.cardscanner.data.Prices
import com.zeroxion.cardscanner.data.VARIANT_HOLO
import com.zeroxion.cardscanner.data.VARIANT_NORMAL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Export und Import: Alles kommt zurück, und Vorhandenes wird nie ungefragt ersetzt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val staging get() = File(app.noBackupFilesDir, "import")

    @Before
    fun emptyDevice() = wipe()

    /** Wie ein neues Handy: nichts im App-Speicher. */
    private fun wipe() {
        app.filesDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        staging.deleteRecursively()
    }

    private fun photo(folder: String, name: String, content: String = name): String =
        File(app.filesDir, "$folder/$name.jpg").apply {
            parentFile?.mkdirs()
            writeText(content)
        }.absolutePath

    private fun item(uid: String, photoPath: String? = null, groupId: String? = null) = CollectionItem(
        uid = uid,
        card = CardInfo(
            id = "sv03-125", lang = "de", name = "Glurak-ex", localId = "125", setId = "sv03",
            setName = "Obsidian Flammen", officialCount = 197, rarity = "Selten", imageBase = "https://example.org/a",
            normal = Prices(trend = 4.02), holo = Prices(low = 1.0, avg7 = 2.5), priceUpdated = "2026-12-01", idProduct = 7L,
        ),
        photoPath = photoPath,
        variant = VARIANT_NORMAL,
        quantity = 1,
        addedAt = 1L,
        refreshedAt = 1L,
        groupId = groupId,
    )

    private fun export(store: CollectionStore): ByteArray = runBlocking {
        ByteArrayOutputStream().also { CollectionArchive.write(it, store.snapshot(), now = 5L) }.toByteArray()
    }

    private fun read(bytes: ByteArray): ImportFile {
        staging.deleteRecursively()
        return CollectionArchive.read(ByteArrayInputStream(bytes), staging, app.filesDir)
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Zwei Karten, eine Kategorie und ein Binder mit Cover. */
    private suspend fun filledStore(): CollectionStore {
        val store = CollectionStore(app)
        val group = store.addGroup("Lenas Karten")
        store.add(item("a", photoPath = photo("photos", "foto-a"), groupId = group.id))
        store.add(item("b").copy(quantity = 3, variant = VARIANT_HOLO))
        val binder = store.addBinder("Feuer", photo("covers", "cover-1"), BinderLayout(2, 2), now = 9L)
        store.setBinderSlot(binder.id, 5, "a")
        return store
    }

    @Test
    fun everythingComesBackOnANewDevice() = runBlocking {
        val store = filledStore()
        val before = store.snapshot()
        val bytes = export(store)
        wipe()

        val fresh = CollectionStore(app)
        val file = read(bytes)
        val preview = fresh.previewImport(file)
        assertEquals(2, preview.newCards)
        assertEquals(1, preview.newGroups)
        assertEquals(1, preview.newBinders)
        assertFalse(preview.hasConflicts)
        assertTrue("Die Vorschau darf nichts ändern", fresh.snapshot().isEmpty)

        fresh.applyImport(file, replace = false)
        assertEquals(before, fresh.snapshot())
        assertEquals(before, CollectionStore(app).snapshot())
        assertEquals("foto-a", File(before.items.first { it.uid == "a" }.photoPath!!).readText())
        assertEquals("cover-1", File(before.binders.single().coverPath!!).readText())
    }

    @Test
    fun importingTwiceChangesNothing() = runBlocking {
        val store = filledStore()
        val before = store.snapshot()
        val file = read(export(store))
        val preview = store.previewImport(file)
        assertEquals(2, preview.sameCards)
        assertFalse(preview.hasNew || preview.hasConflicts)

        store.applyImport(file, replace = true)
        assertEquals(before, store.snapshot())
    }

    /** Karte und Binder nach dem Export geändert: ohne "ersetzen" bleibt der Stand auf dem Gerät. */
    @Test
    fun changedCardsAreOnlyReplacedOnRequest() = runBlocking {
        val store = filledStore()
        val bytes = export(store)
        val binder = store.binders.value.single()
        store.update("a") { it.copy(quantity = 8, groupId = null, refreshedAt = 99L, card = it.card.copy(normal = Prices(trend = 50.0))) }
        store.remove("b")
        store.add(item("neu"))
        store.renameBinder(binder.id, "Umbenannt")
        store.setBinderCover(binder.id, photo("covers", "cover-2"))

        val file = read(bytes)
        val preview = store.previewImport(file)
        assertEquals(1, preview.newCards)
        assertEquals(1, preview.changedCards)
        assertEquals(1, preview.changedBinders)

        store.applyImport(file, replace = false)
        assertEquals(setOf("a", "b", "neu"), store.items.value.map { it.uid }.toSet())
        assertEquals(8, store.items.value.first { it.uid == "a" }.quantity)
        assertEquals("Umbenannt", store.binders.value.single().name)
        assertTrue(store.binders.value.single().coverPath!!.endsWith("cover-2.jpg"))
        assertFalse("Nicht übernommene Fotos bleiben draußen", File(app.filesDir, "covers/cover-1.jpg").exists())

        store.applyImport(read(bytes), replace = true)
        val replaced = store.items.value.first { it.uid == "a" }
        assertEquals(1, replaced.quantity)
        assertEquals(store.groups.value.single().id, replaced.groupId)
        assertEquals("Neuere Preise bleiben", 50.0, replaced.unitPrice!!, 0.0)
        assertTrue("Karten, die nicht in der Datei stehen, bleiben", store.items.value.any { it.uid == "neu" })
        assertEquals("Feuer", store.binders.value.single().name)
        assertEquals("cover-1", File(store.binders.value.single().coverPath!!).readText())
        assertFalse("Das ersetzte Cover wird aufgeräumt", File(app.filesDir, "covers/cover-2.jpg").exists())
    }

    /** Neuere Preise allein sind kein Unterschied, nach dem gefragt werden muss. */
    @Test
    fun priceUpdatesAreNoConflict() = runBlocking {
        val store = filledStore()
        val file = read(export(store))
        store.update("a") { it.copy(refreshedAt = 99L, card = it.card.copy(normal = Prices(trend = 50.0))) }
        assertFalse(store.previewImport(file).hasConflicts)
        store.applyImport(file, replace = true)
        assertEquals(50.0, store.items.value.first { it.uid == "a" }.unitPrice!!, 0.0)
    }

    /** Dieselbe Kategorie, auf dem neuen Handy schon von Hand angelegt: keine zweite mit gleichem Namen. */
    @Test
    fun groupsWithTheSameNameAreJoined() = runBlocking {
        val bytes = export(filledStore())
        wipe()
        val store = CollectionStore(app)
        val own = store.addGroup("lenas karten")
        store.applyImport(read(bytes), replace = false)
        assertEquals(listOf(own), store.groups.value)
        assertEquals(own.id, store.items.value.first { it.uid == "a" }.groupId)
    }

    @Test
    fun missingPhotosComeBack() = runBlocking {
        val store = filledStore()
        val bytes = export(store)
        val photo = File(store.items.value.first { it.uid == "a" }.photoPath!!)
        photo.delete()

        val file = read(bytes)
        assertEquals(1, store.previewImport(file).missingPhotos)
        store.applyImport(file, replace = false)
        assertEquals("foto-a", photo.readText())
    }

    @Test
    fun exportWithoutAPhotoStillWorks() = runBlocking {
        val store = filledStore()
        File(store.items.value.first { it.uid == "a" }.photoPath!!).delete()
        val out = ByteArrayOutputStream()
        assertEquals(1, CollectionArchive.write(out, store.snapshot(), now = 5L))
        val file = read(out.toByteArray())
        assertNull(file.data.items.first { it.uid == "a" }.photoPath)
        assertEquals(0, file.lostPhotos)
    }

    @Test
    fun foreignAndDamagedFilesAreRejected() = runBlocking {
        val good = export(filledStore())
        val bad = mapOf(
            "kein ZIP" to "Hallo".toByteArray(),
            "leer" to ByteArray(0),
            "fremdes ZIP" to zip("foto.txt" to "x"),
            "fremdes JSON" to zip("sammlung.json" to "{\"format\":\"anders\"}"),
            "kaputtes JSON" to zip("sammlung.json" to "{\"format\":"),
            "ohne Karten" to zip("sammlung.json" to "{\"format\":\"kartenscanner-sammlung\",\"version\":1}"),
            "neuere Version" to zip("sammlung.json" to "{\"format\":\"kartenscanner-sammlung\",\"version\":2}"),
            "abgeschnitten" to good.copyOf(120),
        )
        bad.forEach { (name, bytes) ->
            assertThrows(name, ImportException::class.java) { read(bytes) }
        }
    }

    /** Eine manipulierte Datei darf nichts außerhalb der Fotoordner ablegen. */
    @Test
    fun entriesCannotEscapeTheirFolder() {
        val file = read(
            zip(
                "../../boese.jpg" to "x",
                "photos/../collection.jpg" to "x",
                "collection.json" to "[]",
                "sammlung.json" to """{"format":"kartenscanner-sammlung","version":1,"groups":[],"binders":[],
                    "items":[{"uid":"a","cardId":"x","photoPath":"photos/../../boese.jpg"},{"name":"ohne Kennung"}]}""",
            ),
        )
        assertTrue(file.staged.isEmpty())
        assertNull(file.data.items.single().photoPath)
        assertEquals(1, file.unreadable)
        assertEquals(1, file.lostPhotos)
        assertFalse(staging.exists())
    }

    /** Der Weg der App: exportieren, importieren, Rückfrage beantworten. */
    @Test
    fun viewModelAsksBeforeImporting() {
        val target = Uri.parse("content://test/export.zip")
        val out = ByteArrayOutputStream()
        val resolver = shadowOf(app.contentResolver)
        resolver.registerOutputStream(target, out)
        runBlocking { filledStore() }
        val vm = MainViewModel(app)
        await { vm.items.value.size == 2 }
        vm.exportTo(target)
        await { vm.backup.value == BackupState.Idle }
        assertTrue(out.size() > 0)

        vm.changeQuantity("a", 4)
        await { vm.items.value.first { it.uid == "a" }.quantity == 5 }

        val source = Uri.parse("content://test/import.zip")
        fun open() {
            resolver.registerInputStream(source, ByteArrayInputStream(out.toByteArray()))
            vm.openImport(source)
            await { vm.backup.value is BackupState.Confirm }
        }
        open()
        assertEquals(1, (vm.backup.value as BackupState.Confirm).preview.changedCards)
        assertEquals("Vor der Antwort ändert sich nichts", 5, vm.items.value.first { it.uid == "a" }.quantity)
        vm.cancelImport()
        await { vm.backup.value == BackupState.Idle }
        assertEquals(5, vm.items.value.first { it.uid == "a" }.quantity)
        assertFalse(staging.exists())

        open()
        vm.confirmImport(replace = true)
        await { vm.backup.value == BackupState.Idle }
        assertEquals(1, vm.items.value.first { it.uid == "a" }.quantity)
    }

    /** Arbeitet die Hauptschleife ab, bis [done] gilt (höchstens zehn Sekunden). */
    private fun await(done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!done()) {
            check(System.nanoTime() < end) { "Zeit abgelaufen" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }
}
