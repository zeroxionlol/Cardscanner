package com.zeroxion.cardscanner
import org.junit.Test
import java.net.URL
import java.net.URLEncoder
class LiveApiTest {
    @Test fun probe() {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        for (q in listOf("de/cards?attacks.name=" + e("Cross-Fusionsangriff"), "de/cards?attacks.name=" + e("Dyna-Wunder"), "de/cards?attacks.name=" + e("Fusionsangriff"),
            "de/cards?attacks=" + e("Cross-Fusionsangriff"), "de/cards?attacks.0.name=" + e("Cross-Fusionsangriff"), "de/cards?hp=eq:310", "de/cards?hp=eq:310&attacks.name=" + e("Dyna-Wunder"),
            "de/cards?attacks.name=" + e("Donnerschock"), "de/cards?attacks.name=" + e("Gibtesnicht"), "de/cards/swsh8-114", "de/cards/30th-c-026")) {
            val t = System.currentTimeMillis()
            val r = runCatching { (URL("https://api.tcgdex.net/v2/" + q).openConnection() as java.net.HttpURLConnection).let { c -> "" + c.responseCode + " " + (if (c.responseCode < 300) c.inputStream else c.errorStream).bufferedReader().readText() } }.getOrElse { it.toString() }
            println("LIVE probe " + q + " ms=" + (System.currentTimeMillis() - t) + " n=" + Regex("\"id\"").findAll(r).count() + " " + r.take(900))
        }
    }
}
