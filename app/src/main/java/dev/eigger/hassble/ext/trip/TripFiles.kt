package dev.eigger.hassble.ext.trip

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * File names of the trip folder and the rotation rule.
 * One trip owns `trip_<stamp>.csv` and `trip_<stamp>.gpx`. Later phases add
 * `imu_trip_<stamp>.csv` and `segments_trip_<stamp>.csv`. All of them rotate together.
 */
object TripFiles {
    private val NAME = Regex("^(?:imu_|segments_)?(trip_\\d{8}_\\d{6})\\.(?:csv|gpx)$")

    /** Id of a new trip, from the local time: `trip_20261219_153012`. */
    fun newTripId(nowMs: Long): String =
        "trip_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(nowMs))

    /** Trip id of a file name, or null for a file that is not ours. */
    fun tripIdOf(fileName: String): String? = NAME.matchEntire(fileName)?.groupValues?.get(1)

    /** Names to delete so that only the newest [keep] trips stay. Foreign files stay. */
    fun filesToDelete(names: List<String>, keep: Int): List<String> {
        val ids = names.mapNotNull { tripIdOf(it) }.distinct().sortedDescending()
        val drop = ids.drop(keep.coerceAtLeast(1)).toSet()
        return names.filter { tripIdOf(it) in drop }
    }
}
