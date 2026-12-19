package dev.eigger.hassble.ext

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Optional top-level `ext:` block of the YAML config. Every field has a default,
 * so a config without this block behaves like upstream. See docs/FORK.md.
 */
@Serializable
data class ExtConfig(
    val obd: ExtObdConfig = ExtObdConfig(),
    val trip: ExtTripConfig = ExtTripConfig(),
    val sensors: ExtSensorsConfig = ExtSensorsConfig(),
)

/** OBD throughput diagnostics (ext/obd/ObdMetrics.kt). */
@Serializable
data class ExtObdConfig(
    /** Publish the throughput counters as diagnostic entities. */
    val metrics: Boolean = true,
    /** Time between two publications. Values below 10 s are raised to 10 s. */
    @SerialName("metrics_interval") val metricsInterval: String = "10s",
)

/** GPS trip log (ext/trip). Off by default. */
@Serializable
data class ExtTripConfig(
    val enabled: Boolean = false,
    /** Id of the car. It names the HA device and the position entity. */
    @SerialName("car_id") val carId: String = "rapid",
    /** Id of the OBD device that starts and stops the trip. Null means any OBD device. */
    val device: String? = null,
    /** Time between two positions sent to HA. Values below 1 s are raised to 1 s. */
    @SerialName("publish_interval") val publishInterval: String = "10s",
    /** Send the live position to HA as a device tracker. */
    @SerialName("publish_position") val publishPosition: Boolean = true,
    /** Number of newest trips that stay on the phone. */
    @SerialName("keep_files") val keepFiles: Int = 50,
    /** Time the OBD link may stay down before the trip ends. */
    @SerialName("stop_grace") val stopGrace: String = "30s",
    /** Sensor key in the YAML for each OBD column of the CSV. */
    @SerialName("obd_keys") val obdKeys: Map<String, String> = DEFAULT_OBD_KEYS,
) {
    companion object {
        val DEFAULT_OBD_KEYS = mapOf(
            "speed" to "speed",
            "rpm" to "rpm",
            "throttle" to "throttle",
            "load" to "load",
            "map" to "map",
        )
    }
}

/**
 * Motion sensors and road roughness (ext/sensors). Off by default.
 * Runs only while a trip runs, so `ext.trip.enabled` must be on too.
 */
@Serializable
data class ExtSensorsConfig(
    val enabled: Boolean = false,
    /** Sample rate of the motion sensors in Hz. Range 5 to 100. */
    @SerialName("rate_hz") val rateHz: Int = 50,
    /** Length of one road segment in metres. */
    @SerialName("segment_m") val segmentM: Double = 100.0,
    /** Segments slower than this are skipped. */
    @SerialName("min_speed_kmh") val minSpeedKmh: Double = 15.0,
    /** Score = rms / speed^k, with speed in m/s. */
    @SerialName("speed_exponent") val speedExponent: Double = 1.0,
)
