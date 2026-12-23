package com.ember.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.*
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class LanActivity : Activity() {
    private var lan: Lan? = null
    private var lock: WifiManager.MulticastLock? = null
    private var target: InetSocketAddress? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val status = TextView(this).apply { text = "Looking on this network…" }
        val tag = TextView(this).apply {
            text = "experimental"
            textSize = 11f
            alpha = .45f
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true
            setPadding(48, 48, 48, 48); addView(tag); addView(status); addView(list)
        })
        lock = getSystemService(WifiManager::class.java).createMulticastLock("ember").apply { acquire() }
        var shown = emptySet<String>()
        lan = runCatching { Lan(Build.MODEL, getExternalFilesDir("lan")!!, { p -> runOnUiThread {
            if (p.keys != shown) {
                shown = p.keys.toSet(); list.removeAllViews()
                p.forEach { (label, at) -> list.addView(Button(this).apply {
                    text = label
                    setOnClickListener {
                        target = at
                        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 1)
                    }
                }) }
            }
        } }, { question ->
            val answer = CompletableFuture<Boolean>()
            runOnUiThread {
                AlertDialog.Builder(this).setMessage(question).setCancelable(false)
                    .setPositiveButton("Accept") { _, _ -> answer.complete(true) }
                    .setNegativeButton("No") { _, _ -> answer.complete(false) }.show()
            }
            runCatching { answer.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
        }, { m -> runOnUiThread { status.text = m } }) }
            .onFailure { status.text = "lan: ${it.message}" }.getOrNull()
        runCatching { lan?.start() }.onFailure { status.text = "lan: ${it.message}" }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val to = target ?: return
        if (result != RESULT_OK || data == null) return
        val clip = data.clipData
        val uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        val items = uris.mapNotNull { uri ->
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val size = c.getColumnIndex(OpenableColumns.SIZE)
                if (size < 0 || c.isNull(size)) return@use null
                Lan.Item(c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)), c.getLong(size)) {
                    contentResolver.openInputStream(uri)!!
                }
            }
        }
        if (items.isNotEmpty()) lan?.send(to, items)
    }

    override fun onDestroy() { lan?.close(); lock?.release(); super.onDestroy() }
}
