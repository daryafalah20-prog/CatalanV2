package ir.catalan.v2
import java.net.URL

// اگر VPN وصل است اشتراک از داخل تونل گرفته می‌شود و اگر نشد، مستقیم
fun fetchSubscription(u: String): List<String> {
    fun get(proxy: java.net.Proxy): String {
        val c = URL(u).openConnection(proxy)
        c.connectTimeout = 10000; c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "CatalanV2/1.9 (Android)")
        val code = (c as java.net.HttpURLConnection).responseCode
        if (code !in 200..299) error("خطای HTTP $code")
        return c.getInputStream().bufferedReader().readText()
    }
    val raw = if (Vpn.active != null) runCatching { get(Speed.proxy()) }.getOrElse { get(java.net.Proxy.NO_PROXY) }
        else get(java.net.Proxy.NO_PROXY)
    return (if ("://" in raw) raw else b64(raw)).lines().map { it.trim() }.filter { it.isNotEmpty() }
}
