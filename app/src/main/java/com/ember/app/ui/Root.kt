package com.ember.app.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.runtime.collectAsState
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.provider.Settings as PhoneSettings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ember.app.Access
import com.ember.app.BuildConfig
import com.ember.app.Feel
import com.ember.app.Fmt
import com.ember.app.Heat
import com.ember.app.Eta
import com.ember.app.Mode
import com.ember.app.Orb
import com.ember.app.Outgoing
import com.ember.app.Phase
import com.ember.app.Progress
import com.ember.app.Settings
import com.ember.app.TapViewModel
import kotlinx.coroutines.delay
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

internal val PagePad = 28.dp

/** How far the orb travels to say "send" or "receive". */
private val Stop = 104.dp

/** How far it sinks when something fails. */
private val Sink = 34.dp

/**
 * The orb's own tap target: a square this wide, centred on the glow. The glow is the control, and this is the
 * reach a thumb gets at it — the ring is told the same number so it never claims a tap meant for the orb.
 */
private val OrbTarget = 220.dp

/** How long the orb takes to glide to a stop after you let go, in milliseconds. */
private const val GlideMs = 460f

/** Eases from [from] to [to] over [ms], writing each frame. */
private suspend fun glide(from: Float, to: Float, ms: Float, set: (Float) -> Unit) {
    if (from == to) return
    val start = withFrameNanos { it }
    while (true) {
        val t = ((withFrameNanos { it } - start) / 1_000_000f) / ms
        set(from + (to - from) * Soft.transform(t.coerceIn(0f, 1f)))
        if (t >= 1f) break
    }
    set(to)
}

/**
 * One page. A glow sits on it (the orb), and everything else is type. No lists of devices, no accept dialogs.
 *
 * The orb is also the only control: drag it up and it settles high, which means sending; pull it down and it
 * settles low, which means receiving; leave it in the middle and nothing is armed. Its height is the mode, so
 * there is nothing on the page you have to read and believe.
 *
 * Speed is heat. The faster bytes move, the warmer the paper and the glow get, and the heavier the numerals
 * grow. While bytes move the orb stops being an orb and becomes a bead on a progress line.
 */
@Composable
fun Root(vm: TapViewModel) {
    val p = LocalPalette.current
    val phase by vm.phase.collectAsStateWithLifecycle()
    val note by vm.note.collectAsStateWithLifecycle()
    val sad by vm.sad.collectAsStateWithLifecycle()
    val peers by vm.peers.collectAsStateWithLifecycle()
    val asking by vm.asking.collectAsStateWithLifecycle()
    val queue by vm.queue.collectAsStateWithLifecycle()
    val owed by vm.owed.collectAsStateWithLifecycle()
    val trail by vm.trail.collectAsStateWithLifecycle()
    val newer by vm.newer.collectAsStateWithLifecycle()
    val installing by vm.installing.collectAsStateWithLifecycle()
    val nfc = nfcOn()
    val view = LocalView.current
    val ctx = LocalContext.current

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ok = Access.granted(ctx)
        if (ok) Feel.begin(view)
        vm.onAccess(ok)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) { Feel.queued(view); vm.add(uris) }
    }
    LaunchedEffect(Unit) { if (Access.granted(ctx)) vm.onAccess(true) }

    // ---- where the orb sits ---------------------------------------------------------------------------

    val density = LocalDensity.current
    val stopPx = remember(density) { with(density) { Stop.toPx() } }
    val sinkPx = remember(density) { with(density) { Sink.toPx() } }

    // One value owns the orb's height. The finger writes it directly while dragging, and a single glide takes it
    // to a stop when you let go. The jitter came from two owners: an animated base plus a drag offset, added
    // together, so the same movement was applied twice and the two animations pulled against each other.
    val settle = when (phase) {
        is Phase.Receive -> stopPx
        is Phase.Send -> -stopPx
        else -> 0f
    }
    var orbY by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragVelocityY by remember { mutableFloatStateOf(0f) }
    var glide by remember { mutableIntStateOf(0) }
    val darkTheme = LocalDark.current
    val sendFiles = (phase as? Phase.Send)?.files.orEmpty()
    val mascot = rememberMascotState(
        phase = phase,
        files = sendFiles,
        sad = sad != null,
        dragVelocityY = dragVelocityY,
        dragging = dragging,
    )

    // Spatial scenery off keeps the plain bead on the line.
    val porter = rememberPorter(phase, Settings.scenery)

    LaunchedEffect(settle, glide, dragging) {
        if (dragging) return@LaunchedEffect        // the finger is in charge; stop any glide mid-flight
        dragVelocityY = 0f
        glide(orbY, settle, GlideMs) { orbY = it }
    }

    val sink by animateFloatAsState(if (sad != null) sinkPx else 0f, tween(700, easing = Soft), label = "sink")
    val drawnY = orbY + sink

    // While linking or moving, touches and Back do nothing: only the cross cancels.
    val busy = phase is Phase.Linking || phase is Phase.Moving
    val movable = phase !is Phase.NeedAccess && !busy
    BackHandler(enabled = busy) {}

    // ---- the sheet behind the orb ---------------------------------------------------------------------

    // One value for both side pages: 1 is settings (from the left), -1 connections (from the right), 0 neither.
    // The finger writes it while dragging; letting go past a third of the way settles that page open.
    var side by remember { mutableFloatStateOf(0f) }
    var sideWanted by remember { mutableIntStateOf(0) }
    val lan = rememberLanNeighbours(vm)
    SideEffect { vm.lanCancel = lan::cancel }
    var sideHeld by remember { mutableStateOf(false) }
    var pageW by remember { mutableIntStateOf(1) }
    LaunchedEffect(sideWanted, sideHeld) {
        if (!sideHeld) glide(side, sideWanted.toFloat(), 340f) { side = it }
    }
    BackHandler(enabled = sideWanted != 0 || side != 0f) { sideWanted = 0 }
    val sheet = side.coerceAtLeast(0f)
    val friends = (-side).coerceAtLeast(0f)
    val cover = abs(side)

    // ---- the stage: heat, the orb, the bloom ----------------------------------------------------------

    val heatTarget = (phase as? Phase.Moving)?.let { Heat.of(it.speed) } ?: 0f
    val heat by animateFloatAsState(heatTarget, tween(1400, easing = Soft), label = "heat")

    val orbScale by animateFloatAsState(
        when (phase) {
            is Phase.NeedAccess -> .5f
            is Phase.Neutral -> 1f
            is Phase.Receive -> .9f
            is Phase.Send -> .9f
            is Phase.Linking -> .3f
            is Phase.Moving -> .12f
            is Phase.Done -> .6f
            is Phase.Lost -> .4f
        },
        tween(900, easing = Soft), label = "orbScale",
    )
    val orbAlpha by animateFloatAsState(
        when (phase) {
            is Phase.NeedAccess -> .35f
            is Phase.Neutral -> .7f
            is Phase.Receive -> .9f
            is Phase.Send -> .9f
            is Phase.Linking -> 1f
            is Phase.Moving -> .1f
            is Phase.Done -> .7f
            is Phase.Lost -> .3f
        },
        tween(900, easing = Soft), label = "orbAlpha",
    )

    // It breathes slowly while it waits to receive, and twice as fast while a batch waits for a touch.
    val breath = remember { Animatable(0f) }
    val eager = phase is Phase.Send && (phase as? Phase.Send)?.files?.isNotEmpty() == true
    LaunchedEffect(eager) {
        val ms = if (eager) 1400 else 3250
        while (true) {
            breath.animateTo(1f, tween(ms, easing = FastOutSlowInEasing))
            breath.animateTo(0f, tween(ms, easing = FastOutSlowInEasing))
        }
    }

    // A touch, and a delivery, each make the page bloom once from the top edge, where phones meet.
    val bloom = remember { Animatable(0f) }
    val ringPulse = remember { Animatable(0f) }
    var pulse by remember { mutableIntStateOf(0) }
    LaunchedEffect(pulse) {
        if (pulse > 0) {
            bloom.snapTo(0f)
            bloom.animateTo(1f, tween(500, easing = Soft))
            bloom.animateTo(0f, tween(1800, easing = FastOutSlowInEasing))
        }
    }

    // A link rings out from the orb once, the way a struck bell does, and fades as it goes.
    LaunchedEffect(pulse) {
        if (pulse > 0) {
            ringPulse.snapTo(0f)
            ringPulse.animateTo(1f, tween(1100, easing = Soft))
        }
    }

    // Every moment has its sound and its haptic, chosen in Feel.kt.
    var prev by remember { mutableStateOf<Phase>(phase) }
    LaunchedEffect(phase::class) {
        val was = prev
        prev = phase
        when (phase) {
            is Phase.Linking -> if (was !is Phase.Linking) { Feel.touched(view); pulse++ }
            is Phase.Moving -> if (was !is Phase.Moving) Feel.linked(view)
            is Phase.Done -> { Feel.done(view); pulse++ }
            is Phase.Lost -> Feel.lost(view)
            is Phase.Send -> if (was !is Phase.Send) Feel.queued(view)
            is Phase.Receive -> if (was !is Phase.Receive) Feel.aside(view)
            else -> {}
        }
    }

    // Progress climbs a pentatonic scale: one note per tenth.
    val step = (phase as? Phase.Moving)?.let { Progress.step(Progress.percent(it.done, it.total)) } ?: -1
    LaunchedEffect(step) { if (step > 0) Feel.step(view, step) }

    // One file opens in whatever handles it. A batch has no single file to open, so it opens Downloads.
    val open = { d: Phase.Done ->
        val u = d.where
        val go = if (u != null) {
            Intent(Intent.ACTION_VIEW).setDataAndType(u, d.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { ctx.startActivity(go) }.isSuccess
        if (!ok) vm.say(if (u != null) "Nothing here opens that." else "Couldn't open Downloads.")
    }

    val figment = remember {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        Figment(if (am.isLowRamDevice || am.memoryClass <= 192) 52 else 80)
    }
    val scenery = Settings.scenery && phase is Phase.Neutral && side == 0f
    // Leaving home dissolves it letter by letter; coming back writes it in again.
    val presence by animateFloatAsState(if (scenery) 1f else 0f, tween(if (scenery) 1800 else 700), label = "ascii")
    val showing = Settings.scenery && (scenery || presence > 0f)
    LaunchedEffect(showing, figment) {
        if (showing) while (true) withFrameMillis { figment.tick = it }
    }
    LaunchedEffect(sad != null, phase is Phase.Done) { figment.feel(sad != null, phase is Phase.Done) }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { pageW = it.width.coerceAtLeast(1) }
            .drawBehind {
                val tint = lerp(Color(vm.colour), p.ember, heat)
                val glow = if (sad != null) lerp(tint, Color(0xFF7C7C86), .65f) else tint
                // The orb is pushed aside by the page coming in from the left: it travels right by the same
                // fraction of the width the sheet has travelled, and fades as the sheet covers it.
                val home = Offset(size.width * .5f + side * size.width * .42f, size.height * .5f + drawnY)
                val at = home

                drawRect(lerp(p.paper, p.warm, heat * .85f))
                drawRect(
                    Brush.radialGradient(
                        listOf(glow.copy(alpha = 0.05f + 0.20f * heat), Color.Transparent),
                        center = at,
                        radius = size.width * 1.15f,
                    )
                )

                if (showing && figment.tick > 0L) {
                    val dots = lerp(p.ink, p.accent, .6f).toArgb()
                    val hot = lerp(p.ink, glow, .7f).toArgb()
                    figment.draw(drawContext.canvas.nativeCanvas, size.width, size.height, Offset(size.width * .5f, home.y), size.width * .19f, dots, hot, presence)
                }

                val b = breath.value
                val moving = phase as? Phase.Moving
                if (moving != null && Settings.scenery) {
                    drawPorter(
                        porter, glow, PagePad.toPx(), size.width - PagePad.toPx(), at.y,
                        darkTheme, p.ink, p.accent,
                    )
                } else if (moving != null) {
                    // The orb becomes a bead on a line: the line is the batch, the bead is how far it has got.
                    val frac =
                        if (moving.total > 0) (moving.done.toFloat() / moving.total).coerceIn(0f, 1f) else 0f
                    val x0 = PagePad.toPx()
                    val x1 = size.width - PagePad.toPx()
                    val to = x0 + (x1 - x0) * frac
                    drawLine(p.ink.copy(alpha = .12f), Offset(x0, at.y), Offset(x1, at.y), strokeWidth = 1.dp.toPx())
                    if (frac > 0f) {
                        drawLine(glow, Offset(x0, at.y), Offset(to, at.y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    }
                    drawCircle(glow.copy(alpha = .14f), radius = 24.dp.toPx(), center = Offset(to, at.y))
                    drawCircle(glow, radius = 5.5f.dp.toPx(), center = Offset(to, at.y))
                } else {
                    val r = size.width * .19f * orbScale * (1f + .04f * b)
                    if (orbAlpha > 0.01f && r > 1f) {
                        val mood = mascot.moodFor(phase, sendFiles.size, sad != null)
                        val orb: DrawScope.() -> Unit = {
                            drawEmberMascot(
                                c = glow,
                                anchor = at,
                                r = r,
                                alpha = orbAlpha * (1f - cover),
                                breath = b,
                                state = mascot,
                                mood = mood,
                                files = sendFiles,
                                darkTheme = darkTheme,
                                inkColor = p.ink,
                                accentColor = p.accent,
                            )
                        }
                        if (phase is Phase.Done && Settings.scenery) porterFinale(porter, glow, at, r, orb) else orb()
                    }
                }

                val rp = ringPulse.value
                if (rp > 0.001f && rp < 1f) {
                    drawCircle(
                        glow.copy(alpha = (1f - rp) * .45f),
                        radius = size.width * .10f + size.width * .60f * rp,
                        center = at,
                        style = Stroke(width = 1.5f.dp.toPx()),
                    )
                }

                val v = bloom.value
                if (v > 0.001f) {
                    drawRect(
                        Brush.radialGradient(
                            listOf(glow.copy(alpha = .5f * v), Color.Transparent),
                            center = Offset(size.width * .5f, 0f),
                            radius = size.height * (.25f + .75f * v),
                        )
                    )
                }
            }
            .pointerInput(movable, stopPx) {
                if (!movable) { dragging = false; return@pointerInput }
                detectVerticalDragGestures(
                    onDragStart = {
                        dragging = true
                        mascot.wake()
                    },
                    onVerticalDrag = { _, dy ->
                        dragVelocityY = dy
                        orbY = (orbY + dy).coerceIn(-stopPx * 1.8f, stopPx * 1.8f)
                    },
                    onDragEnd = {
                        dragging = false
                        dragVelocityY = 0f
                        // The view model decides whether this release counts: mid-transfer only a real pull
                        // to the other side cancels. Either way the orb glides back to wherever it belongs.
                        vm.setMode(Orb.landing(orbY, stopPx))
                        glide++
                    },
                    onDragCancel = {
                        dragging = false
                        dragVelocityY = 0f
                        glide++
                    },
                )
            }
    ) {
        // Subtle whispered thought drifting quietly near the mascot (never loud or cluttered)
        val thought = mascot.thought
        val tAlpha = mascot.thoughtAlpha.value * (1f - cover)
        if (thought != null && tAlpha > 0.01f && phase !is Phase.Moving && phase !is Phase.NeedAccess) {
            val thoughtOffsetY = if (sendFiles.isNotEmpty()) 64.dp else (-78).dp
            Text(
                thought,
                color = p.ink.copy(alpha = 0.48f * tAlpha),
                fontFamily = Type.serif(300, italic = true),
                fontStyle = FontStyle.Italic,
                fontSize = 14.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset {
                        val rx = (side * pageW * .42f + with(density) { mascot.roamX.value.dp.toPx() }).roundToInt()
                        val ry = (drawnY + with(density) { (thoughtOffsetY + mascot.roamY.value.dp - 4.dp * tAlpha).toPx() }).roundToInt()
                        IntOffset(rx, ry)
                    }
                    .graphicsLayer { alpha = tAlpha },
            )
        }

        // Tiny overflow badge when more than 5 files are stacked on its head
        if (sendFiles.size > 5 && phase is Phase.Send) {
            Text(
                "+${sendFiles.size - 5}",
                color = p.accent.copy(alpha = 0.72f * (1f - cover)),
                fontFamily = Type.serif(400, italic = true),
                fontStyle = FontStyle.Italic,
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset {
                        val rx = (side * pageW * .42f + with(density) { (mascot.roamX.value.dp + 38.dp).toPx() }).roundToInt()
                        val ry = (drawnY + with(density) { (mascot.roamY.value.dp - 118.dp).toPx() }).roundToInt()
                        IntOffset(rx, ry)
                    },
            )
        }

        // The ring: every phone nearby, in the colour it chose, drifting around the orb, with the name its orb
        // goes by once there is more than one to tell apart. Tap one to link to it instead of touching it — the
        // road for phones with no NFC, and the faster one when you can see the phone you mean. Drag from one orb
        // through others and let go to send to all of them; while that queue is being served, the ring shows the
        // queue itself.
        //
        // Composed before the orb, not after it: a pointer event goes to one sibling only — the topmost one whose
        // bounds it falls in — so a full-screen ring drawn over the orb takes every tap on it, whatever the ring
        // then does with them. Underneath, the orb keeps the taps inside its own square and the ring gets the rest.
        val send = phase as? Phase.Send
        if ((send != null && peers.isNotEmpty()) || (queue.isNotEmpty() && busy)) {
            // The ring travels with the orb, so pulling the sheet in takes the whole room with it.
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    translationX = side * pageW * .42f
                    alpha = 1f - cover
                }
            ) {
                Ring(
                    peers = if (send != null) peers else emptyList(),
                    queue = queue,
                    moving = busy,
                    orbY = drawnY,
                    breath = breath.value,
                    hold = OrbTarget / 2,
                    onTap = { vm.link(it) },
                    onFan = { vm.linkAll(it) },
                )
            }
        }

        // The orb is the control. It has no ink of its own; this is just the target around the glow.
        Box(
            Modifier
                .align(Alignment.Center)
                .offset { IntOffset((side * pageW * .42f).roundToInt(), drawnY.roundToInt()) }
                .size(OrbTarget)
                // Dragging the orb and tapping the ring are gestures a screen reader can't make: offer both as actions.
                .semantics {
                    contentDescription = "Ember"
                    if (movable) customActions = listOf(
                        CustomAccessibilityAction("Send files") { vm.setMode(Mode.SEND); pick.launch(arrayOf("*/*")); true },
                        CustomAccessibilityAction("Receive") { vm.setMode(Mode.RECEIVE); true },
                        CustomAccessibilityAction("Stop") { vm.setMode(Mode.NEUTRAL); true },
                        CustomAccessibilityAction("Connections") { sideWanted = -1; true },
                    ) + peers.map { peer ->
                        CustomAccessibilityAction("Send to " + peer.name.ifEmpty { "a nearby phone" }) { vm.link(peer); true }
                    }
                }
                .pointerInput(phase::class) {
                    detectTapGestures(
                        onTap = {
                            Feel.press(view)
                            when (val cur = vm.phase.value) {
                                is Phase.Send -> {
                                    mascot.poke(isSendWithFiles = cur.files.isNotEmpty())
                                    pick.launch(arrayOf("*/*"))
                                }
                                is Phase.Receive -> {
                                    mascot.poke(isSendWithFiles = false)
                                    vm.say("Waiting for a phone that has a file.")
                                }
                                is Phase.Neutral -> {
                                    mascot.poke(isSendWithFiles = false)
                                }
                                else -> {}
                            }
                        },
                        onLongPress = {
                            Feel.dial(view)
                            when (val cur = vm.phase.value) {
                                is Phase.Send -> {
                                    if (cur.files.isNotEmpty()) {
                                        mascot.poke(isSendWithFiles = true)
                                    } else {
                                        mascot.pet()
                                        pick.launch(arrayOf("*/*"))
                                    }
                                }
                                else -> mascot.pet()
                            }
                        },
                    )
                }
                // Up and down is the mode; right is the sheet. Two axes, so the two gestures never argue: a
                // drag that is not mostly sideways is left for the orb's own vertical drag to take.
                .pointerInput(movable) {
                    if (!movable) return@pointerInput
                    val release = {
                        sideHeld = false
                        sideWanted = if (side > .35f) 1 else if (side < -.35f) -1 else 0
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { sideHeld = true },
                        onHorizontalDrag = { _, dx ->
                            side = (side + dx / pageW).coerceIn(-1f, 1f)
                        },
                        onDragEnd = release,
                        onDragCancel = release,
                    )
                }
        )

        AnimatedContent(
            targetState = phase,
            transitionSpec = {
                fadeIn(tween(700, delayMillis = 120, easing = Soft)) togetherWith fadeOut(tween(300))
            },
            contentKey = { it::class },
            label = "page",
        ) { ph ->
            when (ph) {
                is Phase.NeedAccess -> AccessPage { Feel.press(view); ask.launch(Access.needed()) }
                is Phase.Neutral -> ModePage(Mode.NEUTRAL, sad ?: note, emptyList(), {}, nfc = nfc)
                is Phase.Receive -> ModePage(Mode.RECEIVE, sad ?: note, emptyList(), {}, nfc = nfc)
                is Phase.Send -> ModePage(
                    Mode.SEND, sad ?: note, ph.files, { vm.remove(it) }, peers.isNotEmpty(),
                    nfc = nfc, owed = owed,
                )
                is Phase.Linking -> Bottom { Hint(sad ?: note ?: (if (trail.isEmpty()) "linking" else "linking  ·  $trail")) }
                is Phase.Moving -> MovingPage(ph, heat)
                is Phase.Done -> DonePage(ph, onOpen = { open(ph) }, onAgain = { Feel.press(view); vm.again() })
                is Phase.Lost -> LostPage(
                    ph,
                    onAgain = { Feel.press(view); vm.again() },
                    onLeave = { Feel.press(view); vm.leave() },
                )
            }
        }

        if (busy) {
            Text(
                "✕", color = p.ink.copy(alpha = .6f), fontSize = 26.sp,
                modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 96.dp)
                    .semantics { contentDescription = "cancel transfer" }
                    .clickable(remember { MutableInteractionSource() }, indication = null) { Feel.press(view); vm.cancel() }
                    .padding(20.dp),
            )
        }

        // Other devices on this network ride along as extra mascots once the orb is up in send state.
        if (phase is Phase.Send && cover < 1f) {
            LanOrbs(
                lan, { vm.linkLan(it) { items -> lan.send(it.at, items) } },
                Modifier.align(Alignment.TopCenter).padding(top = 128.dp)
                    .graphicsLayer { translationX = side * pageW * .42f; alpha = 1f - cover },
            )
        }
        // The page behind the orb. Composed only while some of it is on screen, and sliding on the very value
        // the finger wrote, so a swipe that is let go early goes back without a jump.
        SettingsSheet(open = sheet, onClose = { sideWanted = 0 }, vm = vm)
        ConnectionsPage(open = friends, onClose = { sideWanted = 0 })

        LanAsk(lan)

        // Not over a share that opened the app: that person came to send something.
        if (!Settings.toured && (phase is Phase.Neutral || phase is Phase.NeedAccess)) Tour()

        asking?.let { who ->
            Column(
                Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 180.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("$who wants to send", color = p.ink, fontFamily = Type.serif(300, italic = true), fontSize = 18.sp)
                Row {
                    listOf("accept" to true, "decline" to false).forEach { (label, yes) ->
                        Text(
                            label, color = if (yes) p.accent else p.ink.copy(alpha = .5f),
                            fontFamily = Type.serif(400, italic = true), fontSize = 18.sp,
                            modifier = Modifier
                                .clickable(remember { MutableInteractionSource() }, indication = null) { vm.answer(yes) }
                                .padding(20.dp),
                        )
                    }
                }
            }
        }

        // The build and what it can see, in the corner. Small enough to ignore, exact enough to end an argument
        // about which version is installed and whether discovery is finding anything.
        if (phase !is Phase.NeedAccess) {
            Text(
                BuildConfig.VERSION_NAME + "  ·  " + (if (peers.isEmpty()) "alone" else "${peers.size} nearby"),
                color = p.ink.copy(alpha = .22f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomEnd).systemBarsPadding()
                    .padding(end = PagePad, bottom = 14.dp),
            )
        }

        // A newer Ember exists: tapping it downloads and opens the installer here, no browser in between.
        val fresh = newer
        val calm = phase is Phase.Neutral || phase is Phase.Receive || phase is Phase.Send
        val working = installing
        if (working != null) {
            Text(
                working,
                color = p.accent.copy(alpha = .8f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 16.sp,
                modifier = Modifier.align(Alignment.TopEnd).systemBarsPadding()
                    .padding(top = 78.dp, end = PagePad),
            )
        } else if (fresh != null && calm) {
            Column(
                Modifier.align(Alignment.TopEnd).systemBarsPadding()
                    .padding(top = 72.dp, end = PagePad),
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    "v" + fresh.version + " is out",
                    color = p.accent,
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 16.sp,
                    modifier = Modifier
                        .clickable(remember { MutableInteractionSource() }, indication = null) {
                            Feel.press(view); vm.installUpdate()
                        }
                        .padding(vertical = 6.dp),
                )
                Text(
                    "later",
                    color = p.ink.copy(alpha = .3f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 14.sp,
                    modifier = Modifier
                        .clickable(remember { MutableInteractionSource() }, indication = null) { vm.skipUpdate() }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}


/**
 * NFC on or off. It is not a setting the app can read and be told about: it arrives as a broadcast, and a value
 * read once per recomposition goes stale the moment the person flips the tile.
 */
@Composable
private fun nfcOn(): Boolean {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(NfcAdapter.getDefaultAdapter(ctx)?.isEnabled == true) }
    DisposableEffect(ctx) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                on = NfcAdapter.getDefaultAdapter(ctx)?.isEnabled == true
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                ctx, rx, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
        onDispose { runCatching { ctx.unregisterReceiver(rx) } }
    }
    return on
}

private fun openNfcSettings(ctx: Context) {
    runCatching {
        ctx.startActivity(Intent(PhoneSettings.ACTION_NFC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
