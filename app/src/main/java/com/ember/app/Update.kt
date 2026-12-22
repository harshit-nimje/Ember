package com.ember.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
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

    /** Where a downloaded update waits for the installer. */
    fun file(ctx: Context): File = File(File(ctx.filesDir, "update").apply { mkdirs() }, "ember.apk")

    /**
     * Fetches the APK to [file]. [onProgress] is 0..100, or -1 while the size is still unknown. Returns null for
     * anything that is not a whole download: a partial APK must never reach the installer.
     */
    suspend fun fetch(ctx: Context, url: String, onProgress: (Int) -> Unit): File? =
        withContext(Dispatchers.IO) {
            runCatching {
                val out = file(ctx)
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Ember")
                }
                try {
                    if (conn.responseCode != 200) return@runCatching null
                    val total = conn.contentLengthLong
                    conn.inputStream.use { input ->
                        out.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var read = 0L
                            var last = -2
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                read += n
                                val pct = if (total > 0) ((read * 100) / total).toInt() else -1
                                if (pct != last) { last = pct; onProgress(pct) }
                            }
                        }
                    }
                    if (out.length() < 1024 || (total > 0 && out.length() != total)) return@runCatching null
                    out
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }

    /** Whether this phone lets Ember install an app at all. */
    fun canInstall(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 26) ctx.packageManager.canRequestPackageInstalls() else true

    /** Send the person to the one switch that matters, rather than telling them where it is. */
    fun askToInstall(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** Hand the downloaded APK to the system installer. The person still confirms; Android has no silent path. */
    fun install(ctx: Context, apk: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.isSuccess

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
