package tw.local.subtitle

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/** 透明頁：檢查權限 → 取得聲音擷取授權 → 啟動字幕服務（主畫面按鈕與快速設定圖塊共用） */
class StartActivity : Activity() {
    private val REQ_CAP = 11
    private val REQ_PERM = 12

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.PLAY && Shell.ready()) {
            // Shizuku 加強模式：先自動補齊權限、免除每次的擷取確認視窗
            App.bg { ShizukuBoost.grantAll(); App.ui { proceed() } }
        } else proceed()
    }

    private fun proceed() {
        if (!Overlay.canDraw(this)) {
            Toast.makeText(this, "請允許「顯示在其他應用程式上層」後再按開始", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            finish(); return
        }
        val need = mutableListOf<String>()
        if (Prefs.source == "audio" && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), REQ_PERM); return }
        askCapture()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (Prefs.source == "audio" && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "需要「錄音」權限才能擷取影片聲音（只擷取播放中的聲音，不錄麥克風）", Toast.LENGTH_LONG).show()
            finish(); return
        }
        askCapture()
    }

    private fun askCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val i = if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                else mpm.createScreenCaptureIntent()
        runCatching { startActivityForResult(i, REQ_CAP) }.onFailure { finish() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, code: Int, data: Intent?) {
        super.onActivityResult(req, code, data)
        if (req == REQ_CAP) {
            if (code == RESULT_OK && data != null) {
                CaptionService.start(this, code, data)
                Toast.makeText(this, "字幕已開始，切到影片 App 播放即可", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
