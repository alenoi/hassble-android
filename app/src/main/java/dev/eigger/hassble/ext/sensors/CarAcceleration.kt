package dev.eigger.hassble.ext.sensors

import kotlin.math.cos
import kotlin.math.sin

/**
 * Acceleration along and across the direction of travel, as the mean of each window
 * of [windowMs]. Input: linear acceleration in the world frame of the rotation vector
 * (east, magnetic north) and GPS fixes. Times are in milliseconds of one clock.
 * Pure Kotlin. Not thread safe.
 */
class CarAcceleration(private val windowMs: Long) {
    /** m/s2. [longitudinal] is positive when the car speeds up, [lateral] in a right turn. */
    data class Mean(val longitudinal: Double, val lateral: Double)

    private var bearingDeg = 0.0
    private var declinationDeg = 0.0
    private var bearingAtMs: Long? = null

    private var windowStartMs: Long? = null
    private var sumLong = 0.0
    private var sumLat = 0.0
    private var count = 0

    /**
     * One GPS fix. Its course counts only at [MIN_SPEED_MPS] or faster, because GPS has
     * no good course at walking speed. [declination] is magnetic north east of true north.
     */
    fun onFix(nowMs: Long, speedMps: Float?, bearing: Float?, declination: Float) {
        if (speedMps == null || bearing == null || speedMps < MIN_SPEED_MPS) return
        bearingDeg = bearing.toDouble()
        declinationDeg = declination.toDouble()
        bearingAtMs = nowMs
    }

    /** One sample. Returns the mean of the window that this sample closes, or null. */
    fun onSample(tMs: Long, east: Double, north: Double): Mean? {
        var closed: Mean? = null
        val start = windowStartMs
        if (start == null) {
            windowStartMs = tMs
        } else if (tMs - start >= windowMs) {
            // After a gap in the samples the old window is out of date, so it is dropped.
            if (count > 0 && tMs - start < 2 * windowMs) closed = Mean(sumLong / count, sumLat / count)
            windowStartMs = tMs
            sumLong = 0.0
            sumLat = 0.0
            count = 0
        }
        val at = bearingAtMs
        // Without a recent course the sample has no direction, and does not count.
        if (at != null && tMs - at <= BEARING_HOLD_MS && east.isFinite() && north.isFinite()) {
            val a = project(east, north, bearingDeg, declinationDeg)
            sumLong += a.longitudinal
            sumLat += a.lateral
            count++
        }
        return closed
    }

    companion object {
        const val MIN_SPEED_MPS = 3.0f
        const val BEARING_HOLD_MS = 10_000L

        /** Split a magnetic-frame vector along and right of the true course [bearingDeg]. */
        fun project(east: Double, north: Double, bearingDeg: Double, declinationDeg: Double): Mean {
            val d = Math.toRadians(declinationDeg)
            val trueEast = east * cos(d) + north * sin(d)
            val trueNorth = north * cos(d) - east * sin(d)
            val b = Math.toRadians(bearingDeg)
            return Mean(
                longitudinal = trueEast * sin(b) + trueNorth * cos(b),
                lateral = trueEast * cos(b) - trueNorth * sin(b),
            )
        }
    }
}
