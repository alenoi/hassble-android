package dev.eigger.hassble.ext.trip

import android.content.Context
import dev.eigger.hassble.ble.DeviceLinkStatus
import dev.eigger.hassble.ble.isLinkUp
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.config.Source
import dev.eigger.hassble.config.parseDurationMs
import dev.eigger.hassble.ext.ExtCatalog
import dev.eigger.hassble.ext.ExtEntityStore
import dev.eigger.hassble.ext.ExtTripConfig
import dev.eigger.hassble.ext.GpsState
import dev.eigger.hassble.ext.sensors.SensorsController
import dev.eigger.hassble.net.ConnectionState
import dev.eigger.hassble.net.DeviceRef
import dev.eigger.hassble.net.EntityMsg
import dev.eigger.hassble.net.HaWsClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Starts and stops the trip with the OBD link, and sends the live position to HA.
 * A short link loss (less than `stop_grace`) does not end the trip.
 */
class TripController(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Asks the service to add the location type to its foreground service. */
    private val addLocationType: () -> Unit,
    /** Motion sensors of the trip (ext/sensors). Started and stopped with the trip. */
    private val sensors: SensorsController,
    /** Sends each finished trip to HA (ext/trip). */
    private val uploader: TripUploader,
) {
    private var cfg = ExtTripConfig()
    private var tripDevices: Set<String> = emptySet()
    private var recorder: TripRecorder? = null
    private var obd: ObdLatest? = null
    private var stopJob: Job? = null
    private var lastPublishMs = 0L
    private var stopGeneration = 0

    @Volatile
    private var ws: HaWsClient? = null

    fun attach(client: HaWsClient?) {
        ws = client
        declareTracker()
    }

    @Synchronized
    fun configure(config: GatewayConfig) {
        cfg = config.ext.trip
        tripDevices = if (!cfg.enabled) emptySet() else config.devices
            .filter { it.source == Source.obd && (cfg.device == null || cfg.device == it.id) }
            .map { it.id }
            .toSet()
        if (!cfg.enabled) endTrip()
        declareTracker()
    }

    /** The bridge (re)connected: HA lost the declaration. */
    fun redeclare() = declareTracker()

    @Synchronized
    fun onLinkStatus(status: DeviceLinkStatus) {
        if (status.profileId !in tripDevices) return
        if (status.state.isLinkUp()) {
            cancelStop()
            if (recorder?.running != true) beginTrip()
        } else if (recorder?.running == true && stopJob == null) {
            val graceMs = parseDurationMs(cfg.stopGrace, DEFAULT_GRACE_MS)
            val generation = ++stopGeneration
            stopJob = scope.launch {
                delay(graceMs)
                synchronized(this@TripController) {
                    // The link may have come back while this block waited for the lock.
                    if (generation != stopGeneration) return@synchronized
                    stopJob = null
                    endTrip()
                }
            }
        }
    }

    /** Feed of every decoded sensor value (hook in BleRuntime). Must stay cheap. */
    fun onValue(deviceId: String, key: String, value: Any?) {
        if (deviceId in tripDevices) obd?.put(key, value)
    }

    @Synchronized
    fun stop() {
        cancelStop()
        endTrip()
    }

    private fun cancelStop() {
        stopGeneration++
        stopJob?.cancel()
        stopJob = null
    }

    private fun beginTrip() {
        addLocationType()
        val latest = ObdLatest(cfg.obdKeys)
        val r = TripRecorder(context, latest, cfg.keepFiles) { fix ->
            // State for the device card, without coordinates.
            ExtEntityStore.shared.put(trackerUid(), GpsState(true, fix.accuracyM, fix.speedMps))
            publish(fix)
            sensors.onFix(fix)
        }
        if (r.start()) {
            obd = latest
            recorder = r
            lastPublishMs = 0L
            ExtEntityStore.shared.put(trackerUid(), GpsState(hasFix = false))
            val dir = r.tripDir
            val id = r.tripId
            if (dir != null && id != null) sensors.start(dir, id)
            uploader.onTripStarted(id.orEmpty())
        }
    }

    private fun endTrip() {
        val r = recorder ?: return
        recorder = null
        obd = null
        val id = r.tripId
        sensors.stop()
        r.stop()
        uploader.onTripEnded(id) // FORK: after the files are closed
        ExtEntityStore.shared.put(trackerUid(), null)
        clearTracker()
    }

    private fun trackerUid() = ExtCatalog.positionUid(cfg.carId)

    private fun declareTracker() {
        val client = ws ?: return
        if (!cfg.enabled || !cfg.publishPosition) return
        client.declareEntity(
            EntityMsg(
                id = 0, uniqueId = trackerUid(), platform = "device_tracker", name = "Position",
                device = DeviceRef(cfg.carId, cfg.carId.replaceFirstChar { it.uppercase() }),
            ),
        )
    }

    /** Runs on the location thread. Position data goes only to HA, never to the log. */
    private fun publish(fix: Fix) {
        if (!cfg.publishPosition) return
        val client = ws ?: return
        val now = System.currentTimeMillis()
        val intervalMs = parseDurationMs(cfg.publishInterval, DEFAULT_PUBLISH_MS).coerceAtLeast(MIN_PUBLISH_MS)
        if (now - lastPublishMs < intervalMs) return
        if (client.connectionState.value != ConnectionState.Connected) return
        lastPublishMs = now
        val value = HashMap<String, Any?>()
        value["latitude"] = fix.lat
        value["longitude"] = fix.lon
        fix.accuracyM?.let { value["gps_accuracy"] = it.toDouble() }
        // FORK: course (deg) and speed (m/s) like the Companion tracker, for the nav card
        fix.bearing?.let { value["course"] = it.toDouble() }
        fix.speedMps?.let { value["speed"] = it.toDouble() }
        client.sendStates(listOf(trackerUid() to value))
    }

    private fun clearTracker() {
        val client = ws ?: return
        if (!cfg.publishPosition) return
        if (client.connectionState.value != ConnectionState.Connected) return
        client.sendStates(listOf(trackerUid() to mapOf("latitude" to null, "longitude" to null)))
    }

    private companion object {
        const val DEFAULT_GRACE_MS = 30_000L
        const val DEFAULT_PUBLISH_MS = 10_000L
        const val MIN_PUBLISH_MS = 1_000L
    }
}
