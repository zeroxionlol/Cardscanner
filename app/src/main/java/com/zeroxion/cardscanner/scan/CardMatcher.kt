package com.zeroxion.cardscanner.scan

import com.zeroxion.cardscanner.data.CardBrief
import com.zeroxion.cardscanner.data.CardInfo
import com.zeroxion.cardscanner.data.ScanLangs
import com.zeroxion.cardscanner.data.TcgDexApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Sucht zu einem gelesenen Kartentext die passenden Karten in der Datenbank. */
object CardMatcher {
    /** @param lang Sprache der Datenbank, in der die Karte gefunden wurde */
    private class Scored(val brief: CardBrief, val score: Int, val lang: String)

    /** Ab dieser Wertung gilt eine Karte als sicher erkannt; die Namenssuche entfällt dann. */
    private const val CERTAIN = 95

    /** So viele Karten werden höchstens anhand ihres Bildes verglichen (je rund 20 KB). */
    private const val MAX_IMAGES = 40
    private const val IMAGE_TIME_NANOS = 6_000_000_000L

    /**
     * Sammlungen mit Nachdrucken alter Karten samt Jubiläums-Stempel. Auf ihnen steht die Nummer
     * des Originals ("114/264"), in der Datenbank sind sie aber eigene Karten mit eigenem Preis.
     */
    private val stampedReprintSets = listOf("30th-c")

    private fun nameBonus(candidate: String, names: List<String>): Int =
        names.maxOfOrNull { (CardTextParser.similarity(candidate, it) * 20).toInt() } ?: 0

    /**
     * Wertung für Nummer + Setgröße. Eine verlesene Ziffer führt zu einer fremden Karte; passt der
     * Name gar nicht, soll sie deshalb nicht vor der richtigen landen. Englische Ersatztreffer
     * heißen anders als aufgedruckt, dort sagt der Name nichts aus.
     */
    private fun numberScore(candidate: String, names: List<String>, comparable: Boolean): Int {
        val bonus = nameBonus(candidate, names)
        return when {
            names.isEmpty() || (!comparable && bonus < 12) -> 82
            bonus < 8 -> 72 + bonus / 2
            else -> 78 + bonus
        }
    }

    /** Fremde Motive erreichen selten mehr als 0,4, dasselbe Motiv auch mit Glanz meist über 0,7. */
    private fun artBonus(similarity: Float): Int = ((similarity - 0.3f) * 50f).toInt().coerceIn(0, 30)

    private fun setIdOf(cardId: String): String = cardId.substringBeforeLast('-')

    /** Alle Karten der Sammlungen mit Jubiläums-Logo, samt der Sprache, in der sie gefunden wurden. */
    private suspend fun reprintPool(lang: String): List<Pair<CardBrief, String>> = withContext(Dispatchers.IO) {
        runCatching {
            stampedReprintSets.flatMap { setId ->
                TcgDexApi.setCards(lang, setId).map { it to lang } +
                    if (lang != "en") TcgDexApi.setCards("en", setId).map { it to "en" } else emptyList()
            }.distinctBy { it.first.id }
        }.getOrDefault(emptyList())
    }

    /** Der Nachdruck aus [pool]. Gleicher Name genügt nicht ("Pikachu" gibt es hundertfach): es muss dieselbe Karte sein. */
    private suspend fun twinOf(id: String, name: String, pool: List<Pair<CardBrief, String>>): Pair<CardBrief, String>? =
        pool.filter { CardTextParser.similarity(it.first.name, name) >= 0.99 }
            .firstOrNull { (candidate, _) ->
                withContext(Dispatchers.IO) { runCatching { TcgDexApi.samePrint(candidate.id, id) }.getOrDefault(false) }
            }

    /** Nachdruck mit Jubiläums-Logo zu einer von Hand gewählten Karte, oder null. */
    suspend fun stampedReprint(card: CardInfo): CardInfo? {
        if (ScanLangs.isAsian(card.lang) || card.setId in stampedReprintSets) return null
        val (brief, foundIn) = twinOf(card.id, card.name, reprintPool(card.lang)) ?: return null
        return withContext(Dispatchers.IO) { runCatching { TcgDexApi.card(foundIn, brief.id) }.getOrNull() }
            ?.copy(reprintOf = card.id)
    }

    /** Beste Treffer zuerst, höchstens acht (plus gestempelte Nachdrucke direkt hinter ihrem Original).
     *
     * @param art vergleicht das fotografierte Motiv mit Datenbankbildern; entscheidet, wenn der Text nicht reicht
     */
    suspend fun find(parsed: ParsedCard, lang: String, art: ArtComparer? = null): List<CardInfo> = coroutineScope {
        val scored = LinkedHashMap<String, Scored>()
        fun offer(brief: CardBrief, score: Int, foundIn: String = lang) {
            val old = scored[brief.id]
            when {
                old == null || old.score < score ->
                    scored[brief.id] = Scored(brief, score, if (old?.lang == lang) lang else foundIn)
                // Gleiche Karte, schwächerer Treffer: merken, dass es sie auch in der gewünschten Sprache gibt.
                foundIn == lang && old.lang != lang -> scored[brief.id] = Scored(old.brief, old.score, lang)
            }
        }

        val localId = parsed.localId
        val asian = ScanLangs.isAsian(lang)
        val setTotal = parsed.setTotal
        // Westliche Sprachen teilen sich die Set-Kennungen; die englische Datenbank ist am vollständigsten.
        val english = lang != "en" && !asian

        /**
         * Karten eines Sets mit der gelesenen Nummer. Neue Promos fehlen in der deutschen oder
         * französischen Datenbank oft noch – dann zählt der englische Eintrag.
         */
        fun numbered(setId: String, id: String): List<Pair<CardBrief, String>> {
            val local = TcgDexApi.setCards(lang, setId).filter { CardTextParser.sameLocalId(it.localId, id) }
            if (local.isNotEmpty() || !english) return local.map { it to lang }
            return TcgDexApi.setCards("en", setId)
                .filter { CardTextParser.sameLocalId(it.localId, id) }
                .map { it to "en" }
        }

        // 1) Set-Kürzel + Nummer ("MEP DE 094"): der einzige Weg zu Promos und Energien ohne Setgröße.
        val setCode = parsed.setCode
        if (localId != null && setCode != null && !asian) {
            val setIds = withContext(Dispatchers.IO) {
                CardTextParser.setCodeCandidates(setCode)
                    .firstNotNullOfOrNull { code -> TcgDexApi.setIdsByCode(code).takeIf { it.isNotEmpty() } }
                    .orEmpty()
            }
            setIds.take(4)
                .map { setId -> async(Dispatchers.IO) { numbered(setId, localId) } }
                .awaitAll().flatten()
                .forEach { (card, foundIn) -> offer(card, CERTAIN + nameBonus(card.name, parsed.names), foundIn) }
        }

        // 2) Nummer + Setgröße ("136/189") grenzen das Set meist eindeutig ein.
        suspend fun offerNumbered(number: CardNumber, penalty: Int) {
            val wantedTotal = number.setTotal ?: return
            val sets = withContext(Dispatchers.IO) {
                val digital = TcgDexApi.digitalSetIds()
                // Asiatische Karten haben eigene Sets; westliche teilen sich die englische Set-Liste.
                TcgDexApi.sets(if (asian) lang else "en")
                    .filter { it.official == wantedTotal || it.total == wantedTotal }
                    .filterNot { it.id.lowercase() in digital }
                    .take(8)
            }
            sets.map { set -> async(Dispatchers.IO) { numbered(set.id, number.localId) } }
                .awaitAll().flatten()
                .forEach { (card, foundIn) ->
                    offer(card, numberScore(card.name, parsed.names, foundIn == lang) - penalty, foundIn)
                }
        }
        if (localId != null) offerNumbered(CardNumber(localId, setTotal), penalty = 0)
        // Passt die Karte nicht zum Namen, war vielleicht eine andere Lesart der Nummer die richtige.
        if (scored.values.none { it.score >= 90 }) {
            for (other in parsed.otherNumbers) offerNumbered(other, penalty = 3)
        }

        // 3) Pokédex-Nummer + Kartennummer: unabhängig von Sprache und Schrift des Namens.
        val dexId = parsed.dexId
        if (localId != null && dexId != null && !asian && scored.values.none { it.score >= 78 }) {
            withContext(Dispatchers.IO) { runCatching { TcgDexApi.searchByDex("en", dexId, localId) }.getOrDefault(emptyList()) }
                .filter { CardTextParser.sameLocalId(it.localId, localId) }
                .asReversed()
                .forEach { offer(it, 70 + nameBonus(it.name, parsed.names), "en") }
        }

        /** Karten, deren Set die gelesene Setgröße hat: dort ist eher die Nummer verlesen als das Set. */
        val sameSizeSets: Set<String> = if (setTotal == null) emptySet() else withContext(Dispatchers.IO) {
            runCatching { TcgDexApi.sets(if (asian) lang else "en") }.getOrDefault(emptyList())
                .filter { it.official == setTotal }.map { it.id }.toSet()
        }

        // 4) Namenssuche, mit der Nummer gegengeprüft.
        for (name in parsed.names.take(2)) {
            if (scored.values.any { it.score >= CERTAIN }) break
            for (term in CardTextParser.searchTerms(name)) {
                val local = withContext(Dispatchers.IO) { TcgDexApi.searchByName(lang, term) }
                val numberFound = localId != null && local.any { CardTextParser.sameLocalId(it.localId, localId) }
                // Englisch dazu, wenn die Sprache nichts kennt – oder zwar den Namen, aber nicht diese Nummer.
                val foreign = when {
                    !english || numberFound -> emptyList()
                    local.isEmpty() -> withContext(Dispatchers.IO) { TcgDexApi.searchByName("en", term) }
                    localId != null -> withContext(Dispatchers.IO) { TcgDexApi.searchByName("en", term) }
                        .filter { CardTextParser.sameLocalId(it.localId, localId) }
                    else -> emptyList()
                }
                val hits = local.map { it to lang } + foreign.map { it to "en" }
                if (hits.isEmpty()) continue
                // Die API liefert alt → neu; bei gleicher Wertung sollen neuere Karten vorn stehen.
                for ((hit, foundIn) in hits.asReversed()) {
                    val idMatch = localId != null && CardTextParser.sameLocalId(hit.localId, localId)
                    val base = when {
                        idMatch -> 60
                        setIdOf(hit.id) in sameSizeSets -> 45
                        localId == null -> 30
                        else -> 5
                    }
                    offer(hit, base + nameBonus(hit.name, listOf(name)), foundIn)
                }
                break
            }
        }

        // Name verlesen: mit seinen Hälften suchen und nur ähnlich geschriebene Namen gelten lassen.
        if (scored.isEmpty()) {
            for (name in parsed.names.take(2)) {
                for (fragment in CardTextParser.fragments(name)) {
                    withContext(Dispatchers.IO) { TcgDexApi.searchByName(lang, fragment) }
                        .asReversed()
                        .filter { CardTextParser.similarity(it.name, name) >= 0.6 }
                        .forEach { hit ->
                            val idMatch = localId != null && CardTextParser.sameLocalId(hit.localId, localId)
                            val base = if (idMatch) 55 else if (setIdOf(hit.id) in sameSizeSets) 40 else 20
                            offer(hit, base + nameBonus(hit.name, listOf(name)))
                        }
                }
                if (scored.isNotEmpty()) break
            }
        }

        // 5) Attacken: auf Holokarten oft das Einzige, was noch lesbar ist. Zwei passende Attacken wiegen
        // so viel wie Name und Nummer zusammen, eine einzelne teilen sich viele Karten.
        if (parsed.attacks.isNotEmpty() && scored.values.none { it.score >= 78 }) {
            val hits = parsed.attacks.map { attack ->
                async(Dispatchers.IO) { runCatching { TcgDexApi.searchByAttack(lang, attack) }.getOrDefault(emptyList()) }
            }.awaitAll()
            val counts = hits.flatMap { found -> found.map { it.id }.distinct() }.groupingBy { it }.eachCount()
            for (brief in hits.flatten().asReversed().distinctBy { it.id }) {
                val count = counts.getValue(brief.id)
                val old = scored[brief.id]?.score
                offer(brief, if (old != null) old + 15 * count else 20 + 20 * count + nameBonus(brief.name, parsed.names))
            }
        }

        // Ohne sichere Nummer bleiben oft Dutzende gleichnamige Karten: KP und Motiv entscheiden.
        val top = scored.values.sortedByDescending { it.score }
        val unsure = top.size > 1 && (top[0].score < 90 || top[1].score > top[0].score - 5)
        if (unsure) {
            val bonus = HashMap<String, Int>()
            val hp = parsed.hp
            if (hp != null && top[0].score < 78) {
                val term = CardTextParser.searchTerms(top[0].brief.name).firstOrNull() ?: top[0].brief.name
                withContext(Dispatchers.IO) {
                    runCatching { TcgDexApi.searchByNameAndHp(top[0].lang, term, hp) }.getOrDefault(emptyList())
                }.forEach { bonus[it.id] = 8 }
            }
            if (art != null) {
                val deadline = System.nanoTime() + IMAGE_TIME_NANOS
                val slots = Semaphore(8)
                top.sortedByDescending { it.score + (bonus[it.brief.id] ?: 0) }
                    .take(MAX_IMAGES)
                    .map { candidate ->
                        async(Dispatchers.IO) {
                            slots.withPermit {
                                val url = candidate.brief.imageUrl
                                if (url == null || System.nanoTime() > deadline) null
                                else TcgDexApi.smallImage(url)?.let { art.similarity(it) }
                                    ?.let { candidate.brief.id to it }
                            }
                        }
                    }
                    .awaitAll().filterNotNull()
                    .forEach { (id, similarity) -> bonus[id] = (bonus[id] ?: 0) + artBonus(similarity) }
            }
            for (candidate in top) {
                val extra = bonus[candidate.brief.id] ?: continue
                scored[candidate.brief.id] = Scored(candidate.brief, candidate.score + extra, candidate.lang)
            }
        }

        val ranked = scored.values.sortedByDescending { it.score }.take(8)

        // 6) Gestempelte Nachdrucke gleichnamiger Karten als Alternative anbieten.
        val reprintOf = LinkedHashMap<String, String>()
        val reprints = ArrayList<Pair<CardBrief, String>>()
        val originals = ranked.take(3).filter { it.score >= 60 && setIdOf(it.brief.id) !in stampedReprintSets }
        if (originals.isNotEmpty() && !asian) {
            val pool = reprintPool(lang)
            for (original in originals) {
                val twin = twinOf(original.brief.id, original.brief.name, pool) ?: continue
                if (reprintOf.putIfAbsent(twin.first.id, original.brief.id) == null) reprints += twin
            }
        }

        // Details und Preise laden – in der Sprache, in der die Karte gefunden wurde. Eine Karte,
        // die es nur englisch gibt, gar nicht erst in der anderen Sprache anfragen.
        val wanted = ranked.filterNot { it.brief.id in reprintOf }.map { Triple(it.brief.id, it.lang, it.score) } +
            reprints.map { (brief, foundIn) -> Triple(brief.id, foundIn, 0) }
        val results = wanted.map { (id, foundIn, score) ->
            async(Dispatchers.IO) { runCatching { TcgDexApi.card(foundIn, id)?.let { it to score } } }
        }.awaitAll()
        val loaded = results.mapNotNull { it.getOrNull() }
        // Treffer gefunden, aber keiner ließ sich laden: das ist ein Verbindungsfehler, kein "nichts gefunden".
        if (loaded.isEmpty()) results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }

        val main = loaded.filterNot { it.first.id in reprintOf }
            .sortedByDescending { (card, score) ->
                score + if (setTotal != null && card.officialCount == setTotal) 3 else 0
            }
            .map { it.first }
        val twins = loaded.mapNotNull { (card, _) -> reprintOf[card.id]?.let { card.copy(reprintOf = it) } }
        main.flatMap { card -> listOf(card) + twins.filter { it.reprintOf == card.id } }
    }
}
