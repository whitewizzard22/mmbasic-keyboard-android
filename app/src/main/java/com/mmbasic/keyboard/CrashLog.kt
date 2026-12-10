package com.mmbasic.keyboard

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Finds out why the app closed unexpectedly (3.19).
 *
 * 1. If the app's own code crashes, the error and where it happened are written to a file before Android closes it.
 * 2. On Android 11 and later, Android itself keeps a record of why the app last stopped (crash, frozen, out of
 *    memory, killed…), which catches closes the app's own code never sees.
 * The next time the app opens, MainActivity shows the report once, with a Copy button.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val text = "Crash at ${stamp(System.currentTimeMillis())} in thread \"${thread.name}\"\n" +
                    "Version ${version(app)} · Android ${Build.VERSION.RELEASE} · ${Build.MODEL}\n\n$sw"
                File(app.filesDir, FILE).writeText(text)
            } catch (t: Throwable) {
                // nothing more can be done here
            }
            if (previous != null) previous.uncaughtException(thread, e)
            else { android.os.Process.killProcess(android.os.Process.myPid()); System.exit(10) }
        }
    }

    /** A report about the last time the app closed unexpectedly, or null. Each report is given only once. */
    fun takeReport(context: Context): String? {
        val parts = ArrayList<String>()
        val f = File(context.filesDir, FILE)
        if (f.exists()) {
            try { parts.add(f.readText()) } catch (t: Throwable) { }
            f.delete()
        }
        if (Build.VERSION.SDK_INT >= 30) exitReason(context)?.let { parts.add(it) }
        return if (parts.isEmpty()) null else parts.joinToString("\n\n— — —\n\n")
    }

    @android.annotation.TargetApi(30)
    private fun exitReason(context: Context): String? {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return null
            val prefs = context.getSharedPreferences("crashlog", Context.MODE_PRIVATE)
            if (prefs.getLong("lastExitSeen", 0L) == info.timestamp) return null
            prefs.edit().putLong("lastExitSeen", info.timestamp).apply()
            // Normal ways of closing are not reported
            val normal = setOf(
                ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_USER_REQUESTED,
                ApplicationExitInfo.REASON_USER_STOPPED, 15 /* package state change */, 16 /* package updated */)
            if (info.reason in normal) return null
            val name = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH -> "crashed (error in the app's code)"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed (native code)"
                ApplicationExitInfo.REASON_ANR -> "froze and was stopped (not responding)"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "stopped because the tablet ran low on memory"
                ApplicationExitInfo.REASON_SIGNALED -> "stopped by the system (signal ${info.status})"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "stopped for using too much battery or processing"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
                ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "stopped because a permission changed"
                ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "stopped because something it needed stopped"
                ApplicationExitInfo.REASON_OTHER -> "stopped by the system (other reason)"
                14 -> "frozen by the system"
                else -> "stopped (reason ${info.reason})"
            }
            val sb = StringBuilder()
            sb.append("Android's record: the app ").append(name).append(" at ").append(stamp(info.timestamp)).append(".\n")
            info.description?.let { if (it.isNotBlank()) sb.append("Details: ").append(it).append('\n') }
            sb.append("Was on screen: ").append(if (info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) "yes" else "no")
            sb.append(" · memory used: ").append(info.pss / 1024).append(" MB\n")
            if (info.reason == ApplicationExitInfo.REASON_ANR) {
                info.traceInputStream?.bufferedReader()?.use { r ->
                    val lines = r.readLines()
                    val start = lines.indexOfFirst { it.contains("\"main\"") }.coerceAtLeast(0)
                    sb.append("\nWhat the app was doing:\n").append(lines.drop(start).take(40).joinToString("\n"))
                }
            }
            sb.toString()
        } catch (t: Throwable) {
            null
        }
    }

    private fun version(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    } catch (t: Throwable) { "?" }

    private fun stamp(ms: Long): String = SimpleDateFormat("d MMM yyyy HH:mm:ss", Locale.UK).format(Date(ms))
}
