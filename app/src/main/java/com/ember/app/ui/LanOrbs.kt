package com.ember.app.ui

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.PatternMatcher
import androidx.annotation.RequiresApi
import com.ember.app.Offline
import android.os.Looper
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
internal fun rememberLanNeighbours(watch: Lan.Watch): LanNeighbours {
    val ctx = LocalContext.current
    val main = remember { Handler(Looper.getMainLooper()) }
    val holder = remember { LanNeighbours() }
    holder.watch = watch
    holder.peersFlow = { m -> main.post { holder.peers = m } }
    holder.questionFlow = { q, a -> main.post { holder.question = q; holder.answer = a } }
    holder.progressFlow = { f -> main.post { holder.progress = if (f < 0f) null else f } }
    holder.logFlow = { m -> main.post { holder.line = m } }
    holder.dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "lan")
    holder.home = ctx.filesDir
    holder.colour = com.ember.app.Colour.of(ctx)
    holder.main = { who, c -> main.post { com.ember.app.Friends.met(ctx, com.ember.app.Tag.encode("", c, who)) } }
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
    var home: File = File(".")
    var colour = 0
    var main: (String, Int) -> Unit = { _, _ -> }
    var watch: Lan.Watch? = null
    var name: String = "phone"
    var peersFlow: (Map<String, LanPeer>) -> Unit = {}
    var questionFlow: (String, CompletableFuture<Boolean>) -> Unit = { _, _ -> }
    var progressFlow: (Float) -> Unit = {}
    var logFlow: (String) -> Unit = {}
    private var lan: Lan? = null

    fun start() {
        lan = runCatching {
            Lan(
                name = name, kind = "phone", dir = dir, home = home, colour = colour,
                met = { who, c -> main(who, c) },
                peers = { m -> peersFlow(m) },
                ask = { q ->
                    val a = CompletableFuture<Boolean>()
                    questionFlow(q, a)
                    runCatching { a.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
                },
                log = { m -> logFlow(m) },
                progress = { f -> progressFlow(f) },
            ).also { it.watch = watch; it.start() }
        }.getOrNull()
    }

    fun send(to: InetSocketAddress, items: List<Lan.Item>) { lan?.send(to, items) }
    fun cancel() { lan?.cancel() }
    fun close() { leave(); lan?.close(); lan = null }

    private var joined: ConnectivityManager.NetworkCallback? = null
    private var net: ConnectivityManager? = null

    /** Join the PC's own network. Android shows one sheet to approve it, like pairing. */
    @RequiresApi(29)
    fun findPc(cm: ConnectivityManager) {
        leave()
        line = "looking for your PC…"
        val spec = WifiNetworkSpecifier.Builder()
            .setSsidPattern(PatternMatcher(Offline.PREFIX, PatternMatcher.PATTERN_PREFIX))
            .setWpa2Passphrase(Offline.PASS).build()
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val main = Handler(Looper.getMainLooper())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { main.post { cm.bindProcessToNetwork(network); restart() } }
            override fun onUnavailable() { main.post { line = "no PC found. press go offline on it" } }
            override fun onLost(network: Network) { main.post { leave(); restart() } }
        }
        net = cm
        joined = callback
        runCatching { cm.requestNetwork(request, callback) }.onFailure { line = "couldn't look for your PC" }
    }

    private fun restart() { lan?.close(); peers = emptyMap(); start() }

    private fun leave() {
        val callback = joined ?: return
        joined = null
        net?.bindProcessToNetwork(null)
        runCatching { net?.unregisterNetworkCallback(callback) }
    }

    fun reply(yes: Boolean) { answer?.complete(yes); answer = null; question = null }
}

/**
 * Desktop and other phones on this network, drawn as small mascots beside the orb — a pc carries a
 * laptop on its head. Tap one and the queued files go to it.
 */
@Composable
internal fun LanOrbs(n: LanNeighbours, onPick: (LanPeer) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    if (n.peers.isEmpty()) {
        if (Build.VERSION.SDK_INT >= 29) Text(
            "no Wi-Fi? find my PC", color = p.accent, fontFamily = Type.serif(300, italic = true),
            fontStyle = FontStyle.Italic, fontSize = 15.sp,
            modifier = modifier
                .clickable(remember { MutableInteractionSource() }, indication = null) {
                    n.findPc(ctx.getSystemService(ConnectivityManager::class.java))
                }
                .padding(12.dp),
        )
        return
    }
    val dark = p.paper.luminance() < .5f
    val states = remember { mutableMapOf<String, MascotState>() }
    Alive { states.values }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        n.peers.forEach { (label, peer) ->
            val st = states.getOrPut(label) { MascotState() }
            val grow = animateFloatAsState(if (n.progress != null) .82f else 1f, spring(stiffness = 420f), label = "grow")
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(64.dp)
                    .pointerInput(label) {
                        detectTapGestures { onPick(peer) }
                    },
            ) {
                Canvas(Modifier.size(44.dp)) {
                    val at = Offset(size.width / 2f, size.height * .62f)
                    val u = size.width * .28f * grow.value
                    buddy(Color(0xFF000000.toInt() or peer.colour), at, u, st, n.progress != null, .5f, 1f, dark, p.ink, p.accent)
                    if (peer.kind == "pc") laptopOnHead(p.ink.copy(alpha = .55f), at, u)
                }
                if (n.peers.size > 1) Text(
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
