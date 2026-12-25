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
        /** 字幕正在顯示 */
        @Volatile var running = false
            private set
        /** 已取得擷取授權（含暫停中）：繼續時不用再按確認 */
        @Volatile var alive = false
            private set
        const val ACTION_STOP = "stop"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_PICK = "pick_region"
        const val ACTION_CHECK = "check"
        /** 已經幾秒沒有收到任何聲音（0＝有聲音） */
        @Volatile var quietSec = 0
            private set
        /** 這次開字幕後有沒有收到過聲音 */
        @Volatile var heard = false
            private set

        /** 一直沒聲音時的白話說明（給字幕、通知、主畫面共用）；正常時回 null */
        fun quietHint(ctx: Context): String? {
            if (!running || Prefs.source != "audio" || quietSec < 15) return null
            val only = Prefs.str(Prefs.ONLY_PKG)
            if (only.isNotEmpty()) {
                val name = runCatching { ctx.packageManager.run { getApplicationLabel(getApplicationInfo(only, 0)).toString() } }.getOrDefault(only)
                return "沒聲音：現在只聽「$name」。看別的 App 要到 ③ 改成全部 App"
            }
            return if (heard) "沒收到聲音：影片暫停了嗎？"
                   else "還沒收到聲音：請播放影片；Netflix 等 App 會禁止擷取，換 YouTube 試試"
        }
        const val KEEP = "keep_projection"

        fun keep() = Prefs.bool(KEEP, true)
        private fun send(ctx: Context, a: String) = ctx.startService(Intent(ctx, CaptionService::class.java).setAction(a))
        fun pause(ctx: Context) = send(ctx, ACTION_PAUSE)
        fun resume(ctx: Context) = send(ctx, ACTION_RESUME)

        /** 啟動時的設定（字幕來源／語言／引擎）；設定改了就要整個重開才會套用 */
        fun sig() = "${Prefs.source}|${Prefs.lang}|${Prefs.engine}|${Prefs.str(Prefs.ONLY_PKG)}"
        @Volatile var startedSig = ""
            private set

        /** 懸浮按鈕／圖塊共用：開 ↔ 關 */
        fun toggle(ctx: Context) {
            if (alive && !running && startedSig != sig()) {
                // 暫停中改了設定：直接用新設定重開（舊的擷取授權不能換模式沿用）
                stop(ctx)
                App.ui(700) { ctx.startActivity(Intent(ctx, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return
            }
            when {
                running && keep() -> pause(ctx)
                running -> stop(ctx)
                alive -> resume(ctx)
                else -> ctx.startActivity(Intent(ctx, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }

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
    @Volatile private var paused = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); return START_NOT_STICKY }
            ACTION_PAUSE -> { if (alive) setPaused(true); return START_NOT_STICKY }
            ACTION_RESUME -> { if (alive) setPaused(false) else stopSelf(); return START_NOT_STICKY }
            ACTION_PICK -> { RegionPicker.show(this); return START_NOT_STICKY }
        }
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
            paused = false
            Transcript.begin()
            startedSig = sig()
            BubbleService.start(this) // 「字」跟著字幕出現（完全停止時會自動關掉）
            if (Prefs.source == "screen") startScreen(mp) else startCapture(mp)
            running = true; alive = true
            refreshTile()
        } catch (e: Throwable) {
            Overlay.show(this); Overlay.notice("啟動失敗：${e.message}")
            App.ui(4000) { shutdown() }
        }
        return START_NOT_STICKY
    }

    private var screen: ScreenReader? = null

    /** 讀畫面字幕模式：不擷取聲音，改讀畫面上的原字幕 */
    private val statusTick = object : Runnable {
        override fun run() {
            if (screen == null) return
            runCatching { getSystemService(android.app.NotificationManager::class.java).notify(1, notif()) }
            App.main.postDelayed(this, 3000)
        }
    }

    private fun startScreen(mp: MediaProjection) {
        Overlay.show(this)
        screen = ScreenReader(this, mp).also { it.start() }
        App.main.removeCallbacks(statusTick); App.main.postDelayed(statusTick, 3000)
        App.ui(600) { Overlay.notice("讀畫面字幕中：請把這行字幕拖到不會蓋住原字幕的地方") }
    }

    private fun startCapture(mp: MediaProjection) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw IllegalStateException("缺少錄音權限")
        val b = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
        // 只聽指定 App：例如同時開音樂和影集，只翻譯其中一個
        val only = Prefs.str(Prefs.ONLY_PKG)
        if (only.isNotEmpty()) {
            runCatching { packageManager.getApplicationInfo(only, 0).uid }
                .onSuccess { b.addMatchingUid(it) }
                .onFailure { Overlay.notice("找不到指定的 App，改成聽全部聲音") }
        }
        val cfg = b.build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(Engine.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val min = AudioRecord.getMinBufferSize(Engine.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, 3200) * 4)
            .setAudioPlaybackCaptureConfig(cfg).build()
        if (r.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("音訊擷取初始化失敗")
        record = r
        Overlay.show(this)
        val e: Engine = when {
            Prefs.engine == "gemini" -> GeminiEngine()
            Prefs.needWhisper -> WhisperEngine()
            else -> SenseVoiceEngine()
        }
        engine = e
        e.start()
        r.startRecording()
        loop = true
        Thread {
            val b = ByteArray(3200) // 100ms
            var zeroMs = 0
            quietSec = 0; heard = false
            while (loop) {
                val n = r.read(b, 0, b.size)
                if (n <= 0) { Thread.sleep(20); continue }
                // 長時間完全無訊號：可能影片暫停，或該 App 禁止擷取聲音
                var allZero = true
                for (k in 0 until n) if (b[k].toInt() != 0) { allZero = false; break }
                if (allZero && !paused) zeroMs += n / 32 else zeroMs = 0
                if (!allZero) heard = true
                val was = quietSec; quietSec = zeroMs / 1000
                // 15 秒沒聲音提醒一次，1 分鐘再提醒一次；通知和主畫面會一直顯示到有聲音為止
                if (quietSec != was && (quietSec == 15 || quietSec == 60)) { quietHint(this@CaptionService)?.let { Overlay.notice(it.substringBefore('；').substringBefore('。')) }; renotify() }
                if (was >= 15 && quietSec == 0) renotify()
                if (!paused) engine?.feed(b, n)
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

    /** 暫停：保留擷取授權與已載入的辨識模型，只停止餵聲音、收起字幕；繼續時瞬間恢復 */
    private fun setPaused(p: Boolean) {
        paused = p
        screen?.paused = p
        running = !p
        if (p) Overlay.hide() else { Overlay.show(this); Overlay.notice("字幕繼續") }
        runCatching { getSystemService(android.app.NotificationManager::class.java).notify(1, notif()) }
        refreshTile()
    }

    private fun renotify() = App.ui {
        if (alive) runCatching { getSystemService(android.app.NotificationManager::class.java).notify(1, notif()) }
    }

    private fun stopCapture() {
        loop = false; quietSec = 0
        runCatching { record?.stop() }; runCatching { record?.release() }; record = null
        runCatching { engine?.stop() }; engine = null
        runCatching { screen?.stop() }; screen = null
        App.main.removeCallbacks(statusTick)
    }

    private fun shutdown() {
        stopCapture()
        Transcript.end()
        runCatching { projection?.stop() }; projection = null
        Overlay.hide()
        running = false; alive = false; paused = false
        refreshTile()
        if (BubbleService.autoHide()) BubbleService.stop(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { if (running) shutdown(); super.onDestroy() }

    private fun refreshTile() = runCatching {
        BubbleService.refresh()
        TileService.requestListeningState(this, ComponentName(this, SubtitleTile::class.java))
    }

    /**
     * Android 15 分享畫面時會把通知內容換成「公開版」（預設是空的，按鈕會不見）：公開版也放一樣的內容。
     * 兩份要各自建立：Builder.build() 回傳的是同一個物件，指到自己會無限循環當機。
     */
    private fun notif(): Notification = buildNotif().also { it.publicVersion = buildNotif() }

    private fun buildNotif(): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val check = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java).setAction(ACTION_CHECK)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val mode = when {
            Prefs.source == "screen" -> "讀畫面字幕"
            Prefs.engine == "gemini" -> "Gemini"
            Prefs.needWhisper -> "免費離線（多語言）"
            else -> "免費離線"
        }
        val b = Notification.Builder(this, App.CH)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(if (!paused) "繁中字幕執行中" else if (BuildConfig.PLAY) "繁中字幕已暫停（點「繼續」或快速設定開關）" else "繁中字幕已暫停（點懸浮按鈕「字」繼續）")
            .setContentText(screen?.status ?: quietHint(this) ?: "${Prefs.langLabel()} → 繁體中文｜$mode 模式")
            .setStyle(Notification.BigTextStyle().bigText(screen?.status?.let { "${Prefs.langLabel()} → 繁中｜$mode\n$it" } ?: quietHint(this) ?: "${Prefs.langLabel()} → 繁體中文｜$mode 模式"))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "完全停止", stop).build())
            .apply { if (Transcript.enabled()) addAction(Notification.Action.Builder(null, "🔎 查證", check).build()) }
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setGroup("caption")   // 不要和「字」的通知疊成一組，按鈕才直接看得到
        if (BuildConfig.PLAY) {
            // Play 版沒有懸浮按鈕：在通知上放暫停／繼續
            val act = if (paused) ACTION_RESUME else ACTION_PAUSE
            val pr = PendingIntent.getService(this, 4, Intent(this, CaptionService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, if (paused) "繼續" else "暫停", pr).build())
        }
        if (Prefs.source == "screen") {
            val pick = PendingIntent.getService(this, 3, Intent(this, CaptionService::class.java).setAction(ACTION_PICK), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, "框選字幕範圍", pick).build())
        }
        return b.build()
    }
}
