package com.ember.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Is there a newer Ember than this one?
 *
 * The app is offline on purpose: nothing about a transfer ever touches the network. This is the single exception,
 * and it is a plain read of the repo's latest release: no identifier, no account, no payload. It is asked once
 * per launch, never blocks anything, and a phone with no internet simply never hears about an update.
 */
object Update {

    /** A newer release: [version] to show, [url] to open (the APK itself when there is one). */
    class Found(val version: String, val url: String)

    private const val API = "https://api.github.com/repos/harshit-nimje/Ember/releases/latest"

    suspend fun latest(current: String): Found? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4_000
                readTimeout = 4_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Ember")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name")
                if (!Version.newer(tag, current)) return@runCatching null

                // Prefer the APK itself, so "get it" is one tap rather than a page to read.
                var url = json.optString("html_url")
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        if (a.optString("name").endsWith(".apk")) {
                            url = a.optString("browser_download_url")
                            break
                        }
                    }
                }
                if (url.isBlank()) return@runCatching null
                Found(Version.parse(tag).joinToString("."), url)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
