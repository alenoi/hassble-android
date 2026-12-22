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
    val diag: ExtDiagConfig = ExtDiagConfig(),
    val upload: ExtUploadConfig = ExtUploadConfig(),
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
    /** Id of the OBD device whose link and engine speed run the trip. Null means any OBD device. */
    val device: String? = null,
    /** Time between two positions sent to HA. Values below 1 s are raised to 1 s. */
    @SerialName("publish_interval") val publishInterval: String = "10s",
    /** Send the live position to HA as a device tracker. */
    @SerialName("publish_position") val publishPosition: Boolean = true,
    /** Number of newest trips that stay on the phone. */
    @SerialName("keep_files") val keepFiles: Int = 50,
    /** Time the OBD link may stay down before the trip ends. */
    @SerialName("stop_grace") val stopGrace: String = "30s",
    /** Time without an engine speed above 0 before the trip ends. Needs `rpm` in [obdKeys]. */
    @SerialName("engine_off_grace") val engineOffGrace: String = "3m",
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
    /** Time between two longitudinal and lateral acceleration values. Values below 1 s are raised to 1 s. */
    @SerialName("accel_publish_interval") val accelPublishInterval: String = "1s",
)

/**
 * Diagnostics (ext/diag): PID discovery, mode 22 DIDs, fault codes, report and clear.
 * Off by default. Every command goes through the poll loop of the OBD device.
 */
@Serializable
data class ExtDiagConfig(
    val enabled: Boolean = false,
    /** Id of the OBD device that gets the diagnostics. Null means every OBD device. */
    val device: String? = null,
    /** Find the supported mode 01 PIDs and publish those that are not polled fast. */
    @SerialName("discover_pids") val discoverPids: Boolean = true,
    /** Time between two reads of one discovered PID. Minimum 5 s. */
    @SerialName("pid_interval") val pidInterval: String = "30s",
    /** Time between two reads of one DID. Minimum 5 s. */
    @SerialName("did_interval") val didInterval: String = "60s",
    /** Smallest time between two slow requests. The fast polling gets the rest of the time. */
    @SerialName("min_gap") val minGap: String = "1s",
    /** Time between two fault code reads (modes 03, 07, 0A). Minimum 30 s. */
    @SerialName("dtc_interval") val dtcInterval: String = "5m",
    /** Folder in the HA media source `local`. The fault reports go there. */
    @SerialName("report_dir") val reportDir: String = "rapid_reports",
    /** Number of newest reports that stay on the phone. Minimum 1. */
    @SerialName("keep_reports") val keepReports: Int = 20,
    /** Read the VIN (mode 09 PID 02) into the report. The log never gets it. */
    @SerialName("report_vin") val reportVin: Boolean = false,
    /** Mode 22 data identifiers. Empty means none. */
    val dids: List<ExtDidConfig> = emptyList(),
)

/** One mode 22 data identifier. The formula uses the bytes after `62 <did>` as a, b, c, d. */
@Serializable
data class ExtDidConfig(
    /** CAN request header of the ECU, for example `7E0`. */
    val header: String = "7E0",
    /** Two bytes as hex, for example `147F`. */
    val did: String,
    /** Short id. Names the HA entity. Default is `did_<hex>`. */
    val key: String? = null,
    val name: String,
    val unit: String? = null,
    val formula: String = "a",
    /** Decimals of the HA display. */
    @SerialName("accuracy_decimals") val accuracyDecimals: Int? = null,
)

/**
 * Upload of each finished trip to the HA media source (ext/trip/TripUploader.kt).
 * It works with `ext.trip.enabled`. The files hold the full track, with positions.
 * The upload goes over any network, mobile data too.
 */
@Serializable
data class ExtUploadConfig(
    val enabled: Boolean = true,
    /** Folder in the HA media source `local`. The trip files go there. */
    val dir: String = "rapid_trips",
)
