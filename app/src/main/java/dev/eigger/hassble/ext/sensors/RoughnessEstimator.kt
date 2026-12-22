package dev.eigger.hassble.ext.sensors

import dev.eigger.hassble.ext.trip.Fix
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Road roughness for each stretch of road of about [segmentM] metres.
 *
 * Input: world-frame vertical acceleration samples (about 50 Hz) and GPS fixes.
 * The samples pass a high-pass filter (removes gravity and slow body motion) and a
 * low-pass filter (removes sensor noise). A segment closes when the fixes add up to
 * [segmentM]. Its score is `rms / v^speedExponent`, with rms in m/s2 and v in m/s.
 * A segment slower than [minSpeedMps] is dropped. Pure Kotlin. Not thread safe.
 */
class RoughnessEstimator(
    private val segmentM: Double = 100.0,
    private val minSpeedMps: Double = 15.0 / 3.6,
    private val speedExponent: Double = 1.0,
    highPassHz: Double = 0.5,
    lowPassHz: Double = 20.0,
    private val maxFixGapMs: Long = 5_000L,
    /** Called for each stretch that closes without a segment. No position is passed. */
    private val onDropped: (reason: DropReason, lengthM: Double, speedMps: Double) -> Unit = { _, _, _ -> },
) {
    /** Why a stretch of road gives no segment. */
    enum class DropReason(val text: String) {
        /** Fixes more than `maxFixGapMs` apart, or time went back. */
        GAP("fix gap"),
        TOO_SLOW("too slow"),
        NO_SAMPLES("no samples"),
    }

    /** One closed stretch of road. Position is the end of the stretch. */
    data class Segment(
        val startMs: Long,
        val endMs: Long,
        val lat: Double,
        val lon: Double,
        val lengthM: Double,
        val speedMps: Double,
        /** RMS of the filtered vertical acceleration, m/s2. */
        val rms: Double,
        /** Largest filtered vertical acceleration, in g. */
        val peakG: Double,
        val roughIdx: Double,
    )

    private val hpRc = 1.0 / (2 * PI * highPassHz)
    private val lpRc = 1.0 / (2 * PI * lowPassHz)

    // filter state
    private var lastSampleMs = -1L
    private var prevIn = 0.0
    private var hp = 0.0
    private var lp1 = 0.0
    private var lp2 = 0.0

    // segment state
    private var lastFix: Fix? = null
    private var segStartMs = -1L
    private var segDistM = 0.0
    private var sumSq = 0.0
    private var count = 0
    private var peak = 0.0

    /** One vertical acceleration sample in m/s2, gravity included. */
    fun onSample(tMs: Long, azWorld: Double) {
        if (!azWorld.isFinite()) return
        val y = filter(tMs, azWorld)
        if (segStartMs >= 0 && tMs >= segStartMs) {
            sumSq += y * y
            count++
            peak = maxOf(peak, abs(y))
        }
    }

    /** One GPS fix. Returns the segment that this fix closes, or null. */
    fun onFix(fix: Fix): Segment? {
        val prev = lastFix
        lastFix = fix
        if (prev == null || fix.timeMs <= prev.timeMs || fix.timeMs - prev.timeMs > maxFixGapMs) {
            if (prev != null && segDistM > 0.0) onDropped(DropReason.GAP, segDistM, averageSpeed(prev.timeMs))
            startSegment(fix)
            return null
        }
        segDistM += distanceM(prev.lat, prev.lon, fix.lat, fix.lon)
        if (segDistM < segmentM) return null
        val speed = averageSpeed(fix.timeMs)
        val result = if (speed >= minSpeedMps && count > 0) {
            val rms = sqrt(sumSq / count)
            Segment(
                startMs = segStartMs, endMs = fix.timeMs, lat = fix.lat, lon = fix.lon,
                lengthM = segDistM, speedMps = speed, rms = rms, peakG = peak / G,
                roughIdx = rms / speed.pow(speedExponent),
            )
        } else {
            onDropped(if (speed < minSpeedMps) DropReason.TOO_SLOW else DropReason.NO_SAMPLES, segDistM, speed)
            null
        }
        startSegment(fix)
        return result
    }

    /** Speed over the open segment, up to [untilMs], in m/s. */
    private fun averageSpeed(untilMs: Long): Double {
        val seconds = (untilMs - segStartMs) / 1000.0
        return if (seconds > 0) segDistM / seconds else 0.0
    }

    private fun startSegment(fix: Fix) {
        segStartMs = fix.timeMs
        segDistM = 0.0
        sumSq = 0.0
        count = 0
        peak = 0.0
    }

    /** High-pass (first order) then low-pass (two first-order stages), with the real time step. */
    private fun filter(tMs: Long, x: Double): Double {
        val dtMs = tMs - lastSampleMs
        if (lastSampleMs < 0 || dtMs <= 0 || dtMs > MAX_SAMPLE_GAP_MS) {
            // First sample or a gap: restart the filters without a jump.
            lastSampleMs = tMs
            prevIn = x
            hp = 0.0
            lp1 = 0.0
            lp2 = 0.0
            return 0.0
        }
        val dt = dtMs / 1000.0
        lastSampleMs = tMs
        val hpA = hpRc / (hpRc + dt)
        hp = hpA * (hp + x - prevIn)
        prevIn = x
        val lpA = dt / (lpRc + dt)
        lp1 += lpA * (hp - lp1)
        lp2 += lpA * (lp1 - lp2)
        return lp2
    }

    companion object {
        const val G = 9.80665
        private const val MAX_SAMPLE_GAP_MS = 1_000L
        private const val EARTH_RADIUS_M = 6_371_000.0

        /** Great-circle distance in metres (haversine). */
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dp = p2 - p1
            val dl = Math.toRadians(lon2 - lon1)
            val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
            return 2 * EARTH_RADIUS_M * asin(sqrt(a))
        }
    }
}
