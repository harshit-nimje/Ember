package com.ember.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ember.app.Feel
import com.ember.app.Friend
import com.ember.app.Friends
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin

/** Slides in from the right: everyone this phone has swapped files with, huddled together. */
@Composable
internal fun ConnectionsPage(
    open: Float,
    onClose: () -> Unit,
    all: List<Friend> = Friends.all,
    onNetwork: () -> Unit = {},
) {
    if (open <= 0f) return
    val p = LocalPalette.current
    val ctx = LocalContext.current
    var forgetting by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { Friends.load(ctx) }
    BackHandler { onClose() }

    Column(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationX = (1f - open) * size.width }
            .background(p.paper.copy(alpha = (.70f + .30f * open).coerceAtMost(.995f)))
            // Children go first; whatever they leave alone stops here and a right swipe closes.
            .pointerInput(Unit) {
                var dx = 0f
                detectHorizontalDragGestures(onDragStart = { dx = 0f }) { change, d ->
                    change.consume()
                    dx += d
                    if (dx > 72.dp.toPx()) onClose()
                }
            }
            .pointerInput(Unit) { detectTapGestures { forgetting = null } }
            .systemBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            "connections", color = p.ink.copy(alpha = .32f),
            fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 16.sp,
            modifier = Modifier.padding(start = 12.dp, top = 76.dp, bottom = 10.dp),
        )
        Text(
            "on this network →", color = p.ember, fontFamily = Type.serif(400), fontSize = 15.sp,
            modifier = Modifier
                .padding(start = 12.dp, bottom = 22.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null) { onNetwork() },
        )
        if (all.isEmpty()) {
            Text(
                "nobody here yet. send someone something.", color = p.ink.copy(alpha = .5f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 19.sp,
                modifier = Modifier.padding(12.dp),
            )
        } else BoxWithConstraints(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            // One clock for the page; [Alive] gives each state its own offset by position.
            val states = remember { HashMap<String, MascotState>() }
            Alive { all.map { states.getOrPut(it.name) { MascotState() } } }
            val cols = if (all.size <= 4) 2 else 3
            // Read once, here: BoxWithConstraintsScope is a layout scope marker, so its members resolve only in
            // this immediate content lambda — inside the loops below there is no implicit receiver for them.
            val width = maxWidth
            val cell = width / cols
            val rows = (all.size + cols - 1) / cols
            Box(Modifier.fillMaxWidth().height(cell * (rows * .95f + .5f))) {
                all.forEachIndexed { i, f ->
                    key(f.name) {
                        // Steady jitter from the name, so nobody stands in line and nobody jumps about.
                        val h = abs(f.name.hashCode() % 1000) / 1000f
                        val row = i / cols
                        val alone = row == rows - 1 && all.size % cols == 1
                        val x = if (alone) (width - cell) / 2 else cell * (i % cols)
                        val y = cell * (row * .95f + (i % cols % 2) * .28f + h * .14f)
                        Huddler(
                            f, states.getOrPut(f.name) { MascotState() }, i, (h - .5f) * 12f,
                            Modifier.offset(x + cell * ((h - .5f) * .16f), y).size(cell, cell * 1.15f),
                            onHold = { forgetting = f.name },
                        )
                    }
                }
            }
        }
    }
    forgetting?.let { name ->
        Box(Modifier.fillMaxSize().systemBarsPadding().padding(bottom = 48.dp), androidx.compose.ui.Alignment.BottomCenter) {
            Text(
                "forget $name?", color = p.accent,
                fontFamily = Type.serif(400, italic = true), fontSize = 20.sp,
                modifier = Modifier
                    .background(p.paper)
                    .pointerInput(name) { detectTapGestures { Friends.forget(ctx, name); forgetting = null } }
                    .padding(20.dp),
            )
        }
    }
}

/** One mascot and its sign. */
@Composable
private fun Huddler(f: Friend, state: MascotState, i: Int, lean: Float, modifier: Modifier, onHold: () -> Unit) {
    val p = LocalPalette.current
    val dark = LocalDark.current
    val view = LocalView.current
    var taps by remember { mutableIntStateOf(0) }
    var happy by remember { mutableStateOf(false) }
    val pop = remember { Animatable(0f) }       // swells in, then the sign unfurls
    val unroll = remember { Animatable(0f) }
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = p.ink, fontFamily = Type.serif(400), fontSize = 14.sp)
    val colour = Color(f.colour)

    LaunchedEffect(Unit) {
        delay(i * 90L)
        pop.animateTo(1f, spring(dampingRatio = .45f, stiffness = 260f))
    }
    LaunchedEffect(Unit) {
        delay(i * 90L + 200)
        unroll.animateTo(1f, spring(dampingRatio = .35f, stiffness = 120f))
    }
    LaunchedEffect(taps) {
        if (taps == 0) return@LaunchedEffect
        happy = true
        unroll.snapTo(.5f)
        unroll.animateTo(1f, spring(dampingRatio = .3f, stiffness = 200f))
        delay(900)
        happy = false
    }

    Canvas(
        modifier
            .semantics { contentDescription = f.name }
            .pointerInput(f.name) {
                detectTapGestures(
                    onTap = { Feel.press(view); taps++ },
                    onLongPress = { Feel.dial(view); onHold() },
                )
            }
    ) {
        val t = state.ambientTime
        val u = size.width * .24f * pop.value.coerceAtLeast(0f)
        if (u < 1f) return@Canvas
        val at = Offset(size.width / 2f, size.height * .42f)
        val text = measurer.measure(f.name, style, maxLines = 1, softWrap = false)
        val room = size.width * 1.02f
        // Longest names shrink the lettering to fit the cell.
        val shrink = minOf(1f, (room - 16.dp.toPx()) / text.size.width)
        val want = (text.size.width * shrink + 16.dp.toPx()).coerceAtLeast(u * .9f)
        val w = want * unroll.value.coerceAtLeast(0f)
        val h = text.size.height + 8.dp.toPx()
        val sign = at + Offset(0f, u * .95f + sin(t * 2.2f) * u * .06f)

        rotate(lean + sin(t * 1.3f) * 2f, at) {
            buddy(colour, at, u, state, happy, sin(t * 2f) * .5f + .5f, 1f, dark, p.ink, p.accent)
            val tl = sign - Offset(w / 2f, h / 2f)
            drawRoundRect(p.paper, tl, Size(w, h), CornerRadius(6.dp.toPx()))
            drawRoundRect(colour, tl, Size(w, h), CornerRadius(6.dp.toPx()), style = Stroke(2.dp.toPx()))
            val scale = shrink * unroll.value.coerceIn(0f, 1f)
            if (scale > .05f) {
                drawContext.canvas.save()
                drawContext.transform.scale(scale, scale, sign)
                drawText(text, topLeft = sign - Offset(text.size.width / 2f, text.size.height / 2f))
                drawContext.canvas.restore()
            }
            // Same short arms however long the name: a wide sign is held nearer its middle.
            val reach = minOf(w / 2f, u * .85f)
            for (side in listOf(-1f, 1f)) {
                hugArm(
                    colour, at + Offset(side * u * .82f, u * .05f), Offset(sign.x + side * reach, tl.y - u * .03f),   // rest on the top edge, clear of the name
                    at + Offset(side * u * 1.12f, u * .56f), u,
                )
            }
        }
    }
}
