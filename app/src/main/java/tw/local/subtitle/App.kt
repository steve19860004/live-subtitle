package tw.local.subtitle

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        if (!BuildConfig.PLAY) Shell.init()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CH, "字幕執行中", NotificationManager.IMPORTANCE_LOW)
        )
        bg { S2T.warmUp() }
    }

    companion object {
        lateinit var app: App
            private set
        const val CH = "caption"
        val main = Handler(Looper.getMainLooper())
        private val pool = Executors.newFixedThreadPool(3)
        fun bg(block: () -> Unit) { pool.execute { runCatching(block) } }
        fun ui(block: () -> Unit) { main.post(block) }
        fun ui(delayMs: Long, block: () -> Unit) { main.postDelayed(block, delayMs) }
    }
}
