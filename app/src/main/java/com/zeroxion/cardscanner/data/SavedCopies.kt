package com.zeroxion.cardscanner.data

/** Exemplare einer gescannten Karte, die schon in der Kategorie liegen, in die sie gespeichert würde. */
data class SavedCopies(
    /** Kategorie, für die geprüft wurde; null steht für Karten ohne Kategorie. */
    val group: CardGroup?,
    /** Aufteilung nach Variante, z. B. "2× Normal · 1× Holo / Reverse (EN)". */
    val details: String,
) {
    val title: String
        get() = if (group != null) "Schon in „${group.name}“ gespeichert" else "Schon ohne Kategorie gespeichert"

    companion object {
        /**
         * Sucht [card] nur in der Kategorie [groupId]; Exemplare in anderen Kategorien zählen nicht.
         * Gibt es die Kategorie nicht (mehr), zählen wie beim Speichern die Karten ohne Kategorie.
         */
        fun of(card: CardInfo, items: List<CollectionItem>, groups: List<CardGroup>, groupId: String?): SavedCopies? {
            val group = groups.firstOrNull { it.id == groupId }
            val copies = items.filter { it.groupId == group?.id && isSameCard(it.card, card) }
            if (copies.isEmpty()) return null
            val details = copies.groupBy { it.variant to it.card.lang }.map { (key, same) ->
                val (variant, lang) = key
                val label = if (variant == VARIANT_HOLO) "Holo / Reverse" else "Normal"
                val language = if (lang == card.lang) "" else " (${lang.uppercase()})"
                "${same.sumOf { it.quantity }}× $label$language"
            }
            return SavedCopies(group, details.joinToString(" · "))
        }

        /** Westliche Sprachen teilen sich die Kennungen; asiatische Sets haben je Sprache eigene Karten. */
        private fun isSameCard(a: CardInfo, b: CardInfo): Boolean =
            a.id == b.id && (a.lang == b.lang || (!ScanLangs.isAsian(a.lang) && !ScanLangs.isAsian(b.lang)))
    }
}
