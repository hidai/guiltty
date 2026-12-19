package io.github.hidai.guiltty

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Keeps a report of internal errors (Kotlin exceptions and Rust panics) in app storage,
 * so the user can copy it at the next start. Devices without developer options give no
 * other way to see them.
 */
object CrashLog {
    private const val MAX_LINES = 60
    private lateinit var file: File

    /** Called once, when the app process starts. */
    fun install(context: Context) {
        val f = File(context.filesDir, "crash.txt")
        file = f
        Native.init(f.path)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val lines = e.stackTraceToString().lines()
                // A stack overflow gives thousands of lines; the first ones are enough.
                val trace = lines.take(MAX_LINES).joinToString("\n") +
                    if (lines.size > MAX_LINES) "\n... ${lines.size - MAX_LINES} more lines" else ""
                f.appendText("Exception in thread ${thread.name}:\n$trace\n")
            } catch (_: Exception) {
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** The saved report with app and device details, or null if there is none. Clears it. */
    fun take(context: Context): String? {
        if (!file.exists()) return null
        val text = file.readText().trim()
        file.delete()
        if (text.isEmpty()) return null
        return "guiltty ${context.appVersion()}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
            "${Build.MANUFACTURER} ${Build.MODEL}\n\n$text"
    }
}
