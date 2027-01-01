package ir.catalan.v2
import android.content.Context
import android.net.TrafficStats
import java.util.Locale

// مصرف داده‌ی خود برنامه و نمایش خوانای آن
data class Traffic(val rx: Long, val tx: Long) {
    companion object {
        fun of(c: Context) = c.applicationInfo.uid.let { Traffic(TrafficStats.getUidRxBytes(it), TrafficStats.getUidTxBytes(it)) }
    }
}

// مثل 5 B/s و 1.3 KB/s
fun formatSpeed(b: Long) = when {
    b < 1024 -> "%d B/s".format(Locale.US, b)
    b < 1L shl 20 -> "%.1f KB/s".format(Locale.US, b / 1024.0)
    else -> "%.1f MB/s".format(Locale.US, b / 1048576.0)
}

fun formatSize(b: Long) = when {
    b < 1L shl 20 -> "%d KB".format(Locale.US, b / 1024)
    b < 1L shl 30 -> "%.1f MB".format(Locale.US, b / 1048576.0)
    else -> "%.2f GB".format(Locale.US, b / 1073741824.0)
}

fun formatDuration(seconds: Long) = "%02d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60)
