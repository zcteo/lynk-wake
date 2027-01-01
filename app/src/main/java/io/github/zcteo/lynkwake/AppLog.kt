package io.github.zcteo.lynkwake

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轻量运行日志：同时写 logcat 和外部应用私有目录的滚动文件，方便事后排查。
 * 文件：/sdcard/Android/data/<包名>/files/lynkwake.log（超过上限轮转一份 .1）。
 */
object AppLog {
    private const val TAG = "LynkWake"
    private const val FILE_NAME = "lynkwake.log"
    private const val MAX_BYTES = 1024L * 1024L
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun i(context: Context, message: String) {
        Log.i(TAG, message)
        append(context, "I", message)
    }

    fun w(context: Context, message: String) {
        Log.w(TAG, message)
        append(context, "W", message)
    }

    fun w(context: Context, message: String, throwable: Throwable) {
        Log.w(TAG, message, throwable)
        append(context, "W", "$message (${throwable.javaClass.simpleName})")
    }

    private fun append(context: Context, level: String, message: String) {
        synchronized(lock) {
            try {
                val appContext = context.applicationContext
                val file = logFile(appContext)
                if (file.length() >= MAX_BYTES) rotate(file)
                val line = "${timeFormat.format(Date())} $level $message\n"
                file.appendText(line)
            } catch (_: Exception) {
                // 日志失败不影响业务
            }
        }
    }

    private fun logFile(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        return File(dir, FILE_NAME)
    }

    private fun rotate(file: File) {
        val backup = File(file.parentFile, "$FILE_NAME.1")
        if (backup.exists()) backup.delete()
        file.renameTo(backup)
    }
}
