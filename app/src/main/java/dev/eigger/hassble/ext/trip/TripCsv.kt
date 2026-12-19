package dev.eigger.hassble.ext.trip

import java.util.Locale

/** One GPS fix. Optional parts are null when the receiver gave none. */
data class Fix(
    /** UTC time of the fix, in epoch milliseconds. */
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double?,
    val speedMps: Float?,
    val accuracyM: Float?,
    val bearing: Float?,
)

/** CSV format of one trip: GPS columns first, then the latest OBD values. */
object TripCsv {
    /** OBD columns, in file order. */
    val OBD_COLUMNS = listOf("speed", "rpm", "throttle", "load", "map")

    val GPS_COLUMNS = listOf("t_ms", "lat", "lon", "alt", "speed_mps", "acc_m", "bearing")

    val HEADER: String = (GPS_COLUMNS + OBD_COLUMNS.map { "obd_$it" }).joinToString(",")

    /** One row. [obd] has the value of each OBD column, or null for an empty cell. */
    fun row(fix: Fix, obd: (String) -> Double?): String {
        val cells = ArrayList<String>(GPS_COLUMNS.size + OBD_COLUMNS.size)
        cells += fix.timeMs.toString()
        cells += num(fix.lat, 7)
        cells += num(fix.lon, 7)
        cells += fix.alt?.let { num(it, 1) }.orEmpty()
        cells += fix.speedMps?.let { num(it.toDouble(), 2) }.orEmpty()
        cells += fix.accuracyM?.let { num(it.toDouble(), 1) }.orEmpty()
        cells += fix.bearing?.let { num(it.toDouble(), 1) }.orEmpty()
        for (c in OBD_COLUMNS) cells += obd(c)?.let { num(it, 2) }.orEmpty()
        return cells.joinToString(",")
    }

    /** Fixed decimals, with a dot in every locale. */
    fun num(v: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", v)
}
