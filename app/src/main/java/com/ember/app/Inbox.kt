package com.ember.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** iPhone to Android, through the drop server (web/worker.js). */
object Inbox {
    class Box(val id: String, val code: String)
    class Item(val index: Int, val name: String, val size: Long)

    private val base get() = BuildConfig.LINK_BASE.trimEnd('/')

    fun link(box: Box) = "$base/s/${box.id}"
    val site get() = base.substringAfter("://")

    private fun <T> call(path: String, method: String, read: (HttpURLConnection) -> T): T? {
        val c = URL(base + path).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.setRequestProperty("x-ember-key", BuildConfig.UPLOAD_KEY)
            if (c.responseCode in 200..299) read(c) else null
        } finally {
            c.disconnect()
        }
    }

    private fun json(c: HttpURLConnection) = JSONObject(c.inputStream.bufferedReader().use { it.readText() })

    suspend fun open(): Box? = withContext(Dispatchers.IO) {
        runCatching { call("/r", "POST") { c -> json(c).let { Box(it.getString("id"), it.getString("code")) } } }
            .getOrNull()
    }

    /** The files once the iPhone has finished sending, else null. */
    suspend fun poll(box: Box): List<Item>? = withContext(Dispatchers.IO) {
        runCatching {
            call("/r/${box.id}", "GET") { c ->
                val j = json(c)
                val a = j.getJSONArray("files")
                if (!j.getBoolean("done")) null
                else List(a.length()) { a.getJSONObject(it).let { f -> Item(f.getInt("i"), f.getString("name"), f.getLong("size")) } }
            }
        }.getOrNull()
    }

    /** Saves one file into Downloads/Ember. */
    suspend fun fetch(ctx: Context, box: Box, item: Item): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            call("/f/${box.id}/${item.index}/${Uri.encode(item.name)}", "GET") { c ->
                c.inputStream.use { Files.saveStream(ctx, item.name, item.size, it) }
            }
        }.getOrNull() == true
    }
}
