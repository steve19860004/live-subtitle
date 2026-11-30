package tw.local.subtitle

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.service.quicksettings.TileService
import android.content.ComponentName

/** 前景服務：擷取「其他 App 正在播放的聲音」→ 交給字幕引擎 → 懸浮字幕 */
class CaptionService : Service() {
    companion object {
        @Volatile var running = false
            private set
        const val ACTION_STOP = "stop"

        fun start(ctx: Context, code: Int, data: Intent) {
            val i = Intent(ctx, CaptionService::class.java).putExtra("code", code).putExtra("data", data)
            ctx.startForegroundService(i)
        }
        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, CaptionService::class.java).setAction(ACTION_STOP))
        }
    }

    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var engine: Engine? = null
    @Volatile private var loop = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { shutdown(); return START_NOT_STICKY }
        // 加上「麥克風」類型：背景時語音服務才拿得到錄音權限（否則會回「缺少權限」）
        val withMic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        runCatching { startForeground(1, notif(), withMic) }
            .onFailure { startForeground(1, notif(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) }
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra("data", Intent::class.java) else intent?.getParcelableExtra("data")
        if (code != Activity.RESULT_OK || data == null) { shutdown(); return START_NOT_STICKY }
        val old = projection
        if (running || old != null) { stopCapture(); projection = null }
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val mp = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("無法取得擷取授權")
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { App.ui { if (projection === mp) shutdown() } }
            }, App.main)
            projection = mp
            runCatching { old?.stop() }
            startCapture(mp)
            running = true
            refreshTile()
        } catch (e: Throwable) {
            Overlay.show(this); Overlay.notice("啟動失敗：${e.message}")
            App.ui(4000) { shutdown() }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(mp: MediaProjection) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw IllegalStateException("缺少錄音權限")
        val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(Engine.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val min = AudioRecord.getMinBufferSize(Engine.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, 3200) * 4)
            .setAudioPlaybackCaptureConfig(cfg).build()
        if (r.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("音訊擷取初始化失敗")
        record = r
        Overlay.show(this)
        val e: Engine = if (Prefs.engine == "gemini") GeminiEngine() else OfflineEngine(this) { msg -> switchToGemini(msg) }
        engine = e
        e.start()
        r.startRecording()
        loop = true
        Thread {
            val b = ByteArray(3200) // 100ms
            var zeroMs = 0
            while (loop) {
                val n = r.read(b, 0, b.size)
                if (n <= 0) { Thread.sleep(20); continue }
                // 長時間完全無訊號：可能影片暫停，或該 App 禁止擷取聲音
                var allZero = true
                for (k in 0 until n) if (b[k].toInt() != 0) { allZero = false; break }
                zeroMs = if (allZero) zeroMs + 100 else 0
                if (zeroMs == 15_000) Overlay.notice("沒收到聲音：影片暫停中，或此 App 禁止擷取聲音")
                engine?.feed(b, n)
            }
        }.apply { isDaemon = true; name = "capture"; start() }
    }

    /** 免費模式不能用時，這次改用 Gemini（不改使用者設定） */
    private fun switchToGemini(msg: String) = App.ui {
        if (!loop) return@ui
        val old = engine
        val g = GeminiEngine()
        engine = g
        runCatching { old?.stop() }
        g.start()
        Overlay.notice(msg)
    }

    private fun stopCapture() {
        loop = false
        runCatching { record?.stop() }; runCatching { record?.release() }; record = null
        runCatching { engine?.stop() }; engine = null
    }

    private fun shutdown() {
        stopCapture()
        runCatching { projection?.stop() }; projection = null
        Overlay.hide()
        running = false
        refreshTile()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { if (running) shutdown(); super.onDestroy() }

    private fun refreshTile() = runCatching {
        BubbleService.refresh()
        TileService.requestListeningState(this, ComponentName(this, SubtitleTile::class.java))
    }

    private fun notif(): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val mode = if (Prefs.engine == "gemini") "Gemini" else "免費離線"
        return Notification.Builder(this, App.CH)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("繁中字幕執行中")
            .setContentText("${Prefs.langLabel()} → 繁體中文｜$mode 模式")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "停止字幕", stop).build())
            .setOngoing(true)
            .build()
    }
}
