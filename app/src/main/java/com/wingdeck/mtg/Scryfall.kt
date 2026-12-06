package com.wingdeck.mtg

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One card from Scryfall. Double-faced cards keep their faces; text fields join both faces. */
class Card(val json: JSONObject) {
    private val faces: List<JSONObject> = json.optJSONArray("card_faces")?.let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }
    } ?: emptyList()

    val id: String = json.optString("id")
    val name: String = json.optString("name")
    val rulingsUri: String = json.optString("rulings_uri")
    val image: String? = json.optJSONObject("image_uris")?.optString("normal")?.ifEmpty { null }
        ?: faces.firstOrNull()?.optJSONObject("image_uris")?.optString("normal")?.ifEmpty { null }
    val backImage: String? = if (json.optJSONObject("image_uris") == null)
        faces.getOrNull(1)?.optJSONObject("image_uris")?.optString("normal")?.ifEmpty { null } else null

    fun field(key: String): String = json.optString(key).ifEmpty {
        faces.map { it.optString(key) }.filter { it.isNotEmpty() }.joinToString("\n— // —\n")
    }

    fun summary(): String {
        val sb = StringBuilder()
        sb.append(name)
        field("mana_cost").let { if (it.isNotEmpty()) sb.append("   ").append(it.replace("\n— // —\n", " // ")) }
        sb.append("\n").append(field("type_line").replace("\n— // —\n", " // ")).append("\n\n")
        sb.append(field("oracle_text"))
        val pt = if (json.has("power") || faces.any { it.has("power") })
            field("power").replace("\n— // —\n", "//") + "/" + field("toughness").replace("\n— // —\n", "//") else ""
        if (pt.isNotEmpty()) sb.append("\n\n").append(pt)
        field("loyalty").let { if (it.isNotEmpty()) sb.append("\n\nLoyalty ").append(it) }
        val legal = json.optJSONObject("legalities")?.optString("commander").orEmpty()
        val usd = json.optJSONObject("prices")?.optString("usd").orEmpty()
        sb.append("\n\n")
        if (legal.isNotEmpty()) sb.append("Commander: ").append(legal.replace('_', ' '))
        if (usd.isNotEmpty() && usd != "null") sb.append("   ·   $").append(usd)
        val rank = json.optInt("edhrec_rank", 0)
        if (rank > 0) sb.append("   ·   EDHREC #").append(rank)
        return sb.toString()
    }
}

/** Minimal Scryfall client. Sends the required headers and spaces calls out politely. */
object Scryfall {
    private const val UA = "WingDeck/0.1 (personal LG Wing app; github.com/KhanAppsDev/Wingdeck)"
    private const val API = "https://api.scryfall.com"
    private var last = 0L
    private val images = LruCache<String, Bitmap>(16)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    @Synchronized
    private fun get(url: String): JSONObject {
        val wait = 550 - (System.currentTimeMillis() - last) // search/named are capped at 2 per second
        if (wait > 0) Thread.sleep(wait)
        last = System.currentTimeMillis()
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "application/json")
            c.connectTimeout = 10000
            c.readTimeout = 15000
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                val details = runCatching { JSONObject(body).optString("details") }.getOrDefault("")
                throw IOException(details.ifEmpty { "Scryfall error $code" })
            }
            return JSONObject(body)
        } finally {
            c.disconnect()
        }
    }

    fun named(name: String): Card = Card(get("$API/cards/named?fuzzy=${enc(name)}"))

    fun search(query: String): List<Card> {
        val data = get("$API/cards/search?q=${enc(query)}").getJSONArray("data")
        return (0 until minOf(data.length(), 60)).map { Card(data.getJSONObject(it)) }
    }

    fun random(query: String): Card =
        Card(get("$API/cards/random" + if (query.isBlank()) "" else "?q=${enc(query)}"))

    /** Every printing of this card (newest first), for flipping through alternate art. */
    fun prints(card: Card): List<Card> {
        val uri = card.json.optString("prints_search_uri")
        if (uri.isEmpty()) return listOf(card)
        val data = get(uri).getJSONArray("data")
        return (0 until data.length()).map { Card(data.getJSONObject(it)) }.filter { it.image != null }
    }

    /** "Commander Masters · 2023 · #42 · $1.20" */
    fun printLabel(card: Card): String {
        val j = card.json
        val usd = j.optJSONObject("prices")?.optString("usd").orEmpty()
        return listOf(j.optString("set_name"), j.optString("released_at").take(4), "#" + j.optString("collector_number"),
            if (usd.isNotEmpty() && usd != "null") "$$usd" else "").filter { it.isNotEmpty() && it != "#" }.joinToString(" · ")
    }

    fun rulings(card: Card): List<String> {
        if (card.rulingsUri.isEmpty()) return emptyList()
        val data = get(card.rulingsUri).getJSONArray("data")
        return (0 until data.length()).map { i ->
            data.getJSONObject(i).let { "${it.optString("published_at")}: ${it.optString("comment")}" }
        }
    }

    /** Card images come from Scryfall's image servers, which have no rate limit. */
    fun image(url: String): Bitmap? {
        images.get(url)?.let { return it }
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.setRequestProperty("User-Agent", UA)
            c.connectTimeout = 10000
            c.readTimeout = 20000
            BitmapFactory.decodeStream(c.inputStream)?.also { images.put(url, it) }
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }
}
