package com.ember.app.ui

import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.runtime.collectAsState
import com.ember.app.Armed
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
import kotlin.math.roundToInt

private val PagePad = 28.dp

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

/** How long each of the app's own thoughts stays on the page. */
private const val BeatMs = 4600L

/**
 * What Ember thinks about while it waits to be told what to do. It opens by teaching the one gesture that
 * matters, then it just talks to itself: the page should feel alive before you have done anything to it.
 */
private object Thoughts {
    private val lines = listOf(
        "yank on me",
        "wanna send something?",
        "can't wait to receive some tea",
        "ohh, hi there",
        "seems quiet here",
        "do something",
        "two phones, one tap",
        "nothing here yet",
        "i move things",
        "got anything for me?",
        "up is out, down is in",
        "still here",
    )

    private fun greeting(): String = when (LocalTime.now().hour) {
        in 5..11 -> "good morning"
        in 12..16 -> "good afternoon"
        in 17..21 -> "good evening"
        else -> "still up?"
    }

    /** The instruction first, so the gesture is learnt once, then a shuffled deck that never repeats itself. */
    fun deck(): List<String> = listOf("up to send, down to receive") + (lines + greeting()).shuffled()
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
    val iphone by vm.iphone.collectAsStateWithLifecycle()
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

    // A phone cannot be an NFC reader and an NFC tag at once, so this is a deliberate swap: while the iPhone
    // link is on, this phone is a tag and cannot read another Android's tag. Owned here rather than by the page
    // so a mode transition cannot leave it set after the mode has moved on.
    // Re-armed on every resume, because MainActivity clears it on pause.
    LifecycleResumeEffect(iphone?.url, nfc) {
        Armed.link.value = if (nfc) iphone?.url else null
        onPauseOrDispose { }
    }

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

    LaunchedEffect(settle, glide, dragging) {
        if (dragging) return@LaunchedEffect        // the finger is in charge; stop any glide mid-flight
        dragVelocityY = 0f
        val from = orbY
        if (from == settle) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val t = ((now - start) / 1_000_000f) / GlideMs
            orbY = from + (settle - from) * Soft.transform(t.coerceIn(0f, 1f))
            if (t >= 1f) break
        }
        orbY = settle
    }

    val sink by animateFloatAsState(if (sad != null) sinkPx else 0f, tween(700, easing = Soft), label = "sink")
    val drawnY = orbY + sink

    // While linking or moving, touches and Back do nothing: only the cross cancels.
    val busy = phase is Phase.Linking || phase is Phase.Moving
    val movable = phase !is Phase.NeedAccess && !busy
    BackHandler(enabled = busy) {}

    // ---- the sheet behind the orb ---------------------------------------------------------------------

    // One value is the sheet: 0 closed, 1 open, and the finger writes it directly while dragging, so the page
    // follows the swipe instead of waiting for it to end. Letting go past a third of the way settles it open.
    var sheet by remember { mutableFloatStateOf(0f) }
    var sheetWanted by remember { mutableStateOf(false) }
    var sheetHeld by remember { mutableStateOf(false) }
    var pageW by remember { mutableIntStateOf(1) }
    LaunchedEffect(sheetWanted, sheetHeld) {
        if (sheetHeld) return@LaunchedEffect            // the finger is in charge; stop a glide mid-flight
        val to = if (sheetWanted) 1f else 0f
        val from = sheet
        if (from == to) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val t = ((now - start) / 1_000_000f) / 340f
            sheet = from + (to - from) * Soft.transform(t.coerceIn(0f, 1f))
            if (t >= 1f) break
        }
        sheet = to
    }
    BackHandler(enabled = sheetWanted || sheet > 0f) { sheetWanted = false }

    // The same again from the right, for connections.
    var friends by remember { mutableFloatStateOf(0f) }
    var friendsWanted by remember { mutableStateOf(false) }
    LaunchedEffect(friendsWanted, sheetHeld) {
        if (sheetHeld) return@LaunchedEffect
        val to = if (friendsWanted) 1f else 0f
        val from = friends
        if (from == to) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) {
            val t = ((withFrameNanos { it } - start) / 1_000_000f) / 340f
            friends = from + (to - from) * Soft.transform(t.coerceIn(0f, 1f))
            if (t >= 1f) break
        }
        friends = to
    }
    // Where the orb has been pushed (right is positive), and how much of it is covered.
    val side = sheet - friends
    val cover = (sheet + friends).coerceAtMost(1f)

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
            is Phase.Linking -> { Feel.touched(view); pulse++ }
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

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { pageW = it.width.coerceAtLeast(1) }
            .drawBehind {
                val tint = lerp(Color(vm.colour), p.ember, heat)
                val glow = if (sad != null) lerp(tint, Color(0xFF7C7C86), .65f) else tint
                // The orb is pushed aside by the page coming in from the left: it travels right by the same
                // fraction of the width the sheet has travelled, and fades as the sheet covers it.
                val at = Offset(size.width * .5f + side * size.width * .42f, size.height * .5f + drawnY)

                drawRect(lerp(p.paper, p.warm, heat * .85f))
                drawRect(
                    Brush.radialGradient(
                        listOf(glow.copy(alpha = 0.05f + 0.20f * heat), Color.Transparent),
                        center = at,
                        radius = size.width * 1.15f,
                    )
                )

                val b = breath.value
                val moving = phase as? Phase.Moving
                if (moving != null) {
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
                        CustomAccessibilityAction("Connections") { friendsWanted = true; true },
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
                        sheetHeld = false
                        sheetWanted = sheet > .35f
                        friendsWanted = friends > .35f
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { sheetHeld = true },
                        onHorizontalDrag = { _, dx ->
                            val next = (sheet - friends + dx / pageW).coerceIn(-1f, 1f)
                            sheet = next.coerceAtLeast(0f)
                            friends = (-next).coerceAtLeast(0f)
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
                    iphone = iphone, onIphone = { vm.setIphone(it) }, nfc = nfc, owed = owed,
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

        if (busy) {
            Text(
                "✕", color = p.ink.copy(alpha = .6f), fontSize = 26.sp,
                modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 96.dp)
                    .semantics { contentDescription = "cancel transfer" }
                    .clickable(remember { MutableInteractionSource() }, indication = null) { Feel.press(view); vm.cancel() }
                    .padding(20.dp),
            )
        }

        // The page behind the orb. Composed only while some of it is on screen, and sliding on the very value
        // the finger wrote, so a swipe that is let go early goes back without a jump.
        SettingsSheet(open = sheet, onClose = { sheetWanted = false }, vm = vm)
        ConnectionsPage(open = friends, onClose = { friendsWanted = false })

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

// =====================================================================================================
// Pages
// =====================================================================================================

@Composable
private fun AccessPage(onAllow: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad)) {
        Spacer(Modifier.height(88.dp))
        Reveal(200) { Label("nearby") }
        Spacer(Modifier.height(10.dp))
        Reveal(600) { Big("Allow nearby.") }
        Spacer(Modifier.height(28.dp))
        Reveal(1200) {
            Text(
                "So Ember can find the phone you touch. Files go straight between the two phones.",
                color = p.ink.copy(alpha = .6f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                fontSize = 19.sp, lineHeight = 27.sp,
            )
        }
        Spacer(Modifier.weight(1f))
        Reveal(1800) { Action("allow", onClick = onAllow) }
        Spacer(Modifier.height(48.dp))
    }
}

/**
 * Neutral, receiving or sending: the same page with one word and, when there is a queue, the queue itself.
 * Nothing here is a button. The orb is the control, and these lines only say what the orb is doing.
 */
@Composable
private fun ModePage(
    mode: Mode,
    line: String?,
    files: List<Outgoing>,
    onRemove: (Outgoing) -> Unit,
    hasPeers: Boolean = false,
    iphone: TapViewModel.IphoneLink? = null,
    onIphone: (Boolean) -> Unit = {},
    nfc: Boolean = true,
    owed: List<String> = emptyList(),
) {
    val p = LocalPalette.current

    // Neutral is the only page with nothing to say, so it says something on its own.
    val deck = remember { Thoughts.deck() }
    var beat by remember { mutableIntStateOf(0) }
    LaunchedEffect(mode) {
        if (mode != Mode.NEUTRAL) return@LaunchedEffect
        while (true) { delay(BeatMs); beat++ }
    }
    val ctx = LocalContext.current
    val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled != false
    val small = line ?: if (mode == Mode.NEUTRAL) deck[beat % deck.size] else defaultLine(mode, files, hasPeers, nfc, wifi, owed)

    val url = if (mode == Mode.SEND) iphone?.url else null
    var code by remember(url) { mutableStateOf(url != null) }

    Box(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad)) {
        if (mode != Mode.NEUTRAL) {
            Text(
                if (mode == Mode.SEND) "send" else "receive",
                color = p.ink.copy(alpha = .3f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 16.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(top = 76.dp),
            )
        }
        if (mode == Mode.SEND && files.isNotEmpty()) {
            Column(Modifier.align(Alignment.BottomStart).padding(bottom = 92.dp)) {
                files.take(4).forEachIndexed { idx, f ->
                    key(f.uri) { Reveal(idx * 65) { FileRow(f, onRemove) } }
                }
                if (files.size > 4) {
                    Reveal(4 * 65) {
                        Text(
                            "+${files.size - 4} more",
                            color = p.ink.copy(alpha = .3f),
                            fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 15.sp,
                        )
                    }
                }
            }
        }
        // The iPhone handoff: the code works with or without NFC.
        if (mode == Mode.SEND && Settings.iphone) {
            val label = when {
                iphone?.url != null -> "show code"
                iphone != null -> "uploading ${iphone.percent}% · stop"
                else -> "iPhone link"
            }
            Box(Modifier.align(Alignment.TopEnd).padding(top = 68.dp)) {
                Action(label, dim = iphone == null) {
                    when {
                        iphone?.url != null -> code = true
                        else -> onIphone(iphone == null)
                    }
                }
            }
        }
        Hint(small, Modifier.align(Alignment.BottomStart).padding(bottom = 40.dp))
    }
    AnimatedVisibility(
        visible = code && url != null,
        enter = fadeIn(tween(350, easing = Soft)) + scaleIn(tween(500, easing = Soft), initialScale = .94f),
        exit = fadeOut(tween(220)) + scaleOut(tween(220), targetScale = .97f),
    ) {
        val last = remember { url.orEmpty() }
        LinkCard(last, nfc, onClose = { code = false }, onStop = { onIphone(false) })
    }
}

private fun defaultLine(
    mode: Mode,
    files: List<Outgoing>,
    hasPeers: Boolean,
    nfc: Boolean,
    wifi: Boolean,
    owed: List<String> = emptyList(),
): String = when (mode) {
    Mode.NEUTRAL -> "up to send, down to receive"
    Mode.RECEIVE -> when {
        !wifi -> "turn Wi-Fi on for speed. no network needed"
        nfc -> "touch a phone that has a file"
        else -> "waiting. the sender taps your glow"
    }
    Mode.SEND -> when {
        files.isEmpty() -> "tap the glow to choose files"
        !wifi -> "turn Wi-Fi on for speed. no network needed"
        // A fan that outlived the app: who this batch still owes, and nothing else. The orbs themselves are
        // gone with the process that linked to them, so the names are the honest remainder.
        owed.isNotEmpty() && !hasPeers -> "still owed to " + owed.joinToString("  ·  ")
        hasPeers -> if (nfc) "touch a phone, or tap a glow" else "tap a glow to send"
        else -> if (nfc) "touch the other phone" else "looking for phones. put the other in receive"
    }
}

/** One queued file. Swipe it left to take it off the batch. */
@Composable
private fun FileRow(f: Outgoing, onRemove: (Outgoing) -> Unit) {
    val p = LocalPalette.current
    val view = LocalView.current
    var dx by remember(f) { mutableFloatStateOf(0f) }
    var armed by remember(f) { mutableStateOf(false) }
    val slide by animateFloatAsState(dx, spring(dampingRatio = 0.72f, stiffness = 700f), label = "slide")
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .offset { IntOffset(slide.roundToInt(), 0) }
            .graphicsLayer { alpha = (1f + slide / 260.dp.toPx()).coerceIn(.2f, 1f) }
            .pointerInput(f) {
                val threshold = -110.dp.toPx()
                detectHorizontalDragGestures(
                    onHorizontalDrag = { _, d ->
                        dx = (dx + d).coerceAtMost(0f)
                        val past = dx < threshold
                        if (past != armed) {
                            armed = past
                            if (past) Feel.dial(view)
                        }
                    },
                    onDragEnd = {
                        if (dx < threshold) {
                            Feel.aside(view)
                            onRemove(f)
                        } else {
                            dx = 0f
                            armed = false
                        }
                    },
                    onDragCancel = {
                        dx = 0f
                        armed = false
                    },
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            f.meta.name, color = p.ink.copy(alpha = .78f),
            fontFamily = Type.serif(350), fontWeight = FontWeight(350), fontSize = 17.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            Fmt.size(f.meta.size), color = p.ink.copy(alpha = .3f),
            fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 14.sp,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

/** The numerals are the whole page. Heavier means faster. */
@Composable
private fun MovingPage(m: Phase.Moving, heat: Float) {
    val p = LocalPalette.current
    val pct = Progress.percent(m.done, m.total)
    val w = Heat.weight(heat)

    Box(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad)) {
        Row(
            Modifier.align(Alignment.Center).offset(y = (-92).dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                "$pct", color = p.ink,
                fontFamily = Type.serif(w), fontWeight = FontWeight(w), fontSize = 132.sp,
                letterSpacing = (-0.02).em,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            Text(
                "%", color = p.ink.copy(alpha = .45f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 28.sp,
                modifier = Modifier.padding(start = 6.dp, bottom = 26.dp),
            )
        }
        Column(Modifier.align(Alignment.Center).offset(y = 58.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                m.name, color = p.ink.copy(alpha = .5f),
                fontFamily = Type.serif(350), fontWeight = FontWeight(350), fontSize = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                Fmt.status(m.index, m.count, m.speed, Eta.seconds(m.done, m.total, m.speed)),
                color = p.ink.copy(alpha = .35f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 15.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }

        // One batch, several phones: they stand in line, each with its own bar, because the radio serves them
        // one at a time. The one being served fills; the ones behind it wait their turn in the same place.
        if (m.targets.size > 1) {
            val frac = if (m.total > 0) (m.done.toFloat() / m.total).coerceIn(0f, 1f) else 0f
            Column(Modifier.align(Alignment.BottomStart).padding(bottom = 78.dp)) {
                m.targets.forEachIndexed { i, who -> QueueRow(who, i, m.at, frac) }
            }
        }
    }
}

/** One phone in the queue: its name, where it has got to, and a hairline that fills. */
@Composable
private fun QueueRow(name: String, index: Int, at: Int, frac: Float) {
    val p = LocalPalette.current
    val done = index < at
    val live = index == at
    val fill by animateFloatAsState(
        if (done) 1f else if (live) frac else 0f, tween(300, easing = LinearEasing), label = "fill",
    )
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                color = p.ink.copy(alpha = if (live) .8f else .38f),
                fontFamily = Type.serif(if (live) 400 else 300),
                fontWeight = FontWeight(if (live) 400 else 300), fontSize = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                when {
                    done -> "sent"
                    live -> "${(frac * 100).roundToInt()}%"
                    else -> "waiting"
                },
                color = p.ink.copy(alpha = .3f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 13.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Spacer(Modifier.height(5.dp))
        Box(
            Modifier.fillMaxWidth().height(1.dp).drawBehind {
                drawRect(p.ink.copy(alpha = .12f))
                if (fill > 0f) drawRect(p.ember.copy(alpha = .85f), size = Size(size.width * fill, size.height))
            }
        )
    }
}

@Composable
private fun DonePage(d: Phase.Done, onOpen: () -> Unit, onAgain: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad)) {
        Spacer(Modifier.height(88.dp))
        Reveal(100) { Label(if (d.sending) "sent" else "received") }
        Spacer(Modifier.height(10.dp))
        Reveal(500) {
            Text(
                d.name, color = p.ink,
                fontFamily = Type.serif(300), fontWeight = FontWeight(300),
                fontSize = 44.sp, lineHeight = 48.sp, letterSpacing = (-0.005).em,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(14.dp))
        Reveal(900) {
            Text(
                Fmt.summary(d.bytes, d.seconds), color = p.ink.copy(alpha = .38f),
                fontFamily = Type.serif(350), fontWeight = FontWeight(350), fontSize = 17.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        Spacer(Modifier.weight(1f))
        Reveal(1400) {
            Row {
                if (!d.sending) {
                    Action("open", onClick = onOpen)
                    Spacer(Modifier.width(28.dp))
                }
                Action(if (d.sending) "send to another" else "again", onClick = onAgain)
            }
        }
        Spacer(Modifier.height(48.dp))
    }
}

@Composable
private fun LostPage(l: Phase.Lost, onAgain: () -> Unit, onLeave: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad)) {
        Spacer(Modifier.height(88.dp))
        Reveal(100) { Big("Lost it.") }
        Spacer(Modifier.height(22.dp))
        Reveal(700) {
            Text(
                l.why, color = p.ink.copy(alpha = .6f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                fontSize = 19.sp, lineHeight = 27.sp,
            )
        }
        Spacer(Modifier.weight(1f))
        Reveal(1200) {
            Row {
                if (l.files.isNotEmpty()) {
                    Action("again", onClick = onAgain)
                    Spacer(Modifier.width(28.dp))
                    Action("leave it", dim = true, onClick = onLeave)
                } else {
                    Action("ok", onClick = onAgain)
                }
            }
        }
        Spacer(Modifier.height(48.dp))
    }
}

// =====================================================================================================
// Small pieces
// =====================================================================================================

@Composable
private fun Bottom(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad).padding(bottom = 40.dp)) {
        Box(Modifier.align(Alignment.BottomStart)) { content() }
    }
}

/** The one quiet line at the foot of the page. Changing text glides softly up and crossfades. */
@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        transitionSpec = {
            (slideInVertically(tween(420, easing = Soft)) { it / 3 } + fadeIn(tween(420, easing = Soft))) togetherWith
                (slideOutVertically(tween(240, easing = Soft)) { -it / 4 } + fadeOut(tween(240, easing = Soft)))
        },
        label = "hint",
    ) { t ->
        Text(
            t, color = p.ink.copy(alpha = .32f),
            fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
            fontSize = 16.sp, lineHeight = 22.sp,
        )
    }
}

@Composable
private fun Label(text: String) {
    val p = LocalPalette.current
    Text(
        text, color = p.ink.copy(alpha = .32f),
        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 16.sp,
    )
}

@Composable
private fun Big(text: String) {
    val p = LocalPalette.current
    Text(
        text, color = p.ink,
        fontFamily = Type.serif(300), fontWeight = FontWeight(300), fontSize = 44.sp,
        letterSpacing = (-0.005).em,
    )
}

/** Lowercase italic in the accent colour, like Still's "begin fresh". */
@Composable
private fun Action(text: String, dim: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    val click by rememberUpdatedState(onClick)
    var down by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (down) 1f else 0f, spring(stiffness = 600f), label = "press")
    Text(
        text, color = if (dim) p.ink.copy(alpha = .4f) else p.accent,
        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 24.sp,
        modifier = Modifier
            .graphicsLayer { scaleX = 1f - .05f * press; scaleY = scaleX; alpha = 1f - .3f * press }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { down = true; tryAwaitRelease(); down = false },
                    onTap = { click() },
                )
            }
            .padding(vertical = 10.dp),
    )
}

/** Things arrive one after another and settle, never pop. */
@Composable
private fun Reveal(delayMs: Int, content: @Composable () -> Unit) {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        a.animateTo(1f, tween(900, easing = Soft))
    }
    Box(
        Modifier.graphicsLayer {
            alpha = a.value
            translationY = (1f - a.value) * 14.dp.toPx()
        }
    ) { content() }
}
