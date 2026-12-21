package com.zeroxion.cardscanner.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Textdatei, die weder ein Absturz noch ein leerer Akku beim Schreiben zerstört: Neuer Inhalt geht erst
 * vollständig in eine Nebendatei, und die vorige Fassung bleibt als Sicherung (".bak") liegen.
 */
internal class SafeFile(private val file: File) {
    private val backup = File(file.path + ".bak")
    private val partial = File(file.path + ".tmp")

    /**
     * @param value gelesener Inhalt, oder null, wenn es noch keinen gibt oder keine Fassung lesbar war
     * @param damaged eine Fassung war unlesbar (sie bleibt als ".defekt-…" erhalten)
     */
    class Loaded<T : Any>(val value: T?, val damaged: Boolean)

    /** Liest die Datei; ist sie unlesbar, die Sicherung. [parse] wirft bei ungültigem Inhalt eine Ausnahme. */
    fun <T : Any> read(parse: (String) -> T): Loaded<T> {
        var damaged = false
        for (candidate in listOf(file, backup)) {
            println("TRACE read $candidate exists=${candidate.exists()} len=${candidate.length()}")
            if (!candidate.exists()) continue
            try {
                return Loaded(parse(candidate.readText()), damaged)
            } catch (e: Exception) {
                damaged = true
                setAside(candidate)
            }
        }
        return Loaded(null, damaged)
    }

    /** Ersetzt den Inhalt. Schlägt das fehl (etwa bei vollem Speicher), bleibt die alte Fassung lesbar. */
    fun write(text: String) {
        FileOutputStream(partial).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        if (file.exists()) file.renameTo(backup)
        if (!partial.renameTo(file)) throw IOException("${file.name} konnte nicht gespeichert werden")
    }

    /** Beiseitelegen statt überschreiben: vielleicht lässt sich der Inhalt noch retten. */
    private fun setAside(broken: File) {
        broken.renameTo(File("${broken.path}.defekt-${System.currentTimeMillis()}"))
    }
}
