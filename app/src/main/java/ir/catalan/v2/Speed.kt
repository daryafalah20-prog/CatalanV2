package ir.catalan.v2
import org.json.JSONObject
import java.net.*
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

// تست سرعت با سرورهای Cloudflare؛ وقتی VPN وصل است از داخل هسته رد می‌شود
object Speed {
    val pass: String = java.util.UUID.randomUUID().toString()
    @Volatile private var run = 0
    fun stop() { run++ }

    // ورودی محلیِ رمزدار هسته؛ برای تست سرعت و دریافت اشتراک از داخل تونل
    fun proxy(): Proxy {
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication() = PasswordAuthentication("c", pass.toCharArray())
        })
        return Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 10818))
    }

    fun start(vpn: Boolean, emit: (JSONObject) -> Unit) {
        val id = ++run
        val proxy = if (vpn) proxy() else Proxy.NO_PROXY
        fun open(path: String) = (URL("https://speed.cloudflare.com/$path").openConnection(proxy) as HttpURLConnection)
            .apply { connectTimeout = 8000; readTimeout = 8000 }
        fun send(o: JSONObject) { if (id == run) emit(o.put("vpn", vpn)) }
        thread {
            try {
                val info = open("cdn-cgi/trace").inputStream.bufferedReader().readLines().associate { it.substringBefore('=') to it.substringAfter('=') }
                send(JSONObject().put("ph", "info").put("ip", info["ip"]).put("loc", info["loc"]).put("colo", info["colo"]))
                val times = (1..6).map {
                    val t = System.nanoTime()
                    open("__down?bytes=0").inputStream.use { s -> s.readBytes() }
                    (System.nanoTime() - t) / 1e6
                }.drop(1)
                send(JSONObject().put("ph", "ping").put("ping", times.sorted()[times.size / 2].toInt())
                    .put("jit", times.zipWithNext { a, b -> Math.abs(a - b) }.average().toInt()))
                var total = 0L
                for (ph in listOf("down", "up")) {
                    if (id != run) return@thread
                    val bytes = AtomicLong()
                    val begin = System.nanoTime()
                    val end = begin + 8_000_000_000L
                    fun alive() = id == run && System.nanoTime() < end
                    val workers = (1..3).map { thread {
                        val buf = ByteArray(16384)
                        runCatching {
                            while (alive()) {
                                if (ph == "down") open("__down?bytes=10000000").inputStream.use { s ->
                                    while (alive()) { val n = s.read(buf); if (n < 0) break; bytes.addAndGet(n.toLong()) }
                                } else open("__up").run {
                                    doOutput = true; setFixedLengthStreamingMode(262144)
                                    outputStream.use { o -> repeat(16) { o.write(buf); bytes.addAndGet(buf.size.toLong()) } }
                                    inputStream.use { it.readBytes() }
                                }
                            }
                        }
                    } }
                    var last = 0L; var lastT = begin; var v = 0.0
                    while (alive()) {
                        Thread.sleep(250)
                        val now = System.nanoTime(); val b = bytes.get()
                        val inst = (b - last) * 8e3 / (now - lastT)
                        v = if (v == 0.0) inst else v * .65 + inst * .35
                        last = b; lastT = now
                        send(JSONObject().put("ph", ph).put("v", v).put("p", ((now - begin) / 8e9).coerceAtMost(1.0)).put("mb", (total + b) / 1048576.0))
                    }
                    val avg = bytes.get() * 8e3 / (System.nanoTime() - begin)
                    workers.forEach { it.join(9000) }
                    if (bytes.get() == 0L) error("no data")
                    total += bytes.get()
                    send(JSONObject().put("ph", ph + "Done").put("v", avg).put("mb", total / 1048576.0))
                }
                send(JSONObject().put("ph", "done"))
            } catch (e: Exception) { send(JSONObject().put("ph", "err")) }
        }
    }
}
