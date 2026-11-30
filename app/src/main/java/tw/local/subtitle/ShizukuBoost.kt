package tw.local.subtitle

/** Shizuku 加強：用 adb 身分一次補齊權限，並讓「聲音擷取」不再每次跳確認視窗 */
object ShizukuBoost {
    fun grantAll(): String {
        val p = App.app.packageName
        val cmds = listOf(
            "appops set $p PROJECT_MEDIA allow",
            "appops set $p SYSTEM_ALERT_WINDOW allow",
            "pm grant $p android.permission.RECORD_AUDIO",
            "appops set $p RECORD_AUDIO allow",
            "pm grant $p android.permission.POST_NOTIFICATIONS",
            "dumpsys deviceidle whitelist +$p",
        ) + (OfflineEngine.pick(App.app)?.packageName?.let { g ->
            // 語音服務也要能用麥克風權限，否則會回「缺少權限」
            listOf("pm grant $g android.permission.RECORD_AUDIO", "appops set $g RECORD_AUDIO allow")
        } ?: emptyList())
        var ok = 0
        val fails = mutableListOf<String>()
        for (c in cmds) { val r = Shell.exec(c); if (r.ok) ok++ else fails += c.split(' ').getOrElse(3) { c } }
        return if (fails.isEmpty()) "已用 Shizuku 完成授權（$ok 項），之後開字幕不會再跳確認視窗"
               else "完成 $ok 項，失敗：${fails.joinToString()}"
    }

    /** 讓某個 App 在背景也能用麥克風（預設只有前景能用） */
    fun grantMic(pkg: String) {
        Shell.exec("pm grant $pkg android.permission.RECORD_AUDIO")
        Shell.exec("appops set $pkg RECORD_AUDIO allow")
        val me = App.app.packageName
        Shell.exec("appops set $me RECORD_AUDIO allow")
    }

    /** 回傳麥克風 appops 狀態文字，例如 allow / foreground / ignore */
    fun micMode(pkg: String): String =
        Shell.exec("appops get $pkg RECORD_AUDIO").out.let { o ->
            when { o.contains("allow") -> "隨時允許"; o.contains("foreground") -> "僅前景"; o.contains("ignore") || o.contains("deny") -> "已拒絕"; else -> o.take(30) }
        }

    fun projectAllowed(): Boolean =
        Shell.ready() && Shell.exec("appops get ${App.app.packageName} PROJECT_MEDIA").out.contains("allow")
}
