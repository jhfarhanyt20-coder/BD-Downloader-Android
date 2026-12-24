package com.vibecoder.vibedownloader.data

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import com.vibecoder.vibedownloader.Prefs
import org.json.JSONArray
import org.json.JSONObject

data class Bookmark(val name: String, val url: String)

/** The user's own sites on the browser's first page. Kept on the phone only. Used from the main thread. */
object Bookmarks {
    private const val MAX = 100
    val items = mutableStateListOf<Bookmark>()
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        items.addAll(runCatching {
            val arr = JSONArray(Prefs(context).bookmarks ?: "[]")
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = siteUrl(o.optString("url")) ?: return@mapNotNull null
                Bookmark(o.optString("name").ifBlank { hostOf(url) }, url)
            }
        }.getOrDefault(emptyList()))
    }

    fun has(url: String?): Boolean = url != null && key(url).let { k -> items.any { key(it.url) == k } }

    /** Adds a site, or renames it when it is already there. False when the address is not a web address. */
    fun add(context: Context, address: String, name: String): Boolean {
        val url = siteUrl(address) ?: return false
        val mark = Bookmark(name.trim().take(60).ifBlank { hostOf(url) }, url)
        val at = items.indexOfFirst { key(it.url) == key(url) }
        if (at >= 0) items[at] = mark else {
            if (items.size >= MAX) return false
            items.add(mark)
        }
        save(context)
        return true
    }

    fun remove(context: Context, url: String) {
        val k = key(url)
        items.removeAll { key(it.url) == k }
        save(context)
    }

    fun same(a: String, b: String) = key(a) == key(b)

    private fun save(context: Context) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("name", it.name).put("url", it.url)) }
        Prefs(context).bookmarks = arr.toString()
    }

    /** "google.com" or a full link; null for anything that is not an http(s) address. */
    fun siteUrl(input: String): String? {
        val t = input.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        val url = when {
            t.startsWith("http://", true) || t.startsWith("https://", true) -> t
            t.contains("://") -> return null
            else -> "https://$t"
        }
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return null
        return if (Regex("""^[^\s/.]+(\.[^\s/.]+)+$""").matches(host)) url else null
    }

    fun hostOf(url: String): String = (Uri.parse(url).host ?: url).lowercase().removePrefix("www.").removePrefix("m.")

    /** The same page with or without www, a slash at the end or a #part counts as one bookmark. */
    private fun key(url: String): String {
        val u = Uri.parse(url)
        return hostOf(url) + (if (u.port > 0) ":${u.port}" else "") + (u.encodedPath ?: "").trimEnd('/') + (u.encodedQuery?.let { "?$it" } ?: "")
    }
}
