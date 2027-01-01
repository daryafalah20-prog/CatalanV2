package ir.catalan.v2
import android.net.Uri
import android.util.Base64
import org.json.JSONObject

// نام فعلی (حتی اگر کاربر عوضش کرده) داخل لینک خروجی گذاشته می‌شود
fun withName(link: String, name: String): String {
    if (!link.startsWith("vmess://")) return link.substringBefore('#') + "#" + Uri.encode(name)
    val json = JSONObject(b64(link.substring(8))).put("ps", name).toString()
    return "vmess://" + Base64.encodeToString(json.toByteArray(), Base64.NO_WRAP)
}

// لینک‌های معتبر از متن ساده یا Base64
fun readLinks(text: String): List<String> {
    val plain = if ("://" in text) text else runCatching { b64(text.filterNot { it.isWhitespace() }) }.getOrDefault("")
    return plain.removePrefix("\uFEFF").lines().map { it.trim() }.filter { runCatching { parse(it) }.isSuccess }
}

// دو لینک با تنظیمات یکسان، حتی با نام متفاوت، یک سرور حساب می‌شوند
fun serverKey(link: String) = runCatching { parse(link).outbound.toString() }.getOrDefault(link)
