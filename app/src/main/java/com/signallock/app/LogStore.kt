package com.signallock.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogStore {
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(tag: String, message: String) {
        val clean = message.replace("\r", " ").replace("\n", " ⏎ ").take(1600)
        lines.addLast("[${timeFormat.format(Date())}] $tag: $clean")
        while (lines.size > MAX_LINES) lines.removeFirst()
    }

    @Synchronized
    fun dump(): String = if (lines.isEmpty()) "暂无日志" else lines.joinToString("\n")

    @Synchronized
    fun clear() = lines.clear()
}
