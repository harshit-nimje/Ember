package com.ember.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ember.app.Feel
import com.ember.app.Peer
import com.ember.app.TapViewModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The ring: every phone nearby, in the colour it chose, drifting around the orb.
 *
 * Two things live here that the page itself does not have. The first is names: as soon as there is more than one
 * orb in the ring, each one says what it is called, so "which phone is which" is answered by looking.
 *
 * The second is the fan. One finger starts on an orb and sweeps through others; each one it passes is caught, and
 * an energy line runs from the orb it started on to the finger as it goes. Letting go sends the batch to
 * everything that was caught, one orb after another, because the radio links to one phone at a time — the caught
 * orbs stay in the ring and ring out in the order they will be served, so the wait is a queue you can see.
 */

/** How far from the orb the ring sits. */
private val Orbit = 128.dp

/** How close a finger has to come to a dot to start on it, and to sweep it in. Generous: this is a thumb. */
private val Reach = 46.dp

/** The radius of a dot's core, and of the label under it. */
private val DotR = 26.dp
private val LabelW = 130.dp

@Composable
internal fun Ring(
    peers: List<Peer>,
    queue: List<TapViewModel.Target>,
    moving: Boolean,
    orbY: Float,
    breath: Float,
    /** The orb's own target: half the width of the square it owns. A finger in here belongs to the orb. */
    hold: Dp,
    onTap: (Peer) -> Unit,
    onFan: (List<Peer>) -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current

    // While a fan is being served the ring shows the orbs of that queue rather than the room: those are the
    // phones this batch is going to, in the order it will reach them.
    val linked = queue.isNotEmpty()
    val dots: List<Peer> =
        if (linked) queue.map { Peer(it.id, it.endpointId, it.colour, it.name) } else peers.take(7)
    if (dots.isEmpty()) return

    val orbitPx = with(density) { Orbit.toPx() }
    val reachPx = with(density) { Reach.toPx() }
    val holdPx = with(density) { hold.toPx() }
    // The orb glides while the sheet opens and settles; read where it is now rather than restarting the gesture
    // handler (which used to be keyed on it) on every frame of that glide.
    val centreY by rememberUpdatedState(orbY)
    val dotPx = with(density) { DotR.toPx() }
    val wobblePx = with(density) { 5.dp.toPx() }
    val labelPx = with(density) { LabelW.toPx() }

    var box by remember { mutableStateOf(IntSize.Zero) }
    val buddies = remember { HashMap<String, MascotState>() }
    Alive { buddies.values }
    val dark = LocalDark.current
    val palette = LocalPalette.current
    val fan = remember { Fan() }
    val flow = remember { Animatable(0f) }     // the energy line's travelling light
    val born = remember { Animatable(0f) }     // a phone that has just appeared swells into place
    val link = remember { Animatable(0f) }     // the queue's orbs ring out, in order

    LaunchedEffect(dots.size, linked) { born.snapTo(0f); born.animateTo(1f, tween(900, easing = Soft)) }
    LaunchedEffect(linked) {
        if (!linked) return@LaunchedEffect
        link.snapTo(0f)
        link.animateTo(1f, tween(1300, easing = Soft))
    }
    LaunchedEffect(fan.live) {
        if (!fan.live) return@LaunchedEffect
        while (true) {
            flow.animateTo(1f, tween(1100, easing = LinearEasing))
            flow.snapTo(0f)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(dots.map { it.id }, moving) {
                if (moving || dots.isEmpty()) return@pointerInput
                val n = dots.size
                fun under(pos: Offset): Int? {
                    // The orb is the control, and its target is a square of this half-width, not a circle, so the
                    // corners of that square are the orb's too. The orb is composed above this ring, which means a
                    // tap in there never arrives here at all; this guard is what keeps a sweep honest — a finger
                    // that starts on a dot and crosses the orb must not catch the phone on the far side of it.
                    if (holdPx > 0f) {
                        val dx = abs(pos.x - size.width * .5f)
                        val dy = abs(pos.y - (size.height * .5f + centreY))
                        if (dx <= holdPx && dy <= holdPx) return null
                    }
                    for (i in 0 until n) {
                        val c = dotCentre(i, n, size.width.toFloat(), size.height.toFloat(), orbitPx, 0f, centreY)
                        if ((pos - c).getDistance() <= reachPx) return i
                    }
                    return null
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start = under(down.position) ?: return@awaitEachGesture
                    val startDot = dots[start]
                    fan.begin(startDot, dotCentre(start, n, size.width.toFloat(), size.height.toFloat(), orbitPx, 0f, centreY), down.position)
                    var dragged = false
                    var caught = 0
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val up = !change.pressed
                        if (!dragged) {
                            // A finger that never moves is a tap on that orb, and the orb itself says so.
                            if (up) break
                            if ((change.position - down.position).getDistance() < viewConfiguration.touchSlop) continue
                            dragged = true
                            Feel.touched(view)
                        }
                        change.consume()
                        fan.move(change.position) { pos ->
                            under(pos)?.let { dots[it] }?.takeIf { it.id != startDot.id }
                        }
                        if (fan.caught.size != caught) { caught = fan.caught.size; Feel.step(view, caught) }
                        if (up) break
                    }
                    val swept = fan.caught
                    fan.end()
                    if (!dragged) onTap(startDot) else if (swept.isNotEmpty()) onFan(listOf(startDot) + swept)
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val n = dots.size
            dots.forEachIndexed { i, d ->
                val c = dotCentre(i, n, size.width, size.height, orbitPx, sin(breath * 2 * PI + i).toFloat() * wobblePx, orbY)
                // A queue's orbs are already here; only the room's swell in.
                val grow = if (linked) 1f else ((born.value - i * .08f) / .6f).coerceIn(0f, 1f)
                val caught = fan.caught.any { it.id == d.id }
                val me = buddies.getOrPut(d.id) { MascotState() }
                val u = dotPx * .7f * grow
                buddy(Color(d.colour), c, u, me, caught || fan.from?.id == d.id, breath, grow,
                    dark, palette.ink, palette.accent)
                if (caught) {
                    drawCircle(
                        Color(d.colour).copy(alpha = .5f), dotPx * 1.7f, c,
                        style = Stroke(1.5f.dp.toPx()),
                    )
                }
                if (linked) {
                    // The thread back to the orb, and the ring that says "this one has been caught".
                    val t = ((link.value - i * .07f) / .55f).coerceIn(0f, 1f)
                    val from = Offset(size.width * .5f, size.height * .5f + orbY)
                    cord(
                        from, gripAt(c, from, u), Color(d.colour).copy(alpha = .10f + .18f * (1f - t)),
                        breath + i * .1f, 3.dp.toPx(), 1.dp.toPx(),
                    )
                    holdWire(Color(d.colour), c, from, u, me.ambientTime)
                    if (t > 0f && t < 1f) {
                        drawCircle(
                            Color(d.colour).copy(alpha = (1f - t) * .45f),
                            dotPx * (1f + 1.8f * t), c, style = Stroke(1.5f.dp.toPx()),
                        )
                    }
                }
            }

            // The fan: one line to the finger, one to everything it has already swept through.
            val from = fan.from
            if (from != null) {
                val phase = flow.value
                val u = dotPx * .7f
                // Every cord leaves from the first phone's hands.
                val hands = gripAt(fan.fromAt, fan.at, u)
                fan.caught.forEachIndexed { i, d ->
                    val to = dotCentre(dots.indexOf(d), n, size.width, size.height, orbitPx, 0f, orbY)
                    val c = Color(d.colour)
                    val end = gripAt(to, fan.fromAt, u)
                    cord(hands, end, c.copy(alpha = .10f), phase, 8.dp.toPx(), 5.dp.toPx())
                    cord(hands, end, c.copy(alpha = .55f), phase + i * .1f, 8.dp.toPx(), 1.6f.dp.toPx())
                }
                cord(hands, fan.at, Color(0xFF8E9CFF).copy(alpha = .10f), phase, 7.dp.toPx(), 5.dp.toPx())
                cord(hands, fan.at, Color(0xFF8E9CFF).copy(alpha = .7f), phase, 7.dp.toPx(), 1.6f.dp.toPx())

                // Hands go over the wires: the first one feeds the finger, every caught one holds its end.
                holdWire(Color(from.colour), fan.fromAt, fan.at, u, phase * 6f)
                fan.caught.forEach { d ->
                    val to = dotCentre(dots.indexOf(d), n, size.width, size.height, orbitPx, 0f, orbY)
                    holdWire(Color(d.colour), to, fan.fromAt, u, phase * 6f)
                }
            }
        }

        // Names only once there is more than one orb to tell apart.
        if (dots.size > 1 && box.width > 0) {
            val n = dots.size
            dots.forEachIndexed { i, d ->
                if (d.name.isEmpty()) return@forEachIndexed
                val c = dotCentre(i, n, box.width.toFloat(), box.height.toFloat(), orbitPx, 0f, orbY)
                Text(
                    d.name,
                    color = LocalPalette.current.ink.copy(alpha = .42f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 13.sp,
                    textAlign = TextAlign.Center, maxLines = 1,
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                (c.x - labelPx / 2f).roundToInt(),
                                (c.y + with(density) { 26.dp.toPx() }).roundToInt(),
                            )
                        }
                        .width(LabelW)
                        .graphicsLayer { alpha = born.value },
                )
            }
        }
    }
}

/** Where dot [i] of [n] sits: evenly spaced, first one straight up, drifting with the orb's breath. */
private fun dotCentre(i: Int, n: Int, w: Float, h: Float, orbit: Float, wobble: Float, orbY: Float): Offset {
    val angle = (-90.0 + i * (360.0 / n)) * PI / 180.0
    val r = orbit + wobble
    return Offset(
        w * .5f + (cos(angle) * r).toFloat(),
        h * .5f + orbY + (sin(angle) * r).toFloat(),
    )
}

/**
 * A thread, not a line: two strands wound around each other, trading sides along the way, so the connection
 * reads as something knitted rather than drawn. The twist is tapered to nothing at both ends, which is what
 * makes it look tied off at the orb and at the finger instead of cut.
 *
 * [phase] walks the twist along the thread as the finger moves, so it flows while it is being drawn.
 */
private fun DrawScope.cord(from: Offset, to: Offset, c: Color, phase: Float, amp: Float, width: Float) {
    val d = to - from
    val len = d.getDistance().coerceAtLeast(1f)
    val nx = -d.y / len
    val ny = d.x / len
    val steps = 48
    val turns = 4.5f

    for (strand in 0..1) {
        val path = Path()
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            // Tied at both ends, free in the middle.
            val tie = sin(t * PI).toFloat()
            // The two strands are half a turn apart, so they cross where the sine is zero: that is the braid.
            val twist = sin(t * PI * turns + phase * 2f * PI + strand * PI).toFloat()
            // A slow drift across the whole length, so the thread hangs rather than being pinned.
            val hang = sin(t * PI * 1.2f + phase * PI).toFloat() * .4f
            val off = (twist + hang) * amp * tie
            val p = Offset(from.x + d.x * t + nx * off, from.y + d.y * t + ny * off)
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        drawPath(
            path,
            c.copy(alpha = c.alpha * if (strand == 0) 1f else .62f),
            style = Stroke(width * if (strand == 0) 1f else .72f, cap = StrokeCap.Round),
        )
    }
}

/**
 * The finger's own state while a fan is being drawn. Kept in one place because three different things read it:
 * the gesture that fills it, the canvas that draws it, and the release that empties it.
 */
private class Fan {
    var from by mutableStateOf<Peer?>(null)
    var fromAt by mutableStateOf(Offset.Zero)
    var at by mutableStateOf(Offset.Zero)
    var caught by mutableStateOf<List<Peer>>(emptyList())
    val live get() = from != null

    fun begin(p: Peer, at: Offset, finger: Offset) {
        from = p
        fromAt = at
        this.at = finger
        caught = emptyList()
    }

    /** The finger moved: sweep in whatever it is now over, once each, in the order it was swept. */
    fun move(pos: Offset, near: (Offset) -> Peer?) {
        at = pos
        val p = near(pos) ?: return
        if (p.id == from?.id || caught.any { it.id == p.id }) return
        caught = caught + p
    }

    fun end() {
        from = null
        fromAt = Offset.Zero
        at = Offset.Zero
        caught = emptyList()
    }
}
