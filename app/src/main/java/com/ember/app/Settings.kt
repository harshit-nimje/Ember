package com.ember.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/**
 * What the person chose behind the orb: the look, what this orb is called, and when the app is allowed to use
 * the internet. Kept in the same SharedPreferences file the update check already reads, so nothing else has to
 * learn a new file.
 *
 * Every transfer here is phone-to-phone and never touches a network. The app has exactly one online moment,
 * the update check, and [waitForWifi] is its gate.
 */
object Settings {

    /** 0 follow the system, 1 light, 2 dark. */
    var theme by mutableIntStateOf(0)
        private set

    /** Ember's projected scenery on the idle screen. */
    var scenery by mutableStateOf(true)
        private set

    fun updateScenery(on: Boolean) {
        scenery = on
        prefs?.edit()?.putBoolean("scenery", on)?.apply()
    }

    /** Data saver, asked for by hand. */
    var saving by mutableStateOf(false)
        private set

    /** Mirror Android's own data saver: when the phone's is on, this one comes on with it. */
    var follow by mutableStateOf(true)
        private set

    /** What this orb is called in another phone's ring. Empty means "the phone's own name". */
    var name by mutableStateOf("")
        private set

    /** How long a tap on the Quick Settings tile keeps this phone findable. See [Arm]. */
    var armMode by mutableIntStateOf(Arm.TEN_MINUTES)
        private set

    /** Android's own data saver, as the phone reports it. Kept live by a broadcast while the app is alive. */
    var phoneSaving by mutableStateOf(false)
        private set

    /** Whether the welcome tour has been finished or skipped. */
    var toured by mutableStateOf(false)
        private set

    fun finishTour() {
        toured = true
        prefs?.edit()?.putBoolean("toured", true)?.apply()
    }

    /** Show the tour again from the first page: the flag goes back, and Root puts it up. */
    fun retakeTour() {
        toured = false
        prefs?.edit()?.putBoolean("toured", false)?.apply()
    }

    private var prefs: SharedPreferences? = null

    fun init(application: Application) {
        val p = application.getSharedPreferences("ember", Context.MODE_PRIVATE)
        prefs = p
        toured = p.getBoolean("toured", false)
        theme = p.getInt("theme", 0).coerceIn(0, 2)
        saving = p.getBoolean("saving", false)
        scenery = p.getBoolean("scenery", true)
        follow = p.getBoolean("follow", true)
        name = p.getString("name", "").orEmpty().take(MAX_NAME)
        armMode = Arm.mode(application)
        phoneSaving = systemSaving(application)
        watch(application)
    }

    // ---- what this orb is called ---------------------------------------------------------------------

    /** The name this orb answers to: yours if you gave one, the phone's own name otherwise. */
    fun orb(ctx: Context): String {
        val mine = name.trim()
        return if (mine.isNotEmpty()) mine.take(MAX_NAME) else default(ctx)
    }

    /**
     * The phone's own name, tidied. Manufacturers write "SM_G991B" and "Pixel_7_Pro"; a space reads better in
     * a ring of orbs than the underscore, and an empty model (some cheap phones) falls back to "this phone".
     */
    fun default(ctx: Context): String {
        val model = Build.MODEL?.replace('_', ' ')?.trim().orEmpty()
        return model.ifEmpty { "this phone" }.take(MAX_NAME)
    }

    fun updateName(v: String) {
        name = v.replace('\n', ' ').trim().take(MAX_NAME)
        prefs?.edit()?.putString("name", name)?.apply()
    }

    // ---- the look ------------------------------------------------------------------------------------

    fun updateTheme(v: Int) {
        theme = ((v % 3) + 3) % 3
        prefs?.edit()?.putInt("theme", theme)?.apply()
    }

    // ---- data ----------------------------------------------------------------------------------------

    fun updateSaving(on: Boolean) {
        saving = on
        prefs?.edit()?.putBoolean("saving", on)?.apply()
    }

    fun updateFollow(on: Boolean) {
        follow = on
        prefs?.edit()?.putBoolean("follow", on)?.apply()
    }

    // ---- the tile ------------------------------------------------------------------------------------

    /** Ten minutes, until turned off, or one transfer. The tile reads the same value from the same prefs. */
    fun updateArmMode(v: Int) {
        armMode = ((v % 3) + 3) % 3
        prefs?.edit()?.putInt("armMode", armMode)?.apply()
    }

    fun armLabel(): String = when (armMode) {
        Arm.UNTIL_OFF -> "until turned off"
        Arm.ONE_TRANSFER -> "one transfer"
        else -> "10 minutes"
    }

    /**
     * This phone's public id, one per install. It is advertised over the air, so it was never a secret; what
     * matters is that it does not change, or every re-arm would look like a new phone in someone's ring.
     */
    fun deviceId(ctx: Context): ByteArray {
        val p = prefs ?: ctx.applicationContext.getSharedPreferences("ember", Context.MODE_PRIVATE)
        // A new id each day, so the same phone can't be followed by it for longer than that.
        val today = System.currentTimeMillis() / 86_400_000L
        val saved = p.getString("device", null)
        if (saved != null && saved.length == 12 && p.getLong("deviceDay", 0L) == today) {
            return ByteArray(6) { saved.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
        val fresh = ByteArray(6).also { java.security.SecureRandom().nextBytes(it) }
        p.edit().putString("device", fresh.hex()).putLong("deviceDay", today).apply()
        return fresh
    }

    /** 0 off, 1 on, 2 automatic (follow the phone). The two old switches are one choice now. */
    fun saver(): Int = if (follow) 2 else if (saving) 1 else 0

    fun updateSaver(v: Int) {
        val m = ((v % 3) + 3) % 3
        follow = m == 2
        saving = m == 1
        prefs?.edit()?.putBoolean("follow", follow)?.putBoolean("saving", saving)?.apply()
    }

    /** Is the app holding back on data right now? Either it was asked to, or the phone is. */
    fun savingNow(): Boolean = saving || (follow && phoneSaving)

    /**
     * Should this online moment wait for Wi-Fi? Only a metered mobile link is worth refusing; on Wi-Fi, or on a
     * phone whose data is not metered, there is nothing to save.
     */
    fun waitForWifi(ctx: Context): Boolean = savingNow() && onMobile(ctx)

    /** Reading the phone's own data saver costs no permission, and is always current. */
    fun systemSaving(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(ConnectivityManager::class.java)
            ?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }.getOrDefault(false)

    /** On a mobile network that is actually metered: the only case any of this is about. */
    fun onMobile(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    /**
     * Android's data saver is a switch the person flips in the phone's own settings, so it arrives as a
     * broadcast and not as a value to read once. Registered on the application context: it lives as long as the
     * process, so there is nothing to unregister and nothing to leak.
     */
    private fun watch(ctx: Context) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { phoneSaving = systemSaving(ctx) }
        }
        runCatching {
            ContextCompat.registerReceiver(
                ctx, rx, IntentFilter(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED),
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
    }

    /** Nearby caps an endpoint name, and the name rides inside one, so it is kept short. */
    const val MAX_NAME = 24
}
