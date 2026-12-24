import java.awt.*
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Properties
import javax.swing.*

private val windows = System.getProperty("os.name").startsWith("Windows")
private val folder = File(System.getProperty("user.home"), "Ember")

object Prefs {
    private val file = File(folder, "settings")
    private val p = Properties().apply { runCatching { file.reader().use { load(it) } } }
    private fun get(k: String, d: String) = p.getProperty(k, d)
    private fun set(k: String, v: String) {
        p.setProperty(k, v)
        runCatching { folder.mkdirs(); file.writer().use { p.store(it, null) } }
    }
    var name: String
        get() = get("name", System.getenv("COMPUTERNAME") ?: "PC")
        set(v) = set("name", v.replace("|", " ").trim().take(24))
    var tray: Boolean get() = get("tray", "true").toBoolean(); set(v) = set("tray", "$v")
    var autoOffline: Boolean get() = get("autoOffline", "true").toBoolean(); set(v) = set("autoOffline", "$v")
    var startup: Boolean get() = get("startup", "false").toBoolean(); set(v) = set("startup", "$v")
    var saveTo: File
        get() = File(get("saveTo", File(System.getProperty("user.home"), "Downloads/Ember").path))
        set(v) = set("saveTo", v.path)
}

/** A second launch wakes the first one instead of starting another. */
fun firstInstance(show: () -> Unit): Boolean {
    val server = runCatching { ServerSocket(53319, 5, InetAddress.getLoopbackAddress()) }.getOrElse {
        runCatching { Socket(InetAddress.getLoopbackAddress(), 53319).close() }
        return false
    }
    kotlin.concurrent.thread(isDaemon = true) {
        while (true) runCatching { server.accept().close(); SwingUtilities.invokeLater(show) }
    }
    return true
}

/** Closing hides to the tray when that is switched on, so the next transfer is instant. */
fun tray(frame: JFrame, image: Image) {
    fun show() { frame.isVisible = true; frame.extendedState = Frame.NORMAL; frame.toFront() }
    var added = false
    if (SystemTray.isSupported()) runCatching {
        val menu = PopupMenu()
        menu.add(MenuItem("Open Ember").apply { addActionListener { show() } })
        menu.add(MenuItem("Quit").apply { addActionListener { kotlin.system.exitProcess(0) } })
        SystemTray.getSystemTray().add(TrayIcon(image, "Ember", menu).apply {
            isImageAutoSize = true
            addActionListener { show() }
        })
        added = true
    }
    frame.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
    frame.addWindowListener(object : java.awt.event.WindowAdapter() {
        override fun windowClosing(e: java.awt.event.WindowEvent) {
            if (added && Prefs.tray) frame.isVisible = false else kotlin.system.exitProcess(0)
        }
    })
}

private fun self() = ProcessHandle.current().info().command().orElse("")

fun applyStartup() {
    if (!windows || !self().endsWith("Ember.exe")) return
    val key = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    val args = if (Prefs.startup) listOf("reg", "add", key, "/v", "Ember", "/d", "\"${self()}\" --tray", "/f")
    else listOf("reg", "delete", key, "/v", "Ember", "/f")
    runCatching { ProcessBuilder(args).start() }
}

/** With no Wi-Fi or cable, open this PC's own network; close it again once a real one returns. */
fun watchNetwork(say: (String) -> Unit) {
    if (!windows) return
    kotlin.concurrent.thread(isDaemon = true) {
        var mine = false
        var tried = false
        while (true) {
            val up = runCatching {
                val p = ProcessBuilder("powershell", "-NoProfile", "-Command",
                    "@(Get-NetAdapter -Physical | Where-Object { \$_.Status -eq 'Up' -and \$_.MediaType -ne 'BlueTooth' }).Count").start()
                p.inputStream.bufferedReader().readText().trim().toInt() > 0
            }.getOrDefault(true)
            if (up) tried = false
            if (!up && Prefs.autoOffline && !Hotspot.on && !tried) { tried = true; mine = true; Hotspot.toggle(say) }
            else if (up && mine && Hotspot.on) { mine = false; Hotspot.toggle(say) }
            Thread.sleep(10_000)
        }
    }
}

/** Releases are tagged v<version>-b<build>; a higher build with an .exe attached is an update. */
object Update {
    val current: String = Prefs::class.java.getResource("/version.txt")?.readText()?.trim() ?: "dev"
    private fun build(tag: String) = tag.substringAfterLast("-b", "").toIntOrNull()

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 30_000
        setRequestProperty("User-Agent", "Ember")
    }

    fun check(found: (String, String) -> Unit) = kotlin.concurrent.thread(isDaemon = true) {
        val mine = build(current) ?: return@thread
        while (true) {
            runCatching {
                val json = open("https://api.github.com/repos/harshit-nimje/Ember/releases/latest")
                    .inputStream.bufferedReader().readText()
                val tag = Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(json)!!.groupValues[1]
                val url = Regex("\"browser_download_url\"\\s*:\\s*\"([^\"]+\\.exe)\"").find(json)!!.groupValues[1]
                if ((build(tag) ?: 0) > mine) SwingUtilities.invokeLater { found(tag.substringBefore("-b"), url) }
            }
            Thread.sleep(6 * 60 * 60 * 1000L)
        }
    }

    /** Download, install silently once this process has gone, start again. */
    fun install(url: String, say: (String) -> Unit) = kotlin.concurrent.thread {
        runCatching {
            SwingUtilities.invokeLater { say("downloading update…") }
            val file = File.createTempFile("Ember-update", ".exe")
            val conn = open(url)
            conn.inputStream.use { i -> file.outputStream().use { i.copyTo(it) } }
            check(file.length() == conn.contentLengthLong)
            fun quoted(s: String) = "'" + s.replace("'", "''") + "'"
            ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command",
                "Wait-Process -Id ${ProcessHandle.current().pid()}; " +
                    "Start-Process ${quoted(file.path)} -ArgumentList '/qn' -Wait; Start-Process ${quoted(self())}").start()
            kotlin.system.exitProcess(0)
        }.onFailure { SwingUtilities.invokeLater { say("update failed. try again later") } }
    }
}
