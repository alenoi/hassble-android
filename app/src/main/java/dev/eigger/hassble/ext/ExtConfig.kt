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
)

/** OBD throughput diagnostics (ext/obd/ObdMetrics.kt). */
@Serializable
data class ExtObdConfig(
    /** Publish the throughput counters as diagnostic entities. */
    val metrics: Boolean = true,
    /** Time between two publications. Values below 10 s are raised to 10 s. */
    @SerialName("metrics_interval") val metricsInterval: String = "10s",
)
