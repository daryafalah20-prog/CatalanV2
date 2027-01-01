package ir.catalan.v2

// خطاهای فنی به پیام فارسیِ قابل فهم تبدیل می‌شوند؛ خطای ناشناخته با همان متن اصلی می‌ماند
fun friendly(e: Throwable?): String {
    val m = e?.message.orEmpty()
    fun has(vararg k: String) = k.any { m.contains(it, true) }
    // پیام‌های فارسیِ خود برنامه همان‌طور می‌مانند
    if (m.any { it in '\u0600'..'\u06FF' }) return m
    val text = when {
        e is java.net.UnknownHostException || has("no such host") -> "آدرس سرور پیدا نشد. اینترنت و آدرس را بررسی کنید"
        e is java.net.SocketTimeoutException || has("timeout", "deadline exceeded") -> "پاسخی در زمان مقرر نرسید"
        e is javax.net.ssl.SSLException || has("x509", "certificate", "tls:") -> "خطای امنیتی TLS. گواهی، SNI یا ساعت گوشی را بررسی کنید"
        has("connection refused") -> "سرور اتصال را رد کرد"
        has("network is unreachable") -> "اینترنت در دسترس نیست"
        else -> "خطای ناشناخته در اتصال"
    }
    // متن فنی بعد از \u0001 می‌آید تا صفحه آن را در «جزئیات فنی» نشان دهد
    val detail = m.ifEmpty { e?.javaClass?.simpleName.orEmpty() }
    return if (detail.isEmpty()) text else "$text\u0001$detail"
}
