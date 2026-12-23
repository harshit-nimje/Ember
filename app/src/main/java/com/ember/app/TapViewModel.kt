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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the page is showing. One at a time; the screen is a function of this. */
sealed interface Phase {
    /** Nearby needs permissions before anything can happen. */
    object NeedAccess : Phase

    /** Opened, nothing chosen. The orb sits in the middle. */
    object Neutral : Phase

    /** Armed to receive: a touch from a phone with a file lands here. The orb sits low. */
    object Receive : Phase

    /** Sending: the queue is listed under the orb, which sits high. */
    class Send(val files: List<Outgoing>) : Phase

    /** The phones touched; the link is being proven. */
    class Linking(val sending: Boolean, val files: List<Outgoing>) : Phase

    /**
     * [done] and [total] are bytes across the whole batch, not the current file. When one batch is going to
     * several phones, [targets] names them in the order they will be served and [at] is the one being served
     * right now; with a single phone both stay empty and the page draws exactly what it always did.
     */
    data class Moving(
        val sending: Boolean,
        val index: Int,
        val count: Int,
        val name: String,
        val done: Long,
        val total: Long,
        val speed: Double,
        val targets: List<String> = emptyList(),
        val at: Int = 0,
    ) : Phase

    class Done(
        val sending: Boolean,
        val count: Int,
        val name: String,
        val bytes: Long,
        val seconds: Double,
        val where: Uri?,
        val mime: String,
    ) : Phase

    /** A dead end only: something the person has to change. [files] is kept so "again" can resume. */
    class Lost(val why: String, val files: List<Outgoing>) : Phase
}

class TapViewModel(app: Application) : AndroidViewModel(app), Courier.Out {

    private val _phase = MutableStateFlow<Phase>(Phase.NeedAccess)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** A short line that replaces the hint for a moment ("NFC is off."). */
    private val _note = MutableStateFlow<String?>(null)
    val note: StateFlow<String?> = _note.asStateFlow()

    /** The sad orb's line. Set for a couple of seconds after something failed, then cleared. */
    private val _sad = MutableStateFlow<String?>(null)
    val sad: StateFlow<String?> = _sad.asStateFlow()

    /** The update in flight: null when idle, otherwise the line the corner shows. */
    private val _installing = MutableStateFlow<String?>(null)
    val installing: StateFlow<String?> = _installing.asStateFlow()

    /** A newer release, if one exists and this phone has not been told to skip it. */
    private val _newer = MutableStateFlow<Update.Found?>(null)
    val newer: StateFlow<Update.Found?> = _newer.asStateFlow()

    /** Every phone visible around this one while sending: the ring you can pick from instead of tapping. */
    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    /**
     * One phone in a multi-send: the orbs a fan connected, in the order the finger swept them. They are served
     * one after another, because the radio is point-to-point; the queue is what makes that wait read as a queue
     * instead of as a stall.
     */
    class Target(val id: String, val name: String, val colour: Int, val endpointId: String)

    /** The orbs this batch is being handed to, in order. Empty for an ordinary one-phone send. */
    private val _queue = MutableStateFlow<List<Target>>(emptyList())
    val queue: StateFlow<List<Target>> = _queue.asStateFlow()

    /** Which of [queue] is being served right now. */
    private val _at = MutableStateFlow(0)
    val at: StateFlow<Int> = _at.asStateFlow()

    /**
     * Names this batch still owes, from a queue that outlived the app. Shown on the page as a line, never drawn
     * as an orb: the endpoint that would have carried the bytes died with the process that knew it.
     */
    private val _owed = MutableStateFlow<List<String>>(emptyList())
    val owed: StateFlow<List<String>> = _owed.asStateFlow()

    /** Names that already have this batch, keyed case-folded: a fan skips them instead of sending twice. */
    private var served: Map<String, String> = emptyMap()

    /** Phones of this fan that stalled or let go mid-batch. Owed the batch, but not by this fan. */
    private val skipped = mutableSetOf<String>()

    /** Between abandoning one phone and asking the next: anything the dying link still says is ignored. */
    private var leaving = false

    /** What each phone measured last time, keyed case-folded, so the fastest is asked first. */
    private var speeds: Map<String, Tray.Run> = emptyMap()

    private fun key(name: String): String = name.trim().lowercase()

    /**
     * The iPhone link: null when off, [IphoneLink.url] null while the queue is still uploading. Only ever
     * switched on from send mode, where the files are.
     */
    class IphoneLink(val percent: Int, val url: String? = null)
    private val _iphone = MutableStateFlow<IphoneLink?>(null)
    val iphone: StateFlow<IphoneLink?> = _iphone.asStateFlow()

    private var upload: Job? = null
    private var uploaded: List<Outgoing> = emptyList()

    fun setIphone(on: Boolean) {
        upload?.cancel()
        _iphone.value = null
        if (!on) return
        if (!Settings.iphone) { say("The iPhone handoff is off in settings."); return }
        val batch = (_phase.value as? Phase.Send)?.files ?: return
        Drop.refusal(batch)?.let { say(it); return }
        // This upload is the app's only use of a network for a file, so data saver is exactly about it.
        val app = getApplication<Application>()
        if (Settings.waitForWifi(app)) { say("Data saver: the iPhone handoff waits for Wi-Fi."); return }
        uploaded = batch
        _iphone.value = IphoneLink(0)
        upload = viewModelScope.launch {
            val job = coroutineContext[Job]
            val url = Drop.upload(app, batch) { pct ->
                // Arrives on the upload thread; a cancelled upload must not bring the label back.
                _iphone.update { if (job?.isActive == true && it != null) IphoneLink(pct) else it }
            }
            _iphone.value = url?.let { IphoneLink(100, it) }
            if (url == null) { say("Upload failed. Check the internet."); return@launch }
            // The server drops it at one hour; never keep showing a dead code.
            delay(55 * 60_000L)
            _iphone.value = null
            say("The iPhone link expired.")
        }
    }

    // A link is for one exact queue: change it, or leave send mode, and the link goes.
    init {
        viewModelScope.launch {
            phase.collect { if (_iphone.value != null && (it as? Phase.Send)?.files != uploaded) setIphone(false) }
        }
    }

    /** Where the link has got to, live (found, asked, knock, link). Shown under the word linking so a stall explains itself. */
    private val _trail = MutableStateFlow("")
    val trail: StateFlow<String> = _trail.asStateFlow()

    /** Who is asking to send without a tap; null when nobody is. */
    private val _asking = MutableStateFlow<String?>(null)
    val asking: StateFlow<String?> = _asking.asStateFlow()

    override fun ask(who: String?) { _asking.value = who }

    fun answer(yes: Boolean) = courier.answer(yes)

    private val courier = Courier(app, this)
    private val meter = SpeedMeter()

    /** The same file the update check and the skip already use. Written on this thread, in a prefs apply(). */
    private val prefs by lazy {
        getApplication<Application>().getSharedPreferences("ember", android.content.Context.MODE_PRIVATE)
    }

    /** The colour this phone shows up as in someone else's ring, and carries into its notification. */
    val colour by lazy { Colour.of(app) }

    private var mode = Mode.NEUTRAL
    private var files: List<Outgoing> = emptyList()
    private var already: List<Outgoing> = emptyList()   // delivered before a retry; restored once the batch is sent
    private var access = false
    private var resumed = false
    private var pending: List<Uri> = emptyList()
    private var startedAt = 0L
    private var doneBefore = 0L
    private var total = 0L
    private var shownTitle = ""
    private var shownAt = 0L
    private var tries = 0                     // consecutive recoverable failures
    private var timeout: Job? = null
    private var rearmJob: Job? = null
    private var noteJob: Job? = null
    private var sadJob: Job? = null

    init {
        recall()
        speeds = Tray.readSpeeds(prefs.getString("traySpeeds", null))
        lookForNewer()
        // The receiving phone learns of a touch from the NFC service, which lives outside any screen.
        viewModelScope.launch {
            Armed.touches.drop(1).collect {
                val p = _phase.value
                // A second touch while still linking is the sender retrying: accept it and restart the clock.
                if (mode == Mode.RECEIVE && (p is Phase.Receive || (p is Phase.Linking && !p.sending))) touchedAsReceiver()
            }
        }
    }

    // ---- is there a newer one -----------------------------------------------------------------------

    /** Asked once per launch. Failure is silence: no internet is the normal case, not an error to report. */
    private fun lookForNewer() {
        viewModelScope.launch {
            // Data saver: a version number is not worth someone's mobile data. On Wi-Fi, or with saving off,
            // nothing changes.
            if (Settings.waitForWifi(getApplication<Application>())) return@launch
            val found = Update.latest(BuildConfig.VERSION_NAME) ?: return@launch
            val skipped = getApplication<Application>()
                .getSharedPreferences("ember", android.content.Context.MODE_PRIVATE)
                .getString("skipped", null)
            if (found.version != skipped) _newer.value = found
        }
    }

    /**
     * Download this release and hand it to the installer. Android has no silent path for a normal app, so the
     * last step is the system's own confirm dialog; everything before it happens here.
     */
    fun installUpdate() {
        val found = _newer.value ?: return
        if (_installing.value != null) return
        val ctx = getApplication<Application>()
        if (!Update.canInstall(ctx)) {
            Update.askToInstall(ctx)
            say("Allow installs from Ember, then tap again.")
            return
        }
        _installing.value = "downloading"
        viewModelScope.launch {
            val apk = Update.fetch(ctx, found.url) { pct ->
                _installing.value = if (pct < 0) "downloading" else "downloading $pct%"
            }
            if (apk == null) {
                _installing.value = null
                say("Couldn't download the update.")
                return@launch
            }
            _installing.value = "opening installer"
            if (!Update.install(ctx, apk)) {
                _installing.value = null
                say("Couldn't open the installer.")
            } else {
                _installing.value = null
            }
        }
    }

    /** Not now: this version is never mentioned again, the next one still will be. */
    fun skipUpdate() {
        val v = _newer.value?.version ?: return
        getApplication<Application>()
            .getSharedPreferences("ember", android.content.Context.MODE_PRIVATE)
            .edit().putString("skipped", v).apply()
        _newer.value = null
    }

    // ---- lifecycle ---------------------------------------------------------------------------------

    fun onAccess(granted: Boolean) {
        if (!granted) return
        access = true
        if (_phase.value is Phase.NeedAccess) _phase.value = resting()
        val p = pending
        if (p.isNotEmpty()) { pending = emptyList(); add(p) } else syncRadio()
    }

    fun onResume() { resumed = true; syncRadio() }

    fun onPause() {
        resumed = false
        // Bytes in flight keep moving with the screen off or another app in front: the foreground service holds
        // the process open, so nothing is stopped here. Idle listening, though, has no reason to run.
        if (busy()) return
        when (_phase.value) {
            is Phase.Neutral, is Phase.Receive, is Phase.Send -> {
                courier.stop()
                disarm()
                // Opening the app took the job off the tile; leaving it gives the job back. Without this the tile
                // keeps saying "listening" for a phone that stopped being findable the moment the app closed.
                if (Arm.armed(getApplication())) ListenService.begin(getApplication())
            }
            else -> {}
        }
    }

    /**
     * Move the orb: this is the whole mode switch, and the only way a transfer ever ends. Nothing in this app
     * gives up on its own; pulling the orb down is how you cancel, whether or not bytes are moving.
     */
    fun setMode(m: Mode) {
        // While bytes move, only a real pull to the other side cancels. Before this, any drag that ended
        // anywhere cancelled the transfer, and a send cancel also emptied the queue: a brushed screen lost both.
        if (!Orb.counts(mode, m, busy())) return
        if (busy()) cancelTransfer()
        // Leaving send mode is a cancel, and a cancel leaves nothing behind: the next send starts clean.
        val cancelledSend = mode == Mode.SEND && m != Mode.SEND
        if (cancelledSend) { files = emptyList(); already = emptyList() }
        clearQueue()
        if (mode == m && !cancelledSend) {
            // Already here: nothing to re-arm, but a drag is deliberate, so it also dismisses a result page.
            if (_phase.value is Phase.Done || _phase.value is Phase.Lost) {
                _phase.value = resting()
                // A finished batch withdraws the handshake, and the page behind it still says "receiving":
                // coming back to this mode has to put the tap back on offer, or the next touch is answered
                // "not found" by a phone that looks armed.
                syncRadio()
            }
            return
        }
        mode = m
        timeout?.cancel()
        rearmJob?.cancel()
        tries = 0
        courier.stop()
        disarm()
        _phase.value = resting()
        syncRadio()
    }

    private fun cancelTransfer() {
        arrived = 0
        clearQueue()
        timeout?.cancel()
        rearmJob?.cancel()
        courier.stop()
        disarm()
        sadJob?.cancel()
        _sad.value = null
        Live.end()
        _phase.value = resting()
    }

    private fun syncRadio() {
        if (!access || !resumed || busy()) return
        when (mode) {
            Mode.RECEIVE -> arm()
            // Looking around is the point of send mode: the ring should fill with phones before you pick files.
            Mode.SEND -> courier.discover(files)
            Mode.NEUTRAL -> courier.stop()
        }
    }

    private fun arm() {
        // The tile's listener is the same job done from outside the app, and two advertisements under one name
        // would confuse every ring in the room. Opening the app hands the job back to the view model.
        ListenService.end(getApplication())
        val h = Armed.handshake ?: Handshake
            .withId(Settings.deviceId(getApplication()))
            .also { Armed.handshake = it }
        // Claimed before that stop is delivered, not after: the listener's teardown runs a message later on this
        // same thread, and it used to clear the handshake installed right here. The phone then advertised while
        // its card answered every tap with "not found", which is the sender's "that phone isn't receiving".
        Armed.byApp = true
        courier.receive(h, colour, Settings.orb(getApplication<Application>()))
    }

    /** The orb was renamed while this phone was findable: be findable under the new name from now on. */
    fun nameChanged() {
        if (mode == Mode.RECEIVE && !busy()) syncRadio()
    }

    /** Nothing is on its way to a fan of orbs any more. */
    private fun clearQueue() {
        if (_queue.value.isNotEmpty() || _at.value != 0) {
            _queue.value = emptyList()
            _at.value = 0
        }
        served = emptyMap()
        skipped.clear()
        leaving = false
        _owed.value = emptyList()
        keep()
    }

    private fun names(): List<String> = _queue.value.map { it.name }

    // ---- what the phone remembers ------------------------------------------------------------------

    /**
     * Write the batch and the queue down, or wipe them when there is nothing left to remember. This is a prefs
     * apply(): the remembering happens on disk, in the background, with no service and nothing held awake for it.
     * Only a fan queue is kept — an ordinary one-phone batch is not something a restart should resurrect.
     */
    private fun keep() {
        val live = _queue.value
        val items =
            if (live.isNotEmpty()) live.mapIndexed { i, t -> Tray.Item(t.name, t.colour, i < _at.value && t.id !in skipped) }
            else _owed.value.map { Tray.Item(it, 0, false) } + served.values.map { Tray.Item(it, 0, true) }
        if (items.isEmpty() || files.isEmpty()) {
            wipe()
            return
        }
        prefs.edit()
            .putString(
                "trayFiles",
                Tray.files(files.map { Tray.File(it.uri.toString(), it.meta.name, it.meta.size, it.meta.mime) }),
            )
            .putString("trayQueue", Tray.queue(items))
            .apply()
    }

    private fun wipe() {
        prefs.edit().remove("trayFiles").remove("trayQueue").apply()
    }

    /**
     * A queue that outlived the app. Every link died with the process — an endpoint id is only good for the
     * session that opened it — so what comes back is the batch itself, plus who this batch was for and who
     * already has it. The page says who is still owed; the next fan skips the ones that are done.
     */
    private fun recall() {
        val fs = Tray.readFiles(prefs.getString("trayFiles", null))
        val items = Tray.readQueue(prefs.getString("trayQueue", null))
        if (fs.isEmpty() || items.isEmpty()) {
            wipe()
            return
        }
        files = fs.mapNotNull { f ->
            val u = runCatching { Uri.parse(f.uri) }.getOrNull() ?: return@mapNotNull null
            Outgoing(u, Meta(f.name, f.size, f.mime))
        }
        if (files.isEmpty()) {
            wipe()
            return
        }
        mode = Mode.SEND
        dropUnreadable()
        served = items.filter { it.done }.associate { key(it.name) to it.name }
        _owed.value = items.filter { !it.done }.map { it.name }
    }

    /** Files shared in from another app lose their read grant with the process: drop those and say so. */
    private fun dropUnreadable() {
        val app = getApplication<Application>()
        val saved = files
        viewModelScope.launch {
            val gone = withContext(Dispatchers.IO) {
                saved.filter { f ->
                    runCatching { app.contentResolver.openFileDescriptor(f.uri, "r")?.use { } ?: error("gone") }.isFailure
                }
            }
            if (gone.isEmpty()) return@launch
            files = files - gone.toSet()
            if (_phase.value is Phase.Send) _phase.value = Phase.Send(files)
            say("Some saved files can't be read now. Pick them again.")
        }
    }

    private fun resting(): Phase = when (mode) {
        Mode.NEUTRAL -> Phase.Neutral
        Mode.RECEIVE -> Phase.Receive
        Mode.SEND -> Phase.Send(files)
    }

    private fun busy() = _phase.value is Phase.Linking || _phase.value is Phase.Moving

    /** Nothing is being offered any more. */
    private fun disarm() {
        Armed.byApp = false
        Armed.handshake = null
    }

    // ---- sending -----------------------------------------------------------------------------------

    /** Files were picked or shared in. They join the queue; sending still waits for a touch. */
    fun add(uris: List<Uri>) {
        if (!access) { pending = pending + uris; return }
        if (busy()) return
        val app = getApplication<Application>()
        val wanted = uris.distinct().filter { u -> files.none { it.uri == u } }
        if (wanted.isEmpty()) { say("Already on the list."); return }
        viewModelScope.launch {
            val fresh = withContext(Dispatchers.IO) { wanted.mapNotNull { Files.describe(app, it) } }
            if (busy()) return@launch
            val fits = fresh.filter { it.meta.size <= Courier.MAX_FILE }
            if (fits.size < fresh.size) say("Files over 2 GB can't be sent yet.")
            else if (fresh.isEmpty()) say("Can't read that one.")
            if (fits.isNotEmpty()) queue(fits.filter { f -> files.none { it.uri == f.uri } })
        }
    }

    /** Shared text or a link. It travels as a small text file, so the other phone gets something it can keep. */
    fun addText(body: String) {
        if (!access) { say("Allow nearby first."); return }
        if (busy()) return
        val o = Files.text(getApplication<Application>(), body) ?: run { say("Couldn't read that."); return }
        queue(listOf(o))
    }

    private fun queue(fresh: List<Outgoing>) {
        files = files + fresh
        mode = Mode.SEND
        tries = 0
        _phase.value = Phase.Send(files)
        syncRadio()
    }

    fun remove(o: Outgoing) {
        if (busy()) return
        files = files - o
        _phase.value = Phase.Send(files)
        syncRadio()
    }

    /** Set the queue aside and go back to no mode at all. */
    fun clear() {
        if (busy()) return
        files = emptyList()
        setMode(Mode.NEUTRAL)
    }

    /** The reader got an answer (or none) from the phone it touched. Runs on the main thread. */
    fun tapped(reply: ByteArray?) {
        val send = _phase.value as? Phase.Send ?: return
        if (send.files.isEmpty()) return
        val h = Apdu.read(reply)
        if (h == null) {
            // Say which of the two it was: no answer at all is a tag that did not land, an answered "not found"
            // means the other phone is not armed (neutral, or sending too).
            val armed = reply != null && reply.size >= 2
            sad(
                withTrail(
                    if (armed) "That phone isn't receiving. Pull its orb down."
                    else "The tap didn't land. Touch again."
                )
            )
            return
        }
        _phase.value = Phase.Linking(true, send.files)
        startTimeout()
        courier.touched(h)
    }

    /** A phone in the ring was tapped: link to it. No tap behind this, so the link is open (see [Courier]). */
    fun link(p: Peer) {
        val send = _phase.value as? Phase.Send ?: return
        if (busy()) return
        if (send.files.isEmpty()) { say("Pick something to send first."); return }
        clearQueue()
        _phase.value = Phase.Linking(true, send.files)
        startTimeout()
        courier.linkTo(p.endpointId)
    }

    /**
     * A fan of orbs was let go: hand the batch to every one of them, one after another. One orb is just [link],
     * so a single send never grows a queue it does not need.
     */
    fun linkAll(ps: List<Peer>) {
        val send = _phase.value as? Phase.Send ?: return
        if (busy()) return
        // A phone that already has this batch is not asked for it twice — the only thing that survives a
        // restart about a phone is the name it goes by, so that is what the ledger is matched on.
        val unique = ps.distinctBy { it.id }.filter { it.name.isBlank() || key(it.name) !in served }
        if (unique.isEmpty()) {
            if (ps.isNotEmpty()) say("Those orbs already have this batch.")
            return
        }
        if (send.files.isEmpty()) { say("Pick something to send first."); return }
        if (unique.size == 1) { link(unique[0]); return }
        // Fastest first: the phone that measured quickest last time gets the batch first, and a phone this one
        // has never sent to keeps the place the finger gave it. A phone that turns out slow is moved past (see
        // [skipTarget]) and comes last next time.
        val ordered = Tray.rank(unique.map { it.name }, speeds).map { unique[it] }
        val q = ordered.map { Target(it.id, it.name.ifEmpty { "a phone" }, it.colour, it.endpointId) }
        _queue.value = q
        _at.value = 0
        keep()
        _phase.value = Phase.Linking(true, send.files)
        startTimeout()
        courier.linkTo(q[0].endpointId)
    }

    // ---- receiving ---------------------------------------------------------------------------------

    private fun touchedAsReceiver() {
        // Do NOT disarm here. The tap has to be idempotent: if the sender's reply was lost or the reader fired
        // twice, the retry must get the same handshake back, not "not found". Courier takes only the first
        // connection (peer != null rejects the rest), so a second phone still cannot cut in. The handshake is
        // withdrawn once bytes actually start moving (see [meta]) or the attempt ends.
        if (_phase.value !is Phase.Linking) _phase.value = Phase.Linking(false, emptyList())
        startTimeout()
    }

    // ---- ending ------------------------------------------------------------------------------------

    /** From Done: back to listening. From Lost: try the same batch again. */
    fun again() {
        timeout?.cancel()
        courier.stop()
        clearQueue()
        if (mode == Mode.SEND && files.isEmpty()) mode = Mode.NEUTRAL
        tries = 0
        _phase.value = resting()
        syncRadio()
    }

    /** From Lost: let it go, and drop the queue with it. */
    fun leave() {
        timeout?.cancel()
        courier.stop()
        clearQueue()
        files = emptyList()
        already = emptyList()
        mode = Mode.NEUTRAL
        tries = 0
        _phase.value = Phase.Neutral
        syncRadio()
    }

    /** The cross: the only way to stop a link or a transfer by hand. */
    fun cancel() {
        if (!busy()) return
        timeout?.cancel()
        courier.cancel { disarm(); arrived = 0; Live.end(); leave() }
    }

    override fun cancelled() {
        cancelTransfer()      // a sender keeps its queue
        say("The other phone cancelled.")
        syncRadio()
    }

    override fun dropped() {
        val p = _phase.value
        // The sender retries within seconds; if it has cancelled, do not sit on "linking".
        if (p is Phase.Linking && !p.sending) startTimeout(DROPPED_MS)
    }

    private fun startTimeout(ms: Long = LINK_TIMEOUT_MS) {
        timeout?.cancel()
        timeout = viewModelScope.launch {
            delay(ms)
            if (_phase.value !is Phase.Linking) return@launch
            // Which half failed: nothing on the radio at all, or a phone that was there but never answered.
            failedAttempt(
                if (_peers.value.isEmpty()) "No phone in range. Check Bluetooth and Wi-Fi."
                else "That phone never answered. Try again."
            )
        }
    }

    /**
     * An attempt failed. Say it once, keep the queue, and go straight back to the same mode: the batch is still
     * a package waiting to go, so the app keeps listening instead of deciding the attempt is over.
     */
    private fun failedAttempt(why: String) {
        timeout?.cancel()
        clearQueue()
        disarm()
        // What already got there stays there: a retry sends only the rest.
        already = already + files.take(arrived)
        files = files.drop(arrived)
        arrived = 0
        val said = withTrail(why)          // before stop(), which clears the stages behind it
        courier.stop()
        sad(said)
        Live.end()
        _phase.value = resting()
        rearm()
    }

    /**
     * Listening failed quietly (the radio would not start). Nothing has been attempted yet, so there is nothing
     * to tell the person about: wait a little longer each time and try again, for as long as they are in this mode.
     */
    private fun rearm() {
        if (!access || !resumed) return
        rearmJob?.cancel()
        tries++
        val wait = minOf(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl minOf(tries, 4))
        rearmJob = viewModelScope.launch {
            delay(wait)
            if (!busy() && _phase.value !is Phase.Lost) syncRadio()
        }
    }

    /** Mirror the transfer into the notification that outlives the screen. */
    private fun live(m: Phase.Moving) {
        // Android drops notification updates that come too fast, which left the bar behind the page.
        val title = (if (m.sending) "sending " else "receiving ") + m.name
        val now = SystemClock.elapsedRealtime()
        if (title == shownTitle && now - shownAt < NOTICE_MS && m.done < m.total) return
        shownTitle = title
        shownAt = now
        Live.show(
            Notice(
                title = title,
                text = Fmt.status(m.index, m.count, m.speed, Eta.seconds(m.done, m.total, m.speed)),
                percent = Progress.percent(m.done, m.total),
                indeterminate = m.total <= 0L,
                colour = colour,
            )
        )
    }

    fun say(text: String) {
        noteJob?.cancel()
        _note.value = text
        noteJob = viewModelScope.launch { delay(2600); _note.value = null }
    }

    private fun sad(text: String) {
        sadJob?.cancel()
        _sad.value = text
        sadJob = viewModelScope.launch { delay(SAD_MS); _sad.value = null }
    }

    // ---- Courier.Out -------------------------------------------------------------------------------

    /** A transfer that stops moving, on either side, ends and keeps the queue instead of sitting at 0%. */
    private fun watchForStall() {
        timeout?.cancel()
        timeout = viewModelScope.launch {
            delay(STALL_MS)
            // A fan moves on to the phone after this one; a single send has nowhere to go and fails as it did.
            if (_phase.value is Phase.Moving) skipTarget("Nothing moved for a minute.")
        }
    }

    override fun knock() {
        val p = _phase.value
        // An orb tap has no NFC touch behind it, so this is how the receiver learns it is linking.
        if (mode == Mode.RECEIVE && (p is Phase.Receive || (p is Phase.Linking && !p.sending))) touchedAsReceiver()
    }

    private var arrived = 0                   // files of this batch the receiver already has

    override fun delivered(index: Int) { arrived = index + 1 }

    override fun outbound(index: Int, count: Int, name: String) {
        watchForStall()
        tries = 0
        if (index == 0) {
            arrived = 0
            meter.reset()
            startedAt = SystemClock.elapsedRealtime()
            total = files.sumOf { it.meta.size }
        }
        // The receiver adds each file's size as it lands; the sender never did, so file 2's progress used to
        // start again from zero. Every file starts where the ones before it ended.
        doneBefore = Batch.before(files.map { it.meta.size }, index)
        val moving = Phase.Moving(true, index, count, name, doneBefore, total, meter.bytesPerSec, names(), _at.value)
        _phase.value = moving
        if (index == 0) Live.begin(getApplication())
        live(moving)
    }

    override fun meta(m: Meta, index: Int, count: Int, bytes: Long) {
        watchForStall()
        tries = 0
        disarm()          // the link is proven and bytes are coming: now nobody else can touch this handshake
        if (index == 0) {
            meter.reset()
            startedAt = SystemClock.elapsedRealtime()
            doneBefore = 0L
            total = bytes
        }
        val moving = Phase.Moving(false, index, count, m.name, doneBefore, total, meter.bytesPerSec, names(), _at.value)
        _phase.value = moving
        if (index == 0) Live.begin(getApplication())
        live(moving)
    }

    override fun progress(index: Int, done: Long, total: Long, at: Long) {
        val p = _phase.value as? Phase.Moving ?: return
        watchForStall()
        // Cumulative across the batch: per-file counts restart at zero, which read as a negative speed.
        if (at >= 0) meter.sample(at, doneBefore + done)
        // Two sources report this: the receiver's landed count and the sender's own pushed count. Take the
        // higher so the bar only ever climbs, whichever arrived last.
        val next = p.copy(done = maxOf(p.done, doneBefore + done), speed = meter.bytesPerSec)
        _phase.value = next
        live(next)
    }

    override fun received(file: Payload.File, m: Meta, index: Int, bytes: Long) {
        doneBefore += m.size
        // Saving a big last file takes a while and moves no bytes: that is not a stall.
        if (index + 1 >= ((_phase.value as? Phase.Moving)?.count ?: 0)) timeout?.cancel()
        // One at a time and in arrival order (the lock is fair). Saves used to race: a quick last file could
        // declare the batch done before the file ahead of it had finished saving, hiding a failed save, and a
        // slow earlier save could wind the page back to a file that was already over.
        viewModelScope.launch { saves.withLock { finishFile(file, m, index) } }
    }

    private val saves = Mutex()

    private suspend fun finishFile(file: Payload.File, m: Meta, index: Int) {
        // Saving a large file moves no bytes, and it can take longer than the stall timer allows. It is not a
        // stall: hold the clock while the copy runs.
        timeout?.cancel()
        // The file is whole on this phone already; this copy puts it where the person can find it.
        val uri = withContext(Dispatchers.IO) { Files.save(getApplication<Application>(), file, m) }
        // The file is here, so the sender may count it as delivered — whatever this page happens to be showing
        // by now. Withholding the Ack because the page moved on is what left a sender at 0% until it gave up.
        courier.saved(index, uri != null)
        // The orb may have been pulled across while this file was being saved: then this is no longer a
        // transfer, and the page must not be replaced by a result nobody asked for.
        val now = _phase.value as? Phase.Moving ?: return
        val count = now.count
        val secs = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        if (uri == null) {
            failedAttempt("Couldn't save ${m.name}.")
            return
        }
        if (index + 1 >= count) {
            // The tap's secret proved this link. On phones that hand Nearby no auth token, that secret *is* the
            // whole credential, and it used to live as long as the app did — so a proof captured off one link
            // could be replayed on another. A fresh secret after every batch closes that window.
            disarm()
            _phase.value = Phase.Done(
                sending = false,
                count = count,
                name = if (count == 1) m.name else "$count files",
                bytes = if (total > 0) total else doneBefore,
                seconds = secs,
                where = if (count == 1) uri else null,
                mime = m.mime,
            )
            Live.end()
            // Not at once: the last Ack may still be on its way to the sender.
            val done = _phase.value
            viewModelScope.launch {
                delay(CLOSE_GRACE_MS)
                if (_phase.value === done) courier.stop()
            }
        } else if (now.index <= index) {
            // Only ever move forward: the next file may already be on screen.
            _phase.value = Phase.Moving(false, index, count, m.name, doneBefore, total, meter.bytesPerSec)
            watchForStall()
        }
    }

    override fun sent() {
        arrived = 0
        files = (already + files).distinctBy { it.uri }
        already = emptyList()
        val p = _phase.value as? Phase.Moving ?: return
        timeout?.cancel()
        if (leaving) return      // this link was already abandoned; its last word cannot move the queue
        // What this phone managed, so the next fan can start with the one that keeps up.
        measure(_queue.value.getOrNull(_at.value)?.name, total, SystemClock.elapsedRealtime() - startedAt)

        // The next orb of the fan: same batch, a new link. One link at a time is the radio's own rule, so the
        // queue moves on only once this phone has every byte. The page keeps the queue, so the beat between
        // two phones reads as a queue and not as a stall.
        val next = _queue.value.getOrNull(_at.value + 1)
        if (next != null) { advance(next); return }

        // A phone that stalled is still owed the batch: say so instead of claiming the whole fan is done.
        if (skipped.isNotEmpty()) {
            _owed.value = _queue.value.filter { it.id in skipped }.map { it.name }
            _queue.value = emptyList()
            _at.value = 0
            keep()
            say("Still owed to " + _owed.value.joinToString(", ") + ".")
        } else clearQueue()
        val secs = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        val mime = files.firstOrNull()?.meta?.mime ?: "application/octet-stream"
        val done = Phase.Done(
            sending = true,
            count = p.count,
            name = if (p.count == 1) p.name else "${p.count} files",
            bytes = if (total > 0) total else p.total,
            seconds = secs,
            where = null,
            mime = mime,
        )
        _phase.value = done
        Live.end()
        // "Sent" on this side means every byte left. Give the other phone a moment to take the last of them
        // before the link is dropped, then switch the radios off.
        viewModelScope.launch {
            delay(CLOSE_GRACE_MS)
            if (_phase.value === done) courier.stop()
        }
    }

    override fun peers(list: List<Peer>) {
        // Never let the ring keep a phone that has already been linked to.
        _peers.value = if (busy()) emptyList() else list
    }

    /** Move the fan on to [next]: same batch, a new link, the page showing which orb is up. */
    private fun advance(next: Target) {
        _at.value = _at.value + 1
        arrived = 0           // the last phone's count must not trim this phone's queue if it fails
        keep()
        startedAt = SystemClock.elapsedRealtime()
        doneBefore = 0L
        total = files.sumOf { it.meta.size }
        meter.reset()
        _phase.value = Phase.Moving(
            sending = true,
            index = 0,
            count = files.size,
            name = files.firstOrNull()?.meta?.name.orEmpty(),
            done = 0L,
            total = total,
            speed = 0.0,
            targets = names(),
            at = _at.value,
        )
        viewModelScope.launch {
            delay(NEXT_MS)          // let the finished link go before asking for the next one
            if (_phase.value is Phase.Moving) { startTimeout(); courier.retarget(next.endpointId) }
            leaving = false         // the old link is gone; its word no longer counts either way
        }
    }

    /**
     * One phone of a fan stalled or let go. The rest of the batch still deserves to go out, so the fan moves past
     * it and that phone stays owed — instead of the whole queue being thrown away, which is what made one slow
     * phone look like the batch itself failing.
     */
    private fun skipTarget(why: String) {
        if (leaving) return
        val q = _queue.value
        val cur = q.getOrNull(_at.value)
        val next = q.getOrNull(_at.value + 1)
        if (cur == null || next == null) { failedAttempt(why); return }
        leaving = true
        skipped += cur.id
        // Measured as slow, so the next fan asks it last. Any real transfer beats this mark.
        measure(cur.name, 1L, SLOW_MARK_MS)
        courier.dropPeer()      // silence the link this fan was on before the next one is asked
        say("${cur.name} didn't keep up. On to the next phone.")
        advance(next)
    }

    /**
     * Remember what [name] measured, so the next fan starts with the phone that keeps up. Only the last run is
     * kept: a phone that was slow last time and quick this time is quick. The table is capped, because otherwise
     * every orb in every room would be remembered for ever.
     */
    private fun measure(name: String?, bytes: Long, ms: Long) {
        if (name.isNullOrBlank() || bytes <= 0L || ms <= 0L) return
        val fresh = LinkedHashMap(speeds)
        fresh.remove(key(name))
        fresh[key(name)] = Tray.Run(bytes, ms)
        while (fresh.size > SPEEDS_KEPT) fresh.remove(fresh.keys.first())
        speeds = fresh
        prefs.edit().putString("traySpeeds", Tray.speeds(speeds)).apply()
    }

    override fun retry(why: String) {
        val attempting = _phase.value is Phase.Linking || _phase.value is Phase.Moving
        // Say it even when idle: a radio that never starts otherwise looks like an empty room.
        if (!attempting) { say(why); rearm(); return }
        // A fan with phones left in it: one phone letting go is not the batch failing.
        if (_queue.value.size > _at.value + 1) skipTarget(why) else failedAttempt(why)
    }

    override fun stage(trail: String) { _trail.value = trail }

    override fun failed(why: String) {
        timeout?.cancel()
        clearQueue()
        disarm()
        Live.end()
        val said = withTrail(why)
        courier.stop()
        _phase.value = Phase.Lost(said, files)
    }

    /** A failure carries the stages it reached, so the page explains itself instead of needing another guess. */
    private fun withTrail(why: String): String {
        val t = courier.trail()
        return if (t.isEmpty()) why else why + "  (" + t + ")"
    }

    override fun onCleared() {
        Live.end()
        courier.stop()
        disarm()
        super.onCleared()
    }

    private companion object {
        const val LINK_TIMEOUT_MS = 45_000L
        const val DROPPED_MS = 15_000L
        const val CLOSE_GRACE_MS = 4_000L
        const val STALL_MS = 60_000L
        const val NOTICE_MS = 500L
        const val NEXT_MS = 900L
        const val BASE_BACKOFF_MS = 1_400L
        const val MAX_BACKOFF_MS = 15_000L
        const val SAD_MS = 2_600L

        /** How many phones' measured speeds are remembered. A table, not a history. */
        private const val SPEEDS_KEPT = 16

        /** The mark a phone that stalled is left with: one byte in ten minutes, so any real run outranks it. */
        private const val SLOW_MARK_MS = 600_000L
    }
}
