package dev.eigger.hassble.ext.obd

import java.util.Locale

/**
 * Throughput counters of the OBD poll loop, per device (docs/FORK.md, P1).
 *
 * The poll loop calls [record] once for each finished poll. A publisher reads
 * [snapshot] about every 10 seconds. All methods are thread safe.
 * The rates cover a sliding window of [windowMs] milliseconds.
 */
class ObdMetrics(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class Outcome { OK, TIMEOUT, NO_DATA, BUFFER_FULL, NEGATIVE, OTHER }

    /** Counters since the app process started. Rates cover the sliding window. */
    data class Snapshot(
        val ok: Long,
        val timeouts: Long,
        val noData: Long,
        val bufferFull: Long,
        val negative: Long,
        val other: Long,
        val retries: Long,
        /** Good answers per second, all PIDs together. */
        val totalRate: Double,
        /** Good answers per second for each sensor key. */
        val keyRates: Map<String, Double>,
    ) {
        /** Polls of any outcome. */
        val polls: Long get() = ok + timeouts + noData + bufferFull + negative + other
    }

    private class Device {
        var sessionStartMs = 0L
        val counts = LongArray(Outcome.values().size)
        var retries = 0L
        val okTimes = ArrayDeque<Long>()
        val okTimesByKey = HashMap<String, ArrayDeque<Long>>()
    }

    private val devices = HashMap<String, Device>()

    /** Start a new session. The rate window then counts from this moment. */
    fun startSession(deviceId: String) = synchronized(this) {
        val d = devices.getOrPut(deviceId) { Device() }
        d.sessionStartMs = clock()
        d.okTimes.clear()
        d.okTimesByKey.clear()
    }

    fun record(deviceId: String, key: String, outcome: Outcome) = synchronized(this) {
        val d = devices.getOrPut(deviceId) { Device() }
        d.counts[outcome.ordinal]++
        if (outcome == Outcome.OK) {
            val now = clock()
            d.okTimes.addLast(now)
            d.okTimesByKey.getOrPut(key) { ArrayDeque() }.addLast(now)
            prune(d, now)
        }
    }

    fun recordRetry(deviceId: String) = synchronized(this) {
        devices.getOrPut(deviceId) { Device() }.retries++
    }

    fun snapshot(deviceId: String): Snapshot = synchronized(this) {
        val d = devices[deviceId] ?: return Snapshot(0, 0, 0, 0, 0, 0, 0, 0.0, emptyMap())
        val now = clock()
        prune(d, now)
        // Right after a session start the window is not full yet: divide by the real age.
        val spanSec = (minOf(windowMs, now - d.sessionStartMs).coerceAtLeast(MIN_SPAN_MS)) / 1000.0
        Snapshot(
            ok = d.counts[Outcome.OK.ordinal],
            timeouts = d.counts[Outcome.TIMEOUT.ordinal],
            noData = d.counts[Outcome.NO_DATA.ordinal],
            bufferFull = d.counts[Outcome.BUFFER_FULL.ordinal],
            negative = d.counts[Outcome.NEGATIVE.ordinal],
            other = d.counts[Outcome.OTHER.ordinal],
            retries = d.retries,
            totalRate = d.okTimes.size / spanSec,
            keyRates = d.okTimesByKey.mapValues { it.value.size / spanSec },
        )
    }

    private fun prune(d: Device, now: Long) {
        val limit = now - windowMs
        while (d.okTimes.isNotEmpty() && d.okTimes.first() < limit) d.okTimes.removeFirst()
        for (q in d.okTimesByKey.values) {
            while (q.isNotEmpty() && q.first() < limit) q.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 30_000L
        private const val MIN_SPAN_MS = 1_000L

        /**
         * Sort one finished poll into an [Outcome].
         * [raw] is the adapter text (null on timeout). [normalized] is the parsed payload.
         * [negative] is the text for a 7F answer.
         */
        fun classify(raw: String?, normalized: String?, negative: String?): Outcome {
            if (raw == null) return Outcome.TIMEOUT
            val upper = raw.uppercase()
            return when {
                upper.contains("NO DATA") -> Outcome.NO_DATA
                upper.contains("BUFFER FULL") -> Outcome.BUFFER_FULL
                negative != null -> Outcome.NEGATIVE
                normalized == null -> Outcome.OTHER
                else -> Outcome.OK
            }
        }

        /** One line for the live log. */
        fun describe(s: Snapshot): String {
            fun rate(v: Double) = String.format(Locale.ROOT, "%.1f", v)
            val perKey = s.keyRates.entries.sortedBy { it.key }
                .joinToString(" ") { "${it.key}=${rate(it.value)}/s" }
            return "obd throughput: ${rate(s.totalRate)} PID/s" +
                " (ok=${s.ok} timeout=${s.timeouts} no_data=${s.noData}" +
                " buffer_full=${s.bufferFull} negative=${s.negative} retry=${s.retries})" +
                if (perKey.isEmpty()) "" else " [$perKey]"
        }
    }
}
