package dev.eigger.hassble.ext.trip

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * File names of the trip folder and the rotation rule.
 * One trip owns `trip_<stamp>.csv` and `trip_<stamp>.gpx`. Later phases add
 * `imu_trip_<stamp>.csv` and `segments_trip_<stamp>.csv`. All of them rotate together.
 * A marker `trip_<stamp>.up` means the trip waits for its upload (see [TripQueue]).
 * Rotation keeps the trips with a marker, up to [MAX_PENDING].
 */
object TripFiles {
    private val NAME = Regex("^(?:imu_|segments_)?(trip_\\d{8}_\\d{6})\\.(?:csv|gpx|up)$")
    private val PENDING = Regex("^(trip_\\d{8}_\\d{6})\\.up$")
    private val TRIP_CSV = Regex("^(trip_\\d{8}_\\d{6})\\.csv$")

    /** Most queued trips that rotation keeps. Older queued trips rotate out like the others. */
    const val MAX_PENDING = 200

    fun markerName(id: String) = "$id.up"

    /** Trip id of an upload marker name, or null. */
    fun pendingIdOf(fileName: String): String? = PENDING.matchEntire(fileName)?.groupValues?.get(1)

    /** Trip id of a trip CSV name (not the IMU or segments CSV), or null. */
    fun csvIdOf(fileName: String): String? = TRIP_CSV.matchEntire(fileName)?.groupValues?.get(1)

    /** Id of a new trip, from the local time: `trip_20261219_153012`. */
    fun newTripId(nowMs: Long): String =
        "trip_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(nowMs))

    /** Trip id of a file name, or null for a file that is not ours. */
    fun tripIdOf(fileName: String): String? = NAME.matchEntire(fileName)?.groupValues?.get(1)

    /**
     * Names to delete so that only the newest [keep] trips stay. Foreign files stay.
     * A trip that waits for its upload stays too.
     */
    fun filesToDelete(names: List<String>, keep: Int): List<String> {
        val ids = names.mapNotNull { tripIdOf(it) }.distinct().sortedDescending()
        val queued = names.mapNotNull { pendingIdOf(it) }.distinct().sortedDescending().take(MAX_PENDING).toSet()
        val drop = ids.drop(keep.coerceAtLeast(1)).filter { it !in queued }.toSet()
        return names.filter { tripIdOf(it) in drop }
    }
}
