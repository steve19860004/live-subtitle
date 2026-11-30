package tw.local.subtitle

/** Shizuku 加強：用 adb 身分一次補齊權限，並讓「聲音擷取」不再每次跳確認視窗 */
object ShizukuBoost {
    fun grantAll(): String {
        val p = App.app.packageName
        val cmds = listOf(
            "appops set $p PROJECT_MEDIA allow",
            "appops set $p SYSTEM_ALERT_WINDOW allow",
            "pm grant $p android.permission.RECORD_AUDIO",
            "pm grant $p android.permission.POST_NOTIFICATIONS",
            "dumpsys deviceidle whitelist +$p",
        )
        var ok = 0
        val fails = mutableListOf<String>()
        for (c in cmds) { val r = Shell.exec(c); if (r.ok) ok++ else fails += c.substringBefore(" $p").substringAfterLast(' ') }
        return if (fails.isEmpty()) "已用 Shizuku 完成授權（$ok 項），之後開字幕不會再跳確認視窗"
               else "完成 $ok 項，失敗：${fails.joinToString()}"
    }

    fun projectAllowed(): Boolean =
        Shell.ready() && Shell.exec("appops get ${App.app.packageName} PROJECT_MEDIA").out.contains("allow")
}
