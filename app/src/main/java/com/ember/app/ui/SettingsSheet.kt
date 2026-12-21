package com.ember.app.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.ember.app.BuildConfig
import com.ember.app.Feel
import com.ember.app.Settings
import com.ember.app.TapViewModel

/*
 * The page behind the orb: pulled in by swiping right on it, pushed back out by swiping left, or by "close".
 *
 * It is Still's settings sheet, in Still's language — words, no boxes, a faint italic value on the right, tap to
 * change or slide a finger across a row and feel it click. The one thing added is the stagger: each row arrives
 * a little after the one above it, so opening the sheet reads as the page assembling itself rather than as a
 * panel appearing.
 *
 * [open] is the swipe's own progress, 0 to 1. The sheet and its stagger are both functions of it, so the page
 * follows the finger exactly and settles only when the finger does.
 */

private val THEMES = arrayOf("system", "light", "dark")

private fun onOff(b: Boolean) = if (b) "on" else "off"

/** The iPhone handoff needs a build with an upload target and a phone that can be an NFC tag. */
private fun iphoneHere(ctx: Context): Boolean =
    BuildConfig.LINK_BASE.isNotEmpty() &&
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)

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
            .graphicsLayer { translationX = (1f - open) * size.width }
            .background(p.paper.copy(alpha = .99f))
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(p.accent.copy(alpha = .06f), Color.Transparent),
                        center = Offset(size.width * .5f, size.height * .12f),
                        radius = size.width,
                    )
                )
            }
            // Swallow every touch so the page underneath never hears them, and let a left swipe push the sheet
            // back out. One gesture does both: it consumes what it sees, and it watches how far the finger has
            // travelled. Rows are children, so they have already had their tap by the time this runs.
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
            // A handle: tap it, or drag it left, to go back to the orb.
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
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

            Spacer(Modifier.height(18.dp))

            // The orb's own name, first: it is what the rest of the room sees.
            Stagger(0, open) {
                SectionLabel("this orb", top = 26)
                NameRow(onSave = { Settings.updateName(it); vm.nameChanged(); Feel.begin(view) })
            }

            Stagger(1, open) {
                SectionLabel("look", top = 30)
                Item("theme", THEMES[Settings.theme], onStep = { Settings.updateTheme(Settings.theme + it) }) {
                    Settings.updateTheme(Settings.theme + 1)
                    Feel.dial(view)
                }
            }

            Stagger(2, open) {
                SectionLabel("data", top = 30)
                Item(
                    "data saver",
                    onOff(Settings.savingNow()),
                    note = when {
                        Settings.saving -> "the iPhone handoff and the update check wait for Wi-Fi"
                        Settings.follow && Settings.phoneSaving -> "on from your phone's own data saver"
                        else -> "files never use mobile data either way"
                    },
                ) {
                    Settings.updateSaving(!Settings.saving)
                    Feel.select(view, Settings.saving)
                }
            }

            Stagger(3, open) {
                Item(
                    "follow phone",
                    onOff(Settings.follow),
                    note = if (Settings.phoneSaving) "your phone's data saver is on" else "mirror Android's data saver",
                ) {
                    Settings.updateFollow(!Settings.follow)
                    Feel.select(view, Settings.follow)
                }
            }

            Stagger(4, open) {
                SectionLabel("iphone", top = 30)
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

            Stagger(5, open) {
                Spacer(Modifier.height(36.dp))
                Text(
                    "close",
                    color = p.accent,
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 22.sp,
                    modifier = Modifier
                        .clickable(remember { MutableInteractionSource() }, null) { onClose() }
                        .padding(vertical = 10.dp),
                )
                Text(
                    "ember " + BuildConfig.VERSION_NAME,
                    color = p.ink.copy(alpha = .2f),
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(48.dp))
            }
        }
    }
}

/**
 * A row arrives a little after the one above it, and a little further to the left, so the page assembles itself
 * as the finger pulls it in. Both are functions of [open], which is the swipe itself.
 */
@Composable
private fun Stagger(i: Int, open: Float, content: @Composable () -> Unit) {
    val t = ((open - i * .05f) / .45f).coerceIn(0f, 1f)
    Box(
        Modifier.graphicsLayer {
            alpha = t
            translationY = (1f - t) * 16.dp.toPx()
            translationX = (1f - t) * -14.dp.toPx()
        }
    ) { content() }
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
            .padding(vertical = 13.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                "name",
                color = p.ink.copy(alpha = .85f),
                fontFamily = Type.serif(330), fontWeight = FontWeight(330),
                fontSize = 22.sp, letterSpacing = (-0.005).em,
                modifier = Modifier.weight(1f),
            )
            if (editing) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it.replace('\n', ' ').take(Settings.MAX_NAME) },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = p.accent,
                        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 20.sp,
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
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 20.sp,
                    maxLines = 1,
                )
            }
        }
        Text(
            if (editing) "tap done on the keyboard" else "the name other phones see in their ring",
            color = p.ink.copy(alpha = .32f),
            fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 14.sp,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** The heading over a group of rows: a faint italic word, the same one Still uses. */
@Composable
private fun SectionLabel(name: String, top: Int = 36) {
    val p = LocalPalette.current
    Text(
        name,
        color = p.ink.copy(alpha = .3f),
        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 14.sp,
        modifier = Modifier.padding(top = top.dp, bottom = 4.dp),
    )
}

/**
 * One line: label left, value right. Tap acts. If [onStep] is given, sliding a finger across the row turns it
 * like a dial: right is more, and each detent clicks.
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
    val a = if (dim) 0.28f else 1f

    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = a }
            .clickable(remember { MutableInteractionSource() }, null, enabled = !dim) { onTap() }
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
            .padding(vertical = 13.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                label,
                color = p.ink.copy(alpha = .85f),
                fontFamily = Type.serif(330), fontWeight = FontWeight(330),
                fontSize = 22.sp, letterSpacing = (-0.005).em,
                modifier = Modifier.weight(1f),
            )
            Text(
                value,
                color = p.accent,
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 20.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        if (note != null) {
            Text(
                note,
                color = p.ink.copy(alpha = .32f),
                fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = 14.sp,
                maxLines = 1,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
