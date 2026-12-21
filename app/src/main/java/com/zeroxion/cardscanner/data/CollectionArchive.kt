package com.zeroxion.cardscanner.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Die gewählte Datei lässt sich nicht importieren; [message] ist für den Nutzer gedacht. */
class ImportException(override val message: String) : IOException(message)

/**
 * Gelesene, aber noch nicht übernommene Sicherung.
 *
 * @param data Inhalt; die Fotopfade zeigen schon auf den endgültigen Platz im App-Speicher
 * @param staged endgültiger Pfad → ausgepacktes Foto, das dorthin gehört
 * @param unreadable Karten und Binder, die in der Datei unvollständig sind und fehlen werden
 * @param lostPhotos Fotos, die in der Datei stehen müssten, aber fehlen (etwa weil sie abgeschnitten ist)
 */
class ImportFile(
    val data: CollectionData,
    val staged: Map<String, File>,
    val unreadable: Int,
    val lostPhotos: Int,
)

/**
 * Sicherungsdatei der Sammlung: ein ZIP mit "sammlung.json" und den Fotos in "photos/" und "covers/".
 * Karten, Kategorien und Binder stehen darin im selben Format wie im App-Speicher ([CollectionJson]),
 * nur die Fotopfade sind relativ.
 */
internal object CollectionArchive {
    private const val FORMAT = "kartenscanner-sammlung"
    private const val VERSION = 1
    private const val JSON_ENTRY = "sammlung.json"
    private const val PHOTOS = "photos"
    private const val COVERS = "covers"

    /** Grenzen gegen kaputte oder manipulierte Dateien. */
    private const val MAX_JSON_BYTES = 64L * 1024 * 1024
    private const val MAX_PHOTO_BYTES = 32L * 1024 * 1024

    private const val NOT_A_BACKUP = "Das ist keine Sicherung aus dieser App."
    private const val DAMAGED = "Die Datei ist beschädigt oder unvollständig. Es wurde nichts importiert."

    /** Nur einfache Dateinamen: Eine Datei darf nichts außerhalb der Fotoordner ablegen. */
    private val photoEntry = Regex("($PHOTOS|$COVERS)/([A-Za-z0-9_-]+\\.jpg)")

    /** Schreibt die Sicherung und liefert die Zahl der Fotos, die auf dem Gerät fehlten. */
    fun write(target: OutputStream, data: CollectionData, now: Long): Int {
        // Fotos, die auf dem Gerät fehlen, werden gar nicht erst eingetragen: Was eingetragen ist, muss auch drin sein.
        val present = data.photoPaths.filterTo(HashSet()) { File(it).isFile }
        fun entry(folder: String, path: String?) = path?.takeIf { it in present }?.let { "$folder/${File(it).name}" }
        ZipOutputStream(target.buffered()).use { zip ->
            val json = JSONObject()
                .put("format", FORMAT)
                .put("version", VERSION)
                .put("exportedAt", now)
                .put(
                    "items",
                    JSONArray(CollectionJson.encodeItems(data.items.map { it.copy(photoPath = entry(PHOTOS, it.photoPath)) })),
                )
                .put("groups", JSONArray(CollectionJson.encodeGroups(data.groups)))
                .put(
                    "binders",
                    JSONArray(CollectionJson.encodeBinders(data.binders.map { it.copy(coverPath = entry(COVERS, it.coverPath)) })),
                )
            zip.putNextEntry(ZipEntry(JSON_ENTRY))
            zip.write(json.toString().toByteArray())
            zip.closeEntry()

            // JPEGs sind schon komprimiert; nochmals packen kostet nur Zeit.
            zip.setLevel(0)
            val photos = LinkedHashMap<String, String>()
            data.items.forEach { item -> entry(PHOTOS, item.photoPath)?.let { photos[it] = item.photoPath!! } }
            data.binders.forEach { binder -> entry(COVERS, binder.coverPath)?.let { photos[it] = binder.coverPath!! } }
            for ((name, path) in photos) {
                File(path).inputStream().use { source ->
                    zip.putNextEntry(ZipEntry(name))
                    source.copyTo(zip)
                    zip.closeEntry()
                }
            }
        }
        return data.photoPaths.size - present.size
    }

    /**
     * Liest eine Sicherung. Die Fotos landen vorerst in [staging]; am Bestand ändert sich nichts.
     * [filesDir] ist der App-Speicher, in dem die Fotos später liegen.
     */
    fun read(source: InputStream, staging: File, filesDir: File): ImportFile {
        var json: String? = null
        val staged = HashMap<String, File>()
        try {
            ZipInputStream(source.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == JSON_ENTRY) {
                        json = zip.readLimited()
                        continue
                    }
                    if (!photoEntry.matches(entry.name)) continue
                    val file = File(staging, entry.name)
                    val folder = checkNotNull(file.parentFile)
                    if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Speicherordner fehlt")
                    file.outputStream().use { zip.copyLimited(it, MAX_PHOTO_BYTES) }
                    staged[File(filesDir, entry.name).absolutePath] = file
                }
            }
        } catch (e: java.util.zip.ZipException) {
            throw ImportException(DAMAGED)
        } catch (e: java.io.EOFException) {
            throw ImportException(DAMAGED)
        }
        return parse(json ?: throw ImportException(NOT_A_BACKUP), staged, filesDir)
    }

    private fun parse(text: String, staged: Map<String, File>, filesDir: File): ImportFile = try {
        val root = JSONObject(text)
        if (root.str("format") != FORMAT) throw ImportException(NOT_A_BACKUP)
        if (root.optInt("version", 0) > VERSION) {
            throw ImportException("Die Sicherung stammt aus einer neueren Version der App. Bitte aktualisiere zuerst die App.")
        }
        val items = root.getJSONArray("items")
        val groups = root.getJSONArray("groups")
        val binders = root.getJSONArray("binders")

        val lost = HashSet<String>()

        /** Endgültiger Pfad, wenn das Foto in der Datei steckt oder schon auf dem Gerät liegt; sonst null. */
        fun resolve(entry: String?): String? {
            if (entry == null) return null
            val file = File(filesDir, entry)
            if (photoEntry.matches(entry) && (file.absolutePath in staged || file.isFile)) return file.absolutePath
            lost += entry
            return null
        }

        val data = CollectionData(
            items = CollectionJson.decodeItems(items.toString()).map { it.copy(photoPath = resolve(it.photoPath)) },
            groups = CollectionJson.decodeGroups(groups.toString()),
            binders = CollectionJson.decodeBinders(binders.toString()).map { it.copy(coverPath = resolve(it.coverPath)) },
        )
        val unreadable = items.length() - data.items.size + binders.length() - data.binders.size
        ImportFile(data, staged, unreadable, lost.size)
    } catch (e: JSONException) {
        throw ImportException(DAMAGED)
    }

    private fun InputStream.readLimited(): String {
        val out = java.io.ByteArrayOutputStream()
        copyLimited(out, MAX_JSON_BYTES)
        return out.toString("UTF-8")
    }

    private fun InputStream.copyLimited(out: OutputStream, limit: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val n = read(buffer)
            if (n < 0) return
            total += n
            if (total > limit) throw ImportException(DAMAGED)
            out.write(buffer, 0, n)
        }
    }
}
