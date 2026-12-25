package tw.local.player

import android.app.Activity
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class Main : Activity() {
    companion object { var mp: MediaPlayer? = null }
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = TextView(this).apply { textSize = 28f; setPadding(40, 60, 40, 20) }
        fun play(at: Int) {
            mp?.release()
            mp = MediaPlayer.create(this, R.raw.talk, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(), 0)
                .apply { seekTo(at); start() }
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(t)
        for ((n, at) in listOf("從頭播" to 0, "從第 40 秒播" to 40_000)) box.addView(Button(this).apply { text = n; textSize = 22f; setOnClickListener { play(at) } })
        box.addView(Button(this).apply { text = "停"; textSize = 22f; setOnClickListener { mp?.release(); mp = null } })
        setContentView(box)
        t.post(object : Runnable { override fun run() { t.text = runCatching { mp?.let { "播放中 ${it.currentPosition / 1000} 秒" } }.getOrNull() ?: "停止"; t.postDelayed(this, 300) } })
        play(0)
    }
}
