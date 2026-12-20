package com.ember.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy

/** A file the sender has queued: where to read it, and what to call it on the other side. */
class Outgoing(val uri: Uri, val meta: Meta)

/** Another phone in the room, as seen before anything is connected: its public id, where to reach it, its colour. */
class Peer(val id: String, val endpointId: String, val colour: Int)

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
        /** Receiver only: file [index] of [count] is announced, and the batch is [bytes] long in total. */
        fun meta(m: Meta, index: Int, count: Int, bytes: Long)
        fun progress(index: Int, done: Long, total: Long)
        fun received(file: Payload.File, m: Meta, index: Int, bytes: Long)
        fun sent()
        /** Recoverable: the app keeps the queue and tries again. */
        /** Every phone currently visible around us, with its colour. Empty once discovery stops. */
        fun peers(list: List<Peer>)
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

    /**
     * Ask for the fast road. [ConnectionType.DISRUPTIVE] lets Nearby use Wi-Fi Direct, which is the one that
     * moves bytes, at the cost of possibly dropping the phone's other Wi-Fi links while it runs; BALANCED (the
     * default) decides for itself and more often settles for Bluetooth or a plain LAN. [setDisruptiveUpgrade]
     * then lets a link that started slow be upgraded mid-transfer instead of living with the first choice.
     *
     * This is a request, not a guarantee: Nearby still picks what the two radios and the OS allow, so the only
     * real answer to "is it faster" is two phones and a stopwatch.
     */
    private val options = ConnectionOptions.Builder()
        .setConnectionType(ConnectionType.DISRUPTIVE)
        .setDisruptiveUpgrade(true)
        .build()

    /** Whether the next request asks for the fast road. The first attempt never does: see [request]. */
    private var fast = false
    private val main = Handler(Looper.getMainLooper())

    /** The last few stages this link reached. Only ever read to explain a failure. */
    private val trace = ArrayDeque<String>()

    private fun mark(stage: String) {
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
    private var peerOk = false

    // receiving: what we are findable as, and whether discovery is already running
    private var advertisingId: String? = null
    private var discovering = false

    // sender
    private var files: List<Outgoing> = emptyList()
    private val found = HashMap<String, String>()   // public id -> endpoint id
    private val peers = LinkedHashMap<String, Peer>()
    private var requested = false
    private var filePayloadId = 0L
    private var sendIndex = 0

    // receiver
    private var slot: Slot? = null
    private var meta: Meta? = null
    private var incoming: Payload.File? = null
    private var incomingId = 0L
    private var incomingDone = false
    private var receivedCount = 0

    // ---- entry points ------------------------------------------------------------------------------

    /** Be findable under [h]'s public id, in [colour], until a touch comes. */
    fun receive(h: Handshake, colour: Int) {
        val name = Tag.encode(h.name, colour)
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
        afterStop {
            if (role != Role.RECEIVE) return@afterStop
            client.startAdvertising(
                name, SERVICE_ID, lifecycle,
                AdvertisingOptions.Builder().setStrategy(strategy).build(),
            ).addOnFailureListener { e -> if (role == Role.RECEIVE) radioFailed(e) }
        }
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
        if (role != Role.SEND) { out.retry("Not looking for phones yet. Touch again."); return }
        hand = h
        connectIfReady()
        if (!requested) rescanSoon()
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
        peer = null; auth = null; peerOk = false; requested = false
    }

    fun stop() {
        role = Role.NONE
        discovering = false
        advertisingId = null
        files = emptyList()
        clearTransfer()
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
    }

    private fun clearTransfer() {
        finished = false
        hand = null; peer = null; auth = null; peerOk = false
        found.clear(); requested = false; filePayloadId = 0L; sendIndex = 0
        trace.clear(); out.stage("")
        if (peers.isNotEmpty()) { peers.clear(); out.peers(emptyList()) }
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
            val id = Tag.id(info.endpointName)
            found[id] = endpointId
            peers[id] = Peer(id, endpointId, Tag.colour(info.endpointName))
            mark("found")
            out.peers(peers.values.toList())
            connectIfReady()
        }

        override fun onEndpointLost(endpointId: String) {
            val gone = peers.values.filter { it.endpointId == endpointId }
            gone.forEach { peers.remove(it.id); found.remove(it.id) }
            if (gone.isNotEmpty()) out.peers(peers.values.toList())
        }
    }

    /**
     * The person tapped a phone in the ring. With [h] the link is proven with the code behind it, exactly as a
     * tap proves itself; without it there is nothing to prove and the link is open (see [Wire.OPEN]).
     */
    fun linkTo(endpointId: String, h: Handshake? = null) {
        if (role != Role.SEND || requested) return
        requested = true
        hand = h
        request(endpointId)
    }

    /**
     * Ask to connect. The first attempt is plain, because that is the path Nearby documents and the one that
     * cannot be refused for asking too much. Only a refused link is retried as a disruptive (Wi-Fi Direct)
     * upgrade, so the fast road can never be the reason a transfer does not start.
     */
    private fun request(id: String) {
        mark(if (fast) "asked fast" else "asked")
        val task = if (fast) {
            client.requestConnection("ember", id, lifecycle, options)
        } else {
            client.requestConnection("ember", id, lifecycle)
        }
        task.addOnFailureListener { e -> if (role == Role.SEND) radioFailed(e) }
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
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (role == Role.NONE) { client.rejectConnection(endpointId); return }
            val old = peer
            if (old != null) {
                // A link that is half-dead (never proved, never moved a byte) must not lock the phone out of every
                // later one: that is how a single failed try used to make every try after it be refused. Only a
                // link that is really moving bytes keeps the phone to itself.
                val moving = peerOk && (meta != null || incoming != null || receivedCount > 0 || sendIndex > 0)
                if (moving) { client.rejectConnection(endpointId); return }
                if (old != endpointId) client.disconnectFromEndpoint(old)
                dropLink()
            }
            // Receiving is the consent now: putting the orb down means "I am findable", so a phone that picked
            // this one off its ring is let in. The tap still proves itself; an open link proves nothing.
            peer = endpointId
            // Optional in this SDK version, and null on many devices. Left null it would short-circuit every
            // message below, so the link would come up and then say nothing at all.
            auth = info.rawAuthenticationToken ?: EMPTY
            mark("knock")
            client.acceptConnection(endpointId, payloads)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (endpointId != peer || finished) return
            if (!result.status.isSuccess) {
                dropLink()
                // One retry, and only to ask for the plain road instead of the fast one.
                if (fast) {
                    fast = false
                    connectIfReady()
                    return
                }
                out.retry("The link was refused. Touch again.")
                return
            }
            mark("link")
            if (role == Role.SEND) {
                val h = hand; val a = auth
                if (h != null) {
                    val token = a ?: EMPTY
                    client.sendPayload(endpointId, Payload.fromBytes(Wire.proof(Wire.SENDER, h.secret, token)))
                } else {
                    // Picked off the ring rather than tapped: there is no shared secret to prove, so the link
                    // is declared open and the files go straight away.
                    peerOk = true
                    client.sendPayload(endpointId, Payload.fromBytes(bytesOf(Wire.OPEN.code)))
                    sendIndex = 0
                    sendNext(endpointId)
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            if (endpointId != peer || role == Role.NONE) return
            val done = finished
            dropLink()
            if (!done) out.retry("The other phone let go.")
        }
    }

    // ---- bytes -------------------------------------------------------------------------------------

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (finished || endpointId != peer) return
            when (payload.type) {
                Payload.Type.BYTES -> payload.asBytes()?.let { message(endpointId, it) }
                Payload.Type.FILE -> {
                    val f = payload.asFile()
                    if (role == Role.RECEIVE && peerOk && incoming == null && f != null) {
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
            val mine = if (role == Role.SEND) filePayloadId else incomingId
            if (mine == 0L || update.payloadId != mine) return
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS ->
                    out.progress(sendIndex, update.bytesTransferred, update.totalBytes)
                PayloadTransferUpdate.Status.SUCCESS -> {
                    out.progress(sendIndex, update.totalBytes, update.totalBytes)
                    if (role == Role.SEND) {
                        sendIndex++
                        sendNext(endpointId)          // the next file starts only once this one is whole
                    } else {
                        incomingDone = true
                        tryFinish()
                    }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> out.retry("It was interrupted. Touch again.")
            }
        }
    }

    private fun message(from: String, b: ByteArray) {
        val h = hand ?: run {
            if (role == Role.RECEIVE) out.retry("Lost the tap. Touch again.")
            return
        }
        val a = auth ?: EMPTY
        if (b.isEmpty()) return
        when (b[0].toInt().toChar()) {
            Wire.SENDER -> if (role == Role.RECEIVE && !peerOk) {
                if (proves(b, Wire.SENDER, h.secret, a)) {
                    peerOk = true
                    mark("proved")
                    client.sendPayload(from, Payload.fromBytes(Wire.proof(Wire.RECEIVER, h.secret, a)))
                } else {
                    out.failed("That wasn't the phone you touched.")
                }
            }
            Wire.RECEIVER -> if (role == Role.SEND && !peerOk) {
                if (proves(b, Wire.RECEIVER, h.secret, a)) {
                    peerOk = true
                    mark("proved")
                    sendIndex = 0
                    sendNext(from)
                } else {
                    out.failed("Another phone answered. Nothing was sent.")
                }
            }
            Wire.OPEN -> if (role == Role.RECEIVE && !peerOk) {
                // Somebody chose this phone off their ring. No tap behind it, so nothing to prove.
                peerOk = true
            }
            Wire.SLOT -> if (role == Role.RECEIVE && peerOk) Slot.decode(b)?.let { slot = it }
            Wire.META -> if (role == Role.RECEIVE && peerOk && meta == null) {
                val m = Meta.decode(b)
                val s = slot
                if (m == null || s == null) {
                    out.retry("Couldn't read what was coming.")
                } else {
                    meta = m
                    out.meta(m, s.index, s.count, s.bytes)
                    // A small file can finish before its own name arrives: the bytes were already whole and
                    // waiting for this, so finish it now instead of waiting for an update that never comes.
                    tryFinish()
                }
            }
        }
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
        client.sendPayload(to, payload)
        out.outbound(sendIndex, files.size, f.meta.name)
    }

    private fun tryFinish() {
        if (finished || role != Role.RECEIVE || !incomingDone) return
        val f = incoming ?: return
        val m = meta ?: return
        val s = slot ?: return
        mark("got")
        receivedCount++
        incoming = null; incomingDone = false; incomingId = 0L; meta = null
        if (receivedCount >= s.count) finished = true
        out.received(f, m, s.index, s.bytes)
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
            else -> out.retry("The radio stumbled. Trying again.")
        }
    }

    companion object {
        private val EMPTY = ByteArray(0)
        const val SERVICE_ID = "com.ember.app.v1"
        const val TOUCH_WINDOW_MS = 20_000L
        private const val STOP_SETTLE_MS = 250L
        private const val RESCAN_MS = 4_000L
        private const val NO_PLAY_SERVICES = "Google Play services is missing or out of date."
    }
}
