package com.gonpu.app

import android.app.Application
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局崩溃捕获：未捕获异常写入 `filesDir/logs/crash-<ts>.txt` 与 `last_crash.txt`，
 * 然后交给系统默认处理（进程仍会退出，符合 Android 语义）。
 * 调试页启动时读取 last_crash.txt 展示，便于在真机上无 adb 定位闪退。
 */
class GoNpuApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeCrashLog(thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun writeCrashLog(thread: Thread, throwable: Throwable) {
        val dir = File(filesDir, "logs").apply { mkdirs() }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("GoNPU crash @ ${fmt.format(Date())}  thread=${thread.name}")
        sb.appendLine("version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        sb.appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine(throwable.stackTraceToString())
        var cause = throwable.cause
        var depth = 0
        while (cause != null && depth < 5) {
            sb.appendLine("Caused by: ${cause.stackTraceToString()}")
            cause = cause.cause
            depth++
        }
        File(dir, "crash-${System.currentTimeMillis()}.txt").writeText(sb.toString())
        File(dir, LAST_CRASH_FILE).writeText(sb.toString())
        // 只保留最近 5 份
        dir.listFiles { f -> f.name.startsWith("crash-") }
            ?.sortedByDescending { it.name }
            ?.drop(5)
            ?.forEach { it.delete() }
    }

    companion object {
        const val LAST_CRASH_FILE = "last_crash.txt"

        fun lastCrash(filesDir: File): String? =
            File(filesDir, LAST_CRASH_FILE).takeIf { it.exists() && it.length() > 0 }?.readText()
    }
}
