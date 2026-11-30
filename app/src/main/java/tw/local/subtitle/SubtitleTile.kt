package tw.local.subtitle

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** 下拉快速設定的「繁中字幕」開關：看影片時不用回 App */
class SubtitleTile : TileService() {
    override fun onStartListening() { update() }

    private fun update() {
        val t = qsTile ?: return
        t.state = if (CaptionService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = getString(R.string.tile_name)
        t.updateTile()
    }

    override fun onClick() {
        if (CaptionService.running || CaptionService.alive) { CaptionService.toggle(this); App.ui(500) { update() }; return }
        val i = Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}
