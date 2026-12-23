package com.ember.app.ui

import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ember.app.Lan
import com.ember.app.LanPeer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A laptop riding on top of the blob's head, so a pc reads as a pc at mascot size. */
private fun DrawScope.laptopOnHead(c: Color, at: Offset, u: Float) {
    val w = u * 1.5f; val h = u * .95f
    val top = at.y - u * 1.9f
    drawRoundRect(
        c.copy(alpha = .92f), Offset(at.x - w / 2, top), Size(w, h),
        CornerRadius(u * .16f, u * .16f),
    )
    drawRoundRect(
        Color(0x00000000), Offset(at.x - w / 2 + u * .12f, top + u * .12f),
        Size(w - u * .24f, h - u * .24f), CornerRadius(u * .08f, u * .08f),
    )
    // the base it sits on, and the little hinge line
    drawRoundRect(
        c, Offset(at.x - w * .62f, top + h), Size(w * 1.24f, u * .22f),
        CornerRadius(u * .1f, u * .1f),
    )
}

/** Same-network send, inside the app: no second icon, no system dialog of our own. */
@Composable
internal fun LanPage(open: Boolean, onClose: () -> Unit) {
    if (!open) return
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val main = remember { Handler(Looper.getMainLooper()) }
    var peers by remember { mutableStateOf<Map<String, LanPeer>>(emptyMap()) }
    var status by remember { mutableStateOf("looking on this network…") }
    var progress by remember { mutableStateOf<Float?>(null) }
    var question by remember { mutableStateOf<String?>(null) }
    var answer by remember { mutableStateOf<CompletableFuture<Boolean>?>(null) }
    var target by remember { mutableStateOf<InetSocketAddress?>(null) }
    val states = remember { mutableMapOf<String, MascotState>() }
    val dark = p.paper.luminance() < .5f
    BackHandler { onClose() }

    val lan = remember {
        Lan(
            name = android.os.Build.MODEL ?: "phone",
            kind = "phone",
            dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "lan"),
            peers = { m -> main.post { peers = m } },
            ask = { q ->
                val a = CompletableFuture<Boolean>()
                main.post { question = q; answer = a }
                runCatching { a.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
            },
            log = { m -> main.post { status = m } },
            progress = { f -> main.post { progress = if (f < 0f) null else f } },
        )
    }

    DisposableEffect(lan) {
        val lock = (ctx.getSystemService(android.content.Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)
            ?.createMulticastLock("ember")?.apply { acquire() }
        lan.start()
        onDispose { lan.close(); lock?.release() }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val to = target ?: return@rememberLauncherForActivityResult
        val items = uris.mapNotNull { uri ->
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val size = c.getColumnIndex(OpenableColumns.SIZE)
                if (size < 0 || c.isNull(size)) return@use null
                Lan.Item(c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)), c.getLong(size)) {
                    ctx.contentResolver.openInputStream(uri)!!
                }
            }
        }
        if (items.isNotEmpty()) lan.send(to, items)
    }

    Alive { states.values }

    Box(Modifier.fillMaxSize().background(p.paper.copy(alpha = .97f)).systemBarsPadding()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Text(
                "on this network", color = p.ink.copy(alpha = .32f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 16.sp,
                modifier = Modifier.padding(start = 12.dp, top = 76.dp, bottom = 6.dp),
            )
            Text(
                status, color = p.ink.copy(alpha = .45f), fontFamily = Type.serif(300, italic = true),
                fontStyle = FontStyle.Italic, fontSize = 13.sp,
                modifier = Modifier.padding(start = 12.dp, bottom = 18.dp),
            )
            progress?.let { f ->
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).height(2.dp)
                        .background(p.ink.copy(alpha = .12f)),
                ) {
                    Box(
                        Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).height(2.dp)
                            .background(p.ember.copy(alpha = .85f)),
                    )
                }
            }
            peers.forEach { (label, peer) ->
                val st = states.getOrPut(label) { MascotState() }
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null) {
                            target = peer.at
                            picker.launch(arrayOf("*/*"))
                        }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Canvas(Modifier.size(52.dp)) {
                        val at = Offset(size.width / 2f, size.height * .62f)
                        buddy(p.ember, at, size.width * .3f, st, false, .5f, 1f, dark, p.ink, p.accent)
                        if (peer.kind == "pc") laptopOnHead(p.ink.copy(alpha = .7f), at, size.width * .3f)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(peer.name, color = p.ink, fontFamily = Type.serif(400), fontSize = 19.sp)
                        Text(
                            if (peer.kind == "pc") "computer · tap to send" else "phone · tap to send",
                            color = p.ink.copy(alpha = .38f), fontFamily = Type.serif(300, italic = true),
                            fontStyle = FontStyle.Italic, fontSize = 12.sp,
                        )
                    }
                }
            }
            if (peers.isEmpty()) {
                Text(
                    "nobody else here yet. open ember on the other device, on the same wi-fi.",
                    color = p.ink.copy(alpha = .5f), fontFamily = Type.serif(300, italic = true),
                    fontStyle = FontStyle.Italic, fontSize = 17.sp,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Asking to receive, in the app's own hand rather than a system dialog.
        question?.let { q ->
            Box(Modifier.fillMaxSize().background(p.paper.copy(alpha = .9f)), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        q, color = p.ink, fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                        fontSize = 21.sp,
                    )
                    Spacer(Modifier.height(24.dp))
                    Row {
                        Text(
                            "no", color = p.ink.copy(alpha = .45f), fontFamily = Type.serif(400), fontSize = 17.sp,
                            modifier = Modifier
                                .clickable(remember { MutableInteractionSource() }, indication = null) {
                                    answer?.complete(false); question = null; answer = null
                                }
                                .padding(16.dp),
                        )
                        Text(
                            "accept", color = p.ember, fontFamily = Type.serif(400), fontSize = 17.sp,
                            modifier = Modifier
                                .clickable(remember { MutableInteractionSource() }, indication = null) {
                                    answer?.complete(true); question = null; answer = null
                                }
                                .padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}
