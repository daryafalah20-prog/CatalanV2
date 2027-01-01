package ir.catalan.v2
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

// دکمهٔ VPN در پنل تنظیمات سریع (کنار حالت هواپیما)
class VpnTile : TileService() {
    override fun onStartListening() { Vpn.tileChanged = { draw() }; draw() }
    override fun onStopListening() { Vpn.tileChanged = {} }

    private fun draw() {
        val t = qsTile ?: return
        t.state = if (Vpn.active != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "CatalanV2"
        t.updateTile()
    }

    override fun onClick() {
        if (Vpn.active != null) {
            runCatching { startService(Intent(this, Vpn::class.java).setAction(Vpn.STOP)) }
            return
        }
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        val links = prefs.getString("links", "")!!.lines().filter { it.isNotBlank() }
        val link = prefs.getString("sel", null)?.takeIf { it in links } ?: links.firstOrNull()
        // بدون سرور یا بدون مجوز VPN باید اول اپ باز شود
        if (link == null || VpnService.prepare(this) != null) return openApp()
        // اگر اندروید اجازهٔ شروع از پس‌زمینه ندهد، خود اپ باز می‌شود
        runCatching { startService(Intent(this, Vpn::class.java).putExtra("link", link)) }.onFailure { openApp() }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openApp() {
        Toast.makeText(this, "اول یک بار از داخل اپ وصل شوید", Toast.LENGTH_LONG).show()
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        else startActivityAndCollapse(i)
    }
}
