package ir.catalan.v2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

class Vpn : VpnService() {
    companion object {
        const val STOP = "ir.catalan.v2.STOP"
        @Volatile var active: String? = null
        @Volatile var pending = false
        @Volatile var lastError: String? = null
        var since = 0L
        var start = Traffic(0, 0)
        var changed: (String?) -> Unit = {}
        var tileChanged: () -> Unit = {}
        // مرحلهٔ واقعی اتصال برای نمایش لحظه‌ای: off, connecting, on, reconnecting, waiting, stopping
        @Volatile var phase = "off"
        var phaseChanged: () -> Unit = {}
        // همهٔ روشن و خاموش کردن‌ها پشت سر هم و بیرون از رشتهٔ اصلی انجام می‌شوند
        private val worker = Executors.newSingleThreadExecutor()
        // فقط داخل worker خوانده و نوشته می‌شوند
        private var tun: ParcelFileDescriptor? = null
        private var core: CoreController? = null
        private var owner: Vpn? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("s", MODE_PRIVATE) }
    private var last = Traffic(0, 0)
    private var lastText = ""
    private var title = "CatalanV2"
    private var ticking = false
    // شمارهٔ آخرین درخواست؛ نتیجهٔ درخواست‌های قدیمی‌تر نادیده گرفته می‌شود
    private var lastId = 0

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) stopTick() else if (active != null) startTick()
        }
    }

    // با عوض شدن شبکه (وای‌فای و دیتا) هسته از نو اجرا می‌شود تا اتصال‌های مرده باقی نمانند
    private var net: Network? = null
    @Volatile private var lost = false
    private val rejoin = Runnable {
        val link = active
        if (link != null && !pending) { val id = lastId; setPhase("reconnecting"); worker.execute { startVpn(link, id, true) } }
    }
    // همیشه روی رشتهٔ اصلی صدا زده می‌شود
    private fun setPhase(p: String) {
        if (phase == p) return
        phase = p
        val text = when (p) { "reconnecting" -> "در حال اتصال دوباره…"; "waiting" -> "منتظر اینترنت…"; else -> null }
        if (text != null && active != null) getSystemService(NotificationManager::class.java).notify(1, note(text))
        lastText = ""
        phaseChanged()
        tileChanged()
    }
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            handler.post {
                val changedNet = net != null && net != n
                net = n
                lost = false
                if (active != null) {
                    setUnderlyingNetworks(arrayOf(n))
                    if (phase == "waiting") setPhase("on")
                }
                if (changedNet) { handler.removeCallbacks(rejoin); handler.postDelayed(rejoin, 1500) }
            }
        }
        override fun onLost(n: Network) {
            handler.post {
                if (n != net) return@post
                lost = true
                if (active != null && !pending) setPhase("waiting")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("speed", "سرعت اتصال", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) })
        runCatching { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network) }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        lastId = id
        if (i?.action == STOP) { stopVpn(id, true); return START_NOT_STICKY }
        // بدون لینک یعنی سیستم سرویس را بالا آورده (VPN همیشه‌روشن یا راه‌اندازی دوباره)
        val alwaysOn = i?.action == VpnService.SERVICE_INTERFACE
        val link = i?.getStringExtra("link")
            ?: prefs.getString("sel", null)?.takeIf { alwaysOn || prefs.getBoolean("on", false) }
        if (link == null) { stopVpn(id, false); return START_NOT_STICKY }
        pending = true
        lastError = null
        title = prefs.getString("n$link", null)?.ifEmpty { null } ?: runCatching { parse(link).name }.getOrDefault("CatalanV2")
        stopTick()
        foreground(note("در حال اتصال…"))
        setPhase("connecting")
        worker.execute { startVpn(link, id) }
        return START_STICKY
    }

    private fun startVpn(link: String, id: Int, again: Boolean = false, tries: Int = 0) {
        // تونل قبلی تا ساخته شدن تونل جدید باز می‌ماند تا ترافیک بیرون نریزد
        val old = tun
        runCatching { core?.stopLoop() }
        core = null
        try {
            val server = parse(link)
            Libv2ray.initCoreEnv(filesDir.absolutePath, "")
            val b = Builder().setSession("CatalanV2").setMtu(1500)
                .addAddress("10.10.0.2", 30).addRoute("0.0.0.0", 0)
                .addAddress("fd00::2", 126).addRoute("::", 0)
                .addDnsServer("1.1.1.1").addDisallowedApplication(packageName)
            // برنامه‌هایی که کاربر خواسته بیرون از VPN بمانند (حذف‌شده‌ها نادیده گرفته می‌شوند)
            prefs.getStringSet("bypass", emptySet())!!.forEach { runCatching { b.addDisallowedApplication(it) } }
            val t = b.establish() ?: error("مجوز VPN داده نشده")
            tun = t
            runCatching { old?.close() }
            val c = Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long = 0
                override fun shutdown(): Long = 0
                override fun onEmitStatus(p0: Long, p1: String?): Long = 0
            })
            core = c
            c.startLoop(config(server, true, prefs.getBoolean("irDirect", true)), t.fd)
            check(c.isRunning) { "هسته اجرا نشد" }
            owner = this
            val begin = Traffic.of(this)
            if (!again) { start = begin; since = SystemClock.elapsedRealtime() }
            active = link
            prefs.edit().putBoolean("on", true).apply()
            handler.post {
                net?.let { setUnderlyingNetworks(arrayOf(it)) }
                // اگر در این فاصله درخواست قطع رسیده باشد، اعلان دوباره ساخته نمی‌شود
                if (active == link) {
                    last = begin
                    if (getSystemService(PowerManager::class.java).isInteractive) startTick()
                    pending = false
                    setPhase(if (lost) "waiting" else "on")
                    report(null)
                }
            }
        } catch (e: Exception) {
            // در اتصال دوباره، تونل باز می‌ماند (ترافیک بیرون نمی‌ریزد) و تا سه بار دوباره تلاش می‌شود
            if (again && tries < 3) {
                handler.postDelayed({ if (active == link && !pending) worker.execute { startVpn(link, lastId, true, tries + 1) } }, 3000)
                return
            }
            closeCore()
            val msg = friendly(e)
            handler.post {
                if (id != lastId) return@post
                pending = false
                lastError = msg
                removeForeground()
                setPhase("off")
                report(msg)
                stopSelf(id)
            }
        }
    }

    private fun stopVpn(id: Int, byUser: Boolean) {
        if (byUser) prefs.edit().putBoolean("on", false).apply()
        stopTick()
        handler.removeCallbacks(rejoin)
        pending = true
        if (active != null || phase != "off") setPhase("stopping")
        worker.execute {
            closeCore()
            handler.post {
                if (id != -1 && id != lastId) return@post
                pending = false
                removeForeground()
                setPhase("off")
                report(null)
                stopSelf(id)
            }
        }
    }

    private fun closeCore() {
        active = null
        runCatching { core?.stopLoop() }
        runCatching { tun?.close() }
        core = null; tun = null; owner = null
    }

    // هم صفحهٔ اپ و هم دکمهٔ بالای گوشی از وضعیت جدید باخبر می‌شوند
    private fun report(error: String?) { changed(error); tileChanged() }

    // اعلان زندهٔ سرعت؛ وقتی صفحه خاموش است کاملاً متوقف می‌شود
    private val tick = object : Runnable {
        override fun run() {
            val now = Traffic.of(this@Vpn)
            val text = "${formatSpeed((now.tx - last.tx) / 3)}↑  ${formatSpeed((now.rx - last.rx) / 3)}↓"
            if (phase == "on" && text != lastText) {
                lastText = text
                getSystemService(NotificationManager::class.java).notify(1, note(text))
            }
            last = now
            handler.postDelayed(this, 3000)
        }
    }
    private fun startTick() {
        if (ticking) return
        ticking = true
        lastText = ""
        last = Traffic.of(this)
        handler.post(tick)
    }
    private fun stopTick() { ticking = false; handler.removeCallbacks(tick) }

    @Suppress("DEPRECATION")
    private fun note(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "speed") else Notification.Builder(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, Vpn::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return b.setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .addAction(Notification.Action.Builder(null, "قطع اتصال", stop).build())
            .build()
    }

    private fun foreground(n: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            else startForeground(1, n)
        }
    }
    private fun removeForeground() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(1)
    }

    override fun onRevoke() {
        prefs.edit().putBoolean("on", false).apply()
        stopVpn(-1, true)
        stopSelf()
    }

    override fun onDestroy() {
        stopTick()
        handler.removeCallbacks(rejoin)
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
        runCatching { unregisterReceiver(screen) }
        val me = this
        worker.execute {
            if (owner === me) {
                closeCore()
                handler.post { phase = "off"; phaseChanged(); report(null) }
            }
        }
        super.onDestroy()
    }
}
