package com.ember.app

import android.app.Application
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.nearby.connection.Payload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the page is showing. One at a time; the screen is a function of this. */
sealed interface Phase {
    /** Nearby needs permissions before anything can happen. */
    object NeedAccess : Phase

    /** Armed to receive: a touch from a phone with a file lands here. */
    object Idle : Phase

    /** A file is chosen and waiting for a touch. */
    class Queued(val file: Outgoing) : Phase

    /** The phones touched; the link is being proven. */
    class Linking(val sending: Boolean, val file: Outgoing?) : Phase

    data class Moving(
        val sending: Boolean,
        val name: String,
        val done: Long,
        val total: Long,
        val speed: Double,
    ) : Phase

    class Done(
        val sending: Boolean,
        val name: String,
        val bytes: Long,
        val seconds: Double,
        val where: Uri?,
        val mime: String,
    ) : Phase

    /** [file] is set when we were sending, so "again" can pick up where it left off. */
    class Lost(val why: String, val file: Outgoing?) : Phase
}

class TapViewModel(app: Application) : AndroidViewModel(app), Courier.Out {

    private val _phase = MutableStateFlow<Phase>(Phase.NeedAccess)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** A short line that replaces the hint for a moment ("NFC is off."). */
    private val _note = MutableStateFlow<String?>(null)
    val note: StateFlow<String?> = _note.asStateFlow()

    private val courier = Courier(app, this)
    private val meter = SpeedMeter()
    private var startedAt = 0L
    private var access = false
    private var resumed = false
    private var pending: Uri? = null
    private var lastFile: Outgoing? = null
    private var timeout: Job? = null
    private var noteJob: Job? = null

    init {
        // The receiving phone learns of a touch from the NFC service, which lives outside any screen.
        viewModelScope.launch {
            Armed.touches.drop(1).collect { if (_phase.value is Phase.Idle) touchedAsReceiver() }
        }
    }

    // ---- lifecycle -----------------------------------------------------------------------------------

    fun onAccess(granted: Boolean) {
        if (!granted) return
        access = true
        if (_phase.value is Phase.NeedAccess) _phase.value = Phase.Idle
        val p = pending
        if (p != null) { pending = null; offer(p) } else syncRadio()
    }

    fun onResume() { resumed = true; syncRadio() }

    fun onPause() {
        resumed = false
        // Idle and Queued are only listening; stop. A transfer in flight is left alone.
        when (_phase.value) {
            is Phase.Idle, is Phase.Queued -> { courier.stop(); Armed.handshake = null }
            else -> {}
        }
    }

    private fun syncRadio() {
        if (!access || !resumed) return
        when (val p = _phase.value) {
            is Phase.Idle -> { val h = Handshake.fresh(); Armed.handshake = h; courier.receive(h) }
            is Phase.Queued -> courier.discover(p.file)
            else -> {}
        }
    }

    // ---- sending -------------------------------------------------------------------------------------

    /** A file was picked or shared in. */
    fun offer(uri: Uri) {
        if (!access) { pending = uri; return }
        when (_phase.value) {
            is Phase.Linking, is Phase.Moving -> return
            else -> {}
        }
        val o = Files.describe(getApplication<Application>(), uri)
        if (o == null) { say("Can't read that one."); return }
        queue(o)
    }

    private fun queue(o: Outgoing) {
        timeout?.cancel()
        Armed.handshake = null
        lastFile = o
        _phase.value = Phase.Queued(o)
        if (resumed) courier.discover(o) else courier.stop()
        val nfc = NfcAdapter.getDefaultAdapter(getApplication<Application>())
        if (nfc == null) say("This phone has no NFC.") else if (!nfc.isEnabled) say("NFC is off.")
    }

    /** Set the queued file aside. */
    fun unqueue() {
        if (_phase.value !is Phase.Queued) return
        courier.stop()
        _phase.value = Phase.Idle
        syncRadio()
    }

    /** The reader got an answer (or none) from the phone it touched. Runs on the main thread. */
    fun tapped(reply: ByteArray?) {
        val q = _phase.value as? Phase.Queued ?: return
        val h = Apdu.read(reply)
        if (h == null) { say("The other phone isn't open on Ember."); return }
        _phase.value = Phase.Linking(true, q.file)
        startTimeout()
        courier.touched(h)
    }

    // ---- receiving -----------------------------------------------------------------------------------

    private fun touchedAsReceiver() {
        Armed.handshake = null          // taken: nobody else can touch this handshake
        _phase.value = Phase.Linking(false, null)
        startTimeout()
    }

    // ---- ending --------------------------------------------------------------------------------------

    /** From Done: back to listening. From Lost: try the same file again. */
    fun again() {
        val p = _phase.value
        timeout?.cancel()
        courier.stop()
        val f = (p as? Phase.Lost)?.file
        if (f != null) { queue(f) } else { _phase.value = Phase.Idle; syncRadio() }
    }

    /** From Lost: let it go. */
    fun leave() {
        timeout?.cancel()
        courier.stop()
        _phase.value = Phase.Idle
        syncRadio()
    }

    private fun startTimeout() {
        timeout?.cancel()
        timeout = viewModelScope.launch {
            delay(LINK_TIMEOUT_MS)
            if (_phase.value is Phase.Linking) lose("No link. Touch again.")
        }
    }

    private fun lose(why: String) {
        timeout?.cancel()
        Armed.handshake = null
        courier.stop()
        _phase.value = Phase.Lost(why, sendingFile())
    }

    /** The file to offer again after a failure, only if this phone was the sender. */
    private fun sendingFile(): Outgoing? = when (val p = _phase.value) {
        is Phase.Linking -> if (p.sending) p.file else null
        is Phase.Queued -> p.file
        is Phase.Moving -> if (p.sending) lastFile else null
        else -> null
    }

    fun say(text: String) {
        noteJob?.cancel()
        _note.value = text
        noteJob = viewModelScope.launch { delay(2600); _note.value = null }
    }

    // ---- Courier.Out ---------------------------------------------------------------------------------

    override fun outbound() {
        val f = (_phase.value as? Phase.Linking)?.file ?: lastFile ?: return
        timeout?.cancel()
        meter.reset()
        startedAt = SystemClock.elapsedRealtime()
        _phase.value = Phase.Moving(true, f.meta.name, 0L, f.meta.size, 0.0)
    }

    override fun meta(m: Meta) {
        timeout?.cancel()
        meter.reset()
        startedAt = SystemClock.elapsedRealtime()
        _phase.value = Phase.Moving(false, m.name, 0L, m.size, 0.0)
    }

    override fun progress(done: Long, total: Long) {
        val p = _phase.value as? Phase.Moving ?: return
        meter.sample(SystemClock.elapsedRealtime(), done)
        _phase.value = p.copy(done = done, total = if (total > 0) total else p.total, speed = meter.bytesPerSec)
    }

    override fun sent() {
        val p = _phase.value as? Phase.Moving ?: return
        val secs = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        val mime = lastFile?.meta?.mime ?: "application/octet-stream"
        val done = Phase.Done(true, p.name, p.total, secs, null, mime)
        _phase.value = done
        // "Sent" on this side means every byte left. Give the other phone a moment to take the last of them
        // before the link is dropped, then switch the radios off.
        viewModelScope.launch {
            delay(CLOSE_GRACE_MS)
            if (_phase.value === done) courier.stop()
        }
    }

    override fun received(file: Payload.File, m: Meta) {
        val secs = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        viewModelScope.launch {
            // The file is whole on this phone already; this copy puts it where the person can find it.
            val uri = withContext(Dispatchers.IO) { Files.save(getApplication<Application>(), file, m) }
            if (uri == null) {
                lose("Couldn't save it.")
            } else {
                _phase.value = Phase.Done(false, m.name, m.size, secs, uri, m.mime)
                courier.stop()          // everything is on this phone; nothing more to listen for
            }
        }
    }

    override fun failed(why: String) = lose(why)

    override fun onCleared() {
        courier.stop()
        Armed.handshake = null
        super.onCleared()
    }

    private companion object {
        const val LINK_TIMEOUT_MS = 15_000L
        const val CLOSE_GRACE_MS = 3_000L
    }
}
