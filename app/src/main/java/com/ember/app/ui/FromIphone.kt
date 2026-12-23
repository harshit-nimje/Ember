package com.ember.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import android.app.Application
import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ember.app.Armed
import com.ember.app.BuildConfig
import com.ember.app.Inbox
import com.ember.app.Settings
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Outlives the receive page and rotation, so a save is not cut off by another screen. */
internal class FromIphoneModel(app: Application) : AndroidViewModel(app) {
    var box by mutableStateOf<Inbox.Box?>(null)
        private set
    var files by mutableStateOf<List<Inbox.Item>?>(null)
        private set
    var line by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)          // opening, waiting, offering or saving
        private set
    var saving by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun start() {
        if (BuildConfig.LINK_BASE.isEmpty()) { line = "no link server in this build"; return }
        stop()
        busy = true
        line = "opening"
        job = viewModelScope.launch {
            val b = Inbox.open()
            if (b == null) { end("no server. check the internet"); return@launch }
            box = b
            line = null
            val until = SystemClock.elapsedRealtime() + 10 * 60_000L     // as long as the server keeps it open
            while (SystemClock.elapsedRealtime() < until) {
                delay(3_000L)
                val got = Inbox.poll(b)
                if (!got.isNullOrEmpty()) { files = got; return@launch }
            }
            end("the code expired")
        }
    }

    fun stop() {
        job?.cancel()
        end(null)
    }

    private fun end(why: String?) {
        box = null
        files = null
        busy = false
        line = why
    }

    /** What fails stays listed, so "accept" again retries just that. */
    fun accept() {
        val b = box ?: return
        val got = files ?: return
        if (saving) return
        val app = getApplication<Application>()
        if (Settings.waitForWifi(app)) { line = "data saver: waiting for Wi-Fi"; return }
        saving = true
        job = viewModelScope.launch {
            val failed = mutableListOf<Inbox.Item>()
            got.forEachIndexed { i, f ->
                line = "saving ${i + 1} of ${got.size}"
                if (!Inbox.fetch(app, b, f)) failed += f
            }
            saving = false
            if (failed.isEmpty()) end("saved ${got.size} to Downloads/Ember")
            else { files = failed; line = "${failed.size} failed. accept to retry" }
        }
    }
}

/** On the receive page: open an inbox, let the iPhone tap or type the code, ask, then save. */
@Composable
internal fun FromIphone(nfc: Boolean, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val model: FromIphoneModel = viewModel()
    val box = model.box
    val files = model.files

    val url = box?.takeIf { files == null }?.let { Inbox.link(it) }
    LifecycleResumeEffect(url, nfc) {
        if (url != null && nfc) Armed.link.value = url
        onPauseOrDispose { if (url != null) Armed.link.value = null }
    }

    @Composable
    fun word(text: String, size: Int = 15, alpha: Float = .6f) = Text(
        text, color = p.ink.copy(alpha = alpha),
        fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = size.sp,
    )

    Column(modifier, horizontalAlignment = Alignment.End) {
        if (!model.saving) {
            Action(if (model.busy) "stop" else "from iPhone", dim = model.busy) {
                if (model.busy) model.stop() else model.start()
            }
        }
        if (files != null) {
            files.take(3).forEach { word(it.name) }
            if (files.size > 3) word("+${files.size - 3} more")
            if (!model.saving) Row {
                Action("accept") { model.accept() }
                Spacer(Modifier.width(20.dp))
                Action("no", dim = true) { model.stop() }
            }
        } else if (box != null) {
            word(box.code, 34, .9f)
            word(if (nfc) "touch the iPhone here, or type this at" else "type this on the iPhone at")
            word(Inbox.site)
        }
        model.line?.let { word(it) }
    }
}
