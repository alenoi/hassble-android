package dev.eigger.hassble.ext.sensors

import android.content.Context
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.ext.ExtCatalog
import dev.eigger.hassble.ext.ExtEntityStore
import dev.eigger.hassble.ext.ExtSensorsConfig
import dev.eigger.hassble.ext.trip.Fix
import dev.eigger.hassble.net.ConnectionState
import dev.eigger.hassble.net.DeviceRef
import dev.eigger.hassble.net.EntityMsg
import dev.eigger.hassble.net.HaWsClient
import java.io.File

/**
 * Owns the [ImuRecorder] of the running trip and sends the roughness of the last
 * segment and the car acceleration to HA. TripController calls [start], [stop] and [onFix].
 */
class SensorsController(private val context: Context) {
    private var cfg = ExtSensorsConfig()
    private var carId = "rapid"
    private var recorder: ImuRecorder? = null

    @Volatile
    private var ws: HaWsClient? = null

    fun attach(client: HaWsClient?) {
        ws = client
        declareSensor()
    }

    @Synchronized
    fun configure(config: GatewayConfig) {
        cfg = config.ext.sensors
        carId = config.ext.trip.carId
        if (!cfg.enabled) stop()
        declareSensor()
    }

    fun redeclare() = declareSensor()

    /** A trip started: record into [dir]. */
    @Synchronized
    fun start(dir: File, tripId: String) {
        if (!cfg.enabled || recorder != null) return
        val r = ImuRecorder(context, dir, tripId, cfg, ::publish, ::publishAcceleration)
        if (r.start()) recorder = r
    }

    @Synchronized
    fun stop() {
        recorder?.stop()
        recorder = null
    }

    /** One GPS fix of the running trip. */
    fun onFix(fix: Fix) {
        recorder?.onFix(fix)
    }

    private fun declareSensor() {
        val client = ws ?: return
        if (!cfg.enabled) return
        val ref = DeviceRef(carId, carId.replaceFirstChar { it.uppercase() })
        client.declareEntity(
            EntityMsg(
                id = 0, uniqueId = ExtCatalog.roughnessUid(carId), platform = "sensor",
                name = ExtCatalog.NAME_ROUGHNESS, device = ref,
                stateClass = "measurement", suggestedDisplayPrecision = ExtCatalog.ROUGHNESS_DECIMALS,
                icon = "mdi:road-variant",
            ),
        )
        // No device class: HA has none for acceleration.
        for ((uid, name) in listOf(
            ExtCatalog.accelLongUid(carId) to ExtCatalog.NAME_ACCEL_LONG,
            ExtCatalog.accelLatUid(carId) to ExtCatalog.NAME_ACCEL_LAT,
        )) {
            client.declareEntity(
                EntityMsg(
                    id = 0, uniqueId = uid, platform = "sensor", name = name, device = ref,
                    unit = ExtCatalog.ACCEL_UNIT, stateClass = "measurement",
                    suggestedDisplayPrecision = ExtCatalog.ACCEL_DECIMALS,
                ),
            )
        }
    }

    /** Only the index goes to HA, never the position of the segment. */
    private fun publish(seg: RoughnessEstimator.Segment) =
        send(listOf(ExtCatalog.roughnessUid(carId) to seg.roughIdx))

    private fun publishAcceleration(a: CarAcceleration.Mean) =
        send(listOf(ExtCatalog.accelLongUid(carId) to a.longitudinal, ExtCatalog.accelLatUid(carId) to a.lateral))

    private fun send(states: List<Pair<String, Double>>) {
        for ((uid, value) in states) ExtEntityStore.shared.put(uid, value)
        val client = ws ?: return
        if (client.connectionState.value != ConnectionState.Connected) return
        client.sendStates(states)
    }
}
