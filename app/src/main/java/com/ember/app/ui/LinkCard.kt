package com.ember.app.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The iPhone download link: handed over by touch, or shared as text. */
@Composable
internal fun LinkCard(url: String, nfc: Boolean, onClose: () -> Unit, onStop: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    BackHandler(onBack = onClose)

    @Composable
    fun word(text: String, alpha: Float, size: Int, tap: (() -> Unit)? = null) = Text(
        text, color = p.ink.copy(alpha = alpha),
        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = size.sp,
        modifier = if (tap == null) Modifier.padding(8.dp)
        else Modifier.pointerInput(url) { detectTapGestures { tap() } }.padding(14.dp),
    )

    Column(
        Modifier.fillMaxSize().background(p.paper)
            // Swallow touches so the orb underneath cannot be dragged.
            .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume() } }
            .pointerInput(Unit) { detectTapGestures { onClose() } },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        word(if (nfc) "touch the iPhone to this phone" else "share the link to the iPhone", .8f, 19)
        word("gone in an hour", .4f, 15)
        Spacer(Modifier.height(18.dp))
        Row {
            word("share link", .9f, 20) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                runCatching { ctx.startActivity(Intent.createChooser(send, null)) }
            }
            word("stop", .5f, 20, onStop)
        }
    }
}
