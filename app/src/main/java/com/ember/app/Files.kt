package com.ember.app

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.gms.nearby.connection.Payload
import java.io.File
import java.io.InputStream

/** The permissions Nearby Connections needs, by Android version, exactly as Google lists them. */
object Access {
    /** What the radio needs. Without these, nothing can move. */
    fun radio(): List<String> = buildList {
        // Google's table drops location above Android 12, but Nearby still refuses to discover without it on
        // many phones (8034 / 8036). Both together: Android 12+ ignores a request for fine on its own.
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }

    /** Everything asked for in one go: the radio, plus the notification that shows a transfer's progress. */
    fun needed(): Array<String> = buildList {
        addAll(radio())
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    /** Only the radio decides whether the app can work. A refused notification is a quiet loss, not a blocker. */
    fun granted(ctx: Context): Boolean =
        radio().all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
}

/** A file that has landed: from Nearby ([payload]) or from our own Wi-Fi Direct socket ([file]). */
class Arrived(val payload: Payload.File? = null, val file: File? = null) {
    fun uri(): Uri? = file?.let { Uri.fromFile(it) } ?: payload?.asUri()
    fun javaFile(): File? = file ?: payload?.asJavaFile()
}

object Files {

    /** Name, size and type of something the person picked or shared, or null if it can't be read. */
    fun describe(ctx: Context, uri: Uri): Outgoing? {
        val cr = ctx.contentResolver
        var name = "file"
        var size = -1L
        // A queue can outlive the screen it was picked on. Ask to keep read access; providers that don't offer
        // it throw, which is fine: the grant just lasts as long as it already would.
        runCatching { cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        try {
            cr.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) c.getString(ni)?.let { name = it }
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
            if (size < 0) size = cr.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (e: Exception) {
            return null
        }
        if (size < 0) size = 0L
        val mime = cr.getType(uri) ?: "application/octet-stream"
        return Outgoing(uri, Meta(name, size, mime))
    }

    /** Removes Nearby's temporary copy of a file that will never be saved. */
    fun discard(ctx: Context, src: Arrived) {
        src.file?.let { it.delete(); return }
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) src.uri()?.let { ctx.contentResolver.delete(it, null, null) }
            else src.javaFile()?.delete()
        }
    }

    /** A downloaded file into Downloads/Ember. False, with nothing left behind, unless all [size] bytes landed. */
    fun saveStream(ctx: Context, raw: String, size: Long, input: InputStream): Boolean {
        val name = safeName(raw)
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                // Without a type, photos would land as unknown files.
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase())
                    ?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Ember")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val to = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            val ok = runCatching { cr.openOutputStream(to)!!.use { input.copyTo(it, BUFFER) } == size }.getOrDefault(false)
            if (ok) cr.update(to, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            else runCatching { cr.delete(to, null, null) }
            return ok
        }
        val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Ember").apply { mkdirs() }
        val to = unique(dir, name)
        val ok = runCatching { to.outputStream().use { input.copyTo(it, BUFFER) } == size }.getOrDefault(false)
        if (!ok) to.delete()
        return ok
    }

    /**
     * Copies a received payload into Downloads/Ember and returns where it landed (null if it couldn't be saved).
     * Android 10+ goes through MediaStore, so no storage permission is needed. Android 8-9 writes to the app's
     * own Downloads folder, which is also permission-free, but the file can't be opened from the app there.
     */
    fun save(ctx: Context, src: Arrived, meta: Meta): Uri? =
        // Our own temporary copy goes whether or not the save worked.
        copyOut(ctx, src, meta).also { src.file?.delete() }

    private fun copyOut(ctx: Context, src: Arrived, meta: Meta): Uri? {
        val cr = ctx.contentResolver
        // The name came off the wire. [Meta] already keeps only the last path segment, but a name is what turns
        // into a path below on Android 8-9, so it is cleaned again here: no separators, no leading dots, no
        // path a file could climb out of the folder with.
        val name = safeName(meta.name)
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val from = src.uri() ?: return null
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, meta.mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Ember")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val to = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                val copied = try {
                    val input: InputStream? = cr.openInputStream(from)
                    val output = cr.openOutputStream(to)
                    if (input == null || output == null) {
                        input?.close(); output?.close()
                        false
                    } else {
                        input.use { i -> output.use { o -> i.copyTo(o, BUFFER) } }
                        true
                    }
                } catch (e: Exception) {
                    false
                }
                // A copy that failed must not leave a hidden half-written row behind, taking up space.
                if (!copied) { runCatching { cr.delete(to, null, null) }; return null }
                cr.update(to, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                // The temporary copy: our own file, or Nearby's.
                if (src.file != null) src.file.delete() else runCatching { cr.delete(from, null, null) }
                to
            } else {
                val from = src.javaFile() ?: return null
                val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Ember").apply { mkdirs() }
                val to = unique(dir, name)
                // Belt and braces: whatever the name turned into, it stays inside the folder it was meant for.
                if (!to.canonicalPath.startsWith(dir.canonicalPath + File.separator)) return null
                from.inputStream().use { ins -> to.outputStream().use { ins.copyTo(it, BUFFER) } }
                runCatching { from.delete() }
                // A file:// URI cannot leave the app on Android 8-9: the other app would be handed a path it
                // has no right to open. This hands out a granted, revocable content URI instead.
                FileProvider.getUriForFile(ctx, ctx.packageName + ".files", to)
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Shared text or a link, written to a small file so it can travel the same road as everything else and
     * arrive as something the other phone can keep. The display name stays readable; the file on disk gets a
     * unique name, so two notes in one batch cannot overwrite each other before they are sent.
     */
    fun text(ctx: Context, body: String): Outgoing? = try {
        val dir = File(ctx.cacheDir, "outbox").apply { mkdirs() }
        val name = nameFor(body)
        val file = File(dir, System.nanoTime().toString() + "-" + name)
        file.writeText(body, Charsets.UTF_8)
        Outgoing(Uri.fromFile(file), Meta(name, file.length(), "text/plain"))
    } catch (e: Exception) {
        null
    }

    private fun nameFor(body: String): String {
        val first = body.lineSequence().firstOrNull()?.trim().orEmpty()
        val clean = first
            .map { if (it.isLetterOrDigit() || it == ' ' || it == '-' || it == '.') it else ' ' }
            .joinToString("")
            .replace(Regex("\\s+"), " ")
            .trim()
        val stem = clean.take(28).trim().ifEmpty { "note" }
        return stem + ".txt"
    }

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var i = 1
        while (f.exists()) { f = File(dir, name.substring(0, dot) + " ($i)" + name.substring(dot)); i++ }
        return f
    }

    /**
     * A name off the wire, made safe to become a path. Separators and leading dots are the two things that turn a
     * name into somewhere else on the disk, and a very long one is a way to break the file system underneath.
     */
    private fun safeName(raw: String): String {
        val flat = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace("\u0000", "")
            .map { if (it.isISOControl()) ' ' else it }
            .joinToString("")
            .trim()
            .trimStart('.')
            .trim()
        return flat.take(96).ifEmpty { "file" }
    }

    private const val BUFFER = 256 * 1024
}
