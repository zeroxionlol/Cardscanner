package com.zeroxion.cardscanner.scan

/** Eine erkannte Textzeile mit ihrer Lage im Foto (Pixel). Fehlt die waagerechte Lage, sind beide Werte 0. [angle]: Drehung im Uhrzeigersinn in Grad. */
data class OcrLine(
    val text: String,
    val top: Int,
    val bottom: Int,
    val left: Int = 0,
    val right: Int = 0,
    val angle: Float = 0f,
) {
    val height: Int get() = bottom - top
    val centerY: Int get() = (top + bottom) / 2
}

/** Eine gelesene Kartennummer mit Setgröße ("125/197"). */
data class CardNumber(val localId: String, val setTotal: Int?)

/**
 * Was sich aus dem Kartentext ablesen ließ.
 *
 * @param setCode aufgedrucktes Set-Kürzel neben der Nummer ("MEP", "SVI")
 * @param dexId Pokédex-Nummer aus der Zeile unter dem Bild ("Nr. 0103")
 * @param hp Kraftpunkte oben rechts
 * @param attacks größer gedruckte Zeilen der unteren Hälfte, vermutlich Namen von Attacken
 * @param otherNumbers abweichende Lesarten der Kartennummer aus anderen Durchgängen
 */
data class ParsedCard(
    val names: List<String>,
    val localId: String?,
    val setTotal: Int?,
    val setCode: String? = null,
    val dexId: Int? = null,
    val hp: Int? = null,
    val otherNumbers: List<CardNumber> = emptyList(),
    val attacks: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = names.isEmpty() && localId == null && attacks.isEmpty()

    /** Nummer samt Set (über Setgröße oder Kürzel): damit ist die Karte in der Regel eindeutig. */
    val hasSetNumber: Boolean get() = localId != null && (setTotal != null || setCode != null)
}

/**
 * Liest aus dem erkannten Text einer Karte den Namen (große Zeile oben)
 * und die Kartennummer unten – als "136/189" oder, bei Promos und Energien
 * ohne Setgröße, als Set-Kürzel mit Nummer ("MEP DE 094").
 * Reines Kotlin ohne Android, damit es sich einfach testen lässt.
 */
object CardTextParser {
    private val fraction =
        Regex("""(?<![A-Za-z0-9])([A-Za-z]{0,3}\d{1,3})\s*/\s*([A-Za-z]{0,3}\d{2,3})(?![0-9])""")
    /** Wie [fraction], aber tolerant gegenüber typischen Lesefehlern (O statt 0, l/I statt 1). */
    private val looseFraction =
        Regex("""(?<![A-Za-z0-9])([0-9OoIl|]{1,3})\s*/\s*([0-9OoIl|]{2,3})(?![A-Za-z0-9])""")
    /** Promos bis Schwert & Schild: das Kürzel gehört zur Nummer ("SWSH123"). */
    private val promo =
        Regex("""(?<![A-Z0-9])(SWSH|SM|XY|BW|HGSS|DP)\s?(\d{1,3})(?![0-9])""")
    /**
     * Aufdruck seit Karmesin & Purpur: Set-Kürzel, Sprache, Nummer – "MEP DE 094", "OBF DE 125/197".
     * Promos und Energien haben keine Setgröße; dort führt nur das Kürzel zum Set.
     */
    private val coded = Regex(
        """(?<![A-Za-z0-9])([A-Z0-9]{2,4})\s*(?:DE|EN|FR|IT|ES|PT)\s*([0-9OoIl|]{1,3})""" +
            """(?:\s*/\s*[0-9OoIl|]{2,3})?(?![A-Za-z0-9])""",
    )
    /** Wie [coded], wenn das winzige Sprachkürzel fehlt oder verlesen wurde ("MEP 094", "MEE oE 016"). */
    private val codedLoose = Regex(
        """(?<![A-Za-z0-9])([A-Z][A-Z0-9]{2,3})\s+(?:[A-Za-z0-9]{1,2}\s+)?(\d{3})(?![A-Za-z0-9]|\s*/)""",
    )
    /** Allein stehende dreistellige Nummer in der untersten Zeile ("016 Illustr. …"). */
    private val bareNumber = Regex("""(?<![A-Za-z0-9/.,])(\d{3})(?![A-Za-z0-9/.,%])""")
    /** Pokédex-Nummer: "Nr. 0103", "NO. 0103", "N° 0103". */
    private val dexNumber = Regex("""(?i)(?<![A-Za-z])N[ro°º]\s*[.,:]?\s*([0-9O]{3,4})(?![0-9])""")
    private val hitPoints =
        Regex("""(?i)\b(?:KP|HP|PV|PS)\s*\d{2,3}\b|\b\d{2,3}\s*(?:KP|HP|PV|PS)\b""")
    /** Nur die Zahl: "KP 120" oder "120 KP". */
    private val hitPointValue = Regex("""(?i)\b(?:KP|HP|PV|PS)\s*(\d{2,3})(?!\d)|(?<!\d)(\d{2,3})\s*(?:KP|HP|PV|PS)\b""")
    private val stage =
        Regex("""(?i)\b(?:BASIS|BASIC|DE BASE|BASE|PHASE\s*\d|STAGE\s*\d|STUFE\s*\d|NIVEAU\s*\d)\b""")
    /** Entwicklungsstufen auf japanischen, koreanischen und chinesischen Karten. */
    private val asianStage =
        Regex("""たね|[12１２]\s*進化|기본|[12]\s*진화|基礎|基础|[12一二]\s*[階阶]\s*[進进]化""")
    private val evolves =
        Regex("""(?i)^\s*(entwickelt\s*sich|evolves\s*from|weiterentwicklung|évolution d|evolution d)""")
    /** "Entwickelt sich aus Mew-V": bei VMAX und VSTAR steht hier in klarer Schrift derselbe Name noch einmal. */
    private val evolvesFromV =
        Regex("""^\W*(?i:entwickelt\s*sich\s*aus|evolves\s*from|[ée]volution\s*de)\s*(\p{L}.*?)[\s-]*V\s*$""")
    /** Das schräge Logo klebt beim Lesen oft am Namen: "MewVMAX", verlesen "MewVAaY". */
    private val gluedLogo = Regex("""^(\p{Lu}[\p{L}'’.-]*\p{Ll})(V[A-Za-z]{0,5})$""")
    private val logos = listOf("VMAX", "VSTAR", "V")
    /** Logos der Kampfstile und der Dynamax-Aufdruck: groß gedruckt, aber nie der Name der Karte. */
    private val badges = listOf(
        "fusionsangriff", "fusions", "angriff", "fokussierterangriff", "fokussierter", "fließenderangriff", "fließender",
        "fusionstrike", "singlestrike", "rapidstrike", "strike", "dynamax", "gigadynamax",
    )
    private val spaces = Regex("""\s+""")
    private val idPattern = Regex("""^([A-Z]*)0*(\d+)$""")
    private val labels = setOf(
        "trainer", "item", "artikel", "unterstützer", "unterstuetzer", "supporter",
        "stadion", "stadium", "energie", "energy", "pokémon", "pokemon",
        "ausrüstung", "pokémon-ausrüstung", "tool", "tera", "ex", "v", "vmax", "vstar", "gx",
    )
    private val suffixes = setOf("ex", "v", "vmax", "vstar", "gx", "v-union", "break", "lv.x")

    /**
     * @param lines Text des ganzen Fotos
     * @param bottomLines derselbe untere Rand, vergrößert gelesen (bevorzugt für die Kartennummer)
     */
    fun parse(lines: List<OcrLine>, bottomLines: List<OcrLine> = emptyList()): ParsedCard {
        val usable = lines.filter { it.text.isNotBlank() }
        val usableBottom = bottomLines.filter { it.text.isNotBlank() }
        if (usable.isEmpty() && usableBottom.isEmpty()) return ParsedCard(emptyList(), null, null)

        val all = usable + usableBottom
        val minTop = all.minOf { it.top }
        val maxBottom = all.maxOf { it.bottom }
        val span = (maxBottom - minTop).coerceAtLeast(1)

        // Kartennummer: erst im vergrößerten unteren Rand suchen, dann im ganzen Foto – jeweils von unten.
        val numberSources = listOf(
            usableBottom.sortedByDescending { it.centerY },
            usable.sortedByDescending { it.centerY },
        )
        val lowerHalf = minTop + span / 2
        val lastLines = minTop + span * 0.86
        var localId: String? = null
        var total: Int? = null
        var setCode: String? = null

        // 1) "136/189": Nummer und Setgröße. Lesen mehrere Durchgänge Verschiedenes, entscheidet die Mehrheit;
        // bei Gleichstand die vergrößerte Lesung vor dem ganzen Foto.
        val readings = numberSources.flatten().mapNotNull { line ->
            fraction.find(line.text)?.let { hit ->
                CardNumber(fixDigits(hit.groupValues[1].uppercase()), hit.groupValues[2].filter { it.isDigit() }.toIntOrNull())
            }
        }.groupBy { normalizeId(it.localId) to it.setTotal }.values.sortedByDescending { it.size }
        val otherNumbers = readings.drop(1).map { it.first() }.take(2)
        readings.firstOrNull()?.first()?.let {
            localId = it.localId
            total = it.setTotal
        }
        if (localId == null) {
            for (source in numberSources) {
                val hit = source.firstNotNullOfOrNull { line ->
                    looseFraction.findAll(line.text).firstOrNull { m ->
                        m.groupValues[1].any { it.isDigit() } && m.groupValues[2].any { it.isDigit() }
                    }
                } ?: continue
                localId = asDigits(hit.groupValues[1])
                total = asDigits(hit.groupValues[2]).toIntOrNull()
                break
            }
        }

        // 2) "MEP DE 094": Set-Kürzel mit Nummer. Das Kürzel hilft auch neben einer Setgröße.
        val codedHit = numberSources.firstNotNullOfOrNull { source ->
            source.filter { it.centerY > lowerHalf }.firstNotNullOfOrNull { line ->
                coded.findAll(line.text).firstOrNull { isSetCode(it.groupValues[1]) && it.groupValues[2].any(Char::isDigit) }
            }
        }
        if (codedHit != null) {
            setCode = codedHit.groupValues[1]
            if (localId == null) localId = asDigits(codedHit.groupValues[2])
        }

        // 3) Ältere Promos: "SWSH123".
        if (localId == null) {
            for (source in numberSources) {
                val hit = source
                    .filter { it.centerY > lowerHalf }
                    .firstNotNullOfOrNull { promo.find(it.text.uppercase()) } ?: continue
                localId = hit.groupValues[1] + hit.groupValues[2]
                break
            }
        }

        // 4) Kürzel und Nummer ohne lesbare Sprache, zuletzt die Nummer allein – nur in den untersten Zeilen.
        if (localId == null) {
            val hit = numberSources.firstNotNullOfOrNull { source ->
                source.filter { it.centerY >= lastLines }.firstNotNullOfOrNull { line ->
                    codedLoose.findAll(line.text).firstOrNull { isSetCode(it.groupValues[1]) }
                }
            }
            if (hit != null) {
                setCode = hit.groupValues[1]
                localId = hit.groupValues[2]
            }
        }
        if (localId == null) {
            localId = numberSources.firstNotNullOfOrNull { source ->
                source.filter { it.centerY >= lastLines && '©' !in it.text }
                    .firstNotNullOfOrNull { bareNumber.find(it.text) }
            }?.groupValues?.get(1)
        }

        val dexId = (usable.sortedBy { it.centerY } + usableBottom)
            .firstNotNullOfOrNull { dexNumber.find(it.text) }
            ?.let { it.groupValues[1].replace('O', '0', ignoreCase = true).toIntOrNull() }
            ?.takeIf { it in 1..1999 }

        val topZone = usable.filter { it.centerY <= minTop + span * 0.25 }
        val pool = topZone.ifEmpty { usable }
        val printed = pool
            .sortedByDescending { it.height }
            .map { repairLogo(cleanName(it.text)) }
            .filter { name -> name.count { it.isLetter() } >= minLetters(name) }
            .filterNot { isBadge(it) }
        val names = withEvolutionHint(printed, pool).distinct().take(3)

        return ParsedCard(names, localId, total, setCode, dexId, readHitPoints(topZone), otherNumbers, readAttacks(usable, minTop, span))
    }

    /**
     * Namen der Attacken: kurze Zeilen in der unteren Kartenhälfte, größer gedruckt als der Text darunter.
     * Sie stehen in schlichter Schrift da und bleiben lesbar, wenn Name und Nummer im Glitzer untergehen.
     */
    private fun readAttacks(lines: List<OcrLine>, minTop: Int, span: Int): List<String> = lines
        .filter { it.centerY > minTop + span * 0.45 && it.centerY < minTop + span * 0.86 }
        .sortedByDescending { it.height }
        .map { line -> spaces.replace(line.text.replace(Regex("""[^\p{L}'’ -]"""), " "), " ").trim(' ', '-', '\'') }
        .filter { text ->
            val letters = text.count { it.isLetter() }
            letters in 5..30 && text.first().isUpperCase() && text.count { it == ' ' } <= 3 &&
                fieldLabels.none { text.startsWith(it, ignoreCase = true) }
        }
        .distinct()
        .take(3)

    /** Beschriftungen unter den Attacken, die keine Attacken sind. */
    private val fieldLabels =
        listOf("Schwäche", "Schwache", "Resistenz", "Rückzug", "Ruckzug", "Weakness", "Resistance", "Retreat", "VMAX", "Illustr")

    /**
     * Ergänzt den Namen aus der Zeile "Entwickelt sich aus Mew-V". Sie ist schlicht gedruckt und oft
     * noch lesbar, wenn der große Name im Glitzer untergeht.
     */
    private fun withEvolutionHint(names: List<String>, pool: List<OcrLine>): List<String> {
        val base = pool.firstNotNullOfOrNull { evolvesFromV.find(it.text.trim()) }
            ?.groupValues?.get(1)?.let { cleanName(it) }
            ?.takeIf { it.length >= minLetters(it) } ?: return names
        if (names.any { it.startsWith("$base ", ignoreCase = true) }) return names
        val star = names.any { it.endsWith(" VSTAR") } || pool.any { it.text.contains("VSTAR", ignoreCase = true) }
        return listOf("$base ${if (star) "VSTAR" else "VMAX"}") + names
    }

    /** Die Zeile "Entwickelt sich aus …", auch verlesen ("Entwickeitsich als Mel"): sie nennt eine andere Karte. */
    private fun isEvolutionLine(raw: String): Boolean {
        if (evolves.containsMatchIn(raw)) return true
        val letters = raw.lowercase().filter { it.isLetter() }
        return evolutionStarts.any { letters.length > it.length && levenshtein(letters.take(it.length), it) <= it.length / 4 }
    }

    private val evolutionStarts = listOf("entwickeltsich", "evolvesfrom")

    private fun isBadge(name: String): Boolean {
        val word = name.lowercase().filter { it.isLetter() }
        return badges.any { levenshtein(word, it) <= it.length / 6 }
    }

    /**
     * Trennt das V-, VMAX- oder VSTAR-Logo vom Namen und berichtigt es: "VAX MewVAaY" wird zu "Mew VMAX".
     * Das kleine Abzeichen links neben dem Namen fällt weg, wenn das Logo auch dahinter steht.
     */
    private fun repairLogo(name: String): String {
        val words = name.split(' ').filter { it.isNotEmpty() }.flatMap { word ->
            val glued = gluedLogo.find(word)
            val logo = glued?.let { logoOf(it.groupValues[2]) }
            if (glued != null && logo != null) listOf(glued.groupValues[1], logo)
            else listOf(if (word.length > 2) logoOf(word, strict = true) ?: word else word)
        }
        return if (words.size > 2 && words.first() in logos && words.last() in logos) words.drop(1).joinToString(" ")
        else words.joinToString(" ")
    }

    /** Das Logo, dem [text] am ähnlichsten sieht, oder null. [strict]: höchstens ein falscher Buchstabe. */
    private fun logoOf(text: String, strict: Boolean = false): String? {
        if (!text.startsWith('V') || (strict && text.any { it.isLowerCase() })) return null
        val upper = text.uppercase()
        val best = (if (strict) logos.dropLast(1) else logos).minByOrNull { levenshtein(upper, it) } ?: return null
        return best.takeIf { levenshtein(upper, it) <= if (strict) 1 else 2 }
    }

    /** Kraftpunkte aus der Kopfzeile: immer ein Vielfaches von 10. */
    private fun readHitPoints(topZone: List<OcrLine>): Int? {
        val labelled = topZone.firstNotNullOfOrNull { hitPointValue.find(it.text) }
            ?.let { hit -> hit.groupValues.drop(1).first { it.isNotEmpty() } }
        // Das winzige "KP" wird oft getrennt oder gar nicht gelesen; die Zahl steht dann allein rechts oben.
        val middle = topZone.maxOfOrNull { it.right }?.div(2) ?: 0
        val value = labelled ?: topZone.firstOrNull { line ->
            line.left > middle && line.text.trim().let { text -> text.length in 2..3 && text.all { it in '0'..'9' } }
        }?.text?.trim()
        return value?.toIntOrNull()?.takeIf { it in 30..400 && it % 10 == 0 }
    }

    /** Wörter, die wie ein Set-Kürzel aussehen, aber keins sind (KP-Angaben, Regelkästen …). */
    private val notSetCodes = setOf("KP", "HP", "PV", "PS", "NR", "NO", "GEW", "GX", "EX", "VMAX", "TAG", "TEAM")

    private fun isSetCode(code: String): Boolean =
        code.any { it.isLetter() } && code !in notSetCodes && promo.matchEntire(code + "1") == null

    /**
     * Schreibweisen, unter denen ein gelesenes Kürzel in der Datenbank stehen kann. Das Regelzeichen
     * davor (ein Buchstabe im Kästchen) klebt beim Lesen manchmal am Kürzel: "JMEP" statt "MEP".
     */
    fun setCodeCandidates(code: String): List<String> {
        val upper = code.trim().uppercase()
        return listOfNotNull(upper, upper.drop(1).takeIf { upper.length == 4 && upper[0].isLetter() })
    }

    private fun asDigits(token: String): String =
        token.map { c ->
            when (c) {
                'O', 'o' -> '0'
                'I', 'l', '|' -> '1'
                else -> c
            }
        }.joinToString("")

    /** "I17" oder "O49" sind verlesene Ziffern, "TG12" oder "SV107" echte Kennungen. */
    private fun fixDigits(id: String): String {
        val prefix = id.takeWhile { !it.isDigit() }
        return if (prefix.isNotEmpty() && prefix.all { it == 'O' || it == 'I' || it == 'L' }) {
            prefix.map { if (it == 'O') '0' else '1' }.joinToString("") + id.drop(prefix.length)
        } else id
    }

    /** Namen in japanischer, koreanischer oder chinesischer Schrift sind oft nur zwei Zeichen lang. */
    private fun minLetters(text: String): Int = if (text.any { it.code >= 0x2E80 }) 2 else 3

    /** Entfernt KP-Angaben, Entwicklungsstufen und Sonderzeichen aus einer Namenszeile. */
    fun cleanName(raw: String): String {
        if (isEvolutionLine(raw)) return ""
        var s = hitPoints.replace(raw, " ")
        s = stage.replace(s, " ")
        s = asianStage.replace(s, " ")
        s = buildString {
            for (c in s) {
                val keep = c.isLetter() || c == '-' || c == '\'' || c == '’' || c == '.' ||
                    c == ' ' || c == '♀' || c == '♂'
                append(if (keep) c else ' ')
            }
        }
        s = spaces.replace(s, " ").trim().trim('-', '.', '\'', ' ')
        if (s.lowercase() in labels) return ""
        return s
    }

    /**
     * Suchbegriffe für die Namenssuche. Zuerst der Name ohne Zusatz (ex, V …):
     * so findet "Glurak ex" sowohl "Glurak EX" als auch "Glurak-ex".
     */
    fun searchTerms(name: String): List<String> {
        val words = name.replace('-', ' ').split(' ').filter { it.isNotBlank() }
        val core = words.filterNot { it.lowercase() in suffixes }
        val base = core.joinToString(" ")
        val longest = core.maxByOrNull { it.length } ?: ""
        return listOf(base, longest, name).filter { it.length >= minLetters(it) }.distinct()
    }

    /**
     * Bruchstücke für die Suche nach einem verlesenen Namen. Die Datenbank findet nur, was wörtlich im
     * Namen vorkommt; steckt in "Giurak" ein Lesefehler, ist aber wenigstens eine Hälfte fehlerfrei.
     */
    fun fragments(name: String): List<String> {
        val word = name.split(' ', '-').filterNot { it.lowercase() in suffixes }.maxByOrNull { it.length } ?: ""
        if (word.length < 6) return emptyList()
        val half = word.length / 2
        return listOf(word.take(half), word.takeLast(half))
    }

    /** Vergleicht Kartennummern unabhängig von führenden Nullen und Großschreibung ("004" = "4"). */
    fun sameLocalId(a: String, b: String): Boolean = normalizeId(a) == normalizeId(b)

    private fun normalizeId(id: String): String {
        val upper = id.trim().uppercase()
        val match = idPattern.find(upper) ?: return upper
        return match.groupValues[1] + match.groupValues[2]
    }

    /** Ähnlichkeit zweier Namen von 0 bis 1. */
    fun similarity(a: String, b: String): Double {
        val x = a.lowercase().replace('-', ' ').trim()
        val y = b.lowercase().replace('-', ' ').trim()
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        if (x.contains(y) || y.contains(x)) return 0.8
        val distance = levenshtein(x, y)
        return (1.0 - distance.toDouble() / maxOf(x.length, y.length)).coerceIn(0.0, 1.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[b.length]
    }
}
