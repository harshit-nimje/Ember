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
import kotlin.math.abs
import kotlin.math.roundToInt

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

// =====================================================================================================
// Pages
// =====================================================================================================

@Composable
internal fun AccessPage(onAllow: () -> Unit) {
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
internal fun ModePage(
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
                iphone?.url != null -> "show link"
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
        if (mode == Mode.RECEIVE && Settings.iphone) {
            FromIphone(nfc, Modifier.align(Alignment.TopEnd).padding(top = 140.dp))   // below the update notice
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
internal fun MovingPage(m: Phase.Moving, heat: Float) {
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
internal fun DonePage(d: Phase.Done, onOpen: () -> Unit, onAgain: () -> Unit) {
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
                Fmt.summary(d.bytes, d.seconds) + if (d.road.isEmpty()) "" else "\n" + d.road, color = p.ink.copy(alpha = .38f),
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
internal fun LostPage(l: Phase.Lost, onAgain: () -> Unit, onLeave: () -> Unit) {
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
internal fun Bottom(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = PagePad).padding(bottom = 40.dp)) {
        Box(Modifier.align(Alignment.BottomStart)) { content() }
    }
}

/** The one quiet line at the foot of the page. Changing text glides softly up and crossfades. */
@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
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
internal fun Action(text: String, dim: Boolean = false, onClick: () -> Unit) {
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
