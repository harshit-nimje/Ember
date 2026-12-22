package com.ember.app.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** The iPhone link as something to point a camera at. Always black on white, whatever the theme. */
@Composable
internal fun LinkCard(url: String, nfc: Boolean, onClose: () -> Unit, onStop: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val code = remember(url) {
        QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
    }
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
        Box(Modifier.background(Color.White, RoundedCornerShape(24.dp)).padding(22.dp)) {
            Canvas(Modifier.size(232.dp)) {
                val cell = size.width / code.width
                for (x in 0 until code.width) for (y in 0 until code.height) {
                    if (code[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + .5f, cell + .5f))
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        word("point the iPhone camera here", .8f, 19)
        word(if (nfc) "or touch the two phones. gone in an hour" else "gone in an hour", .4f, 15)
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
