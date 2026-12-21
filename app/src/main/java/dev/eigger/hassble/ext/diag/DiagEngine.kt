package dev.eigger.hassble.ext.diag

import dev.eigger.hassble.config.parseDurationMs
import dev.eigger.hassble.decode.Decoder
import dev.eigger.hassble.ext.ExtDiagConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/** One VAG mode 22 value from the config, ready for the engine. */
data class DidSpec(
    val header: String,
    val did: Int,
    /** Entity key without the prefix. */
    val key: String,
    val name: String,
    val unit: String?,
    val formula: String,
    val decimals: Int?,
)

/** [ExtDiagConfig] with the durations resolved and the DIDs parsed. */
data class DiagSettings(
    val discoverPids: Boolean,
    val pidIntervalMs: Long,
    val didIntervalMs: Long,
    val minGapMs: Long,
    val dtcIntervalMs: Long,
    val dids: List<DidSpec>,
) {
    companion object {
        const val MIN_INTERVAL_MS = 5_000L
        const val MIN_DTC_INTERVAL_MS = 30_000L
        private val KEY_CHARS = Regex("[^a-z0-9_]")
        private val HEADER = Regex("^[0-9A-Fa-f]{3,8}$")

        fun from(cfg: ExtDiagConfig, log: (String) -> Unit = {}): DiagSettings {
            val dids = ArrayList<DidSpec>()
            val seen = HashSet<String>()
            for (d in cfg.dids) {
                val did = d.did.trim().removePrefix("0x").toIntOrNull(16)
                if (did == null || did !in 0..0xFFFF || !HEADER.matches(d.header.trim())) {
                    log("diag: DID entry '${d.name}' skipped (bad did or header)")
                    continue
                }
                val key = (d.key?.takeIf { it.isNotBlank() } ?: "did_%04x".format(did))
                    .lowercase().replace(KEY_CHARS, "_")
                if (!seen.add(key)) {
                    log("diag: DID entry '${d.name}' skipped (duplicate key $key)")
                    continue
                }
                dids += DidSpec(d.header.trim().uppercase(), did, key, d.name, d.unit, d.formula, d.accuracyDecimals)
            }
            return DiagSettings(
                discoverPids = cfg.discoverPids,
                pidIntervalMs = parseDurationMs(cfg.pidInterval, 30_000L).coerceAtLeast(MIN_INTERVAL_MS),
                didIntervalMs = parseDurationMs(cfg.didInterval, 60_000L).coerceAtLeast(MIN_INTERVAL_MS),
                minGapMs = parseDurationMs(cfg.minGap, 1_000L).coerceAtLeast(0L),
                dtcIntervalMs = parseDurationMs(cfg.dtcInterval, 300_000L).coerceAtLeast(MIN_DTC_INTERVAL_MS),
                dids = dids,
            )
        }
    }
}

/** What the engine tells the world. Called on the poll loop. */
interface DiagSink {
    fun onPidFound(def: StdPids.Def)

    /** [key] is `pid_0c` or the key of a DID. */
    fun onValue(key: String, value: Double)

    fun onDtc(state: DtcState)
}

/** Result of one DTC cycle. A null list means that no ECU answered that mode. */
class DtcState(
    val atMs: Long,
    val stored: List<String>?,
    val pending: List<String>?,
    val permanent: List<String>?,
    val status: Dtc.Status?,
)

/** One text for the adapter and the function to call with its answer (null = timeout). */
class DiagRequest(val cmd: String, val onReply: (String?) -> Unit)

/**
 * Schedules the extra diagnostic requests of one OBD session (docs/FORK.md, P4).
 * The poll loop of NordicElm327Source asks [next] when its own queue is empty, sends what it gets,
 * and hands each answer to [DiagRequest.onReply]. All of this runs on the poll loop; only [exec]
 * and [close] are called from other coroutines.
 *
 * Order: requests of [exec] first, then the DTC cycle, then the PID discovery, then one slow item
 * (PID or DID) at most every `min_gap`.
 * A slow item that gets NO DATA or a negative answer [MAX_STRIKES] times in a row is off until the session ends.
 */
class DiagEngine(
    private val settings: DiagSettings,
    private val fastPids: Set<Int>,
    private val sink: DiagSink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    private class Slow(val key: String, val pid: Int?, val did: DidSpec?, val intervalMs: Long) {
        var nextAt = 0L
        var strikes = 0
        var disabled = false
    }

    private class Batch(val cmds: List<String>) {
        val result = CompletableDeferred<List<String?>>()

        /** The caller gave up before the batch started. It must not run later. */
        @Volatile
        var cancelled = false
    }

    private val slow = ArrayList<Slow>()
    private val batches = ConcurrentLinkedQueue<Batch>()
    private val openBatches = ConcurrentHashMap.newKeySet<Batch>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var closed = false
    private var lastSlowAt = Long.MIN_VALUE / 2

    @Volatile
    private var dtcDueAt = 0L
    private var permanentUnsupported = false

    private val discoveryQueue = ArrayDeque<Int>().also { if (settings.discoverPids) it.add(0x00) }
    private val discovered = ArrayList<Int>()
    private var discoveryReadyAt = 0L
    private var discoveryRetries = 0

    init {
        for (d in settings.dids) slow += Slow(d.key, null, d, settings.didIntervalMs)
    }

    /** Keys of the items that are off for this session. */
    fun disabledKeys(): List<String> = slow.filter { it.disabled }.map { it.key }

    /** Requests to send now. The poll loop calls this when its queue is empty. */
    fun next(now: Long, restoreHeader: String): List<DiagRequest> {
        if (closed) return emptyList()
        while (true) {
            val batch = batches.poll() ?: break
            if (!batch.cancelled) return batchRequests(batch)
        }
        if (now >= dtcDueAt) {
            dtcDueAt = now + settings.dtcIntervalMs
            return dtcCycle()
        }
        if (discoveryQueue.isNotEmpty() && now >= discoveryReadyAt) return listOf(discoveryRequest())
        if (now - lastSlowAt >= settings.minGapMs) {
            val item = slow.filter { !it.disabled && it.nextAt <= now }.minByOrNull { it.nextAt }
            if (item != null) {
                lastSlowAt = now
                item.nextAt = now + item.intervalMs
                return slowRequests(item, restoreHeader)
            }
        }
        return emptyList()
    }

    /** Time at which [next] has something to send, or null when the engine is closed. */
    fun nextDueAtMs(now: Long): Long? {
        if (closed) return null
        if (batches.isNotEmpty()) return now
        var due = dtcDueAt
        if (discoveryQueue.isNotEmpty()) due = minOf(due, discoveryReadyAt)
        val earliest = slow.filter { !it.disabled }.minOfOrNull { it.nextAt }
        if (earliest != null) due = minOf(due, maxOf(earliest, lastSlowAt + settings.minGapMs))
        return due
    }

    /** Sleep of the poll loop. A call of [exec] ends it early. */
    suspend fun sleep(ms: Long) {
        withTimeoutOrNull(ms) { wake.receive() }
    }

    /**
     * Sends [cmds] one after another on the poll loop and returns the raw answers
     * (null = timeout). Fails when the session ends first.
     */
    suspend fun exec(cmds: List<String>): List<String?> {
        check(!closed) { "diag session closed" }
        val batch = Batch(cmds)
        openBatches.add(batch)
        batches.add(batch)
        wake.trySend(Unit)
        try {
            return batch.result.await()
        } finally {
            if (!batch.result.isCompleted) batch.cancelled = true
            openBatches.remove(batch)
        }
    }

    /** Read the trouble codes again at the next chance, for example after a clear. */
    fun requestDtcCycle() {
        dtcDueAt = 0L
        wake.trySend(Unit)
    }

    fun close() {
        closed = true
        for (b in openBatches) b.result.completeExceptionally(IllegalStateException("diag session closed"))
        batches.clear()
    }

    // -- on-demand batches

    private fun batchRequests(b: Batch): List<DiagRequest> {
        val out = arrayOfNulls<String>(b.cmds.size)
        return b.cmds.mapIndexed { i, cmd ->
            DiagRequest(cmd) { raw ->
                out[i] = raw
                if (i == out.lastIndex) b.result.complete(out.toList())
            }
        }
    }

    // -- DTC cycle

    private fun dtcCycle(): List<DiagRequest> {
        var status: Dtc.Status? = null
        var stored: List<String>? = null
        var pending: List<String>? = null
        var permanent: List<String>? = null
        val reqs = ArrayList<DiagRequest>()
        reqs += DiagRequest("0101") { status = Dtc.parseStatus(DiagReply.parse(it)) }
        reqs += DiagRequest("03") { stored = Dtc.parseCodes(DiagReply.parse(it), 0x03) }
        reqs += DiagRequest("07") { pending = Dtc.parseCodes(DiagReply.parse(it), 0x07) }
        if (!permanentUnsupported) {
            reqs += DiagRequest("0A") { raw ->
                val r = DiagReply.parse(raw)
                permanent = Dtc.parseCodes(r, 0x0A)
                if (permanent == null && (r is DiagReply.NoData || (r is DiagReply.Frames && r.negative() != null))) {
                    permanentUnsupported = true
                    log("diag: mode 0A not answered, permanent codes off for this session")
                }
            }
        }
        val last = reqs.removeAt(reqs.lastIndex)
        reqs += DiagRequest(last.cmd) { raw ->
            last.onReply(raw)
            if (stored != null || status != null) {
                sink.onDtc(DtcState(clock(), stored, pending, permanent, status))
            }
        }
        return reqs
    }

    // -- PID discovery

    private fun discoveryRequest(): DiagRequest {
        val base = discoveryQueue.first()
        return DiagRequest("01%02X".format(base)) { raw -> onBitmap(base, raw) }
    }

    private fun onBitmap(base: Int, raw: String?) {
        val r = DiagReply.parse(raw)
        val data = (r as? DiagReply.Frames)?.positive(0x01)
            ?.firstOrNull { it.size >= 6 && (it[1].toInt() and 0xFF) == base }
            ?.copyOfRange(2, 6)
        when {
            data != null -> {
                discoveryQueue.removeFirst()
                discovered += StdPids.supportedIn(base, data)
                if (StdPids.hasNextRange(data) && base < 0xC0) discoveryQueue.addLast(base + 0x20)
            }
            r is DiagReply.Timeout || r is DiagReply.Error -> {
                discoveryRetries++
                if (discoveryRetries >= MAX_STRIKES) {
                    log("diag: PID discovery stopped, adapter does not answer")
                    discoveryQueue.clear()
                } else {
                    discoveryReadyAt = clock() + 2_000L
                }
            }
            else -> discoveryQueue.removeFirst() // NO DATA or negative: this range is not answered
        }
        if (discoveryQueue.isEmpty()) finishDiscovery()
    }

    private fun finishDiscovery() {
        val publish = discovered.filter { !StdPids.isBitmapPid(it) && it !in fastPids && StdPids.has(it) }
        log("diag: ${discovered.size} PIDs supported, ${publish.size} new sensors")
        val now = clock()
        for (pid in publish) {
            val def = StdPids.def(pid) ?: continue
            sink.onPidFound(def)
            slow += Slow(pidKey(pid), pid, null, settings.pidIntervalMs).also { it.nextAt = now }
        }
    }

    // -- slow items

    private fun slowRequests(item: Slow, restoreHeader: String): List<DiagRequest> {
        val pid = item.pid
        if (pid != null) return listOf(DiagRequest("01%02X".format(pid)) { onPidReply(item, pid, it) })
        val did = item.did ?: return emptyList()
        return listOf(
            DiagRequest("ATSH${did.header}") {},
            DiagRequest("22%04X".format(did.did)) { onDidReply(item, did, it) },
            DiagRequest(restoreHeader) {},
        )
    }

    private fun onPidReply(item: Slow, pid: Int, raw: String?) {
        val r = DiagReply.parse(raw)
        val data = (r as? DiagReply.Frames)?.positive(0x01)
            ?.firstOrNull { it.size >= 3 && (it[1].toInt() and 0xFF) == pid }
            ?.let { it.copyOfRange(2, it.size) }
        settle(item, r, data?.let { StdPids.decode(pid, it) })
    }

    private fun onDidReply(item: Slow, did: DidSpec, raw: String?) {
        val r = DiagReply.parse(raw)
        val g = (r as? DiagReply.Frames)?.positive(0x22)
            ?.firstOrNull { it.size >= 3 && (((it[1].toInt() and 0xFF) shl 8) or (it[2].toInt() and 0xFF)) == did.did }
        val value = g?.let {
            try {
                Decoder.evalFormula(did.formula, it.copyOfRange(3, it.size))
            } catch (e: Exception) {
                null
            }
        }
        settle(item, r, value)
    }

    private fun settle(item: Slow, r: DiagReply, value: Double?) {
        if (value != null && value.isFinite()) {
            item.strikes = 0
            sink.onValue(item.key, value)
            return
        }
        val strike = when (r) {
            DiagReply.Timeout, is DiagReply.Error -> false
            DiagReply.NoData -> true
            is DiagReply.Frames -> r.negative()?.isPending != true
        }
        if (!strike) return
        item.strikes++
        if (item.strikes >= MAX_STRIKES) {
            item.disabled = true
            log("diag: ${item.key} off for this session after $MAX_STRIKES failed requests (${describe(r)})")
        }
    }

    private fun describe(r: DiagReply): String = when (r) {
        DiagReply.NoData -> "NO DATA"
        is DiagReply.Frames -> r.negative()?.let { "negative answer %02X".format(it.nrc) } ?: "no matching answer"
        else -> "no answer"
    }

    companion object {
        const val MAX_STRIKES = 3

        fun pidKey(pid: Int): String = "pid_" + StdPids.hex2(pid).lowercase()
    }
}
