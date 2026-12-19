package dev.eigger.hassble.ext.obd

import dev.eigger.hassble.config.DeviceConfig
import dev.eigger.hassble.config.Source
import dev.eigger.hassble.config.parseDurationMs
import dev.eigger.hassble.ext.ExtObdConfig
import dev.eigger.hassble.net.ConnectionState
import dev.eigger.hassble.net.DeviceRef
import dev.eigger.hassble.net.EntityMsg
import dev.eigger.hassble.net.HaWsClient
import dev.eigger.hassble.service.LiveEventLogger
import dev.eigger.hassble.service.LogType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * Publishes [ObdMetrics] as diagnostic entities of each OBD device, and writes a
 * summary line to the live log. The entities attach to the same HA device as the
 * upstream entities of the profile (same device id).
 */
class ObdMetricsPublisher(
    private val scope: CoroutineScope,
    private val metrics: ObdMetrics,
) {
    private var job: Job? = null

    // configure() and redeclare() run on the service thread, publishOnce() on the job.
    @Volatile
    private var devices: List<DeviceConfig> = emptyList()
    private val declaredRateKeys = ConcurrentHashMap.newKeySet<String>()
    private val lastSent = ConcurrentHashMap<String, ObdMetrics.Snapshot>()
    private val lastLogged = ConcurrentHashMap<String, Long>()

    @Volatile
    private var ws: HaWsClient? = null

    fun attach(client: HaWsClient?) {
        ws = client
    }

    fun configure(all: List<DeviceConfig>, cfg: ExtObdConfig) {
        job?.cancel()
        job = null
        devices = if (cfg.metrics) all.filter { it.source == Source.obd && it.obd != null } else emptyList()
        if (devices.isEmpty()) return
        val intervalMs = parseDurationMs(cfg.metricsInterval, MIN_INTERVAL_MS).coerceAtLeast(MIN_INTERVAL_MS)
        declareAll()
        job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                try {
                    publishOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LiveEventLogger.log(LogType.LINK, "obd metrics publish failed: ${e.message}")
                }
            }
        }
    }

    /** Call after the bridge (re)connects: HA lost the declarations. */
    fun redeclare() {
        declaredRateKeys.clear()
        lastSent.clear()
        declareAll()
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun declareAll() {
        val client = ws ?: return
        for (d in devices) {
            val ref = DeviceRef(d.id, d.name)
            client.declareEntity(diagnostic(d.id + UID_TOTAL_RATE, "OBD PID rate", ref, RATE_UNIT, "measurement", 1))
            client.declareEntity(diagnostic(d.id + UID_TIMEOUTS, "OBD timeouts", ref, null, "total_increasing", null))
            client.declareEntity(diagnostic(d.id + UID_NO_DATA, "OBD NO DATA", ref, null, "total_increasing", null))
            client.declareEntity(diagnostic(d.id + UID_BUFFER_FULL, "OBD BUFFER FULL", ref, null, "total_increasing", null))
        }
    }

    private fun diagnostic(
        uid: String,
        name: String,
        ref: DeviceRef,
        unit: String?,
        stateClass: String,
        precision: Int?,
    ) = EntityMsg(
        id = 0, uniqueId = uid, platform = "sensor", name = name, device = ref,
        unit = unit, stateClass = stateClass, suggestedDisplayPrecision = precision,
        entityCategory = "diagnostic",
    )

    private fun publishOnce() {
        for (d in devices) {
            val s = metrics.snapshot(d.id)
            val polled = s.polls
            if (polled > (lastLogged[d.id] ?: 0L)) {
                LiveEventLogger.log(LogType.LINK, "device=${d.id}, ${ObdMetrics.describe(s)}")
                lastLogged[d.id] = polled
            }
            val client = ws ?: continue
            if (client.connectionState.value != ConnectionState.Connected) continue
            if (s == lastSent[d.id]) continue

            val ref = DeviceRef(d.id, d.name)
            val states = ArrayList<Pair<String, Any?>>()
            states += (d.id + UID_TOTAL_RATE) to round1(s.totalRate)
            states += (d.id + UID_TIMEOUTS) to s.timeouts
            states += (d.id + UID_NO_DATA) to s.noData
            states += (d.id + UID_BUFFER_FULL) to s.bufferFull
            for ((key, rate) in s.keyRates) {
                val uid = "${d.id}$UID_KEY_RATE_PREFIX$key"
                if (declaredRateKeys.add(uid)) {
                    client.declareEntity(diagnostic(uid, "OBD rate $key", ref, RATE_UNIT, "measurement", 1))
                }
                states += uid to round1(rate)
            }
            client.sendStates(states)
            lastSent[d.id] = s
        }
    }

    private fun round1(v: Double): Double = (v * 10).roundToLong() / 10.0

    companion object {
        const val MIN_INTERVAL_MS = 10_000L
        private const val RATE_UNIT = "PID/s"
        private const val UID_TOTAL_RATE = "_obd_pid_rate"
        private const val UID_TIMEOUTS = "_obd_timeouts"
        private const val UID_NO_DATA = "_obd_no_data"
        private const val UID_BUFFER_FULL = "_obd_buffer_full"
        private const val UID_KEY_RATE_PREFIX = "_obd_rate_"
    }
}
