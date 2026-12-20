package com.ember.app.ui

import android.content.Intent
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ember.app.Access
import com.ember.app.Feel
import com.ember.app.Fmt
import com.ember.app.Heat
import com.ember.app.Phase
import com.ember.app.Progress
import com.ember.app.TapViewModel
import kotlinx.coroutines.delay

private val PagePad = 28.dp

/**
 * One black page. A glow sits on it (the orb), and everything else is type. No lists, no device names, no
 * progress bars: you touch a phone and watch the page warm up.
 *
 * Speed is heat. The faster bytes move, the warmer the paper and the glow get, and the heavier the numerals
 * grow (weight is temperature, as in Still).
 */
@Composable
fun Root(vm: TapViewModel) {
    val p = LocalPalette.current
    val phase by vm.phase.collectAsStateWithLifecycle()
    val note by vm.note.collectAsStateWithLifecycle()
    val view = LocalView.current
    val ctx = LocalContext.current

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ok = Access.granted(ctx)
        if (ok) Feel.begin(view)
        vm.onAccess(ok)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.offer(uri)
    }
    LaunchedEffect(Unit) { if (Access.granted(ctx)) vm.onAccess(true) }

    // ---- the stage: heat, the orb, the bloom ----------------------------------------------------------

    val heatTarget = (phase as? Phase.Moving)?.let { Heat.of(it.speed) } ?: 0f
    val heat by animateFloatAsState(heatTarget, tween(1400, easing = Soft), label = "heat")

    val orbScale by animateFloatAsState(
        when (phase) {
            is Phase.NeedAccess -> .5f
            is Phase.Idle -> 1f
            is Phase.Queued -> .8f
            is Phase.Linking -> .3f
            is Phase.Moving -> 1.9f
            is Phase.Done -> .6f
            is Phase.Lost -> .4f
        },
        tween(900, easing = Soft), label = "orbScale",
    )
    val orbAlpha by animateFloatAsState(
        when (phase) {
            is Phase.NeedAccess -> .35f
            is Phase.Idle -> .85f
            is Phase.Queued -> 1f
            is Phase.Linking -> 1f
            is Phase.Moving -> .55f
            is Phase.Done -> .7f
            is Phase.Lost -> .3f
        },
        tween(900, easing = Soft), label = "orbAlpha",
    )

    // It breathes slowly while it waits to receive, and twice as fast while a file is waiting for a touch.
    val breath = remember { Animatable(0f) }
    val queued = phase is Phase.Queued
    LaunchedEffect(queued) {
        val ms = if (queued) 1400 else 3250
        while (true) {
            breath.animateTo(1f, tween(ms, easing = FastOutSlowInEasing))
            breath.animateTo(0f, tween(ms, easing = FastOutSlowInEasing))
        }
    }

    // A touch, and a delivery, each make the page bloom once from the top edge, where phones meet.
    val bloom = remember { Animatable(0f) }
    var pulse by remember { mutableIntStateOf(0) }
    LaunchedEffect(pulse) {
        if (pulse > 0) {
            bloom.snapTo(0f)
            bloom.animateTo(1f, tween(500, easing = Soft))
            bloom.animateTo(0f, tween(1800, easing = FastOutSlowInEasing))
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
            is Phase.Queued -> if (was !is Phase.Queued) Feel.queued(view)
            is Phase.Idle -> if (was is Phase.Queued) Feel.aside(view)
            else -> {}
        }
    }

    // Progress climbs a pentatonic scale: one note per tenth.
    val step = (phase as? Phase.Moving)?.let { Progress.step(Progress.percent(it.done, it.total)) } ?: -1
    LaunchedEffect(step) { if (step > 0) Feel.step(view, step) }

    val open = { d: Phase.Done ->
        val u = d.where
        if (u != null) {
            val ok = runCatching {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(u, d.mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.isSuccess
            if (!ok) vm.say("Nothing here opens that.")
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val glow = lerp(p.accent, p.ember, heat)
                val at = Offset(size.width * .5f, size.height * .40f)

                drawRect(lerp(p.paper, p.warm, heat * .85f))
                drawRect(
                    Brush.radialGradient(
                        listOf(glow.copy(alpha = 0.05f + 0.20f * heat), Color.Transparent),
                        center = at,
                        radius = size.width * 1.15f,
                    )
                )

                val b = breath.value
                val r = size.minDimension * 0.22f * orbScale * (0.92f + 0.08f * b)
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
            .pointerInput(phase::class) {
                when (vm.phase.value) {
                    // Hold the glow to choose a file. A plain tap only says so.
                    is Phase.Idle -> detectTapGestures(
                        onTap = { Feel.press(view); vm.say("Hold the glow to choose a file.") },
                        onLongPress = { Feel.press(view); pick.launch(arrayOf("*/*")) },
                    )
                    // Swipe left to set the queued file aside, as in Still.
                    is Phase.Queued -> {
                        var dx = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { dx = 0f },
                            onHorizontalDrag = { _, d -> dx += d },
                            onDragEnd = { if (dx < -120.dp.toPx()) vm.unqueue() },
                        )
                    }
                    else -> {}
                }
            }
    ) {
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
                is Phase.Idle -> Waiting(
                    note, listOf("Touch another phone to receive.", "Hold the glow to choose a file.", "Share to Ember from any app."),
                )
                is Phase.Queued -> QueuedPage(ph, note)
                is Phase.Linking -> Bottom { Hint("linking") }
                is Phase.Moving -> MovingPage(ph, heat)
                is Phase.Done -> DonePage(ph, onOpen = { open(ph) }, onAgain = { Feel.press(view); vm.again() })
                is Phase.Lost -> LostPage(ph, onAgain = { Feel.press(view); vm.again() }, onLeave = { Feel.press(view); vm.leave() })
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

/** Idle: nothing on the page but the glow, and one line that changes now and then. */
@Composable
private fun Waiting(note: String?, hints: List<String>) {
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(7000); i++ } }
    Bottom { Hint(note ?: hints[i % hints.size]) }
}

@Composable
private fun QueuedPage(q: Phase.Queued, note: String?) {
    val p = LocalPalette.current
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(6000); i++ } }
    val hints = listOf("Touch the other phone.", "Swipe left to set it aside.")
    Box(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad)) {
        Column(Modifier.align(Alignment.BottomStart).padding(bottom = 112.dp)) {
            Reveal(0) {
                Text(
                    q.file.meta.name, color = p.ink,
                    fontFamily = Type.serif(330), fontWeight = FontWeight(330),
                    fontSize = 34.sp, lineHeight = 38.sp, letterSpacing = (-0.005).em,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
            Reveal(250) {
                Text(
                    Fmt.size(q.file.meta.size), color = p.ink.copy(alpha = .38f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 20.sp,
                )
            }
        }
        Hint(note ?: hints[i % hints.size], Modifier.align(Alignment.BottomStart).padding(bottom = 40.dp))
    }
}

/** The numerals are the whole page. Heavier means faster. */
@Composable
private fun MovingPage(m: Phase.Moving, heat: Float) {
    val p = LocalPalette.current
    val pct = Progress.percent(m.done, m.total)
    val w = Heat.weight(heat)
    val frac by animateFloatAsState(
        if (m.total > 0) (m.done.toFloat() / m.total).coerceIn(0f, 1f) else 0f,
        tween(500, easing = Soft), label = "frac",
    )
    val tint = lerp(p.accent, p.ember, heat)

    Box(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad)) {
        Column(Modifier.align(Alignment.CenterStart).offset(y = (-60).dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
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
            Text(
                if (m.speed > 0) Fmt.speed(m.speed) + " MB/s" else "·",
                color = p.ink.copy(alpha = .45f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 22.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        Column(Modifier.align(Alignment.BottomStart).padding(bottom = 40.dp)) {
            Text(
                m.name, color = p.ink.copy(alpha = .38f),
                fontFamily = Type.serif(350), fontWeight = FontWeight(350), fontSize = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(14.dp))
            // Sending fills left to right; receiving fills right to left. No words needed for which is which.
            Hairline(frac, fromEnd = !m.sending, tint = tint)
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
                Fmt.size(d.bytes) + "  ·  " + Fmt.seconds(d.seconds), color = p.ink.copy(alpha = .38f),
                fontFamily = Type.serif(350), fontWeight = FontWeight(350), fontSize = 17.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        Spacer(Modifier.weight(1f))
        Reveal(1400) {
            Row {
                if (!d.sending && d.where != null) {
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
                if (l.file != null) {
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
            .clickable(remember { MutableInteractionSource() }, null, onClick = onClick)
            .padding(vertical = 10.dp),
    )
}

@Composable
private fun Hairline(frac: Float, fromEnd: Boolean, tint: Color) {
    val p = LocalPalette.current
    Canvas(Modifier.fillMaxWidth().height(2.dp)) {
        drawRect(p.ink.copy(alpha = .10f))
        val w = size.width * frac
        drawRect(tint, topLeft = Offset(if (fromEnd) size.width - w else 0f, 0f), size = Size(w, size.height))
    }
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
