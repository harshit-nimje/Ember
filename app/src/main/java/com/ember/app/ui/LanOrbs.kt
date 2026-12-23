package com.ember.app.ui

import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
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

/** A laptop riding on the blob's head, so a pc reads as a pc at mascot size. */
private fun DrawScope.laptopOnHead(c: Color, at: Offset, u: Float) {
    val w = u * 1.5f; val h = u * .95f
    val top = at.y - u * 1.95f
    drawRoundRect(c.copy(alpha = .9f), Offset(at.x - w / 2, top), androidx.compose.ui.geometry.Size(w, h),
        androidx.compose.ui.geometry.CornerRadius(u * .3f, u * .3f))
    drawRoundRect(Color(0xFF23262D), Offset(at.x - w / 2 + u * .12f, top + u * .12f),
        androidx.compose.ui.geometry.Size(w - u * .24f, h - u * .24f),
        androidx.compose.ui.geometry.CornerRadius(u * .14f, u * .14f))
    drawRoundRect(c, Offset(at.x - w * .62f, top + h), androidx.compose.ui.geometry.Size(w * 1.24f, u * .22f),
        androidx.compose.ui.geometry.CornerRadius(u * .2f, u * .2f))
}

/**
 * The same-network neighbours, kept alive for the app and offered as extra mascots in send state.
 * Nothing here is a page of its own: the orbs are the whole surface.
 */
@Composable
internal fun rememberLanNeighbours(): LanNeighbours {
    val ctx = LocalContext.current
    val main = remember { Handler(Looper.getMainLooper()) }
    val holder = remember { LanNeighbours() }
    holder.peersFlow = { m -> main.post { holder.peers = m } }
    holder.questionFlow = { q, a -> main.post { holder.question = q; holder.answer = a } }
    holder.progressFlow = { f -> main.post { holder.progress = if (f < 0f) null else f } }
    holder.logFlow = { m -> main.post { holder.line = m } }
    holder.dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "lan")
    holder.name = android.os.Build.MODEL ?: "phone"
    DisposableEffect(holder) {
        val lock = (ctx.getSystemService(android.content.Context.WIFI_SERVICE)
            as? android.net.wifi.WifiManager)?.createMulticastLock("ember")?.apply { acquire() }
        holder.start()
        onDispose { holder.close(); lock?.release() }
    }
    return holder
}

internal class LanNeighbours {
    var peers by mutableStateOf<Map<String, LanPeer>>(emptyMap())
    var question by mutableStateOf<String?>(null)
    var progress by mutableStateOf<Float?>(null)
    var line by mutableStateOf("looking on this network…")
    var answer: CompletableFuture<Boolean>? = null
    var dir: File = File(".")
    var name: String = "phone"
    var peersFlow: (Map<String, LanPeer>) -> Unit = {}
    var questionFlow: (String, CompletableFuture<Boolean>) -> Unit = { _, _ -> }
    var progressFlow: (Float) -> Unit = {}
    var logFlow: (String) -> Unit = {}
    private var lan: Lan? = null

    fun start() {
        lan = runCatching {
            Lan(
                name = name, kind = "phone", dir = dir,
                peers = { m -> peersFlow(m) },
                ask = { q ->
                    val a = CompletableFuture<Boolean>()
                    questionFlow(q, a)
                    runCatching { a.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
                },
                log = { m -> logFlow(m) },
                progress = { f -> progressFlow(f) },
            ).also { it.start() }
        }.getOrNull()
    }

    fun send(to: InetSocketAddress, items: List<Lan.Item>) { lan?.send(to, items) }
    fun close() { lan?.close(); lan = null }

    fun reply(yes: Boolean) { answer?.complete(yes); answer = null; question = null }
}

/**
 * Desktop and other phones on this network, drawn as small mascots beside the orb — a pc carries a
 * laptop on its head. Tap one and the files go straight over the wire.
 */
@Composable
internal fun LanOrbs(n: LanNeighbours, modifier: Modifier = Modifier) {
    if (n.peers.isEmpty()) return
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val dark = p.paper.luminance() < .5f
    val states = remember { mutableMapOf<String, MascotState>() }
    var target by remember { mutableStateOf<InetSocketAddress?>(null) }
    Alive { states.values }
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
        if (items.isNotEmpty()) n.send(to, items)
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        n.peers.forEach { (label, peer) ->
            val st = states.getOrPut(label) { MascotState() }
            val grow = animateFloatAsState(if (n.progress != null) .82f else 1f, spring(stiffness = 420f), label = "grow")
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(64.dp)
                    .pointerInput(label) {
                        detectTapGestures {
                            target = peer.at
                            picker.launch(arrayOf("*/*"))
                        }
                    },
            ) {
                Canvas(Modifier.size(44.dp)) {
                    val at = Offset(size.width / 2f, size.height * .62f)
                    val u = size.width * .28f * grow.value
                    buddy(p.ember, at, u, st, n.progress != null, .5f, 1f, dark, p.ink, p.accent)
                    if (peer.kind == "pc") laptopOnHead(p.ink.copy(alpha = .55f), at, u)
                }
                Text(
                    peer.name.take(10), color = p.ink.copy(alpha = .45f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 11.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Receiving, in the app's own hand: a card over everything, never a system dialog. */
@Composable
internal fun LanAsk(n: LanNeighbours) {
    val p = LocalPalette.current
    val q = n.question ?: return
    val fade by animateFloatAsState(1f, label = "fade")
    Box(
        Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null) { },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Text(
                q, color = p.ink, fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                fontSize = 21.sp,
            )
            Spacer(Modifier.height(26.dp))
            Row {
                Text(
                    "no", color = p.ink.copy(alpha = .45f), fontFamily = Type.serif(400), fontSize = 17.sp,
                    modifier = Modifier
                        .clickable(remember { MutableInteractionSource() }, indication = null) { n.reply(false) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
                Text(
                    "accept", color = p.ember, fontFamily = Type.serif(400), fontSize = 17.sp,
                    modifier = Modifier
                        .clickable(remember { MutableInteractionSource() }, indication = null) { n.reply(true) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        }
    }
}
