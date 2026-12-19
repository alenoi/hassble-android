package dev.eigger.hassble.ext.trip

import java.util.concurrent.ConcurrentHashMap

/**
 * Latest decoded OBD value for each CSV column (speed, rpm, throttle, load, map).
 * The poll thread writes. The location thread reads.
 */
class ObdLatest(
    /** CSV column to sensor key in the YAML. */
    private val columnToKey: Map<String, String>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val value: Double, val atMs: Long)

    private val byKey = ConcurrentHashMap<String, Entry>()
    private val keyToColumn: Map<String, String> = columnToKey.entries.associate { (c, k) -> k to c }

    /** Store a value. Text and other non-numeric values are ignored. */
    fun put(key: String, value: Any?) {
        if (key !in keyToColumn) return
        val number = (value as? Number)?.toDouble() ?: return
        if (!number.isFinite()) return
        byKey[key] = Entry(number, clock())
    }

    /** Value of one column, or null when never set or older than [maxAgeMs]. */
    fun get(column: String, maxAgeMs: Long = MAX_AGE_MS): Double? {
        val key = columnToKey[column] ?: return null
        val e = byKey[key] ?: return null
        return if (clock() - e.atMs <= maxAgeMs) e.value else null
    }

    fun clear() = byKey.clear()

    companion object {
        /** A value older than this is left empty in the CSV. */
        const val MAX_AGE_MS = 10_000L
    }
}
