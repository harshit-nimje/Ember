package com.ember.app.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import com.ember.app.Finale
import com.ember.app.Gait
import com.ember.app.Phase
import com.ember.app.PorterBrain
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** The mascot that carries the file along the progress line. It only ever reads the phase. */
internal class Porter {
    var brain = PorterBrain()
    val body = MascotState()
    var gait by mutableStateOf(Gait.WALK)
    var take by mutableStateOf(0)                        // which variation of the gait is playing
    var shown by mutableFloatStateOf(0f)                 // where it stands, 0..1
    var finale by mutableStateOf(Finale.HOP)
    var after by mutableFloatStateOf(FINALE_S)           // seconds since delivery
    var sending = true
}

private const val FINALE_S = 2.2f

@Composable
internal fun rememberPorter(phase: Phase, on: Boolean): Porter {
    val porter = remember { Porter() }
    val now by rememberUpdatedState(phase)

    LaunchedEffect(on, phase is Phase.Moving) {
        if (!on || phase !is Phase.Moving) return@LaunchedEffect
        var drawn = 0L
        var changeAt = 0L
        var was = Gait.WALK
        porter.shown = 0f
        while (true) withFrameNanos { n ->
            val m = now as? Phase.Moving ?: return@withFrameNanos
            // Thirty frames a second is plenty, and leaves the phone to the transfer.
            if (n - drawn < 32_000_000L) return@withFrameNanos
            val dt = if (drawn == 0L) 0f else ((n - drawn) / 1e9f).coerceAtMost(.1f)
            drawn = n
            val ms = SystemClock.elapsedRealtime()
            val g = porter.brain.update(ms, m.done, m.total, m.speed)
            if (g != was || ms >= changeAt) {
                porter.take = (porter.take + (1..2).random()) % 3   // never the same one twice running
                changeAt = ms + (2400L..4200L).random()
                was = g
            }
            porter.gait = g
            porter.sending = m.sending
            porter.body.bit = when {
                g == Gait.TRUDGE && porter.take == 1 -> MascotBit.PUFF
                g == Gait.WAIT && porter.take == 2 -> MascotBit.SQUINT
                else -> MascotBit.NONE
            }

            val frac = if (m.total > 0) (m.done.toFloat() / m.total).coerceIn(0f, 1f) else 0f
            // A short glide over jumps; a new phone in the queue starts from the left at once.
            porter.shown = if (frac < porter.shown) frac else porter.shown + (frac - porter.shown) * (1f - exp(-dt / .08f))

            val b = porter.body
            val t = (ms % 3_600_000L) / 1000f
            b.ambientTime = t
            b.blinkNow = if (t % 3.4f < .14f) 1f else 0f
            b.sweatProgress = (t * .8f) % 1f
            b.walking = g == Gait.WALK || g == Gait.RUN || g == Gait.TRUDGE || g == Gait.SCRAMBLE
            val cadence = when (g) { Gait.RUN, Gait.SCRAMBLE -> 17f; Gait.TRUDGE -> 4f; else -> 8f }
            b.walkPhase = (b.walkPhase + dt * cadence) % (2f * PI.toFloat())
        }
    }

    // Eyes: ahead when sending, back at what is coming when receiving.
    LaunchedEffect(porter.gait, porter.take, porter.sending) {
        val ahead = if (porter.sending) 1f else -1f
        val glance = porter.take == 1
        porter.body.lookX.snapTo(if (glance) -ahead else ahead)
        porter.body.lookY.snapTo(if (porter.gait == Gait.WAIT && !glance) 1f else 0f)
    }

    // Delivery. The Done page is already up; this only plays on top of it.
    LaunchedEffect(phase::class, on) {
        val d = phase as? Phase.Done
        if (d != null && on) {
            porter.finale = porter.brain.finale(d.bytes, d.seconds)
            porter.brain = PorterBrain()
            var start = 0L
            porter.after = 0f
            while (porter.after < FINALE_S) withFrameNanos { n ->
                if (start == 0L) start = n
                porter.after = (n - start) / 1e9f
            }
        } else if (phase !is Phase.Moving) {
            porter.brain = PorterBrain()
            porter.after = FINALE_S
        }
    }
    return porter
}

private val Parcel = Color(0xFFFFD3BF)

private fun DrawScope.parcel(at: Offset, u: Float, deg: Float) = rotate(deg, at) {
    val w = u * 1.25f
    val h = u * .6f
    val tl = at - Offset(w / 2f, h / 2f)
    drawRoundRect(Parcel, tl, Size(w, h), CornerRadius(u * .18f))
    drawLine(
        Color(0x668A4A3A), Offset(tl.x + w * .22f, at.y), Offset(tl.x + w * .7f, at.y),
        u * .09f, StrokeCap.Round,
    )
}

/** The walker on the line. [y] is the line itself, and [x0]..[x1] its ends. */
internal fun DrawScope.drawPorter(
    porter: Porter, c: Color, x0: Float, x1: Float, y: Float, dark: Boolean, ink: Color, accent: Color,
) {
    val u = 15.dp.toPx()
    val g = porter.gait
    val take = porter.take
    val s = porter.body
    val t = s.ambientTime
    val x = x0 + (x1 - x0) * porter.shown

    drawLine(ink.copy(alpha = .12f), Offset(x0, y), Offset(x1, y), 1.dp.toPx())
    if (porter.shown > 0f) drawLine(c, Offset(x0, y), Offset(x, y), 2.dp.toPx(), StrokeCap.Round)

    val set = g == Gait.WATCH || g == Gait.CROSS          // parcel put down
    val mood = when {
        g == Gait.CROSS -> MascotMood.SAD
        g == Gait.TRUDGE && take == 2 -> MascotMood.STRUGGLING
        g == Gait.SCRAMBLE -> MascotMood.STARTLED
        g == Gait.TIDY && take == 0 -> MascotMood.HAPPY
        else -> MascotMood.IDLE
    }

    val lean = when (g) { Gait.RUN, Gait.SCRAMBLE -> 10f; Gait.TRUDGE -> 4f; else -> 0f }
    val centre = Offset(x, y - u * .82f)

    if (g == Gait.RUN) for (i in 0..2) {
        val tail = x - u * (1.5f + (t * 3f + i * .33f) % 1f * .6f)
        val at = centre.y - u * .2f + i * u * .32f
        drawLine(c.copy(alpha = .5f), Offset(tail, at), Offset(tail - u * .45f, at), u * .08f, StrokeCap.Round)
    }
    if (set) parcel(Offset(x - u * 1.9f, y - u * .32f), u, 0f)

    rotate(lean, Offset(x, y)) {
        drawEmberMascot(
            c, Offset(x, y - u * .82f), u / .56f, 1f, .5f, s, mood, emptyList(), dark, ink, accent, arms = false,
        )
        fun arm(side: Float, hand: Offset) = hugArm(
            c, centre + Offset(side * u * .8f, u * .12f), hand, centre + Offset(side * u * 1.25f, u * .45f), u,
        )
        when {
            g == Gait.CROSS -> {
                arm(-1f, centre + Offset(u * .35f, u * .48f))
                arm(1f, centre + Offset(-u * .35f, u * .56f))
                val brow = Color(0xFFFFE3C0)
                for (side in listOf(-1f, 1f)) drawLine(
                    brow, centre + Offset(side * u * .55f, -u * .14f), centre + Offset(side * u * .22f, u * .02f),
                    u * .08f, StrokeCap.Round,
                )
                // The tapping foot, told as two little ticks on the line.
                if (sin(t * 9f) > 0f) for (i in 0..1) drawLine(
                    ink.copy(alpha = .4f), Offset(x + u * (1f + i * .25f), y - u * .1f),
                    Offset(x + u * (1.15f + i * .3f), y - u * .35f), u * .07f, StrokeCap.Round,
                )
            }
            g == Gait.WATCH -> {
                val wrist = centre + Offset(u * .72f, u * .12f)
                arm(1f, wrist)
                drawCircle(Color.White, u * .24f, wrist)
                val a = t * 4f
                drawLine(Color.Black, wrist, wrist + Offset(cos(a), sin(a)) * (u * .17f), u * .05f)
                // Every other take it taps the glass with the free hand.
                val tap = if (take == 2) abs(sin(t * 10f)) * u * .18f else u * .8f
                arm(-1f, if (take == 2) wrist + Offset(-u * .3f - tap, 0f) else centre + Offset(-u, u * .5f))
            }
            else -> {
                val hitch = if (g == Gait.WALK && take == 2) abs(sin(t * 5f)) * u * .16f else 0f
                val pat = g == Gait.TIDY && take != 0
                val at = centre + Offset(0f, u * .55f - hitch)
                val flap = if (g == Gait.RUN || g == Gait.SCRAMBLE) sin(t * 18f) * 7f else 0f
                parcel(at, u, flap)
                val wipe = g == Gait.TRUDGE && take == 0
                arm(-1f, at + Offset(-u * .62f, 0f))
                arm(
                    1f,
                    when {
                        wipe -> centre + Offset(u * (.2f + .2f * sin(t * 6f)), -u * .42f)
                        pat -> at + Offset(u * .2f, -u * (.15f + .25f * abs(sin(t * 8f))))
                        else -> at + Offset(u * .62f, 0f)
                    },
                )
            }
        }
    }
}

/** Wraps the big orb on the Done page: a hop, a dizzy spell, or a flop of relief. */
internal fun DrawScope.porterFinale(porter: Porter, c: Color, at: Offset, r: Float, orb: DrawScope.() -> Unit) {
    val a = porter.after
    val fade = (1f - a / FINALE_S).coerceIn(0f, 1f)
    if (fade == 0f) return orb()
    val u = r * .56f
    when (porter.finale) {
        Finale.HOP -> translate(top = -abs(sin(a * 8f)) * u * .5f * fade * fade) { orb() }
        Finale.DIZZY -> {
            rotate(sin(a * 9f) * 16f * fade, at + Offset(0f, u)) { orb() }
            for (i in 0..2) {
                val w = a * 6f + i * 2f * PI.toFloat() / 3f
                val star = at + Offset(cos(w) * u * 1.2f, -u * 1.15f + sin(w) * u * .28f)
                drawLine(c.copy(alpha = fade), star - Offset(u * .12f, 0f), star + Offset(u * .12f, 0f), u * .07f, StrokeCap.Round)
                drawLine(c.copy(alpha = fade), star - Offset(0f, u * .12f), star + Offset(0f, u * .12f), u * .07f, StrokeCap.Round)
            }
        }
        Finale.RELIEVED -> {
            val flop = sin((a / FINALE_S) * PI.toFloat())
            scale(1f + .14f * flop, 1f - .2f * flop, at + Offset(0f, u)) { orb() }
            drawCircle(
                c.copy(alpha = .35f * fade), u * (.12f + a * .1f), at + Offset(u * (1.1f + a * .3f), -u * .1f),
                style = Stroke(u * .05f),
            )
        }
    }
}
