package com.ember.app

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import com.google.android.gms.nearby.connection.Payload
import java.io.File
import java.io.InputStream

/** The permissions Nearby Connections needs, by Android version, exactly as Google lists them. */
object Access {
    fun needed(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT <= 31) add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }.toTypedArray()

    fun granted(ctx: Context): Boolean =
        needed().all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
}

object Files {

    /** Name, size and type of something the person picked or shared, or null if it can't be read. */
    fun describe(ctx: Context, uri: Uri): Outgoing? {
        val cr = ctx.contentResolver
        var name = "file"
        var size = -1L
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

    /**
     * Copies a received payload into Downloads/Ember and returns where it landed (null if it couldn't be saved).
     * Android 10+ goes through MediaStore, so no storage permission is needed. Android 8-9 writes to the app's
     * own Downloads folder, which is also permission-free, but the file can't be opened from the app there.
     */
    fun save(ctx: Context, src: Payload.File, meta: Meta): Uri? {
        val cr = ctx.contentResolver
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val from = src.asUri() ?: return null
                val input: InputStream = cr.openInputStream(from) ?: return null
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, meta.name)
                    put(MediaStore.Downloads.MIME_TYPE, meta.mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Ember")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val to = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                input.use { ins ->
                    cr.openOutputStream(to)?.use { ins.copyTo(it, BUFFER) } ?: return null
                }
                cr.update(to, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                runCatching { cr.delete(from, null, null) }   // Nearby's temporary copy
                to
            } else {
                val from = src.asJavaFile() ?: return null
                val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Ember").apply { mkdirs() }
                val to = unique(dir, meta.name)
                from.inputStream().use { ins -> to.outputStream().use { ins.copyTo(it, BUFFER) } }
                runCatching { from.delete() }
                Uri.fromFile(to)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var i = 1
        while (f.exists()) { f = File(dir, name.substring(0, dot) + " ($i)" + name.substring(dot)); i++ }
        return f
    }

    private const val BUFFER = 256 * 1024
}
