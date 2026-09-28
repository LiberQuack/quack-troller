package com.example.btgamepad

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

data class LogEntry(
    val timestamp: String,
    val timeMs: Long,
    val level: String,
    val tag: String,
    val message: String
) {
    fun toJson(): String {
        val escapedMsg = message
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        return """{"timestamp":"$timestamp","timeMs":$timeMs,"level":"$level","tag":"$tag","message":"$escapedMsg"}"""
    }
}

object DebugLogManager {
    const val TAG = "QuackTroller"
    private const val MAX_LOGS = 300
    private val logs = ConcurrentLinkedDeque<LogEntry>()
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun log(level: String, tag: String, message: String) {
        when (level) {
            "D" -> Log.d(tag, message)
            "I" -> Log.i(tag, message)
            "W" -> Log.w(tag, message)
            "E" -> Log.e(tag, message)
            else -> Log.v(tag, message)
        }
        val entry = LogEntry(
            timestamp = synchronized(dateFormat) { dateFormat.format(Date()) },
            timeMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message
        )
        logs.addLast(entry)
        while (logs.size > MAX_LOGS) {
            logs.pollFirst()
        }
    }

    fun d(tag: String = TAG, message: String) = log("D", tag, message)
    fun i(tag: String = TAG, message: String) = log("I", tag, message)
    fun w(tag: String = TAG, message: String) = log("W", tag, message)
    fun e(tag: String = TAG, message: String, tr: Throwable? = null) {
        val fullMsg = if (tr != null) "$message\n${Log.getStackTraceString(tr)}" else message
        log("E", tag, fullMsg)
    }

    fun getLogs(limit: Int = 100): List<LogEntry> {
        val list = logs.toList()
        return if (list.size > limit) list.takeLast(limit) else list
    }

    fun clear() {
        logs.clear()
    }
}
