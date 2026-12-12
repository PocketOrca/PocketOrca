package com.pocketorca.bot

import android.content.Context
import com.pocketorca.bot.core.AppLog
import java.io.PrintWriter
import java.io.StringWriter

/**
 * 未捕获异常兜底（诊断版专用）：
 * 崩溃时把堆栈 + AppLog 埋点写入 SharedPreferences，下次启动在 UI 顶部显示，便于无 adb 现场取证。
 */
object CrashGuard {
    private const val KEY_CRASH = "last_crash"

    fun install(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("pocketorca.settings", Context.MODE_PRIVATE)
        val previous = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val report = buildString {
                    append("time=").append(System.currentTimeMillis()).append('\n')
                    append("thread=").append(thread.name).append('\n')
                    append("== stacktrace ==\n").append(sw.toString())
                    append("\n== trace ==\n").append(AppLog.dump())
                }
                prefs.edit().putString(KEY_CRASH, report.take(12000)).commit()
            }
            if (previous != null) previous.uncaughtException(thread, error)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    fun lastCrash(context: Context): String =
        context.applicationContext
            .getSharedPreferences("pocketorca.settings", Context.MODE_PRIVATE)
            .getString(KEY_CRASH, "")
            .orEmpty()

    fun clearCrash(context: Context) {
        context.applicationContext
            .getSharedPreferences("pocketorca.settings", Context.MODE_PRIVATE)
            .edit().remove(KEY_CRASH).apply()
    }
}
