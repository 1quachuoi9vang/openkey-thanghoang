package com.tuyenmai.openkey.core

data class KeyTimingSummary(val keyCount: Int, val medianNanos: Long, val p99Nanos: Long)

/** Durations of the last [capacity] in-word keys, in memory only. Must never hold what was typed (ADR-017). */
internal class KeyTimings(private val capacity: Int = 2_000) {
    private val durations = LongArray(capacity)
    private var recorded = 0L

    @Synchronized
    fun record(nanos: Long) {
        durations[(recorded++ % capacity).toInt()] = nanos
    }

    /** Null until a key is recorded. */
    @Synchronized
    fun summary(): KeyTimingSummary? {
        val count = minOf(recorded, capacity.toLong()).toInt()
        if (count == 0) return null
        val sorted = durations.copyOf(count).apply { sort() }
        return KeyTimingSummary(count, medianNanos = sorted[(count - 1) / 2], p99Nanos = sorted[(count * 99 + 99) / 100 - 1])
    }
}
