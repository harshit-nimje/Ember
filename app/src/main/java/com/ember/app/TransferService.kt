package com.ember.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** One line of the live notification: what is moving, how far, and whose colour it carries. */
class Notice(
    val title: String,
    val text: String,
    val percent: Int,
    val indeterminate: Boolean,
    val colour: Int,
)

/**
 * The transfer's own notification, and the reason Android lets it finish.
 *
 * A foreground service is the only thing that keeps a process alive when the screen goes off or another app
 * comes forward, so this is what makes a batch survive leaving the app. The view model pushes [Notice] into
 * [state]; the service mirrors it into the notification and stops itself when the transfer is over.
 *
 * On Android 16+ the same notification is a Live Update: it is ongoing, it carries real progress, and it is
 * promoted by the system into the status bar chip. The progress style below only makes that chip prettier.
 */
object Live {
    val state = MutableStateFlow<Notice?>(null)

    /** Ask for the service. Starting one from the background is refused on newer Android, so a refusal is fine:
     *  the transfer keeps running for as long as the process does. */
    fun begin(ctx: Context) {
        runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, TransferService::class.java)) }
    }

    fun show(n: Notice) { state.value = n }

    fun end() { state.value = null }
}

class TransferService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mirror: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        // A foreground service keeps the process, not the CPU: with the screen off the transfer would stall.
        awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ember:transfer")
            .apply { acquire(60 * 60 * 1000L) }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "transfers", NotificationManager.IMPORTANCE_LOW).apply {
                description = "How far a transfer has got"
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A foreground service has to be foreground within a few seconds of being asked for.
        foreground(Live.state.value ?: Notice("ember", "starting", 0, true, Colour.of(this)))
        if (mirror == null) {
            mirror = scope.launch {
                Live.state.collect { n ->
                    if (n == null) {
                        stopSelf()
                    } else {
                        foreground(n)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        awake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun foreground(n: Notice) {
        val note = build(n)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID, note)
        }
    }

    private fun build(n: Notice): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setColor(n.colour)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .setProgress(100, n.percent.coerceIn(0, 100), n.indeterminate)

        // Android 12+ otherwise holds a new service's notification back for up to ten seconds.
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)

        // Android 16 and later: the same progress, dressed as a live update rather than a plain bar.
        if (Build.VERSION.SDK_INT >= 36) {
            b.setStyle(
                Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    // The style keeps its own progress: without this its bar ignores the one set above.
                    .setProgress(n.percent.coerceIn(0, 100))
                    .setProgressIndeterminate(n.indeterminate)
                    .setProgressTrackerIcon(Icon.createWithResource(this, R.drawable.ic_notify))
            )
        }
        return b.build()
    }

    private companion object {
        const val CHANNEL = "transfer"
        const val ID = 0x1EB
    }
}
