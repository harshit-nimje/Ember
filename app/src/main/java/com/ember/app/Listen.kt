package com.ember.app

import android.graphics.drawable.Icon
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.google.android.gms.nearby.connection.Payload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Being findable with the app closed.
 *
 * The tap itself is answered over NFC by [TapService], but the file travels over Nearby, which needs a process
 * running a [Courier] in receive mode. A Quick Settings tile is only a switch, so this is what the switch turns
 * on: an advertisement, a link, and somewhere for the bytes to land.
 *
 * The tile owns one question — is this phone listening, and until when — and it is answered from prefs rather
 * than from memory, because a tap can arrive when this process has been killed and restarted by the NFC service.
 */
object Arm {

    /** A tap on the tile keeps this phone findable for ten minutes. */
    const val TEN_MINUTES = 0

    /** ...or until the tile is tapped again. */
    const val UNTIL_OFF = 1

    /** ...or for exactly one transfer, then it switches itself off. */
    const val ONE_TRANSFER = 2

    private const val TEN_MS = 10 * 60 * 1000L
    private const val KEY_ON = "armOn"
    private const val KEY_UNTIL = "armUntil"
    private const val KEY_MODE = "armMode"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("ember", Context.MODE_PRIVATE)

    /** The window the person chose. Read by the settings page as well as the tile. */
    fun mode(ctx: Context): Int = prefs(ctx).getInt(KEY_MODE, TEN_MINUTES).coerceIn(0, 2)

    fun setMode(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt(KEY_MODE, ((v % 3) + 3) % 3).apply()
    }

    /** True while the tile says this phone is listening and its window has not run out. */
    fun armed(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean(KEY_ON, false)) return false
        val until = p.getLong(KEY_UNTIL, 0L)
        return until == 0L || System.currentTimeMillis() < until
    }

    /** Turn it on for the configured window. */
    fun on(ctx: Context) {
        val until = when (mode(ctx)) {
            UNTIL_OFF, ONE_TRANSFER -> 0L            // no clock: it ends when the tile is tapped or a file lands
            else -> System.currentTimeMillis() + TEN_MS
        }
        prefs(ctx).edit().putBoolean(KEY_ON, true).putLong(KEY_UNTIL, until).apply()
    }

    fun off(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_ON, false).putLong(KEY_UNTIL, 0L).apply()
    }

    /** The tile was tapped. Returns whether this phone is listening afterwards. */
    fun toggle(ctx: Context): Boolean {
        if (armed(ctx)) { off(ctx); return false }
        on(ctx)
        return true
    }

    /** What the tile and the settings row say this window is. */
    fun label(ctx: Context): String = when (mode(ctx)) {
        UNTIL_OFF -> "until turned off"
        ONE_TRANSFER -> "one transfer"
        else -> "10 minutes"
    }
}

/**
 * The receiving end of a tap, with no screen.
 *
 * Started by the tile (or by the system asking again), it advertises under this orb's name, answers the link
 * [TapService] promised, and puts what arrives where the person can find it. It is a foreground service for the
 * same reason [TransferService] is: a process that is not in front gets killed, and a killed process cannot
 * finish a transfer.
 */
class ListenService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var courier: Courier? = null
    private var clock: Job? = null
    private var arrived = 0
    private var saying = ""
    private var batch = 0
    private var shown = false
    private var moving = false
    private var awake: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "listening", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Waiting for a phone to tap"
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Stops the service only. The tile's saved switch is the caller's to change.
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACCEPT || intent?.action == DECLINE) {
            courier?.answer(intent.action == ACCEPT)
            if (courier == null) stopSelf()
            return START_NOT_STICKY
        }
        // A foreground service has to be foreground within a few seconds of being asked for, and then it must
        // not stay one: waiting to be tapped is not an event worth a notification. See [quiet].
        foreground("listening · " + Arm.label(this))
        quiet()
        listen()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        clock?.cancel()
        courier?.stop()
        courier = null
        moving(false)
        quiet()
        // Only hand the tap back if nobody else is promising it: not the tile, and not the page behind it, which
        // asked this listener to stop precisely so it could advertise under the same name itself.
        if (!Arm.armed(this) && !Armed.byApp) Armed.handshake = null
        scope.cancel()
        super.onDestroy()
    }

    private fun listen() {
        if (courier != null) return
        // The page behind this phone may be offering this same tap already, and one process has one Nearby
        // client: a second advertisement under the same name is refused, and the room is left with a half-dead
        // link — a knock that never gets proved — instead of two. The page wins; it is the one being looked at.
        if (Armed.byApp) { stopSelf(); return }
        val h = Armed.handshake ?: Handshake.withId(Settings.deviceId(this)).also { Armed.handshake = it }
        val c = Courier(this, out)
        courier = c
        c.receive(h, Colour.of(this), Settings.orb(this))

        // The window runs out: stop being findable, and stop holding the process.
        clock?.cancel()
        clock = scope.launch {
            while (true) {
                delay(2_000L)
                // The window closing must not cut a file that is still arriving.
                if (!moving && !Arm.armed(this@ListenService)) { stopSelf(); return@launch }
            }
        }
    }

    private val out = object : Courier.Out {

        override fun outbound(index: Int, count: Int, name: String) = Unit

        override fun knock() {
            foreground("a phone is sending", "tap was answered")
        }

        override fun ask(who: String?) = question(who)

        override fun delivered(index: Int) = Unit

        override fun meta(m: Meta, index: Int, count: Int, bytes: Long) {
            moving(true)
            saying = m.name
            batch = count
            foreground("receiving " + m.name, if (count > 1) "${index + 1} of $count" else "", 0)
        }

        override fun progress(index: Int, done: Long, total: Long, at: Long) {
            if (total <= 0L) return
            val percent = (done * 100 / total).toInt().coerceIn(0, 100)
            foreground("receiving " + saying, "$percent%", percent)
        }

        override fun cancelled() = again("cancelled by the sender")

        override fun dropped() = moving(false)

        override fun received(file: Payload.File, m: Meta, index: Int, bytes: Long) {
            scope.launch {
                // Off the main thread: copying a large file here froze the process.
                val where = withContext(Dispatchers.IO) { Files.save(this@ListenService, file, m) }
                // The sender counts a file delivered only when this phone says it has it, and it waits for that
                // before it calls the batch sent. Without this the listener took the file and never answered: the
                // sender's bar reached 100% and stayed there for ever, with the file sitting in Downloads.
                courier?.saved(index, where != null)
                arrived++
                foreground(
                    if (where != null) "saved " + m.name else "couldn't save " + m.name,
                    if (arrived > 1) "$arrived files" else "",
                )
                // "One transfer" means exactly that: the window closes behind the file.
                if (Arm.mode(this@ListenService) == Arm.ONE_TRANSFER && Consent.lastOfBatch(index, batch)) {
                    delay(ADVERTISE_AGAIN_MS)
                    Arm.off(this@ListenService)
                    stopSelf()
                    return@launch
                }
                // The batch is in: nothing is moving any more, so the notification goes with it. The window the
                // tile promised is not over though, so the advertisement has to come back — [Courier] stopped it
                // when the link was proven, and a phone that stopped advertising while its tile says "listening"
                // is exactly a tap that lands on nobody.
                if (Consent.lastOfBatch(index, batch)) {
                    moving(false)
                    quiet()
                    scope.launch {
                        delay(ADVERTISE_AGAIN_MS)
                        if (Arm.armed(this@ListenService)) findable()
                    }
                }
            }
        }

        override fun sent() = Unit

        override fun peers(list: List<Peer>) = Unit

        override fun retry(why: String) {
            again(why)
        }

        override fun stage(trail: String) = Unit

        override fun failed(why: String) {
            foreground("couldn't listen", why)
            Arm.off(this@ListenService)
            stopSelf()
        }
    }

    /** With no screen, the yes or no is asked in a notification of its own. */
    private fun question(who: String?) {
        val manager = getSystemService(NotificationManager::class.java)
        if (who == null) { manager.cancel(ASK_ID); return }
        manager.createNotificationChannel(
            NotificationChannel(ASK_CHANNEL, "requests to send", NotificationManager.IMPORTANCE_HIGH)
        )
        fun action(label: String, what: String, code: Int): Notification.Action {
            val pi = PendingIntent.getService(
                this, code, Intent(this, ListenService::class.java).setAction(what),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val a = Notification.Action.Builder(null as Icon?, label, pi)
            if (Build.VERSION.SDK_INT >= 31 && what == ACCEPT) a.setAuthenticationRequired(true)
            return a.build()
        }
        manager.notify(
            ASK_ID,
            Notification.Builder(this, ASK_CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("$who wants to send")
                .setTimeoutAfter(20_000L)
                .addAction(action("Accept", ACCEPT, 1))
                .addAction(action("Decline", DECLINE, 2))
                .build(),
        )
    }

    /** A transfer ended badly: the advertisement was stopped when the link was proven, so bring it back. */
    private fun again(why: String) {
        val broke = moving
        moving(false)
        foreground("still listening", why)
        scope.launch {
            delay(RETRY_AGAIN_MS)
            if (Arm.armed(this@ListenService)) {
                findable()
                if (broke && !moving) quiet()
            }
        }
    }

    /** A foreground service does not keep the CPU awake with the screen off; a wake lock does. */
    private fun moving(on: Boolean) {
        moving = on
        if (on && awake == null) {
            awake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ember:listen")
                .apply { setReferenceCounted(false) }
        }
        if (on) awake?.acquire(60 * 60 * 1000L) else awake?.let { if (it.isHeld) it.release() }
    }

    /** Findable again after a batch, still under the name the tile promised. */
    private fun findable() {
        val c = courier ?: return
        if (Armed.byApp) return
        val h = Armed.handshake ?: Handshake.withId(Settings.deviceId(this)).also { Armed.handshake = it }
        c.receive(h, Colour.of(this), Settings.orb(this))
    }

    private fun foreground(title: String, text: String = "", percent: Int? = null) {
        val note = build(title, text, percent)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID, note)
        }
        shown = true
    }

    /**
     * Back to a plain background service: the process stays, the notification does not. Android only demands a
     * notification for the few seconds around the start; after that, a phone that is merely waiting has nothing
     * to say. Anything that does move a file calls [foreground] again, so the notification is there exactly
     * while bytes are, and gone when they stop.
     */
    private fun quiet() {
        if (!shown) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        shown = false
    }

    private fun build(title: String, text: String, percent: Int?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setColor(Colour.of(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
        if (percent != null) b.setProgress(100, percent, false)
        else b.setProgress(0, 0, true)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    companion object {
        const val STOP = "com.ember.app.LISTEN_STOP"
        private const val ACCEPT = "com.ember.app.ACCEPT"
        private const val DECLINE = "com.ember.app.DECLINE"
        private const val ASK_CHANNEL = "ask"
        private const val ASK_ID = 0x1ED

        private const val CHANNEL = "listen"
        private const val ID = 0x1EC

        /** How long after the last file the advertisement comes back: the last Ack has to leave first. */
        private const val ADVERTISE_AGAIN_MS = 1_500L
        private const val RETRY_AGAIN_MS = 5_000L

        /**
         * Ask for the listener. A refusal is fine: it means the system said no, and nothing is listening.
         *
         * Always asked, never skipped: a flag saying "one is already up" went stale the moment a stop was
         * requested but not yet delivered, and a tile tapped off and straight back on then said "listening"
         * with nothing behind it. Starting an already-listening service only repeats [onStartCommand], and
         * [listen] ignores a second courier.
         */
        fun begin(ctx: Context) {
            // The page is findable already; asking for the listener here would only make the two fight over the
            // one Nearby client this process has.
            if (Armed.byApp) return
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, ListenService::class.java)) }
        }

        fun end(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, ListenService::class.java).setAction(STOP)) }
        }
    }
}
