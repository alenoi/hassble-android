package dev.eigger.hassble.ext

import dev.eigger.hassble.config.DeviceConfig
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.config.Source
import dev.eigger.hassble.ext.diag.DiagController
import dev.eigger.hassble.ext.diag.DiagSettings

/** One row of the "Extra sensors" section. */
data class ExtRow(val info: ExtInfo, val last: ExtValue?)

/** Ids and names of the extra entities, and the rows of a device card. */
object ExtCatalog {
    const val NAME_ROUGHNESS = "Road roughness"
    const val NAME_ACCEL_LONG = "Longitudinal acceleration"
    const val NAME_ACCEL_LAT = "Lateral acceleration"
    const val ACCEL_UNIT = "m/s²"
    const val ACCEL_DECIMALS = 2
    const val ROUGHNESS_DECIMALS = 3

    fun positionUid(carId: String) = "${carId}_position"

    fun roughnessUid(carId: String) = "${carId}_rough_idx"

    fun accelLongUid(carId: String) = "${carId}_accel_long"

    fun accelLatUid(carId: String) = "${carId}_accel_lat"

    fun diagUid(deviceId: String, suffix: String) = "${deviceId}_diag_$suffix"

    /**
     * The entities that [config] promises on the card of [device], known before any value.
     * The car entities go to the card of `ext.trip.device`, else of `ext.diag.device`,
     * else to every OBD card.
     */
    fun expected(config: GatewayConfig?, device: DeviceConfig): List<ExtInfo> {
        if (config == null || device.source != Source.obd) return emptyList()
        val ext = config.ext
        val out = ArrayList<ExtInfo>()
        val diagDevice = ext.diag.device
            ?.takeIf { id -> ext.diag.enabled && config.devices.any { it.id == id && it.source == Source.obd } }
        val carDevice = ext.trip.device ?: diagDevice
        if (ext.trip.enabled && (carDevice == null || carDevice == device.id)) {
            val car = ext.trip.carId
            out += ExtInfo(positionUid(car), ExtGroup.GPS, "GPS")
            if (ext.sensors.enabled) {
                out += ExtInfo(accelLongUid(car), ExtGroup.ACCEL, NAME_ACCEL_LONG, ACCEL_UNIT, ACCEL_DECIMALS)
                out += ExtInfo(accelLatUid(car), ExtGroup.ACCEL, NAME_ACCEL_LAT, ACCEL_UNIT, ACCEL_DECIMALS)
                out += ExtInfo(roughnessUid(car), ExtGroup.ROUGHNESS, NAME_ROUGHNESS, decimals = ROUGHNESS_DECIMALS)
            }
        }
        if (ext.diag.enabled && (ext.diag.device == null || ext.diag.device == device.id)) {
            for (did in DiagSettings.from(ext.diag).dids) {
                val text = "${did.key} ${did.name}".lowercase()
                val group = when {
                    "knock" in text -> ExtGroup.KNOCK
                    "misfire" in text -> ExtGroup.MISFIRE
                    else -> ExtGroup.DID
                }
                out += ExtInfo(
                    diagUid(device.id, did.key), group, did.name, did.unit,
                    did.decimals ?: DiagController.DEFAULT_DID_DECIMALS,
                )
            }
            for ((suffix, name) in DiagController.FAULT_ENTITIES) {
                out += ExtInfo(diagUid(device.id, suffix), ExtGroup.DTC, name)
            }
        }
        return out.sortedBy { it.group }
    }

    /** [expected] and the discovered PIDs of [deviceId], in display order, with the last values. */
    fun rows(expected: List<ExtInfo>, deviceId: String, snapshot: ExtSnapshot): List<ExtRow> {
        val pids = snapshot.found.values.filter { it.owner == deviceId }.sortedBy { it.uid }
        return (expected + pids).distinctBy { it.uid }.sortedBy { it.group }
            .map { ExtRow(it, snapshot.values[it.uid]) }
    }
}
