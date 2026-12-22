package dev.eigger.hassble.ext.trip

import android.content.Context
import android.os.SystemClock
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
 * Starts and stops the trip with the car engine, and sends the live position to HA.
 * [TripGate] has the rules: engine speed on a live OBD link, `stop_grace` and `engine_off_grace`.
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
    private val gate = TripGate()
    private var endJob: Job? = null
    private var lastPublishMs = 0L
    private var endGeneration = 0

    /** Time of the last failed start. Null: the next rpm value may try at once. */
    private var startFailedAtMs: Long? = null

    /** Sensor key of the engine speed. Null: the config names none. */
    @Volatile
    private var rpmKey: String? = null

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
        rpmKey = cfg.obdKeys["rpm"]
        gate.configure(
            needsRpm = rpmKey != null,
            stopGraceMs = parseDurationMs(cfg.stopGrace, DEFAULT_GRACE_MS),
            engineOffGraceMs = parseDurationMs(cfg.engineOffGrace, DEFAULT_ENGINE_OFF_MS),
        )
        if (cfg.enabled) {
            armEndTimer() // the graces may have changed
        } else {
            gate.onLink(false)
            endTrip()
        }
        declareTracker()
    }

    /** The bridge (re)connected: HA lost the declaration. */
    fun redeclare() = declareTracker()

    @Synchronized
    fun onLinkStatus(status: DeviceLinkStatus) {
        if (status.profileId !in tripDevices) return
        val changed = gate.onLink(status.state.isLinkUp())
        if (gate.beginsWithLink && recorder?.running != true) beginTrip()
        if (changed) armEndTimer()
    }

    /** Feed of every decoded sensor value (hook in BleRuntime). Must stay cheap. */
    fun onValue(deviceId: String, key: String, value: Any?) {
        if (deviceId !in tripDevices) return
        if (key == rpmKey) onRpm(value) // first, so that a new trip gets this value too
        obd?.put(key, value)
    }

    /** Takes the lock only for a running engine. */
    private fun onRpm(value: Any?) {
        val rpm = (value as? Number)?.toDouble() ?: return
        if (rpm <= 0.0) return
        synchronized(this) {
            if (!gate.onRpm(rpm) || recorder?.running == true) return
            // rpm comes several times a second: do not repeat a failed start (no permission) each time.
            val now = SystemClock.elapsedRealtime()
            if (startFailedAtMs?.let { now - it < START_RETRY_MS } == true) return
            beginTrip()
            startFailedAtMs = if (recorder == null) now else null
        }
    }

    @Synchronized
    fun stop() {
        // A late value or link status of the stopping BLE runtime must not start a trip.
        tripDevices = emptySet()
        gate.onLink(false)
        endTrip()
    }

    /**
     * Arm the timer that ends the running trip. Call it again when the end can move earlier.
     * An rpm value only moves the end later: the timer sees that when it wakes.
     */
    private fun armEndTimer() {
        cancelEndTimer()
        if (recorder == null) return
        val firstMs = gate.msUntilEnd() ?: return
        val generation = endGeneration
        endJob = scope.launch {
            var waitMs = firstMs
            while (true) {
                delay(waitMs)
                synchronized(this@TripController) {
                    // The timer may have been replaced while this block waited for the lock.
                    if (generation != endGeneration) return@launch
                    waitMs = gate.msUntilEnd() ?: return@launch
                    if (waitMs <= 0) {
                        endTrip()
                        return@launch
                    }
                }
            }
        }
    }

    private fun cancelEndTimer() {
        endGeneration++
        endJob?.cancel()
        endJob = null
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
            armEndTimer()
        }
    }

    private fun endTrip() {
        cancelEndTimer()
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
        const val DEFAULT_ENGINE_OFF_MS = 180_000L
        const val START_RETRY_MS = 30_000L
        const val DEFAULT_PUBLISH_MS = 10_000L
        const val MIN_PUBLISH_MS = 1_000L
    }
}
