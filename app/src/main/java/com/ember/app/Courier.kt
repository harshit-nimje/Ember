package com.ember.app

import android.content.Context
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import androidx.annotation.RequiresApi
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.BandwidthInfo
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.io.File

/** A file the sender has queued: where to read it, and what to call it on the other side. */
class Outgoing(val uri: Uri, val meta: Meta)

/** Another phone in the room, as seen before anything is connected: its public id, where to reach it, its colour, and the name its orb goes by. */
class Peer(val id: String, val endpointId: String, val colour: Int, val name: String = "")

/**
 * The radio. The tap decided *who*; this moves the bytes (Nearby Connections: BLE to find each other, then it
 * upgrades itself to Wi-Fi Direct / a hotspot / the local network for speed). Offline: no server, no internet.
 *
 * One batch at a time, one peer at a time (P2P_POINT_TO_POINT, which is also the highest-bandwidth strategy).
 * Every callback to [Out] arrives on the main thread, which is where Nearby delivers its own.
 *
 * The order of things, receiver R and sender S:
 *   R advertises under its public id.   S discovers (before or after the touch, whichever order they happen in).
 *   Touch: S learns R's id and secret over NFC.   S requests a connection to R's id.
 *   R accepts only if it was touched in the last 20 s.   Both accept; Nearby encrypts the link.
 *   S -> R  'S' proof   (HMAC of the link's auth token, keyed by the tap secret)
 *   R -> S  'R' proof   (same, other label)         S now knows it reached the phone it touched
 *   For each file:  S -> R  'B' slot (which of how many, batch bytes), 'M' name/size/type, then the bytes.
 *   S waits for each payload to finish before starting the next one, so nothing overlaps on the wire.
 *
 * Failures are split in two. [Out.failed] is a dead end (the radio cannot work at all: no Play services), which
 * the person has to act on. [Out.retry] is everything else, and is expected: Nearby refuses calls that arrive
 * while it is still tearing the last one down, so the app recovers and tries again instead of ending the attempt.
 */
class Courier(context: Context, private val out: Out) {

    interface Out {
        /** Sender only: file [index] of [count] is starting. */
        fun outbound(index: Int, count: Int, name: String)
        /** Receiver only: a sender is linking to this phone. */
        fun knock()
        /** Receiver only: [who] wants to send without a tap; answer with [Courier.answer]. Null withdraws the question. */
        fun ask(who: String?)
        /** Sender only: the receiver has file [index] whole. */
        fun delivered(index: Int)
        /** Receiver only: file [index] of [count] is announced, and the batch is [bytes] long in total. */
        fun meta(m: Meta, index: Int, count: Int, bytes: Long)
        /** [at] is the receiver's clock, or -1 when this count should not move the speed. */
        fun progress(index: Int, done: Long, total: Long, at: Long)
        fun cancelled()
        /** Receiver only: a link went away before it was proven. */
        fun dropped()
        fun received(file: Arrived, m: Meta, index: Int, bytes: Long)
        fun sent()
        /** Every phone currently visible around us, with its colour. Empty once discovery stops. */
        fun peers(list: List<Peer>)
        /** Recoverable: the app keeps the queue and tries again. */
        fun retry(why: String)
        /** The stages the link has reached so far, live, so the page can show where it is stuck. */
        fun stage(trail: String)
        /** Dead end: nothing will work until the person changes something. */
        fun failed(why: String)
    }

    private enum class Role { NONE, RECEIVE, SEND }

    private val ctx = context.applicationContext
    private val client = Nearby.getConnectionsClient(ctx)
    private val strategy = Strategy.P2P_POINT_TO_POINT

    private val main = Handler(Looper.getMainLooper())

    /** The last few stages this link reached. Only ever read to explain a failure. */
    private val trace = ArrayDeque<String>()
    private val traceSession = UUID.randomUUID().toString().take(8)
    private var tapAt = 0L

    /** Milliseconds since this phone's tap, on its own monotonic clock. Never log secrets or names. */
    private fun log(event: String) {
        val zero = if (role == Role.RECEIVE) Armed.touches.value else tapAt
        val t = if (zero == 0L) -1L else SystemClock.elapsedRealtime() - zero
        Log.i("EmberT", "t=$t sid=$traceSession role=$role try=$attempts $event")
    }

    private fun mark(stage: String) {
        log(stage)
        if (trace.lastOrNull() == stage) return
        trace.addLast(stage)
        while (trace.size > 5) trace.removeFirst()
        out.stage(trail())
    }

    fun trail(): String = trace.joinToString(" · ")

    private var role = Role.NONE
    private var finished = false
    private var hand: Handshake? = null
    private var peer: String? = null
    private var auth: ByteArray? = null
    private var peerTag = ""            // the other side's endpoint name, for [Friends]
    private var peerOk = false

    // receiving: what we are findable as, and whether discovery is already running
    private var advertisingId: String? = null
    private var discovering = false

    // sender
    private var files: List<Outgoing> = emptyList()
    private val found = HashMap<String, String>()   // public id -> endpoint id
    private val peers = LinkedHashMap<String, Peer>()
    private var requested = false
    private var target: String? = null      // sender: the endpoint being linked to
    private var attempts = 0
    private var linked = false
    private var toldAt = 0L                 // receiver: when progress was last reported
    private var filePayloadId = 0L
    private var sendIndex = 0
    private var asking: String? = null      // receiver: endpoint waiting for a yes or no
    private var approved = false            // receiver: the person said yes to this link
    private val declined = HashSet<String>()
    private val expire = Runnable { answer(false, remember = false) }
    private var mirrored = false            // sender: the receiver reports its count, so draw only that
    private var beat: Runnable? = null      // receiver: "still saving" while a file is copied

    private var wide = false                // the link has reached its fast radio
    private var tapWait: Runnable? = null  // sender: the beat between a tap and asking
    private var direct: Direct? = null      // our own Wi-Fi Direct road, when Nearby stays slow
    private var awaitingOffer = false
    private var wanted: String? = null      // sender: public id to link to again, once it is found afresh
    private var directFailed = false        // it broke once: don't try it again until a batch gets through
    private var findableAs: String? = null
    private var plain = false               // receiver: a fast link came up dead, so advertise normally
    private val allowed = HashSet<String>() // receiver: already said yes to, so a retry is not asked again

    /** What carried the last batch, for the result page. */
    var road = ""
        private set

    /** Sender: the link came up but the other phone never answered on it. Drop it and ask again, plainly. */
    private val deaf = Runnable {
        val id = target ?: return@Runnable
        if (role != Role.SEND || peerOk || finished) return@Runnable
        mark("no answer")
        val who = peers.values.firstOrNull { it.endpointId == id }?.id
        client.disconnectFromEndpoint(id)
        dropLink()
        if (attempts >= ATTEMPTS || who == null) {
            out.retry("Linked, but nothing got through. Try again.")
        } else {
            findAgain(who)
        }
    }

    private val lost = Runnable {
        if (wanted == null) return@Runnable
        wanted = null
        out.retry("Linked, but nothing got through. Try again.")
    }

    private fun findAgain(who: String) {
        target = null
        wanted = who
        found.remove(who); peers.remove(who)
        client.stopDiscovery()
        main.postDelayed({
            if (role != Role.SEND || wanted == null) return@postDelayed
            client.startDiscovery(
                SERVICE_ID, finder,
                DiscoveryOptions.Builder().setStrategy(strategy).build(),
            ).addOnFailureListener { e -> if (role == Role.SEND) radioFailed(e) }
        }, FIND_AGAIN_MS)
        main.postDelayed(lost, LOST_MS)
    }

    /** Receiver: the same dead link, seen from this end. */
    private val mute = Runnable {
        val id = peer ?: return@Runnable
        if (role != Role.RECEIVE || peerOk || finished) return@Runnable
        mark("no answer")
        client.disconnectFromEndpoint(id)
        dropLink()
        out.dropped()
        reopen()
    }
    private var began = false               // the files have started going to this link
    private var waiting: Runnable? = null   // sender: first file, held until it does

    // receiver
    private var slot: Slot? = null
    private var meta: Meta? = null
    private var incoming: Payload.File? = null
    private var incomingId = 0L
    private var incomingDone = false
    private var receivedCount = 0

    // ---- entry points ------------------------------------------------------------------------------

    /** Be findable under [h]'s public id, in [colour], called [orb], until a touch comes. */
    fun receive(h: Handshake, colour: Int, orb: String = "") {
        val name = Tag.encode(h.name, colour, orb)
        if (role == Role.RECEIVE && advertisingId == name) {
            // Already findable under this id, so the radio is left alone; only the secret is new, and it has to
            // be adopted or this side would check the next proof against the old one and refuse the sender.
            hand = h
            return
        }
        role = Role.RECEIVE
        clearTransfer()
        // After the reset, not before: clearTransfer() wipes hand, and without it this side cannot check the
        // sender's proof or answer with its own, so the link sits there until the sender gives up.
        hand = h
        files = emptyList()
        advertisingId = name
        findableAs = name
        afterStop { advertise(name) }
    }

    private fun advertise(name: String) {
        // A delayed restart must not outlive a stop, a proven link or a rename.
        if (role != Role.RECEIVE || advertisingId != name) return
        val options = AdvertisingOptions.Builder().setStrategy(strategy)
        if (!plain && Road.DISRUPTIVE_FIRST) options.setConnectionType(ConnectionType.DISRUPTIVE)
        client.startAdvertising(name, SERVICE_ID, lifecycle, options.build())
            .addOnSuccessListener { log("advertising disruptive=${!plain && Road.DISRUPTIVE_FIRST}") }
            .addOnFailureListener { e ->
            // Forget the name, or the retry thinks we are already findable and never advertises again.
            if (role == Role.RECEIVE) { advertisingId = null; radioFailed(e) }
        }
    }

    /** A link came to nothing: be findable again, asking nothing special of the radios this time. */
    private fun reopen() {
        val name = findableAs ?: return
        if (role != Role.RECEIVE || (plain && advertisingId == name)) return
        plain = true
        advertisingId = name
        client.stopAdvertising()
        main.postDelayed({ advertise(name) }, STOP_SETTLE_MS)
    }

    /** Start looking for receivers now, so the connection can open the instant the touch tells us which one. */
    fun discover(batch: List<Outgoing>) {
        files = batch
        // Discovery does not carry the file list; only the tap does. So a second call while already looking is
        // just an updated queue, not a reason to tear the radio down and race it.
        if (role == Role.SEND && discovering) return
        role = Role.SEND
        clearTransfer()
        discovering = true
        afterStop {
            if (role != Role.SEND) return@afterStop
            client.startDiscovery(
                SERVICE_ID, finder,
                DiscoveryOptions.Builder().setStrategy(strategy).build(),
            ).addOnFailureListener { e ->
                if (role == Role.SEND) { discovering = false; radioFailed(e) }
            }
        }
    }

    /** The touch happened: [h] is the receiver we meant. */
    fun touched(h: Handshake) {
        // Never a silent no-op: the page is already saying "linking", so a dead end has to say so too.
        if (role != Role.SEND) { out.retry("Not looking for phones yet. Try again."); return }
        // Asking the instant the tap reads can beat the other phone to it, and costs a whole retry.
        cancelTap()
        tapAt = SystemClock.elapsedRealtime()
        log("tap")
        val go = Runnable {
            tapWait = null
            if (role == Role.SEND) {
                hand = h
                connectIfReady()
                if (!requested) rescanSoon()
            }
        }
        tapWait = go
        main.postDelayed(go, TAP_SETTLE_MS)
    }

    private fun cancelTap() {
        tapWait?.let { main.removeCallbacks(it) }
        tapWait = null
    }

    /**
     * Discovery sometimes never reports an advertiser that was already up (or went up while a scan was
     * settling). If the touched phone has not shown up a few seconds after the tap, restart the scan once
     * instead of waiting out the whole timeout for something that will not arrive by itself.
     */
    private fun rescanSoon() {
        main.postDelayed({
            val h = hand
            if (role != Role.SEND || requested || h == null || found.containsKey(h.name)) return@postDelayed
            mark("rescan")
            client.stopDiscovery()
            main.postDelayed({
                if (role != Role.SEND || requested) return@postDelayed
                client.startDiscovery(
                    SERVICE_ID, finder,
                    DiscoveryOptions.Builder().setStrategy(strategy).build(),
                ).addOnFailureListener { e -> if (role == Role.SEND) radioFailed(e) }
            }, STOP_SETTLE_MS)
        }, RESCAN_MS)
    }

    /** Forget the link that was (or was about to be) up, so the next one is not refused as a second link. */
    private fun dropLink() {
        peer = null; auth = null; peerOk = false; linked = false
        wide = false; unhold()
        began = false; main.removeCallbacks(deaf); main.removeCallbacks(mute)
        closeDirect()
        mirrored = false; stopBeat(); forgetAsk()
    }

    private fun closeDirect() {
        if (Build.VERSION.SDK_INT >= 29) direct?.close()
        direct = null
    }

    private fun streaming(): Boolean = Build.VERSION.SDK_INT >= 29 && direct?.streaming == true

    private fun forgetAsk() {
        approved = false
        main.removeCallbacks(expire)
        if (asking != null) { asking = null; out.ask(null) }
    }

    fun answer(yes: Boolean, remember: Boolean = true) {
        val id = asking ?: return
        asking = null
        main.removeCallbacks(expire)
        out.ask(null)
        if (yes) {
            approved = true
            allowed.add(id)
            client.acceptConnection(id, payloads)
        } else {
            if (remember) declined.add(id)
            client.rejectConnection(id)
            dropLink()
            out.dropped()
        }
    }

    fun stop() {
        role = Role.NONE
        discovering = false
        advertisingId = null
        files = emptyList()
        clearTransfer()
        declined.clear()
        allowed.clear()
        plain = false
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
    }

    /** Tell the other phone, give the message a moment to leave, then let the caller tear down. */
    fun cancel(then: () -> Unit) {
        finished = true
        unhold()
        peer?.let { client.sendPayload(it, Payload.fromBytes(bytesOf(Wire.CANCEL.code))) }
        main.postDelayed(then, 300L)
    }

    private fun unhold() {
        waiting?.let { main.removeCallbacks(it) }
        waiting = null
        awaitingOffer = false
    }

    /** Bytes started on Bluetooth crawl, so wait (briefly) for the upgrade to Wi-Fi. */
    private fun startSending(to: String) {
        if (began) return
        log("peerOk startSending wide=$wide")
        began = true
        sendIndex = 0
        if (!Road.direct(wide, Build.VERSION.SDK_INT, files.sumOf { it.meta.size }, directFailed)) {
            road = if (wide) "nearby wi-fi" else "nearby, slow link"
            sendNext(to)
            return
        }
        val go = Runnable {
            waiting = null
            if (Road.direct(wide, Build.VERSION.SDK_INT, files.sumOf { it.meta.size }, directFailed)) {
                askDirect(to)
            } else {
                road = if (wide) "nearby wi-fi" else "nearby, slow link"
                sendNext(to)
            }
        }
        waiting = go
        main.postDelayed(go, UPGRADE_MS)
    }

    /** Nearby stayed slow. Ask the receiver for a Wi-Fi Direct group; no answer means carry on over Nearby. */
    private fun askDirect(to: String) {
        mark("wifi direct")
        val give = Runnable { waiting = null; withoutDirect(to) }
        waiting = give
        awaitingOffer = true
        main.postDelayed(give, OFFER_MS)
        val five = ctx.getSystemService(WifiManager::class.java)?.is5GHzBandSupported == true
        client.sendPayload(to, Payload.fromBytes(bytesOf((if (five) Offer.ASK else Offer.ASK_24).code)))
    }

    private fun withoutDirect(to: String) {
        unhold()
        closeDirect()
        directFailed = true
        if (peer == to) {
            road = "nearby, slow link"
            // Tells a receiver that is still holding a group open to let it go.
            client.sendPayload(to, Payload.fromBytes(bytesOf(Offer.NO.code)))
            sendNext(to)
        } else {
            // Trying the group took the Nearby link with it. Link again; this time Direct is left alone.
            out.retry("Couldn't switch to Wi-Fi Direct. Try again.")
        }
    }

    @RequiresApi(29)
    private fun joinDirect(to: String, offer: Offer) {
        unhold()
        val d = Direct(ctx)
        direct = d
        d.join(offer, files, sendIndex, object : Direct.Source {
            override fun started(index: Int) {
                road = "wi-fi direct"
                sendIndex = index
                mirrored = true
                out.outbound(index, files.size, files[index].meta.name)
            }
            override fun progress(index: Int, done: Long, total: Long, at: Long) = out.progress(index, done, total, at)
            override fun delivered(index: Int) {
                out.progress(index, files[index].meta.size, files[index].meta.size, -1L)
                out.delivered(index)
                sendIndex = index + 1
            }
            override fun finished() {
                finished = true
                directFailed = false
                Friends.met(ctx, peerTag)
                closeDirect()
                out.sent()
            }
            override fun broke(began: Boolean) {
                if (!began) { withoutDirect(to); return }
                directFailed = true
                closeDirect()
                out.retry("Wi-Fi Direct dropped. Try again.")
            }
        })
    }

    private fun hostDirect(from: String, fiveGhz: Boolean) {
        closeDirect()
        val d = Direct(ctx)
        direct = d
        d.host(fiveGhz, { offer ->
            val reply = offer?.encode() ?: bytesOf(Offer.NO.code)
            if (offer == null) closeDirect()
            client.sendPayload(from, Payload.fromBytes(reply))
        }, object : Direct.Sink {
            override fun head(slot: Slot, meta: Meta) {
                road = "wi-fi direct"
                sendIndex = slot.index
                mark("head")
                out.meta(meta, slot.index, slot.count, slot.bytes)
            }
            override fun progress(index: Int, done: Long, total: Long, at: Long) = out.progress(index, done, total, at)
            override fun file(file: File, meta: Meta, slot: Slot) {
                if (Consent.lastOfBatch(slot.index, slot.count)) finished = true
                out.received(Arrived(file = file), meta, slot.index, slot.bytes)
            }
            override fun broke() {
                if (finished) return
                // Before any file the sender falls back on its own, over the Nearby link.
                val mid = streaming()
                val orphaned = peer == null
                closeDirect()
                if (mid || orphaned) {
                    dropLink()
                    out.retry("Wi-Fi Direct dropped. Try again.")
                }
            }
        })
    }

    private fun clearTransfer() {
        cancelTap()
        finished = false
        wide = false; unhold()
        began = false; main.removeCallbacks(deaf); main.removeCallbacks(mute)
        closeDirect()
        mirrored = false; stopBeat(); forgetAsk()
        hand = null; peer = null; auth = null; peerOk = false
        main.removeCallbacks(redo); target = null; attempts = 0; linked = false
        wanted = null; main.removeCallbacks(lost)
        found.clear(); requested = false; filePayloadId = 0L; sendIndex = 0
        trace.clear(); out.stage("")
        if (peers.isNotEmpty()) { peers.clear(); out.peers(emptyList()) }
        // Still set only if the file was never handed over to be saved.
        incoming?.let { client.cancelPayload(incomingId); Files.discard(ctx, Arrived(payload = it)) }
        slot = null; meta = null; incoming = null; incomingId = 0L; incomingDone = false; receivedCount = 0
    }

    /**
     * Tear the previous radio state down *before* asking for the new one, with a beat in between. Nearby answers
     * a start that lands while a stop is still settling with STATUS_OUT_OF_ORDER_API_CALL, and that is what used
     * to end the whole attempt the moment a file was picked.
     */
    private fun afterStop(block: () -> Unit) {
        client.stopAdvertising()
        client.stopAllEndpoints()
        client.stopDiscovery()
        main.postDelayed(block, STOP_SETTLE_MS)
    }

    // ---- discovery (sender) ------------------------------------------------------------------------

    private val finder = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val n = info.endpointName
            val id = Tag.id(n)
            found[id] = endpointId
            peers[id] = Peer(id, endpointId, Tag.colour(n), Tag.name(n))
            mark("found")
            out.peers(peers.values.toList())
            if (role == Role.SEND && id == wanted) {
                wanted = null
                main.removeCallbacks(lost)
                request(endpointId)
                return
            }
            connectIfReady()
        }

        override fun onEndpointLost(endpointId: String) {
            val gone = peers.values.filter { it.endpointId == endpointId }
            gone.forEach { peers.remove(it.id); found.remove(it.id) }
            if (gone.isNotEmpty()) out.peers(peers.values.toList())
        }
    }

    /** A phone in the ring was tapped. No shared secret, so the link is open (see [Wire.OPEN]). */
    fun linkTo(endpointId: String) {
        if (role != Role.SEND || requested) return
        cancelTap()
        requested = true
        hand = null
        request(endpointId)
    }

    /**
     * One phone has the whole batch; aim the same batch at the next one. The radio is P2P_POINT_TO_POINT — one
     * link at a time is its own rule, and also the fastest link it offers — so a queue of phones moves one by
     * one instead of competing for the same radio. Everything that belonged to the finished link is dropped
     * here; [files] and the discovery that found the other phones are kept, so nothing has to be looked up
     * again.
     */
    fun retarget(next: String) {
        if (role != Role.SEND) return
        dropPeer()
        linkTo(next)
    }

    /**
     * Drop the link this fan is on without ending the fan: the view model is about to aim the same batch at the
     * phone after this one. Everything the next link needs — [files] and the discovery that found the others —
     * is kept, which is what [retarget] does too; this is the version for a link that stalled and must be
     * silenced before the beat between two phones, or its last payloads would arrive mid-handover.
     */
    fun dropPeer() {
        if (role != Role.SEND) return
        main.removeCallbacks(redo)
        wanted = null; main.removeCallbacks(lost)
        peer?.let { client.disconnectFromEndpoint(it) }
        dropLink()
        requested = false
        finished = false
        sendIndex = 0
        attempts = 0
        filePayloadId = 0L
    }

    /** One try at linking. A try that fails or hangs is torn down and made again, [ATTEMPTS] times. */
    private fun request(id: String) {
        target = id
        attempts++
        // Scanning while connecting fights over the same radios.
        client.stopDiscovery()
        discovering = false
        mark("asked $attempts")
        redoIn(STALL_MS)
        // The last try asks for nothing special, so wanting speed can never be why a link does not come up.
        // DISRUPTIVE lets Nearby take over Wi-Fi, which is where the speed is. It can also leave a link "up" that
        // carries nothing, so [deaf] checks for an answer and the next try asks plainly.
        val me = Tag.encode("", Colour.of(ctx), Settings.orb(ctx))
        val task = if (Road.disruptive(attempts)) {
            val fast = ConnectionOptions.Builder().setConnectionType(ConnectionType.DISRUPTIVE).build()
            client.requestConnection(me, id, lifecycle, fast)
        } else {
            client.requestConnection(me, id, lifecycle)
        }
        log("request disruptive=${Road.disruptive(attempts)}")
        task.addOnFailureListener { e ->
            log("request failed code=${(e as? ApiException)?.statusCode}")
            if (role != Role.SEND || linked) return@addOnFailureListener
            when ((e as? ApiException)?.statusCode) {
                CommonStatusCodes.API_NOT_CONNECTED,
                CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED,
                CommonStatusCodes.SERVICE_DISABLED -> { main.removeCallbacks(redo); radioFailed(e) }
                else -> redoIn(RETRY_MS)
            }
        }
    }

    private val redo = Runnable {
        val id = target ?: return@Runnable
        if (role != Role.SEND || linked) return@Runnable
        client.disconnectFromEndpoint(id)
        dropLink()
        if (attempts < ATTEMPTS) request(id) else out.retry("Couldn't link. Try again.")
    }

    private fun redoIn(ms: Long) {
        main.removeCallbacks(redo)
        main.postDelayed(redo, ms)
    }

    private fun connectIfReady() {
        if (role != Role.SEND || requested) return
        val h = hand ?: return
        val id = found[h.name] ?: return
        requested = true
        request(id)
    }

    // ---- the connection ----------------------------------------------------------------------------

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onBandwidthChanged(endpointId: String, info: BandwidthInfo) {
            // Only HIGH is Wi-Fi. MEDIUM is 60-200 KB/s, a minute for a few photos, so it is not worth starting on.
            mark("band ${info.quality}")
            if (endpointId != peer || info.quality != BandwidthInfo.Quality.HIGH) return
            // While Direct is being set up the files are no longer Nearby's to send.
            if (direct != null) return
            wide = true
            if (began) road = "nearby wi-fi"
            if (awaitingOffer) {
                // The upgrade arrived late: take it, and tell the receiver to drop its group.
                unhold()
                client.sendPayload(endpointId, Payload.fromBytes(bytesOf(Offer.NO.code)))
                sendNext(endpointId)
            } else {
                waiting?.let { main.removeCallbacks(it); waiting = null; it.run() }
            }
        }

        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (role == Role.NONE) { client.rejectConnection(endpointId); return }
            // Nothing may replace the phone named in an open question, or a yes would go to another one.
            val pending = asking
            if (endpointId in declined || (pending != null && pending != endpointId)) {
                client.rejectConnection(endpointId); return
            }
            val old = peer
            if (old != null) {
                // Only an unproven link gives way: a proven one may just be waiting for its fast radio.
                if (peerOk) { client.rejectConnection(endpointId); return }
                if (old != endpointId) client.disconnectFromEndpoint(old)
                dropLink()
            }
            // A fresh tap is consent. Anything else waits for the person to say yes.
            peer = endpointId
            peerTag = info.endpointName
            // Optional in this SDK version, and null on many devices. Left null it would short-circuit every
            // message below, so the link would come up and then say nothing at all.
            auth = info.rawAuthenticationToken ?: EMPTY
            log("initiated token=${info.rawAuthenticationToken != null}")
            mark("knock")
            // The other side has answered. Accepting can take a while, so stop the clock that would tear it down.
            if (role == Role.SEND) {
                redoIn(ACCEPT_MS)
                client.acceptConnection(endpointId, payloads)
                return
            }
            out.knock()
            if (endpointId in allowed || Consent.tapped(SystemClock.elapsedRealtime(), Armed.touches.value, TOUCH_WINDOW_MS)) {
                approved = true
                allowed.add(endpointId)
                client.acceptConnection(endpointId, payloads)
            } else {
                asking = endpointId
                out.ask(Roster.nameOf(info.endpointName).takeUnless { it.isBlank() || it == "ember" } ?: "A nearby phone")
                main.removeCallbacks(expire)
                main.postDelayed(expire, ASK_MS)
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            log("result code=${result.status.statusCode}")
            if (endpointId != peer || finished) return
            if (!result.status.isSuccess) {
                // A link that is already up and already proven is not on trial again. Nearby re-negotiates the
                // same connection when it changes transport, and a second result that is not a success used to
                // tear down a link that was carrying files: the receiver dropped its peer and its proof, kept a
                // knock on screen it would never prove, and threw away every payload that followed while the
                // sender — whose own result had succeeded — went on sending into it.
                if (linked && peerOk) return
                dropLink()
                if (role == Role.SEND && result.status.statusCode == ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED) {
                    main.removeCallbacks(redo)
                    out.retry("That phone didn't accept.")
                    return
                }
                // The receiver just stays findable: the sender is the one that tries again.
                if (role == Role.SEND) redoIn(RETRY_MS) else out.dropped()
                return
            }
            linked = true
            main.removeCallbacks(redo)
            mark("link")
            if (role == Role.SEND) {
                main.removeCallbacks(deaf)
                main.postDelayed(deaf, PROVE_MS)
                val h = hand; val a = auth
                if (h != null) {
                    val token = a ?: EMPTY
                    client.sendPayload(endpointId, Payload.fromBytes(Wire.proof(Wire.SENDER, h.secret, token)))
                } else {
                    // Picked off the ring rather than tapped: there is no shared secret to prove, so the link is
                    // declared open. Nothing is sent until the receiver echoes it: sending blind into a dead
                    // link is how one phone showed "sending" while the other sat at "link".
                    client.sendPayload(endpointId, Payload.fromBytes(bytesOf(Wire.OPEN.code)))
                }
            } else {
                main.removeCallbacks(mute)
                if (!peerOk) main.postDelayed(mute, MUTE_MS)
            }
        }

        override fun onDisconnected(endpointId: String) {
            if (endpointId != peer || role == Role.NONE) return
            // The socket is its own link; losing Nearby's does not stop it.
            if (streaming()) { peer = null; return }
            // Joining the group can cost the Nearby link before the socket is up: let that attempt finish.
            if (direct != null && !finished) { peer = null; return }
            val done = finished
            val proven = peerOk
            if (role == Role.RECEIVE && !done && meta == null && incoming == null && receivedCount == 0) {
                dropLink()
                out.dropped()
                reopen()
                return
            }
            dropLink()
            if (!done && !proven) {
                if (role == Role.SEND) redoIn(RETRY_MS) else { out.dropped(); reopen() }
                return
            }
            if (!done) out.retry("The other phone let go.")
        }
    }

    // ---- bytes -------------------------------------------------------------------------------------

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            log("rx type=${payload.type} bytes=${payload.asBytes()?.size ?: payload.asFile()?.size}")
            if (finished || endpointId != peer) return
            when (payload.type) {
                Payload.Type.BYTES -> payload.asBytes()?.let { message(endpointId, it) }
                Payload.Type.FILE -> {
                    val f = payload.asFile()
                    // Take the bytes even if the link is not proven *yet*. On a slow phone the first file can
                    // arrive before the OPEN/proof byte payload has been read, and cancelling it there was the
                    // whole of the "stalls part-way and never finishes" report: the sender was never told, so
                    // its bar froze and its stall timer did the rest. Nothing is saved or acknowledged until
                    // the link is proven — see [tryFinish] — so holding the payload costs no trust.
                    if (role == Role.RECEIVE && incoming == null && f != null && f.size <= MAX_FILE) {
                        incoming = f
                        incomingId = payload.id
                    } else {
                        client.cancelPayload(payload.id)
                    }
                }
                else -> client.cancelPayload(payload.id)
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (finished || endpointId != peer) return
            if (update.status != PayloadTransferUpdate.Status.IN_PROGRESS) {
                log("payload status=${update.status} bytes=${update.totalBytes}")
            }
            val mine = if (role == Role.SEND) filePayloadId else incomingId
            if (mine == 0L || update.payloadId != mine) return
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> {
                    // Only the receiver knows what has really landed, so it draws that and tells the sender.
                    val now = SystemClock.elapsedRealtime()
                    if (role == Role.RECEIVE) {
                        if (now - toldAt >= REPORT_MS) {
                            toldAt = now
                            out.progress(sendIndex, update.bytesTransferred, update.totalBytes, now)
                            client.sendPayload(endpointId, Payload.fromBytes(Got.encode(update.bytesTransferred, now)))
                        }
                    } else if (!mirrored) {
                        // The sender's own count is what has left this phone, not what has landed. It is still
                        // better than a bar that never moves, and it keeps the stall timer honest while the
                        // receiver is quiet. No timestamp: speed is measured on the receiver's clock alone.
                        out.progress(sendIndex, update.bytesTransferred, update.totalBytes, -1L)
                    }
                }
                PayloadTransferUpdate.Status.SUCCESS -> {
                    // The sender moves on when the receiver says it has the file (Ack), not now.
                    if (role == Role.RECEIVE) {
                        out.progress(sendIndex, update.totalBytes, update.totalBytes, -1L)
                        incomingDone = true
                        tryFinish()
                    }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> out.retry("It was interrupted. Try again.")
            }
        }
    }

    private fun message(from: String, b: ByteArray) {
        // Before the handshake check: a link picked off the ring has none on the sending side.
        if (b.size == 1 && b[0] == Wire.CANCEL.code.toByte()) {
            finished = true
            unhold()
            out.cancelled()
            return
        }
        if (b.size == 1 && (b[0] == Offer.ASK.code.toByte() || b[0] == Offer.ASK_24.code.toByte())) {
            if (role == Role.RECEIVE && peerOk) hostDirect(from, b[0] == Offer.ASK.code.toByte())
            return
        }
        if (b.size == 1 && b[0] == Offer.NO.code.toByte()) {
            if (role == Role.RECEIVE) closeDirect()
            else if (peerOk && awaitingOffer) withoutDirect(from)
            return
        }
        Offer.decode(b)?.let {
            if (Build.VERSION.SDK_INT >= 29 && role == Role.SEND && peerOk && awaitingOffer) {
                joinDirect(from, it)
            }
            return
        }
        Got.decode(b)?.let {
            if (role == Role.SEND && peerOk) files.getOrNull(sendIndex)?.let { f ->
                mirrored = true
                out.progress(sendIndex, it, f.meta.size, Got.at(b))
            }
            return
        }
        Ack.decode(b)?.let {
            if (role == Role.SEND && peerOk && it == sendIndex) {
                files.getOrNull(it)?.let { f -> out.progress(it, f.meta.size, f.meta.size, -1L) }
                out.delivered(it)
                sendIndex++
                sendNext(from)
            }
            return
        }
        // The open link, and its echo: neither carries a secret, and a link picked off the ring has no handshake on
        // the sending side, so both have to be read before the gate below. They were not, and every ring link sat
        // out the 2.5s fallback because the echo it was sent went unread.
        if (b.size == 1 && b[0] == Wire.OPEN.code.toByte()) {
            when {
                // The receiver has read the OPEN. Only now may the files go.
                role == Role.SEND -> {
                    main.removeCallbacks(deaf)
                    peerOk = true
                    startSending(from)
                }
                !peerOk && !approved -> {
                    // An open link nobody said yes to (it rode in on someone else's tap window).
                    client.disconnectFromEndpoint(from)
                    dropLink()
                    out.dropped()
                }
                !peerOk -> {
                    // Somebody chose this phone off their ring. No tap behind it, so nothing to prove.
                    peerOk = true
                    main.removeCallbacks(mute)
                    quiet()
                    mark("open")
                    // Say it back. A sender that is waiting starts its files on this, so a slow phone can no
                    // longer be still reading the OPEN when the first file lands.
                    client.sendPayload(from, Payload.fromBytes(bytesOf(Wire.OPEN.code)))
                }
            }
            return
        }
        val h = hand ?: run {
            if (role == Role.RECEIVE) out.retry("Lost the tap. Try again.")
            return
        }
        val a = auth ?: EMPTY
        if (b.isEmpty()) return
        val who = b[0].toInt().toChar()
        if (who == Wire.SENDER || who == Wire.RECEIVER) log("proof ok=${proves(b, who, h.secret, a)}")
        when (b[0].toInt().toChar()) {
            Wire.SENDER -> if (role == Role.RECEIVE && !peerOk) {
                if (proves(b, Wire.SENDER, h.secret, a)) {
                    peerOk = true
                    main.removeCallbacks(mute)
                    quiet()
                    mark("proved")
                    client.sendPayload(from, Payload.fromBytes(Wire.proof(Wire.RECEIVER, h.secret, a)))
                } else {
                    out.failed("That wasn't the phone you touched.")
                }
            }
            Wire.RECEIVER -> if (role == Role.SEND && !peerOk) {
                if (proves(b, Wire.RECEIVER, h.secret, a)) {
                    peerOk = true
                    main.removeCallbacks(deaf)
                    mark("proved")
                    startSending(from)
                } else {
                    out.failed("Another phone answered. Nothing was sent.")
                }
            }
            Wire.SLOT -> if (role == Role.RECEIVE && peerOk) Slot.decode(b)?.let { slot = it }
            Wire.META -> if (role == Role.RECEIVE && peerOk && meta == null) {
                val m = Meta.decode(b)
                val s = slot
                if (m == null || s == null) {
                    out.retry("Couldn't read what was coming.")
                } else {
                    meta = m
                    mark("head")
                    out.meta(m, s.index, s.count, s.bytes)
                    // A small file can finish before its own name arrives: the bytes were already whole and
                    // waiting for this, so finish it now instead of waiting for an update that never comes.
                    tryFinish()
                }
            }
        }
    }

    /** Advertising during a transfer takes airtime from it. */
    private fun quiet() {
        client.stopAdvertising()
        advertisingId = null
    }

    /**
     * A proof is an HMAC of the link's own token, keyed by the tap's secret. If the two phones disagree about
     * whether there is a token (one has it, one does not), the same secret still proves the same tap, so a proof
     * over nothing is accepted as well. It is weaker by exactly one binding, never by the secret.
     */
    private fun proves(b: ByteArray, who: Char, secret: ByteArray, auth: ByteArray): Boolean =
        Wire.checks(b, who, secret, auth) ||
            (auth.isNotEmpty() && Wire.checks(b, who, secret, EMPTY))

    private fun sendNext(to: String) {
        if (sendIndex >= files.size) {
            finished = true
            directFailed = false
            Friends.met(ctx, peerTag)
            out.sent()
            return
        }
        val f = files[sendIndex]
        val pfd = try { ctx.contentResolver.openFileDescriptor(f.uri, "r") } catch (e: Exception) { null }
        if (pfd == null) { out.failed("Couldn't read ${f.meta.name}."); return }
        mark("send")
        val payload = Payload.fromFile(pfd)
        filePayloadId = payload.id
        client.sendPayload(to, Payload.fromBytes(Slot(sendIndex, files.size, files.sumOf { it.meta.size }).encode()))
        client.sendPayload(to, Payload.fromBytes(f.meta.encode()))
        client.sendPayload(to, payload).addOnFailureListener {
            if (role == Role.SEND && !finished) out.retry("Couldn't send ${f.meta.name}.")
        }
        out.outbound(sendIndex, files.size, f.meta.name)
    }

    private fun tryFinish() {
        if (finished || role != Role.RECEIVE || !incomingDone) return
        // Proven before it is kept. The payload is accepted early so a slow phone cannot lose the race with the
        // OPEN byte, but nothing leaves this function — no save, no Ack — until the link has said who it is.
        if (!peerOk) return
        val f = incoming ?: return
        val m = meta ?: return
        val s = slot ?: return
        if (f.size > MAX_FILE || m.size > MAX_FILE) {
            // Nothing in this app makes a file that big, and a payload that says it is is a way to fill the disk.
            client.cancelPayload(incomingId)
            incoming = null; incomingDone = false; incomingId = 0L; meta = null; slot = null
            out.retry("That file is too big to take.")
            return
        }
        mark("got")
        receivedCount++
        incoming = null; incomingDone = false; incomingId = 0L; meta = null
        if (receivedCount >= s.count) finished = true
        startBeat(m.size)
        if (road != "nearby wi-fi") road = if (wide) "nearby wi-fi" else "nearby, slow link"
        out.received(Arrived(payload = f), m, s.index, s.bytes)
    }

    /** Copying a big file moves no bytes; repeat the count so the sender's stall timer does not give up. */
    private fun startBeat(bytes: Long) {
        stopBeat()
        val tick = object : Runnable {
            override fun run() {
                val to = peer ?: return
                client.sendPayload(to, Payload.fromBytes(Got.encode(bytes, -1L)))
                main.postDelayed(this, BEAT_MS)
            }
        }
        beat = tick
        main.postDelayed(tick, BEAT_MS)
    }

    private fun stopBeat() {
        beat?.let { main.removeCallbacks(it) }
        beat = null
    }

    /** Receiver: file [index] is saved, so the sender may now count it as delivered. */
    fun saved(index: Int, ok: Boolean = true) {
        stopBeat()
        if (Build.VERSION.SDK_INT >= 29 && streaming()) {
            direct?.verdict(ok)
            if (ok) Friends.met(ctx, peerTag)
            return
        }
        if (!ok) return
        Friends.met(ctx, peerTag)
        peer?.let { client.sendPayload(it, Payload.fromBytes(Ack.encode(index))) }
    }

    // ---- failures ----------------------------------------------------------------------------------

    /**
     * Nearby gives no way to know whether a failure is worth retrying, so this splits on the one thing that is
     * certain: without Play services nothing on this radio can ever work. Everything else is treated as the
     * transient thing it usually is, and the view model caps how many times in a row it will try.
     */
    private fun radioFailed(e: Exception) {
        val code = (e as? ApiException)?.statusCode
        when (code) {
            CommonStatusCodes.API_NOT_CONNECTED,
            CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED,
            CommonStatusCodes.SERVICE_DISABLED -> out.failed(NO_PLAY_SERVICES)
            ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR -> out.failed("Bluetooth is off. Turn it on and touch again.")
            else -> {
                val on = ctx.getSystemService(LocationManager::class.java)
                    ?.let { LocationManagerCompat.isLocationEnabled(it) } ?: true
                // The number is the only thing that says why, so it goes on the page.
                out.retry(if (on) "The radio stumbled (${code ?: e.javaClass.simpleName}). Trying again." else "Turn Location on. Nearby needs it to look around.")
            }
        }
    }

    companion object {
        private val EMPTY = ByteArray(0)
        const val SERVICE_ID = "com.ember.app.v1"
        const val TOUCH_WINDOW_MS = 20_000L
        private const val STOP_SETTLE_MS = 250L
        private const val TAP_SETTLE_MS = 600L
        private const val RESCAN_MS = 4_000L
        private const val STALL_MS = 12_000L
        private const val ACCEPT_MS = 25_000L
        private const val REPORT_MS = 400L
        private const val BEAT_MS = 5_000L
        private const val ASK_MS = 20_000L
        private const val RETRY_MS = 800L
        /** How long to wait for Nearby to reach Wi-Fi before trying our own. */
        private const val UPGRADE_MS = 5_000L
        private const val OFFER_MS = 6_000L

        /** A link with no answer on it for this long is dead. The receiver waits longer, so the sender acts first. */
        private const val PROVE_MS = 8_000L
        private const val FIND_AGAIN_MS = 1_200L
        private const val LOST_MS = 12_000L
        private const val MUTE_MS = 12_000L

        /** A file bigger than this is refused rather than written: nothing here makes one, and a payload that
         *  claims to be is a way to fill the phone's disk. */
        const val MAX_FILE = 2L * 1024 * 1024 * 1024
        private const val ATTEMPTS = 3
        private const val NO_PLAY_SERVICES = "Google Play services is missing or out of date."
    }
}
