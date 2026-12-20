package com.ember.app.ui

import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ember.app.Access
import com.ember.app.BuildConfig
import com.ember.app.Code
import com.ember.app.Feel
import com.ember.app.Fmt
import com.ember.app.Heat
import com.ember.app.Eta
import com.ember.app.Mode
import com.ember.app.Orb
import com.ember.app.Outgoing
import com.ember.app.Phase
import com.ember.app.Progress
import com.ember.app.TapViewModel
import kotlinx.coroutines.delay
import java.time.LocalTime
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val PagePad = 28.dp

/** How far the orb travels to say "send" or "receive". */
private val Stop = 104.dp

/** How far it sinks when something fails. */
private val Sink = 34.dp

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
    val trail by vm.trail.collectAsStateWithLifecycle()
    val newer by vm.newer.collectAsStateWithLifecycle()
    val view = LocalView.current
    val ctx = LocalContext.current

    // The code panel: the last resort, and the only road for a phone with no NFC. [typed] is what the sender
    // has entered, kept here so an orb tapped afterwards links with that code instead of openly.
    val code by vm.code.collectAsStateWithLifecycle()
    var pair by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }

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
    var glide by remember { mutableIntStateOf(0) }

    LaunchedEffect(settle, glide, dragging) {
        if (dragging) return@LaunchedEffect        // the finger is in charge; stop any glide mid-flight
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

    // The orb can be moved at any time except before the app is allowed to do anything, including mid-transfer:
    // pulling it down is how a transfer is cancelled.
    val movable = phase !is Phase.NeedAccess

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
            .drawBehind {
                val tint = lerp(p.accent, p.ember, heat)
                val glow = if (sad != null) lerp(tint, Color(0xFF7C7C86), .65f) else tint
                val at = Offset(size.width * .5f, size.height * .5f + drawnY)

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
                    val r = size.width * .16f * orbScale * (1f + .05f * b)
                    if (orbAlpha > 0.01f && r > 1f) {
                        drawCircle(
                            Brush.radialGradient(
                                listOf(
                                    glow.copy(alpha = orbAlpha * (0.55f + 0.25f * b)),
                                    glow.copy(alpha = orbAlpha * 0.18f),
                                    Color.Transparent,
                                ),
                                center = at,
                                radius = r * 1.7f,
                            ),
                            radius = r * 1.7f,
                            center = at,
                        )
                        drawCircle(glow.copy(alpha = orbAlpha), radius = r * 0.30f, center = at)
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
                if (!movable) return@pointerInput
                detectVerticalDragGestures(
                    onDragStart = { dragging = true },
                    onVerticalDrag = { _, dy ->
                        orbY = (orbY + dy).coerceIn(-stopPx * 1.8f, stopPx * 1.8f)
                    },
                    onDragEnd = {
                        dragging = false
                        // The view model decides whether this release counts: mid-transfer only a real pull
                        // to the other side cancels. Either way the orb glides back to wherever it belongs.
                        vm.setMode(Orb.landing(orbY, stopPx))
                        glide++
                    },
                    onDragCancel = { dragging = false; glide++ },
                )
            }
    ) {
        // The orb is the control. It has no ink of its own; this is just the target around the glow.
        Box(
            Modifier
                .align(Alignment.Center)
                .offset { IntOffset(0, drawnY.roundToInt()) }
                .size(220.dp)
                .pointerInput(phase::class) {
                    detectTapGestures(
                        onTap = {
                            Feel.press(view)
                            when (vm.phase.value) {
                                is Phase.Send -> pick.launch(arrayOf("*/*"))
                                is Phase.Receive -> vm.say("Touch a phone that has a file.")
                                is Phase.Neutral -> vm.say("Up to send. Down to receive.")
                                else -> {}
                            }
                        },
                        onLongPress = {
                            if (vm.phase.value is Phase.Send) { Feel.press(view); pick.launch(arrayOf("*/*")) }
                        },
                    )
                }
        )

        // The ring: every phone nearby, in the colour it chose, drifting around the orb. Tap one to link to it
        // instead of touching it. This is the road for phones with no NFC, and the faster one when you can see
        // the phone you mean.
        val send = phase as? Phase.Send
        if (send != null && peers.isNotEmpty()) {
            val shown = peers.take(7)
            shown.forEachIndexed { i, peer ->
                val angle = (-90.0 + i * (360.0 / shown.size)) * PI / 180.0
                val wobble = (sin(breath.value * 2 * PI + i) * 5.0).toFloat()
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .offset {
                            val r = 128.dp.toPx() + wobble.dp.toPx()
                            IntOffset(
                                (cos(angle) * r).roundToInt(),
                                (sin(angle) * r + orbY).roundToInt(),
                            )
                        }
                        .size(64.dp)
                        .pointerInput(peer.endpointId) {
                            detectTapGestures {
                                Feel.press(view)
                                // With a code typed, the orb tap proves the link with it; without one it is
                                // the open link the ring has always been.
                                val c = Code.read(typed)
                                if (c != null) vm.linkWithCode(peer, c) else vm.link(peer)
                            }
                        }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val c = Color(peer.colour)
                        drawCircle(c.copy(alpha = .08f), radius = size.minDimension * .50f)
                        drawCircle(c.copy(alpha = .20f), radius = size.minDimension * .30f)
                        drawCircle(c, radius = size.minDimension * .15f)
                    }
                }
            }
        }

        // The corner of last resort. The tap and the ring come first; this is the quiet third road, for a phone
        // with no NFC and for anyone who wants to be sure of the orb they picked.
        if ((phase is Phase.Receive || phase is Phase.Send) && !pair) {
            Text(
                "no NFC? use a code",
                color = p.ink.copy(alpha = .22f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 14.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .systemBarsPadding()
                    .padding(end = PagePad, bottom = 16.dp)
                    .pointerInput(Unit) { detectTapGestures { Feel.press(view); pair = true } },
            )
        }

        if (pair) {
            PairSheet(
                code = code,
                typed = typed,
                onTyped = { typed = it },
                onClose = { Feel.press(view); pair = false; typed = "" },
            )
        }
        // Linking, moving or finishing closes the panel: it belongs to the moment before a link, not after one.
        LaunchedEffect(phase::class) {
            if (phase !is Phase.Receive && phase !is Phase.Send) { pair = false; typed = "" }
        }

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
                is Phase.Neutral -> ModePage(Mode.NEUTRAL, sad ?: note, emptyList(), {})
                is Phase.Receive -> ModePage(Mode.RECEIVE, sad ?: note, emptyList(), {})
                is Phase.Send -> ModePage(Mode.SEND, sad ?: note, ph.files, { vm.remove(it) }, peers.isNotEmpty())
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

        // A newer Ember exists. It says so once, in the corner, and takes no for an answer.
        val fresh = newer
        val calm = phase is Phase.Neutral || phase is Phase.Receive || phase is Phase.Send
        if (fresh != null && calm) {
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
                        .pointerInput(fresh.url) {
                            detectTapGestures {
                                Feel.press(view)
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(fresh.url))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }
                        }
                        .padding(vertical = 6.dp),
                )
                Text(
                    "later",
                    color = p.ink.copy(alpha = .3f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 14.sp,
                    modifier = Modifier
                        .pointerInput(fresh.version) { detectTapGestures { vm.skipUpdate() } }
                        .padding(vertical = 4.dp),
                )
            }
        }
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
) {
    val p = LocalPalette.current

    // Neutral is the only page with nothing to say, so it says something on its own.
    val deck = remember { Thoughts.deck() }
    var beat by remember { mutableIntStateOf(0) }
    LaunchedEffect(mode) {
        if (mode != Mode.NEUTRAL) return@LaunchedEffect
        while (true) { delay(BeatMs); beat++ }
    }
    val small = line ?: if (mode == Mode.NEUTRAL) deck[beat % deck.size] else defaultLine(mode, files, hasPeers)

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
                files.take(4).forEach { FileRow(it, onRemove) }
                if (files.size > 4) {
                    Text(
                        "+${files.size - 4} more",
                        color = p.ink.copy(alpha = .3f),
                        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 15.sp,
                    )
                }
            }
        }
        Hint(small, Modifier.align(Alignment.BottomStart).padding(bottom = 40.dp))
    }
}

private fun defaultLine(mode: Mode, files: List<Outgoing>, hasPeers: Boolean): String = when (mode) {
    Mode.NEUTRAL -> "up to send, down to receive"
    Mode.RECEIVE -> "touch a phone that has a file"
    Mode.SEND -> when {
        files.isEmpty() -> "tap the glow to choose files"
        hasPeers -> "touch a phone, or tap a glow"
        else -> "touch the other phone"
    }
}

/** One queued file. Swipe it left to take it off the batch. */
@Composable
private fun FileRow(f: Outgoing, onRemove: (Outgoing) -> Unit) {
    val p = LocalPalette.current
    var dx by remember(f) { mutableFloatStateOf(0f) }
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .offset { IntOffset(dx.roundToInt(), 0) }
            .pointerInput(f) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { _, d -> dx = (dx + d).coerceAtMost(0f) },
                    onDragEnd = { if (dx < -110.dp.toPx()) onRemove(f) else dx = 0f },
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
                Action("again", onClick = onAgain)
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

/**
 * Six characters, and nothing else. In receive mode this phone is the one showing them; in send mode it is the
 * one typing them, and then the orb tapped in the ring is proven with that code before a byte moves.
 */
@Composable
private fun PairSheet(
    code: String?,
    typed: String,
    onTyped: (String) -> Unit,
    onClose: () -> Unit,
) {
    val p = LocalPalette.current
    Box(
        Modifier
            .fillMaxSize()
            .background(p.paper.copy(alpha = .97f))
            .pointerInput(Unit) { detectTapGestures { } }
            .systemBarsPadding()
            .padding(horizontal = PagePad)
    ) {
        Column(Modifier.align(Alignment.CenterStart)) {
            Label(if (code != null) "on the other phone, type" else "type the code it shows")
            Spacer(Modifier.height(20.dp))
            if (code != null) {
                Big(Code.spoken(code))
                Spacer(Modifier.height(16.dp))
                Hint("This phone is listening. It dies when the orb moves.")
            } else {
                BasicTextField(
                    value = typed,
                    onValueChange = { raw ->
                        onTyped(raw.uppercase().filter { it.isLetterOrDigit() }.take(Code.LEN))
                    },
                    textStyle = TextStyle(
                        color = p.ink, fontFamily = Type.serif(300), fontWeight = FontWeight(300),
                        fontSize = 44.sp, letterSpacing = (.14).em,
                    ),
                    cursorBrush = SolidColor(p.accent),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        keyboardType = KeyboardType.Ascii,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (typed.isEmpty()) {
                            Text(
                                "······", color = p.ink.copy(alpha = .16f), fontSize = 44.sp,
                                fontFamily = Type.serif(300),
                            )
                        }
                        inner()
                    },
                )
                Spacer(Modifier.height(16.dp))
                Hint("Then tap its orb. The code is what proves which phone it is.")
            }
        }
        Text(
            "close",
            color = p.accent,
            fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 22.sp,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(vertical = 12.dp)
                .pointerInput(Unit) { detectTapGestures { onClose() } },
        )
    }
}

@Composable
private fun Bottom(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad).padding(bottom = 40.dp)) {
        Box(Modifier.align(Alignment.BottomStart)) { content() }
    }
}

/** The one quiet line at the foot of the page. Changing text crossfades. */
@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Crossfade(targetState = text, modifier = modifier, animationSpec = tween(600, easing = Soft), label = "hint") { t ->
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
    Text(
        text, color = if (dim) p.ink.copy(alpha = .4f) else p.accent,
        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 24.sp,
        modifier = Modifier
            .pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) }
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
