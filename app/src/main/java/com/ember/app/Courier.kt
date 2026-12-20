package com.ember.app

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy

/** A file the sender has queued: where to read it, and what to call it on the other side. */
class Outgoing(val uri: Uri, val meta: Meta)

/**
 * The radio. The tap decided *who*; this moves the bytes (Nearby Connections: BLE to find each other, then it
 * upgrades itself to Wi-Fi Direct / a hotspot / the local network for speed). Offline: no server, no internet.
 *
 * One transfer at a time, one peer at a time (P2P_POINT_TO_POINT, which is also the highest-bandwidth strategy).
 * Every callback to [Out] arrives on the main thread, which is where Nearby delivers its own.
 *
 * The order of things, receiver R and sender S:
 *   R advertises under its public id.   S discovers (before or after the touch, whichever order they happen in).
 *   Touch: S learns R's id and secret over NFC.   S requests a connection to R's id.
 *   R accepts only if it was touched in the last 20 s.   Both accept; Nearby encrypts the link.
 *   S -> R  'S' proof   (HMAC of the link's auth token, keyed by the tap secret)
 *   R -> S  'R' proof   (same, other label)         S now knows it reached the phone it touched
 *   S -> R  'M' name, size, type, then the file.
 */
class Courier(context: Context, private val out: Out) {

    interface Out {
        /** Sender only: both proofs passed, bytes are flowing. */
        fun outbound()
        /** Receiver only: the sender's proof passed and it told us what is coming. */
        fun meta(m: Meta)
        fun progress(done: Long, total: Long)
        fun received(file: Payload.File, m: Meta)
        fun sent()
        fun failed(why: String)
    }

    private enum class Role { NONE, RECEIVE, SEND }

    private val ctx = context.applicationContext
    private val client = Nearby.getConnectionsClient(ctx)
    private val strategy = Strategy.P2P_POINT_TO_POINT

    private var role = Role.NONE
    private var finished = false
    private var hand: Handshake? = null
    private var peer: String? = null
    private var auth: ByteArray? = null
    private var peerOk = false

    // sender
    private var file: Outgoing? = null
    private val found = HashMap<String, String>()   // endpoint name -> endpoint id
    private var requested = false
    private var filePayloadId = 0L

    // receiver
    private var meta: Meta? = null
    private var incoming: Payload.File? = null
    private var incomingId = 0L
    private var incomingDone = false

    // ---- entry points ------------------------------------------------------------------------------

    /** Be findable under [h]'s public id until a touch comes. */
    fun receive(h: Handshake) {
        stop()
        role = Role.RECEIVE
        hand = h
        client.startAdvertising(
            h.name, SERVICE_ID, lifecycle,
            AdvertisingOptions.Builder().setStrategy(strategy).build(),
        ).addOnFailureListener { if (role == Role.RECEIVE) fail(RADIO_OFF) }
    }

    /** Start looking for receivers now, so the connection can open the instant the touch tells us which one. */
    fun discover(f: Outgoing) {
        stop()
        role = Role.SEND
        file = f
        client.startDiscovery(
            SERVICE_ID, finder,
            DiscoveryOptions.Builder().setStrategy(strategy).build(),
        ).addOnFailureListener { if (role == Role.SEND) fail(RADIO_OFF) }
    }

    /** The touch happened: [h] is the receiver we meant. */
    fun touched(h: Handshake) {
        if (role != Role.SEND) return
        hand = h
        connectIfReady()
    }

    fun stop() {
        role = Role.NONE
        finished = false
        hand = null; peer = null; auth = null; peerOk = false
        file = null; found.clear(); requested = false; filePayloadId = 0L
        meta = null; incoming = null; incomingId = 0L; incomingDone = false
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
    }

    // ---- discovery (sender) ------------------------------------------------------------------------

    private val finder = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            found[info.endpointName] = endpointId
            connectIfReady()
        }

        override fun onEndpointLost(endpointId: String) {
            found.values.remove(endpointId)
        }
    }

    private fun connectIfReady() {
        if (role != Role.SEND || requested) return
        val h = hand ?: return
        val id = found[h.name] ?: return
        requested = true
        client.requestConnection("ember", id, lifecycle)
            .addOnFailureListener { if (role == Role.SEND) fail("Couldn't reach it. Touch again.") }
    }

    // ---- the connection ----------------------------------------------------------------------------

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (role == Role.NONE || peer != null) { client.rejectConnection(endpointId); return }
            // The receiver only talks to someone who just touched it. Anyone else knocking is turned away.
            if (role == Role.RECEIVE && SystemClock.elapsedRealtime() - Armed.touches.value > TOUCH_WINDOW_MS) {
                client.rejectConnection(endpointId)
                return
            }
            peer = endpointId
            auth = info.rawAuthenticationToken
            client.acceptConnection(endpointId, payloads)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (endpointId != peer || finished) return
            if (!result.status.isSuccess) { fail("The link was refused. Touch again."); return }
            if (role == Role.SEND) {
                val h = hand; val a = auth
                if (h == null || a == null) { fail("Lost the thread. Touch again."); return }
                client.sendPayload(endpointId, Payload.fromBytes(Wire.proof(Wire.SENDER, h.secret, a)))
            }
        }

        override fun onDisconnected(endpointId: String) {
            if (endpointId == peer && !finished && role != Role.NONE) fail("The other phone let go.")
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
                PayloadTransferUpdate.Status.IN_PROGRESS -> out.progress(update.bytesTransferred, update.totalBytes)
                PayloadTransferUpdate.Status.SUCCESS -> {
                    out.progress(update.totalBytes, update.totalBytes)
                    if (role == Role.SEND) {
                        finished = true
                        out.sent()
                    } else {
                        incomingDone = true
                        tryFinish()
                    }
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> fail("It was interrupted. Touch again.")
            }
        }
    }

    private fun message(from: String, b: ByteArray) {
        val h = hand
        val a = auth
        if (h == null || a == null || b.isEmpty()) return
        when (b[0].toInt().toChar()) {
            Wire.SENDER -> if (role == Role.RECEIVE && !peerOk) {
                if (Wire.checks(b, Wire.SENDER, h.secret, a)) {
                    peerOk = true
                    client.sendPayload(from, Payload.fromBytes(Wire.proof(Wire.RECEIVER, h.secret, a)))
                } else {
                    fail("That wasn't the phone you touched.")
                }
            }
            Wire.RECEIVER -> if (role == Role.SEND && !peerOk) {
                if (Wire.checks(b, Wire.RECEIVER, h.secret, a)) {
                    peerOk = true
                    sendFile(from)
                } else {
                    fail("Another phone answered. Nothing was sent.")
                }
            }
            Wire.META -> if (role == Role.RECEIVE && peerOk && meta == null) {
                val m = Meta.decode(b)
                if (m == null) {
                    fail("Couldn't read what was coming.")
                } else {
                    meta = m
                    out.meta(m)
                    tryFinish()
                }
            }
        }
    }

    private fun sendFile(to: String) {
        val f = file ?: run { fail("Nothing to send."); return }
        val pfd = try { ctx.contentResolver.openFileDescriptor(f.uri, "r") } catch (e: Exception) { null }
        if (pfd == null) { fail("Couldn't read that file."); return }
        val payload = Payload.fromFile(pfd)
        filePayloadId = payload.id
        client.sendPayload(to, Payload.fromBytes(f.meta.encode()))
        client.sendPayload(to, payload)
        out.outbound()
    }

    private fun tryFinish() {
        if (finished || role != Role.RECEIVE || !incomingDone) return
        val f = incoming ?: return
        val m = meta ?: return
        finished = true
        out.received(f, m)
    }

    private fun fail(why: String) {
        if (finished) return
        finished = true
        out.failed(why)
    }

    companion object {
        const val SERVICE_ID = "com.ember.app.v1"
        const val TOUCH_WINDOW_MS = 20_000L
        private const val RADIO_OFF = "Turn on Bluetooth and Wi-Fi, then touch again."
    }
}
