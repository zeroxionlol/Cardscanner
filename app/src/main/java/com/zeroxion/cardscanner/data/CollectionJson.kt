package com.zeroxion.cardscanner.data

import org.json.JSONArray
import org.json.JSONObject

/** Text des Felds, oder null, wenn es fehlt oder leer ist. */
internal fun JSONObject.str(key: String): String? =
    if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null

/** Zahl des Felds, oder null, wenn es fehlt oder keine Zahl ist. */
internal fun JSONObject.dbl(key: String): Double? =
    if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null

private fun <T : Any> JSONArray.mapObjects(read: (JSONObject) -> T?): List<T> =
    (0 until length()).mapNotNull { i -> optJSONObject(i)?.let(read) }

/** Dateiformat der Sammlung. Die Lesefunktionen werfen eine Ausnahme, wenn der Text kein gültiges JSON ist. */
internal object CollectionJson {
    // ---------- Karten ----------

    fun encodeItems(items: List<CollectionItem>): String {
        val array = JSONArray()
        items.forEach { array.put(encode(it)) }
        return array.toString()
    }

    fun decodeItems(text: String): List<CollectionItem> = JSONArray(text).mapObjects(::decode)

    private fun encodePrices(p: Prices?): JSONObject? {
        if (p == null) return null
        val o = JSONObject()
        p.trend?.let { o.put("trend", it) }
        p.avg?.let { o.put("avg", it) }
        p.low?.let { o.put("low", it) }
        p.avg1?.let { o.put("avg1", it) }
        p.avg7?.let { o.put("avg7", it) }
        p.avg30?.let { o.put("avg30", it) }
        return o
    }

    private fun decodePrices(o: JSONObject?): Prices? {
        if (o == null) return null
        return Prices(o.dbl("trend"), o.dbl("avg"), o.dbl("low"), o.dbl("avg1"), o.dbl("avg7"), o.dbl("avg30"))
    }

    private fun encode(item: CollectionItem): JSONObject {
        val c = item.card
        val o = JSONObject()
        o.put("uid", item.uid)
        o.put("variant", item.variant)
        o.put("quantity", item.quantity)
        o.put("addedAt", item.addedAt)
        o.put("refreshedAt", item.refreshedAt)
        item.photoPath?.let { o.put("photoPath", it) }
        item.groupId?.let { o.put("groupId", it) }
        o.put("cardId", c.id)
        o.put("lang", c.lang)
        o.put("name", c.name)
        o.put("localId", c.localId)
        o.put("setId", c.setId)
        o.put("setName", c.setName)
        c.officialCount?.let { o.put("officialCount", it) }
        c.rarity?.let { o.put("rarity", it) }
        c.imageBase?.let { o.put("imageBase", it) }
        encodePrices(c.normal)?.let { o.put("normal", it) }
        encodePrices(c.holo)?.let { o.put("holo", it) }
        c.priceUpdated?.let { o.put("priceUpdated", it) }
        c.idProduct?.let { o.put("idProduct", it) }
        return o
    }

    private fun decode(o: JSONObject): CollectionItem? {
        val uid = o.str("uid") ?: return null
        val cardId = o.str("cardId") ?: return null
        val card = CardInfo(
            id = cardId,
            lang = o.str("lang") ?: "de",
            name = o.str("name") ?: cardId,
            localId = o.str("localId") ?: "",
            setId = o.str("setId") ?: "",
            setName = o.str("setName") ?: "",
            officialCount = if (o.has("officialCount")) o.optInt("officialCount") else null,
            rarity = o.str("rarity"),
            imageBase = o.str("imageBase"),
            normal = decodePrices(o.optJSONObject("normal")),
            holo = decodePrices(o.optJSONObject("holo")),
            priceUpdated = o.str("priceUpdated"),
            idProduct = if (o.has("idProduct")) o.optLong("idProduct") else null,
        )
        return CollectionItem(
            uid = uid,
            card = card,
            photoPath = o.str("photoPath"),
            variant = o.str("variant") ?: VARIANT_NORMAL,
            quantity = o.optInt("quantity", 1).coerceAtLeast(1),
            addedAt = o.optLong("addedAt", 0L),
            refreshedAt = o.optLong("refreshedAt", 0L),
            groupId = o.str("groupId"),
        )
    }

    // ---------- Kategorien ----------

    fun encodeGroups(groups: List<CardGroup>): String {
        val array = JSONArray()
        groups.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name)) }
        return array.toString()
    }

    fun decodeGroups(text: String): List<CardGroup> = JSONArray(text).mapObjects { o ->
        val id = o.str("id") ?: return@mapObjects null
        val name = o.str("name") ?: return@mapObjects null
        CardGroup(id, name)
    }

    // ---------- Binder ----------

    fun encodeBinders(binders: List<Binder>): String {
        val array = JSONArray()
        binders.forEach { b ->
            val slots = JSONObject()
            b.slots.forEach { (index, uid) -> slots.put(index.toString(), uid) }
            val o = JSONObject()
                .put("id", b.id)
                .put("name", b.name)
                .put("columns", b.layout.columns)
                .put("rows", b.layout.rows)
                .put("pages", b.pageCount)
                .put("createdAt", b.createdAt)
                .put("slots", slots)
            b.coverPath?.let { o.put("coverPath", it) }
            array.put(o)
        }
        return array.toString()
    }

    fun decodeBinders(text: String): List<Binder> = JSONArray(text).mapObjects { o ->
        val id = o.str("id") ?: return@mapObjects null
        val slots = HashMap<Int, String>()
        val slotsJson = o.optJSONObject("slots")
        slotsJson?.keys()?.forEach { key ->
            val index = key.toIntOrNull() ?: return@forEach
            val uid = slotsJson.str(key) ?: return@forEach
            if (index >= 0) slots[index] = uid
        }
        val layout = BinderLayout.of(o.optInt("columns", 3), o.optInt("rows", 3))
        Binder(
            id = id,
            name = o.str("name") ?: "Binder",
            coverPath = o.str("coverPath"),
            layout = layout,
            pageCount = maxOf(1, o.optInt("pages", 1), layout.pagesFor(slots.keys)),
            slots = slots,
            createdAt = o.optLong("createdAt", 0L),
        )
    }
}
