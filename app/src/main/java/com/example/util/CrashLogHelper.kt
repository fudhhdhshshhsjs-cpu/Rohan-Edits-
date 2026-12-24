package com.example.util

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant

/**
 * Lightweight, bounded diagnostic logger for crashes and storage errors.
 * Never swallows or suppresses fatal crashes — always chains to the previous
 * UncaughtExceptionHandler after recording diagnostics to disk.
 */
object CrashLogHelper {
    private const val TAG = "RohanEditsSafety"
    private const val MAX_LOG_BYTES = 64 * 1024L // 64 KB cap
    private const val LOG_DIR_NAME = "diagnostics"
    private const val LOG_FILE_NAME = "safety_log.txt"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var handlerInstalled = false

    private val writeLock = Any()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun installUncaughtExceptionHandler(context: Context) {
        init(context)
        if (handlerInstalled) return
        synchronized(this) {
            if (handlerInstalled) return
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    recordError(
                        context = appContext ?: context,
                        category = "UNCAUGHT_CRASH",
                        message = "Thread=${thread.name}: ${throwable.javaClass.simpleName}: ${throwable.message}",
                        throwable = throwable
                    )
                } catch (_: Throwable) {
                    // Never interfere with crash reporting
                } finally {
                    previous?.uncaughtException(thread, throwable)
                }
            }
            handlerInstalled = true
        }
    }

    fun recordError(
        context: Context? = appContext,
        category: String,
        message: String,
        throwable: Throwable? = null
    ) {
        val logLine = if (throwable != null) "$category: $message | ${throwable.javaClass.simpleName}: ${throwable.message}" else "$category: $message"
        runCatching { Log.e(TAG, logLine, throwable) }

        val ctx = context?.applicationContext ?: return
        synchronized(writeLock) {
            runCatching {
                val dir = File(ctx.filesDir, LOG_DIR_NAME).apply { mkdirs() }
                val logFile = File(dir, LOG_FILE_NAME)
                val backupFile = File(dir, "$LOG_FILE_NAME.prev")

                if (logFile.exists() && logFile.length() > MAX_LOG_BYTES) {
                    runCatching {
                        if (backupFile.exists()) backupFile.delete()
                        logFile.renameTo(backupFile)
                    }
                }

                val entry = buildString {
                    append('[')
                    append(Instant.now().toString())
                    append("] [")
                    append(category)
                    append("] ")
                    append(message.take(2_000))
                    if (throwable != null) {
                        append('\n')
                        val sw = StringWriter()
                        throwable.printStackTrace(PrintWriter(sw))
                        append(sw.toString().take(4_000))
                    }
                    append("\n---\n")
                }
                logFile.appendText(entry, Charsets.UTF_8)
            }
        }
    }

    fun readRecentLogs(context: Context, maxChars: Int = 8_000): String {
        return synchronized(writeLock) {
            runCatching {
                val logFile = File(File(context.applicationContext.filesDir, LOG_DIR_NAME), LOG_FILE_NAME)
                if (!logFile.exists()) return@runCatching ""
                val text = logFile.readText(Charsets.UTF_8)
                if (text.length <= maxChars) text else text.takeLast(maxChars)
            }.getOrDefault("")
        }
    }

    fun clearLogs(context: Context) {
        synchronized(writeLock) {
            runCatching {
                val dir = File(context.applicationContext.filesDir, LOG_DIR_NAME)
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }
}
