package com.zeroxion.cardscanner

import com.zeroxion.cardscanner.data.CardInfo
import com.zeroxion.cardscanner.data.StampPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StampPairTest {
    private fun card(id: String, reprintOf: String? = null) = CardInfo(
        id = id, lang = "de", name = "Mew VMAX", localId = "114", setId = id.substringBeforeLast('-'),
        setName = "", officialCount = null, rarity = null, imageBase = null,
        normal = null, holo = null, priceUpdated = null, idProduct = null, reprintOf = reprintOf,
    )

    private val original = card("swsh8-114")
    private val reprint = card("30th-c-026", reprintOf = "swsh8-114")
    private val other = card("swsh8-268")

    @Test
    fun bothPrintsLeadToTheSamePair() {
        val candidates = listOf(original, reprint, other)
        val pair = StampPair(original, reprint)
        assertEquals(pair, StampPair.of(candidates, original))
        assertEquals(pair, StampPair.of(candidates, reprint))
        // Auch wenn ein Suchtreffer vorn eingereiht wurde.
        assertEquals(pair, StampPair.of(listOf(reprint, other, original), reprint))
    }

    @Test
    fun otherCardsHaveNoPair() {
        assertNull(StampPair.of(listOf(original, reprint, other), other))
        assertNull(StampPair.of(listOf(original, other), original))
        assertNull(StampPair.of(listOf(reprint, other), reprint))
        assertNull(StampPair.of(emptyList(), null))
    }
}
