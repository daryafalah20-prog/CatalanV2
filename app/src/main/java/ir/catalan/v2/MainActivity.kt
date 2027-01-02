package ir.catalan.v2
import android.graphics.BitmapFactory
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.PersistableBundle
import android.content.Intent
import android.content.res.Configuration
import android.view.HapticFeedbackConstants
import android.net.VpnService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import android.os.Bundle
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.*
import libv2ray.Libv2ray
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("s", MODE_PRIVATE) }
    private lateinit var web: WebView
    private var links = listOf<String>()
    private var selected: String? = null
    private val pings = HashMap<String, Long>()
    private var busy = ""
    private var error = ""
    private var round = 0
    private var updating = false
    private var shown = false
    // یک صف مشترک: هیچ‌وقت بیشتر از ۴ تست همزمان اجرا نمی‌شود
    private val pool = Executors.newFixedThreadPool(4)
    private var jobs = listOf<Future<*>>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        watchCrashes()
        links = prefs.getString("links", "")!!.lines().filter { it.isNotBlank() }
        selected = prefs.getString("sel", null)?.takeIf { it in links } ?: links.firstOrNull()
        Libv2ray.initCoreEnv(filesDir.absolutePath, "")
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.setBackgroundColor(if (systemDark()) 0xFF0F0F12.toInt() else 0xFFF6F5F8.toInt())
        web.isVerticalScrollBarEnabled = false
        // اندازهٔ قلم سیستم رعایت می‌شود ولی چیدمان به هم نمی‌ریزد
        web.settings.textZoom = (resources.configuration.fontScale * 100).toInt().coerceIn(85, 130)
        web.addJavascriptInterface(Bridge(), "app")
        web.loadUrl("file:///android_asset/ui.html")
        setContentView(web)
        // اجازهٔ نمایش اعلان سرعت (اندروید ۱۳ به بالا)
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 3)
    }
    private fun openScanner() {
        runCatching { startActivityForResult(Intent(this, ScanActivity::class.java), 7) }
            .onFailure { alert("اسکنر باز نشد", "از گزینهٔ «خواندن QR از تصویر» استفاده کنید\u0001${it}") }
    }
    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req != 6) return
        if (res.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) openScanner()
        else alert("دوربین اجازه ندارد", "برای اسکن، مجوز دوربین را از تنظیمات گوشی بدهید یا QR را از تصویر بخوانید")
    }
    // متن آخرین بسته‌شدن ناگهانی نگه داشته می‌شود تا بعد از باز شدن دوباره دیده شود
    private fun watchCrashes() {
        if (crashWatched) return
        crashWatched = true
        val store = applicationContext.getSharedPreferences("s", MODE_PRIVATE)
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { (applicationContext.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", e.stackTraceToString().take(3000))) }
            runCatching { store.edit().putString("crash", e.stackTraceToString().take(3000)).commit() }
            next?.uncaughtException(t, e)
        }
    }
    private fun showCrash() {
        val c = prefs.getString("crash", null) ?: return
        prefs.edit().remove("crash").apply()
        alert("برنامه دفعهٔ قبل ناگهان بسته شد", "متن جزئیات فنی را کپی و ارسال کنید\u0001$c")
    }
    private fun systemDark() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    // تغییر تم گوشی بدون ساختن دوبارهٔ صفحه اعمال می‌شود
    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        web.evaluateJavascript("window.applyTheme&&applyTheme()", null)
    }
    private fun push() {
        val list = JSONArray()
        val groups = subs().sorted().map { it to prefs.getStringSet("s$it", emptySet())!! }
        val hosts = groups.map { Uri.parse(it.first).host ?: it.first }
        val titles = groups.mapIndexed { i, g -> if (hosts.count { it == hosts[i] } > 1) "${hosts[i]} …${g.first.takeLast(6)}" else hosts[i] }
        // سرورهای هر اشتراک کنار هم، دستی‌ها آخر؛ ترتیب پینگ داخل هر گروه حفظ می‌شود
        val groupOf = links.associateWith { l -> groups.indexOfFirst { l in it.second }.let { if (it < 0) groups.size else it } }
        links.sortedBy { groupOf.getValue(it) }.forEach { l ->
            val title = titles.getOrNull(groupOf.getValue(l)) ?: if (groups.isEmpty()) "" else "سرورهای دستی"
            val n = nameOf(l); val c = countryOf(n)
            list.put(JSONObject().put("id", idOf(l)).put("name", n).put("code", c?.code ?: "").put("fa", c?.fa ?: "").put("ms", pings[l] ?: -2L).put("sel", l == selected).put("g", title))
        }
        val s = JSONObject().put("ir", prefs.getBoolean("irDirect", true)).put("list", list).put("on", Vpn.active != null).put("busy", if (busy == CONNECTING) "" else busy).put("phase", if (busy == CONNECTING) "connecting" else Vpn.phase).put("err", error)
        web.evaluateJavascript("update($s)", null)
    }
    // نتیجه‌های پینگ دسته‌ای به صفحه فرستاده می‌شوند
    private var queued = false
    private fun pushSoon() { if (!queued) { queued = true; web.postDelayed({ queued = false; push() }, 500) } }
    private fun idle() { busy = ""; error = ""; push() }
    private fun fail(m: String) { busy = ""; error = m; push() }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // خطاها داخل خود برنامه در یک برگهٔ پایین صفحه نشان داده می‌شوند
    private fun alert(title: String, msg: String) =
        web.evaluateJavascript("showErr(${JSONObject().put("t", title).put("m", msg)})", null)

    inner class Bridge {
        @JavascriptInterface fun copyText(s: String) = runOnUiThread {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("CatalanV2", s))
        }
        private fun ui(f: () -> Unit) = runOnUiThread { f() }
        @JavascriptInterface fun speed() = ui { Speed.start(Vpn.active != null) { o -> runOnUiThread { if (shown) web.evaluateJavascript("sp($o)", null) } } }
        @JavascriptInterface fun speedStop() = Speed.stop()
        @JavascriptInterface fun ready() = ui { push(); auto(); showCrash() }
        @JavascriptInterface fun world() = assets.open("world50.json").bufferedReader().readText()
        @JavascriptInterface fun select(id: String) = ui {
            val l = byId(id) ?: return@ui
            selected = l; prefs.edit().putString("sel", l).apply()
            if (Vpn.active != null && Vpn.active != l) this@MainActivity.connect() else push()
        }
        @JavascriptInterface fun rename(id: String, name: String) = ui { byId(id)?.let { prefs.edit().putString("n$it", name).apply(); push() } }
        @JavascriptInterface fun remove(id: String) = ui { byId(id)?.let { if (Vpn.active == it) stop(); save(links - it) } }
        @JavascriptInterface fun irDirect(v: Boolean) = ui { prefs.edit().putBoolean("irDirect", v).apply(); reconnect(); push() }
        @JavascriptInterface fun apps() = appList()
        @JavascriptInterface fun bypass(pkg: String, v: Boolean) = ui {
            val set = prefs.getStringSet("bypass", emptySet())!!
            prefs.edit().putStringSet("bypass", if (v) set + pkg else set - pkg).apply()
        }
        @JavascriptInterface fun apply() = ui { reconnect() }
        @Suppress("DEPRECATION")
        @JavascriptInterface fun theme(light: Boolean) = ui {
            window.statusBarColor = if (light) 0xFFF6F5F8.toInt() else 0xFF0F0F12.toInt()
            // نوار ناوبری گوشی هم‌رنگ نوار پایین برنامه؛ آیکون تیرهٔ آن از اندروید ۸ ممکن است
            if (android.os.Build.VERSION.SDK_INT >= 26 || !light) window.navigationBarColor = if (light) 0xFFFFFFFF.toInt() else 0xFF18181D.toInt()
            window.decorView.systemUiVisibility = if (light) 0x2010 else 0
            web.setBackgroundColor(if (light) 0xFFF6F5F8.toInt() else 0xFF0F0F12.toInt())
        }
        @JavascriptInterface fun systemDark() = this@MainActivity.systemDark()
        // لرزش کوتاه بومی؛ تنظیم «لرزش لمسی» گوشی رعایت می‌شود
        @JavascriptInterface fun haptic(strong: Boolean) = ui {
            web.performHapticFeedback(if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.VIRTUAL_KEY)
        }
        @JavascriptInterface fun connect() = ui { error = ""; this@MainActivity.connect() }
        @JavascriptInterface fun disconnect() = ui { stop() }
        @JavascriptInterface fun dismiss() = ui { idle() }
        @JavascriptInterface fun best() = ui { this@MainActivity.best() }
        @JavascriptInterface fun removeDead() = ui { this@MainActivity.removeDead() }
        @JavascriptInterface fun ping() = ui { this@MainActivity.ping() }
        @JavascriptInterface fun refresh() = ui { this@MainActivity.refresh() }
        @JavascriptInterface fun exportFile() = ui { this@MainActivity.exportFile() }
        @JavascriptInterface fun exportClip() = ui { copy(links) }
        @JavascriptInterface fun copyServer(id: String) = ui { byId(id)?.let { copy(listOf(it)) } }
        @JavascriptInterface fun clip() = ui { fromClipboard() }
        @JavascriptInterface fun sub(u: String) = ui { addSub(u) }
        @JavascriptInterface fun subList() = JSONArray(subs().sorted()).toString()
        @JavascriptInterface fun removeSub(u: String) = ui { this@MainActivity.removeSub(u) }
        @JavascriptInterface fun battery() = ui {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { alert("تنظیمات باتری باز نشد", "از تنظیمات گوشی، بخش باتری را باز کنید") }
        }
        @JavascriptInterface fun system() = ui { startActivity(Intent("android.settings.VPN_SETTINGS")) }
        @JavascriptInterface fun scan() = ui {
            // مجوز دوربین فقط همین‌جا و با زدن دکمهٔ اسکن خواسته می‌شود
            if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) openScanner()
            else requestPermissions(arrayOf(android.Manifest.permission.CAMERA), 6)
        }
        @JavascriptInterface fun qrImage() = ui { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 5) }
        @JavascriptInterface fun file() = ui { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2) }
    }

    // مدت اتصال و مجموع مصرف از لحظهٔ اتصال
    private var lastRead: Traffic? = null
    private var lastReadAt = 0L
    private val tick = object : Runnable {
        override fun run() {
            if (Vpn.active != null) {
                val now = Traffic.of(this@MainActivity)
                val time = formatDuration((SystemClock.elapsedRealtime() - Vpn.since) / 1000)
                val at = SystemClock.elapsedRealtime()
                val prev = lastRead ?: now
                val gap = (at - lastReadAt).coerceAtLeast(1)
                val down = formatSpeed(((now.rx - prev.rx) * 1000 / gap).coerceAtLeast(0))
                val up = formatSpeed(((now.tx - prev.tx) * 1000 / gap).coerceAtLeast(0))
                lastRead = now; lastReadAt = at
                web.evaluateJavascript("stats('$time','${formatSize(now.rx - Vpn.start.rx)}','${formatSize(now.tx - Vpn.start.tx)}','$down','$up')", null)
            } else lastRead = null
            web.postDelayed(this, 1000)
        }
    }
    // هر بار ورود به اپ: اول آپدیت بی‌صدای اشتراک، بعد تست پینگ
    private var lastAuto = 0L
    private fun auto() {
        val now = SystemClock.elapsedRealtime()
        // تست خودکار رادیو را بیدار می‌کند: حداکثر هر ۱۰ دقیقه، و در حالت ذخیرهٔ باتری هیچ
        val saver = getSystemService(android.os.PowerManager::class.java).isPowerSaveMode
        if (lastAuto != 0L && (saver || now - lastAuto < 600_000)) return
        lastAuto = now
        if (subs().isEmpty()) ping() else if (!updating) refresh(silent = true)
    }
    override fun onRestart() { super.onRestart(); auto() }
    override fun onResume() {
        super.onResume()
        shown = true
        web.onResume()
        Vpn.changed = { e -> if (e != null) fail(e) else idle() }
        Vpn.phaseChanged = { push() }
        lastRead = null
        // نتیجهٔ اتصالی که وقتی صفحه بسته بود تمام شده
        if (busy == CONNECTING && !Vpn.pending) { busy = ""; error = Vpn.lastError ?: "" }
        push(); web.removeCallbacks(tick); web.post(tick)
    }
    override fun onPause() {
        shown = false
        web.removeCallbacks(tick)
        Speed.stop()
        web.evaluateJavascript("window.speedStopped&&speedStopped()", null)
        web.onPause()
        Vpn.changed = {}
        Vpn.phaseChanged = {}
        super.onPause()
    }
    override fun onDestroy() {
        jobs.forEach { it.cancel(false) }
        pool.shutdownNow()
        web.destroy()
        super.onDestroy()
    }
    @Deprecated("back") override fun onBackPressed() { web.evaluateJavascript("back()") { if (it != "true") finish() } }

    private fun idOf(l: String) = l.hashCode().toString()
    private fun byId(id: String) = links.firstOrNull { idOf(it) == id }

    // برنامه‌هایی که آیکون دارند، برای انتخاب استثناهای VPN
    private fun appList(): String {
        val pm = packageManager
        val chosen = prefs.getStringSet("bypass", emptySet())!!
        val out = JSONArray()
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != packageName }.distinctBy { it.first }
            .sortedWith(compareBy({ it.first !in chosen }, { it.second.lowercase() }))
            .forEach { out.put(JSONObject().put("p", it.first).put("n", it.second).put("on", it.first in chosen)) }
        return out.toString()
    }

    private val names = HashMap<String, String>()
    private fun nameOf(l: String) = prefs.getString("n$l", null)?.ifEmpty { null }
        ?: names.getOrPut(l) { runCatching { parse(l).name }.getOrDefault("?") }

    private fun subs() = prefs.getStringSet("subs", emptySet())!!
    private fun addSub(u: String) {
        if (!u.startsWith("https://")) return alert("لینک اشتراک نامعتبر", "لینک اشتراک باید با https شروع شود")
        prefs.edit().putStringSet("subs", subs() + u).apply(); refresh(true)
    }
    // سرورهای هر اشتراک جدا ذخیره می‌شوند تا با حذف آن، فقط همان‌ها پاک شوند
    private fun removeSub(u: String) {
        val rest = subs() - u
        val fromSubs = prefs.getStringSet("fromSubs", emptySet())!!
        val own = prefs.getStringSet("s$u", null) ?: if (rest.isEmpty()) fromSubs else null
        if (own == null) return alert("حذف اشتراک ممکن نیست", "اول یک بار اشتراک‌ها را به‌روزرسانی کنید")
        val gone = own - rest.flatMap { prefs.getStringSet("s$it", emptySet())!! }.toSet()
        if (Vpn.active in gone) stop()
        prefs.edit().putStringSet("subs", rest).putStringSet("fromSubs", fromSubs - gone).remove("s$u").apply()
        save(links.filter { it !in gone })
        toast("اشتراک حذف شد")
    }
    private fun refresh(adding: Boolean = false, silent: Boolean = false) {
        if (subs().isEmpty()) { ping(); return toast("اشتراکی ثبت نشده؛ فقط پینگ تست شد") }
        if (silent) updating = true else { busy = "در حال به‌روزرسانی اشتراک"; push() }
        val urls = subs()
        thread {
            var why: Throwable? = null
            val r = urls.associateWith { u -> runCatching { fetchSubscription(u).filter { runCatching { parse(it) }.isSuccess } }.onFailure { why = it }.getOrNull()?.takeIf { it.isNotEmpty() } }
            runOnUiThread {
                if (silent) updating = false else idle()
                // اشتراکی که حین دانلود حذف شده دوباره اضافه نشود
                val current = r.filterKeys { it in subs() }
                val bySub = current.mapNotNull { (u, l) -> l?.let { u to it } }.toMap()
                if (bySub.isEmpty()) { ping(); if (!silent) alert("به‌روزرسانی اشتراک ناموفق بود", why?.let { friendly(it) } ?: "سرور معتبری در آن نبود"); return@runOnUiThread }
                val old = prefs.getStringSet("fromSubs", emptySet())!!
                // سرورهای اشتراکی که دانلودش ناموفق بود دست‌نخورده می‌مانند
                val failed = current.keys - bySub.keys
                val kept = failed.flatMap { u -> prefs.getStringSet("s$u", null) ?: old }
                val got = (bySub.values.flatten() + kept).distinct()
                if (failed.isNotEmpty() && !silent) alert("بعضی اشتراک‌ها به‌روز نشدند", "${failed.size} اشتراک به‌روز نشد" + (why?.let { "\u0001" + it.message } ?: ""))
                val first = got.firstOrNull { it !in links }; val added = got.count { it !in links }; val removed = old.count { it !in got }
                prefs.edit().putStringSet("fromSubs", got.toSet()).apply()
                bySub.forEach { (u, l) -> prefs.edit().putStringSet("s$u", l.toSet()).apply() }
                val selName = selected?.let { nameOf(it) }
                // ترتیب قبلی (بر اساس پینگ) حفظ می‌شود و سرورهای جدید ته لیست می‌آیند
                val new = (links.filter { it !in old || it in got } + got).distinct()
                // اگر لینک سرور انتخابی عوض شده، سرور هم‌نامش انتخاب می‌ماند
                if (selected !in new) new.firstOrNull { nameOf(it) == selName }?.let { selected = it; prefs.edit().putString("sel", it).apply() }
                save(new)
                if (adding && first != null) showAdded(first)
                if (!silent || added + removed > 0) toast(if (added + removed == 0) "تغییر جدیدی وجود ندارد" else "$added سرور جدید، $removed حذف‌شده")
                ping()
            }
        }
    }
    private fun fromClipboard() {
        val t = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        if (t.isNullOrEmpty()) return alert("کلیپ‌بورد خالی است", "اول لینک کانفیگ را کپی کنید")
        fromText(t)
    }
    private fun fromText(t: String) { if (t.startsWith("http")) addSub(t) else import(t) }
    // تصویر بزرگ کوچک می‌شود تا حافظه پر نشود
    private fun readQrImage(uri: android.net.Uri) {
        thread {
            val text = runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
                o.inSampleSize = 1
                while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 2000) o.inSampleSize *= 2
                o.inJustDecodeBounds = false
                val b = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }!!
                val px = IntArray(b.width * b.height)
                b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, px))), mapOf(DecodeHintType.TRY_HARDER to true)).text
            }.getOrNull()
            runOnUiThread { if (text != null) fromText(text.trim()) else alert("QR پیدا نشد", "تصویر واضح‌تری انتخاب کنید") }
        }
    }
    private fun import(t: String) {
        val found = readLinks(t).distinctBy { serverKey(it) }
        if (found.isEmpty()) return alert("کانفیگ نامعتبر", "متنی که وارد شد لینک سرور قابل خواندنی ندارد")
        val have = links.associateBy { serverKey(it) }
        val new = found.filter { serverKey(it) !in have }
        save(links + new)
        toast(if (new.isEmpty()) "این سرورها از قبل وجود دارند" else "${new.size} سرور اضافه شد")
        showAdded(new.firstOrNull() ?: have.getValue(serverKey(found.first())))
        ping()
    }
    private fun exportText(list: List<String> = links) = list.joinToString("\n") { withName(it, nameOf(it)) }
    private fun copy(list: List<String>) {
        if (list.isEmpty()) return toast("سروری برای خروجی وجود ندارد")
        val clip = ClipData.newPlainText("CatalanV2", exportText(list))
        // لینک‌ها رمز سرور دارند؛ در پیش‌نمایش کلیپ‌بورد نشان داده نشوند
        if (android.os.Build.VERSION.SDK_INT >= 24) clip.description.extras =
            PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast("${list.size} سرور کپی شد")
    }
    private fun exportFile() {
        if (links.isEmpty()) return toast("سروری برای خروجی وجود ندارد")
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "catalan-servers.txt"), 4)
    }
    private fun writeExport(uri: Uri) {
        val text = exportText()
        thread {
            val r = runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
            runOnUiThread { if (r.isSuccess) toast("فایل ذخیره شد") else alert("خطای فایل", "ذخیرهٔ فایل ناموفق بود") }
        }
    }
    // سرور تازه انتخاب می‌شود (اگر VPN خاموش است) و صفحهٔ اتصال باز می‌شود
    private fun showAdded(l: String) {
        if (Vpn.active == null) { selected = l; prefs.edit().putString("sel", l).apply() }
        push(); web.evaluateJavascript("go('home')", null)
    }
    private fun save(new: List<String>) {
        links = new
        if (selected !in links) selected = links.firstOrNull()
        prefs.edit().putString("links", links.joinToString("\n")).putString("sel", selected).apply()
        push()
    }
    // پینگ آسان‌گیر: سرور کند یا شبکهٔ ناپایدار سه فرصت دارد، هر بار با یک آدرس دیگر
    private fun measure(l: String, stale: () -> Boolean = { false }): Long {
        val json = config(parse(l), false)
        var why: Throwable? = null
        for (url in PROBE_URLS) {
            if (stale()) break
            val r = runCatching { Libv2ray.measureOutboundDelay(json, url) }
            val ms = r.getOrDefault(-1L)
            if (ms >= 0) return ms
            why = r.exceptionOrNull() ?: why
        }
        why?.let { throw it }
        return -1L
    }
    // بعد از تمام شدن همهٔ پینگ‌ها: کمترین پینگ بالا، قطع‌ها پایین
    private fun ping() {
        if (isDestroyed) return
        val r = ++round
        jobs.forEach { it.cancel(false) }
        var left = links.size
        jobs = links.map { l -> pool.submit {
            val ms = runCatching { measure(l) { r != round } }.getOrDefault(-1L)
            runOnUiThread {
                if (r != round || isDestroyed) return@runOnUiThread
                pings[l] = ms
                if (--left == 0) save(links.sortedBy { pings[it]?.takeIf { p -> p >= 0 } ?: Long.MAX_VALUE }) else pushSoon()
            }
        } }
    }
    // اتصال بدون تست: پینگ ناموفق یا سرور کند جلوی وصل شدن را نمی‌گیرد
    private fun connect() {
        val i = VpnService.prepare(this)
        if (i != null) return startActivityForResult(i, 1)
        val l = selected ?: return
        busy = CONNECTING; error = ""; push()
        start(l)
    }
    private fun best() {
        val l = links.filter { (pings[it] ?: -1L) >= 0 }.minByOrNull { pings.getValue(it) }
            ?: return toast("اول تست پینگ را اجرا کنید")
        selected = l; prefs.edit().putString("sel", l).apply()
        connect()
    }
    // سرور متصل هیچ‌وقت حذف نمی‌شود؛ اگر هیچ سروری جواب نداده، احتمالاً مشکل از اینترنت است
    private fun removeDead() {
        if (links.none { (pings[it] ?: -1L) >= 0 }) return alert("حذف ممکن نیست", "هیچ سروری پاسخ نداده است. اینترنت را بررسی کنید و دوباره تست پینگ بگیرید")
        val dead = links.filter { pings[it] == -1L && it != Vpn.active }.toSet()
        if (dead.isEmpty()) return toast("سرور بی‌پاسخی پیدا نشد")
        save(links.filter { it !in dead })
        toast("${dead.size} سرور حذف شد")
    }
    private fun reconnect() { if (Vpn.active != null) connect() }
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == 7) {
            data?.getStringExtra("qr")?.let { fromText(it.trim()) }
            data?.getStringExtra("err")?.let { alert("دوربین باز نشد", "برنامه‌های دیگرِ دوربین را ببندید و دوباره تلاش کنید\u0001$it") }
            return
        }
        if (res != RESULT_OK) {
            if (req == 1) fail("برای اتصال باید مجوز VPN را تأیید کنید")
            return
        }
        if (req == 1) return connect()
        val uri = data?.data ?: return
        if (req == 4) return writeExport(uri)
        if (req == 5) return readQrImage(uri)
        thread {
            val text = runCatching {
                contentResolver.openInputStream(uri)!!.bufferedReader().use { r ->
                    val buf = CharArray(1 shl 20); var n = 0
                    while (n < buf.size) { val k = r.read(buf, n, buf.size - n); if (k < 0) break; n += k }
                    String(buf, 0, n)
                }
            }
            runOnUiThread { text.onSuccess { import(it) }.onFailure { alert("خطای فایل", "خواندن فایل ناموفق بود") } }
        }
    }
    private fun start(link: String) {
        Vpn.pending = true
        val i = Intent(this, Vpn::class.java).putExtra("link", link)
        runCatching { startService(i) }.onFailure { Vpn.pending = false; fail("سرویس اجرا نشد") }
    }
    private fun stop() { runCatching { startService(Intent(this, Vpn::class.java).setAction(Vpn.STOP)) } }

    private companion object { var crashWatched = false; const val CONNECTING = "در حال اتصال"; val PROBE_URLS = listOf("https://www.gstatic.com/generate_204", "https://cp.cloudflare.com/generate_204", "https://www.google.com/generate_204") }
}
