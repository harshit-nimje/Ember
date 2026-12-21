package com.ember.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** The iPhone road: the queue goes up to the temporary drop (web/worker.js) and comes back as one link. */
object Drop {

    private const val MAX = 100L * 1024 * 1024   // matches the worker

    /** Why this queue cannot go, or null if it can. */
    fun refusal(files: List<Outgoing>): String? = when {
        BuildConfig.LINK_BASE.isEmpty() -> "No link server in this build."
        files.isEmpty() -> "Pick a file first."
        files.any { it.meta.size <= 0 } -> "One file has no size."
        files.any { it.meta.size > MAX } -> "iPhone link takes 100 MB a file."
        else -> null
    }

    /** The download page's address once every file is up, or null if any of them failed. */
    suspend fun upload(ctx: Context, files: List<Outgoing>, onProgress: (Int) -> Unit): String? =
        withContext(Dispatchers.IO) {
            val base = BuildConfig.LINK_BASE.trimEnd('/')
            val id = UUID.randomUUID().toString().replace("-", "")
            val total = files.sumOf { it.meta.size }
            var sent = 0L
            var last = -1
            for ((i, f) in files.withIndex()) {
                var conn: HttpURLConnection? = null
                try {
                    conn = URL("$base/u/$id/$i/${Uri.encode(f.meta.name)}").openConnection() as HttpURLConnection
                    conn.requestMethod = "PUT"
                    conn.doOutput = true
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 60_000
                    conn.setRequestProperty("x-ember-key", BuildConfig.UPLOAD_KEY)
                    conn.setFixedLengthStreamingMode(f.meta.size)
                    val input = ctx.contentResolver.openInputStream(f.uri) ?: return@withContext null
                    input.use { ins ->
                        conn.outputStream.use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val n = ins.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                sent += n
                                val pct = (sent * 100 / total).toInt().coerceAtMost(99)
                                if (pct != last) { last = pct; onProgress(pct) }
                            }
                        }
                    }
                    if (conn.responseCode != 201) return@withContext null
                } catch (e: java.io.IOException) {
                    return@withContext null
                } catch (e: SecurityException) {
                    return@withContext null
                } finally {
                    conn?.disconnect()
                }
            }
            "$base/d/$id"
        }
}
