package com.ember.app.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import kotlinx.coroutines.delay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.ember.app.Arm
import com.ember.app.BuildConfig
import com.ember.app.Feel
import com.ember.app.Settings
import com.ember.app.TapViewModel

/*
 * The page behind the orb: pulled in from the left by swiping right on the orb, pushed back out by swiping left,
 * by the handle, or by "close".
 *
 * Two things decide how this page feels, and both are load-bearing rather than decoration:
 *
 * 1. Every text here states its line height. Fraunces is a variable font, and left to its own metrics a 22sp
 *    line reserves less height than its glyphs actually use — so the big words spilled over the small ones and
 *    the page read as a pile rather than a list. The type sizes below are the page's whole rhythm; nothing here
 *    may grow a line without growing the line box with it.
 * 2. [open] is the swipe itself, 0 to 1, written by the finger. The sheet's position and its paper's opacity
 *    are functions of it, so the page follows the finger and settles only when it stops; the rows' cascade
 *    starts once it has arrived.
 */

private val THEMES = arrayOf("system", "light", "dark")

/** One switch, three answers: off, on, or let the phone decide. */
private val SAVERS = arrayOf("off", "on", "automatic (android)")

private fun onOff(b: Boolean) = if (b) "on" else "off"

/** The iPhone handoff needs a build with an upload target and a phone that can be an NFC tag. */
private fun iphoneHere(ctx: Context): Boolean =
    BuildConfig.LINK_BASE.isNotEmpty() &&
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)

// The page's type. Size and line box, always together.
private val LabelSize = 22.sp
private val LabelLine = 30.sp
private val ValueSize = 20.sp
private val ValueLine = 27.sp
private val NoteSize = 14.sp
private val NoteLine = 20.sp
private val SectSize = 13.sp
private val SectLine = 18.sp

@Composable
internal fun SettingsSheet(open: Float, onClose: () -> Unit, vm: TapViewModel) {
    if (open <= 0f) return

    val p = LocalPalette.current
    val view = LocalView.current
    val ctx = LocalContext.current
    val iphoneOk = remember { iphoneHere(ctx) }

    BackHandler { onClose() }

    Box(
        Modifier
            .fillMaxSize()
            // Off to the left and slid in, so the gesture and the page agree about which way it came from.
            .graphicsLayer { translationX = (open - 1f) * size.width }
            // Nearly clear while it is being dragged, so the orb can be seen sliding out from under it; solid
            // once it has arrived. Still's sheet shows the page behind it the same way.
            .background(p.paper.copy(alpha = (.70f + .30f * open).coerceAtMost(.995f)))
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(p.accent.copy(alpha = .05f), Color.Transparent),
                        center = Offset(size.width * .5f, size.height * .10f),
                        radius = size.width,
                    )
                )
            }
            // Swallow every touch so the page underneath never hears them, and let a left swipe push the sheet
            // back out. Rows are children, so they have already had their tap by the time this runs.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var closed = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!closed && change.position.x - down.position.x < -72.dp.toPx()) {
                            closed = true
                            onClose()
                        }
                        if (!change.pressed) break
                    }
                }
            }
            .clickable(remember { MutableInteractionSource() }, null) { }
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp)
        ) {
            Handle(onClose)

            Group(0, open) {
                Section("this orb")
                NameRow(onSave = { Settings.updateName(it); vm.nameChanged(); Feel.begin(view) })
            }

            Group(1, open) {
                Section("look")
                Item("theme", THEMES[Settings.theme], onStep = { Settings.updateTheme(Settings.theme + it) }) {
                    Settings.updateTheme(Settings.theme + 1)
                    Feel.dial(view)
                }
            }

            Group(2, open) {
                Section("data")
                Item(
                    "data saver",
                    SAVERS[Settings.saver()],
                    note = when (Settings.saver()) {
                        2 -> if (Settings.phoneSaving) "your phone's data saver is on"
                        else "follows Android's own data saver"
                        1 -> "the iPhone handoff and the update check wait for Wi-Fi"
                        else -> "files never use mobile data either way"
                    },
                    onStep = { Settings.updateSaver(Settings.saver() + it) },
                ) {
                    Settings.updateSaver(Settings.saver() + 1)
                    Feel.select(view, Settings.saver() != 0)
                }
            }

            Group(3, open) {
                Section("iphone")
                Item(
                    "handoff",
                    if (!iphoneOk) "not on this phone" else onOff(Settings.iphone),
                    dim = !iphoneOk,
                    note = if (iphoneOk) "upload a batch for an iPhone to pick up" else "needs an iPhone link and NFC",
                ) {
                    Settings.updateIphone(!Settings.iphone)
                    Feel.select(view, Settings.iphone)
                }
            }

            Group(4, open) {
                Section("tile")
                Item(
                    "quick settings",
                    Settings.armLabel(),
                    note = "the tile arms this phone to receive without opening the app",
                    onStep = { Settings.updateArmMode(Settings.armMode + it) },
                ) {
                    Settings.updateArmMode(Settings.armMode + 1)
                    Feel.select(view, Settings.armMode != Arm.TEN_MINUTES)
                }
            }

            Group(5, open) {
                Spacer(Modifier.height(40.dp))
                Text(
                    "close",
                    color = p.accent,
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                    fontSize = 22.sp, lineHeight = 30.sp,
                    modifier = Modifier
                        .clickable(remember { MutableInteractionSource() }, null) { onClose() }
                        .padding(vertical = 8.dp),
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    "ember " + BuildConfig.VERSION_NAME,
                    color = p.ink.copy(alpha = .2f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                    fontSize = 12.sp, lineHeight = 17.sp,
                )
                Spacer(Modifier.height(56.dp))
            }
        }
    }
}

/**
 * Each row slides in from the left, one after another — the top one first, each arrival clearly its own.
 * Horizontal only: the row is already at its right height, so it travels right into place instead of dropping
 * in from above. The cascade waits until the page has arrived ([open] at 1), so the stagger is seen rather
 * than spent while the sheet is still travelling.
 */
@Composable
private fun Group(i: Int, open: Float, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    val reveal = remember { Animatable(0f) }
    val engaged = open > 0.92f
    LaunchedEffect(engaged) {
        if (engaged) {
            delay(i * 90L)
            reveal.animateTo(1f, tween(520, easing = LinearEasing))
        } else {
            reveal.snapTo(0f)
        }
    }
    // Travel is spread evenly over the whole slide (a front-loaded curve finishes the move in the first blink
    // and reads as a fade); the fade runs ahead of it so the row is visible while it is still moving right.
    val slide = FastOutSlowInEasing.transform(reveal.value)
    val fade = (reveal.value * 2.5f).coerceAtMost(1f)

    Box(
        Modifier.graphicsLayer {
            alpha = fade
            translationX = (1f - slide) * -40.dp.toPx()
        }
    ) {
        Column {
            content()
            if (i < 5) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            scaleX = slide
                            alpha = slide * 0.10f
                        }
                        .background(p.ink),
                )
            }
        }
    }
}

/** Tap it, or drag it left, to go back to the orb. */
@Composable
private fun Handle(onClose: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .pointerInput(Unit) {
                var acc = 0f
                detectHorizontalDragGestures(
                    onDragStart = { acc = 0f },
                    onHorizontalDrag = { _, dx ->
                        acc += dx
                        if (acc < -60.dp.toPx()) { acc = Float.NEGATIVE_INFINITY; onClose() }
                    },
                )
            }
            .clickable(remember { MutableInteractionSource() }, null) { onClose() },
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            Modifier.width(36.dp).height(3.dp)
                .drawBehind { drawRect(p.ink.copy(alpha = .18f), size = Size(size.width, size.height)) }
        )
    }
}

/** The heading over a group: a faint italic word, the same one Still uses. */
@Composable
private fun Section(name: String) {
    val p = LocalPalette.current
    Text(
        name,
        color = p.ink.copy(alpha = .3f),
        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
        fontSize = SectSize, lineHeight = SectLine,
        modifier = Modifier.padding(top = 30.dp, bottom = 6.dp),
    )
}

/**
 * One line: label left, value right. Tap acts. If [onStep] is given, sliding a finger across the row turns it
 * like a dial: right is more, and each detent clicks.
 *
 * The value is the only thing that moves when a row changes: it rises out and the new one settles in, so a tap
 * reads as a change of state rather than as text being replaced.
 */
@Composable
private fun Item(
    label: String,
    value: String,
    dim: Boolean = false,
    note: String? = null,
    onStep: ((Int) -> Unit)? = null,
    onTap: () -> Unit,
) {
    val p = LocalPalette.current
    val view = LocalView.current
    val curStep by rememberUpdatedState(onStep)
    val press = remember { MutableInteractionSource() }
    val down by press.collectIsPressedAsState()
    val squash by animateFloatAsState(
        if (down && !dim) .982f else 1f,
        spring(dampingRatio = 0.65f, stiffness = 520f),
        label = "squash",
    )

    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = if (dim) .28f else 1f
                scaleX = squash
                scaleY = squash
            }
            .clickable(press, null, enabled = !dim) { onTap() }
            .then(
                if (onStep == null || dim) Modifier else Modifier.pointerInput(Unit) {
                    var acc = 0f
                    val stepPx = 26.dp.toPx()
                    detectHorizontalDragGestures(onDragStart = { acc = 0f }) { change, dx ->
                        change.consume()
                        acc += dx
                        val n = (acc / stepPx).toInt()
                        if (n != 0) {
                            acc -= n * stepPx
                            repeat(kotlin.math.abs(n)) { curStep?.invoke(if (n > 0) 1 else -1) }
                            Feel.dial(view)
                        }
                    }
                }
            )
            .padding(vertical = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                label,
                color = p.ink.copy(alpha = .85f),
                fontFamily = Type.serif(330), fontWeight = FontWeight(330),
                fontSize = LabelSize, lineHeight = LabelLine, letterSpacing = (-0.005).em,
                modifier = Modifier.weight(1f),
            )
            AnimatedContent(
                targetState = value,
                transitionSpec = {
                    (slideInVertically(tween(240, easing = Soft)) { it / 2 } + fadeIn(tween(240, easing = Soft))) togetherWith
                        (slideOutVertically(tween(160)) { -it / 2 } + fadeOut(tween(160)))
                },
                label = "value",
            ) { v ->
                Text(
                    v,
                    color = p.accent,
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                    fontSize = ValueSize, lineHeight = ValueLine,
                    textAlign = TextAlign.End,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
        if (note != null) {
            Crossfade(
                targetState = note,
                animationSpec = tween(260, easing = Soft),
                label = "note",
                modifier = Modifier.padding(top = 3.dp),
            ) { n ->
                Text(
                    n,
                    color = p.ink.copy(alpha = .32f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                    fontSize = NoteSize, lineHeight = NoteLine,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The orb's name. Tap the row to write in it; the field is the value itself, in the same type, so nothing about
 * the page changes while you are naming it.
 */
@Composable
private fun NameRow(onSave: (String) -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val save = { onSave(draft); editing = false; keyboard?.hide() }

    LaunchedEffect(editing) {
        if (editing) {
            focus.requestFocus()
            keyboard?.show()
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, null, enabled = !editing) {
                draft = Settings.name.ifEmpty { Settings.default(ctx) }
                editing = true
            }
            .padding(vertical = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                "name",
                color = p.ink.copy(alpha = .85f),
                fontFamily = Type.serif(330), fontWeight = FontWeight(330),
                fontSize = LabelSize, lineHeight = LabelLine, letterSpacing = (-0.005).em,
                modifier = Modifier.weight(1f),
            )
            if (editing) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it.replace('\n', ' ').take(Settings.MAX_NAME) },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = p.accent,
                        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                        fontSize = ValueSize, lineHeight = ValueLine,
                    ),
                    cursorBrush = SolidColor(p.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.weight(1.1f).focusRequester(focus),
                )
            } else {
                Text(
                    Settings.orb(ctx),
                    color = p.accent,
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
                    fontSize = ValueSize, lineHeight = ValueLine,
                    textAlign = TextAlign.End,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            if (editing) "tap done on the keyboard" else "the name other phones see in their ring",
            color = p.ink.copy(alpha = .32f),
            fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic,
            fontSize = NoteSize, lineHeight = NoteLine,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}
