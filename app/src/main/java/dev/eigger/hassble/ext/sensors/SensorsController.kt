package dev.eigger.hassble.ext.sensors

import android.content.Context
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.ext.ExtSensorsConfig
import dev.eigger.hassble.ext.trip.Fix
import dev.eigger.hassble.net.ConnectionState
import dev.eigger.hassble.net.DeviceRef
import dev.eigger.hassble.net.EntityMsg
import dev.eigger.hassble.net.HaWsClient
import java.io.File

/**
 * Owns the [ImuRecorder] of the running trip and sends the roughness of the last
 * segment to HA. TripController calls [start], [stop] and [onFix].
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
        val r = ImuRecorder(context, dir, tripId, cfg, ::publish)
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

    private fun uid() = "${carId}_rough_idx"

    private fun declareSensor() {
        val client = ws ?: return
        if (!cfg.enabled) return
        client.declareEntity(
            EntityMsg(
                id = 0, uniqueId = uid(), platform = "sensor", name = "Road roughness",
                device = DeviceRef(carId, carId.replaceFirstChar { it.uppercase() }),
                stateClass = "measurement", suggestedDisplayPrecision = 3,
                icon = "mdi:road-variant",
            ),
        )
    }

    /** Only the index goes to HA, never the position of the segment. */
    private fun publish(seg: RoughnessEstimator.Segment) {
        val client = ws ?: return
        if (client.connectionState.value != ConnectionState.Connected) return
        client.sendStates(listOf(uid() to seg.roughIdx))
    }
}
