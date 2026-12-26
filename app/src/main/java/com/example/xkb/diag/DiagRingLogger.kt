package com.example.xkb.diag

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bounded, low-memory ring buffer logger designed for 2GB RAM devices (e.g., Redmi A1+).
 * Strictly local in-memory: never writes audio, never uploads data, never logs secrets.
 */
class DiagRingLogger(private val capacity: Int = 80) {

    private val entries = ArrayDeque<String>(capacity)
    private val lock = Any()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(tag: String, message: String) {
        val ts = synchronized(lock) { timeFmt.format(Date()) }
        val line = "[$ts][$tag] $message"
        synchronized(lock) {
            if (entries.size >= capacity) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { entries.toList() }

    fun dumpText(): String = synchronized(lock) {
        if (entries.isEmpty()) "(no diagnostic events recorded yet)"
        else entries.joinToString("\n")
    }

    fun clear() = synchronized(lock) { entries.clear() }
}
