package com.ember.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
                val url = "$base/u/$id/$i/${Uri.encode(f.meta.name)}"
                val before = sent
                var ok = false
                var attempt = 0
                while (!ok && attempt < 3) {
                    ensureActive()
                    if (attempt++ > 0) delay(1500L * attempt)
                    sent = before
                    var conn: HttpURLConnection? = null
                    try {
                        conn = URL(url).openConnection() as HttpURLConnection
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
                        val status = conn.responseCode
                        ok = status == 201
                        if (status in 400..499) return@withContext null   // retrying will not change a refusal
                    } catch (e: java.io.IOException) {
                        // a dropped connection: go round again
                    } catch (e: SecurityException) {
                        return@withContext null
                    } finally {
                        conn?.disconnect()
                    }
                }
                if (!ok) return@withContext null
            }
            "$base/d/$id"
        }
}
