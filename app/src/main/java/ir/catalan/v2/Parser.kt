package ir.catalan.v2
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

data class Server(val name: String, val outbound: JSONObject)

fun b64(s: String) = String(Base64.decode(s.trim().replace('-', '+').replace('_', '/'), Base64.DEFAULT))
private fun obj(vararg p: Pair<String, Any>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }
private fun arr(vararg a: Any) = JSONArray().apply { a.forEach { put(it) } }

private fun stream(q: (String) -> String?): JSONObject {
    val net = q("type") ?: "tcp"
    val sec = q("security") ?: "none"
    require(net in listOf("tcp", "raw", "ws", "grpc", "xhttp", "httpupgrade")) { "انتقال $net پشتیبانی نمی‌شود" }
    val header = q("headerType") ?: "none"
    val s = obj("network" to net, "security" to sec)
    if (net == "ws") s.put("wsSettings", obj("path" to (q("path") ?: "/"), "host" to (q("host") ?: "")))
    if (net == "grpc") s.put("grpcSettings", obj("serviceName" to (q("serviceName") ?: ""),
        "authority" to (q("authority") ?: ""), "multiMode" to (q("mode") == "multi")))
    if (net == "xhttp") s.put("xhttpSettings", obj("path" to (q("path") ?: "/"), "host" to (q("host") ?: ""), "mode" to (q("mode") ?: "auto")))
    if (net == "httpupgrade") s.put("httpupgradeSettings", obj("path" to (q("path") ?: "/"), "host" to (q("host") ?: "")))
    if ((net == "tcp" || net == "raw") && header == "http") s.put("tcpSettings", obj("header" to obj("type" to "http",
        "request" to obj("path" to arr(q("path") ?: "/"), "headers" to obj("Host" to arr(q("host") ?: ""))))))
    // تنظیمات اضافهٔ xhttp که داخل لینک است نباید دور ریخته شود
    q("extra")?.let { x -> runCatching { JSONObject(x) }.getOrNull()?.let { s.optJSONObject("xhttpSettings")?.put("extra", it) } }
    val sni = q("sni") ?: q("host") ?: ""
    if (sec == "tls") s.put("tlsSettings", obj("serverName" to sni, "fingerprint" to (q("fp") ?: "chrome")))
    q("alpn")?.takeIf { it.isNotEmpty() }?.let { a -> s.optJSONObject("tlsSettings")?.put("alpn", JSONArray(a.split(","))) }
    if (sec == "reality") s.put("realitySettings", obj("serverName" to sni, "fingerprint" to (q("fp") ?: "chrome"),
        "publicKey" to (q("pbk") ?: ""), "shortId" to (q("sid") ?: ""), "spiderX" to (q("spx") ?: "")))
    q("pqv")?.takeIf { it.isNotEmpty() }?.let { s.optJSONObject("realitySettings")?.put("mldsa65Verify", it) }
    return s
}

fun parse(link: String): Server {
    if (link.startsWith("vmess://")) {
        val j = JSONObject(b64(link.substring(8)))
        fun g(k: String) = j.optString(k).ifEmpty { null }
        val m = mapOf("type" to g("net"), "security" to g("tls"), "path" to g("path"), "host" to g("host"),
            "sni" to g("sni"), "serviceName" to g("path"), "headerType" to g("type").takeIf { g("net") != "grpc" }, "mode" to g("type"), "authority" to g("host").takeIf { g("net") == "grpc" }, "alpn" to g("alpn"), "fp" to g("fp"))
        val hop = obj("address" to j.getString("add"), "port" to j.getString("port").toInt(),
            "id" to j.getString("id"), "security" to (g("scy") ?: "auto"))
        return Server(g("ps") ?: j.getString("add"), obj("protocol" to "vmess", "settings" to hop, "streamSettings" to stream { m[it] }))
    }
    val name = Uri.decode(link.substringAfter('#', ""))
    var body = link.substringBefore('#')
    if (body.startsWith("ss://") && '@' !in body) body = "ss://" + b64(body.substring(5).substringBefore('?'))
    val u = Uri.parse(body)
    val info = requireNotNull(u.encodedUserInfo) { "لینک ناقص است" }
    val host = requireNotNull(u.host) { "آدرس سرور ندارد" }
    require(u.port > 0) { "پورت ندارد" }
    val hop = obj("address" to host, "port" to u.port)
    val title = name.ifEmpty { host }
    return when (u.scheme) {
        "vless" -> {
            hop.put("id", Uri.decode(info)).put("encryption", u.getQueryParameter("encryption") ?: "none").put("flow", u.getQueryParameter("flow") ?: "")
            Server(title, obj("protocol" to "vless", "settings" to hop, "streamSettings" to stream { u.getQueryParameter(it) }))
        }
        "trojan" -> {
            hop.put("password", Uri.decode(info))
            Server(title, obj("protocol" to "trojan", "settings" to hop,
                "streamSettings" to stream { u.getQueryParameter(it) ?: if (it == "security") "tls" else null }))
        }
        "ss" -> {
            require(u.getQueryParameter("plugin") == null) { "پلاگین پشتیبانی نمی‌شود" }
            val d = Uri.decode(info).let { if (':' in it) it else b64(it) }
            hop.put("method", d.substringBefore(':')).put("password", d.substringAfter(':'))
            Server(title, obj("protocol" to "shadowsocks", "settings" to hop))
        }
        else -> error("پروتکل ناشناخته")
    }
}

fun config(s: Server, tun: Boolean, irDirect: Boolean = false): String {
    val c = obj("log" to obj("loglevel" to "warning"), "outbounds" to arr(s.outbound))
    if (tun) {
        s.outbound.put("tag", "proxy")
        c.put("outbounds", arr(s.outbound, obj("protocol" to "dns", "tag" to "dns-out"), obj("protocol" to "freedom", "tag" to "direct"), obj("protocol" to "blackhole", "tag" to "block")))
        c.put("dns", obj("servers" to arr("https://1.1.1.1/dns-query", "tcp://8.8.8.8"), "queryStrategy" to "UseIPv4"))
        val rules = arr(obj("type" to "field", "port" to "53", "outboundTag" to "dns-out"),
            // شبکهٔ محلی (مودم، پرینتر و ...) از تونل رد نمی‌شود
            obj("type" to "field", "outboundTag" to "direct", "ip" to arr("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
                "127.0.0.0/8", "169.254.0.0/16", "fc00::/7", "fe80::/10")))
        if (irDirect) rules.put(obj("type" to "field", "outboundTag" to "direct", "domain" to arr("domain:ir", "domain:xn--mgba3a4f16a")))
        // QUIC روی بیشتر سرورها بسیار کند است؛ بسته می‌شود تا برنامه‌ها سراغ TCP بروند
        rules.put(obj("type" to "field", "network" to "udp", "port" to "443", "outboundTag" to "block"))
        // سرورِ بدون IPv6 باعث معطلی می‌شود؛ زود رد می‌شود تا IPv4 استفاده شود
        rules.put(obj("type" to "field", "ip" to arr("::/0"), "outboundTag" to "block"))
        c.put("routing", obj("rules" to rules))
    }
    if (tun) c.put("inbounds", arr(obj("tag" to "tun", "protocol" to "tun", "settings" to obj("name" to "xray0", "MTU" to 1500),
        "sniffing" to obj("enabled" to true, "destOverride" to arr("http", "tls", "quic"))),
        // ورودی محلیِ رمزدار فقط برای تست سرعت خود اپ
        obj("tag" to "speed", "listen" to "127.0.0.1", "port" to 10818, "protocol" to "socks",
            "settings" to obj("auth" to "password", "accounts" to arr(obj("user" to "c", "pass" to Speed.pass))))))
    return c.toString()
}
