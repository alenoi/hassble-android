package dev.eigger.hassble.ext.sensors

import dev.eigger.hassble.ext.trip.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class RoughnessEstimatorTest {
    private val g = RoughnessEstimator.G
    private val metresPerDegLat = 111_194.9

    /** Rotation matrix of an axis-angle turn (Rodrigues). Device to world. */
    private fun rotation(ax: Double, ay: Double, az: Double, angle: Double): Array<DoubleArray> {
        val n = sqrt(ax * ax + ay * ay + az * az)
        val x = ax / n
        val y = ay / n
        val z = az / n
        val c = cos(angle)
        val s = sin(angle)
        val t = 1 - c
        return arrayOf(
            doubleArrayOf(t * x * x + c, t * x * y - s * z, t * x * z + s * y),
            doubleArrayOf(t * x * y + s * z, t * y * y + c, t * y * z - s * x),
            doubleArrayOf(t * x * z - s * y, t * y * z + s * x, t * z * z + c),
        )
    }

    private fun quaternion(ax: Double, ay: Double, az: Double, angle: Double): FloatArray {
        val n = sqrt(ax * ax + ay * ay + az * az)
        val h = sin(angle / 2) / n
        return floatArrayOf((ax * h).toFloat(), (ay * h).toFloat(), (az * h).toFloat(), cos(angle / 2).toFloat())
    }

    /** Device-frame vector of a world vector (0, 0, up): R transposed times the vector. */
    private fun deviceVector(r: Array<DoubleArray>, up: Double) =
        floatArrayOf((r[2][0] * up).toFloat(), (r[2][1] * up).toFloat(), (r[2][2] * up).toFloat())

    /** The phone lies flat, stands upright in portrait, or stands rotated into landscape and tilted. */
    private val poses = listOf(
        doubleArrayOf(0.0, 0.0, 1.0, 0.0),
        doubleArrayOf(1.0, 0.0, 0.0, PI / 2),
        doubleArrayOf(1.0, 2.0, 3.0, 2.2),
    )

    private fun fixes(speedMps: Double, seconds: Int): List<Fix> = (0..seconds).map {
        Fix(1_000_000L + it * 1000L, 47.5 + speedMps * it / metresPerDegLat, 19.0, null, null, null, null)
    }

    /** One drive: GPS at 1 Hz, accelerometer at 50 Hz with a vertical wave of [amp] m/s2 at [freqHz]. */
    private fun drive(
        amp: Double,
        pose: DoubleArray = poses[0],
        speedMps: Double = 15.0,
        freqHz: Double = 4.0,
        seconds: Int = 40,
        est: RoughnessEstimator = RoughnessEstimator(),
    ): List<RoughnessEstimator.Segment> {
        val r = rotation(pose[0], pose[1], pose[2], pose[3])
        val q = quaternion(pose[0], pose[1], pose[2], pose[3])
        val out = mutableListOf<RoughnessEstimator.Segment>()
        val gps = fixes(speedMps, seconds)
        var next = 0
        var t = 1_000_000L
        while (next < gps.size) {
            val up = g + amp * sin(2 * PI * freqHz * (t - 1_000_000L) / 1000.0)
            est.onSample(t, Orientation.verticalComponent(q, deviceVector(r, up)))
            t += 20
            while (next < gps.size && gps[next].timeMs <= t) est.onFix(gps[next++])?.let(out::add)
        }
        return out
    }

    @Test
    fun `vertical component does not depend on the phone pose`() {
        for (p in poses) {
            val r = rotation(p[0], p[1], p[2], p[3])
            val v = Orientation.verticalComponent(quaternion(p[0], p[1], p[2], p[3]), deviceVector(r, 7.5))
            assertEquals(7.5, v, 1e-4)
        }
    }

    @Test
    fun `the same road scores the same in three phone orientations within 10 percent`() {
        val scores = poses.map { drive(amp = 0.8, pose = it).drop(1).map { s -> s.roughIdx }.average() }
        val mean = scores.average()
        assertTrue(mean > 0.0)
        for (s in scores) assertEquals(mean, s, mean * 0.10)
    }

    @Test
    fun `a rough road scores higher than a smooth road`() {
        val smooth = drive(amp = 0.2).drop(1).map { it.roughIdx }.average()
        val rough = drive(amp = 1.5).drop(1).map { it.roughIdx }.average()
        assertTrue("rough $rough smooth $smooth", rough > 4 * smooth)
    }

    @Test
    fun `the score is rms over speed and peak is in g`() {
        val seg = drive(amp = 1.0, seconds = 20).last()
        assertEquals(seg.rms / seg.speedMps, seg.roughIdx, 1e-9)
        assertEquals(15.0, seg.speedMps, 0.5)
        assertTrue(seg.lengthM >= 100.0)
        assertTrue("peak ${seg.peakG}", seg.peakG in 0.05..0.12) // amplitude 1 m/s2 is about 0.10 g
    }

    @Test
    fun `speed exponent changes the score`() {
        val k1 = drive(amp = 1.0, est = RoughnessEstimator(speedExponent = 1.0)).last().roughIdx
        val k2 = drive(amp = 1.0, est = RoughnessEstimator(speedExponent = 2.0)).last().roughIdx
        assertEquals(15.0, k1 / k2, 1.0)
    }

    @Test
    fun `slow segments are skipped`() {
        // 10 km/h: 100 m take 36 s. 3 m/s = 10.8 km/h is below the limit of 15 km/h.
        assertTrue(drive(amp = 1.0, speedMps = 3.0, seconds = 120).isEmpty())
        assertTrue(drive(amp = 1.0, speedMps = 5.0, seconds = 60).isNotEmpty())
    }

    @Test
    fun `a dropped stretch is reported with its reason, length and speed`() {
        val drops = mutableListOf<Triple<RoughnessEstimator.DropReason, Double, Double>>()
        val est = RoughnessEstimator { reason, len, speed -> drops += Triple(reason, len, speed) }
        // 3 m/s is below the limit: the stretch closes after 100 m without a segment.
        assertTrue(drive(amp = 1.0, speedMps = 3.0, seconds = 40, est = est).isEmpty())
        assertEquals(RoughnessEstimator.DropReason.TOO_SLOW, drops.first().first)
        assertTrue(drops.first().second >= 100.0)
        assertEquals(3.0, drops.first().third, 0.2)

        drops.clear()
        val gapEst = RoughnessEstimator { reason, len, speed -> drops += Triple(reason, len, speed) }
        val a = Fix(0, 47.5, 19.0, null, null, null, null)
        gapEst.onFix(a)
        gapEst.onFix(a.copy(timeMs = 1_000, lat = 47.5 + 20 / metresPerDegLat))
        gapEst.onFix(a.copy(timeMs = 30_000, lat = 47.5 + 60 / metresPerDegLat))
        assertEquals(RoughnessEstimator.DropReason.GAP, drops.single().first)
        assertEquals(20.0, drops.single().second, 1.0)
    }

    @Test
    fun `a gap in the GPS restarts the segment`() {
        val est = RoughnessEstimator()
        val a = Fix(0, 47.5, 19.0, null, null, null, null)
        assertEquals(null, est.onFix(a))
        // 20 s later and 300 m away: the gap is longer than the limit, so no segment.
        val far = a.copy(timeMs = 20_000, lat = 47.5 + 300 / metresPerDegLat)
        assertEquals(null, est.onFix(far))
    }

    @Test
    fun `distance of one degree of latitude is about 111 km`() {
        assertEquals(111_195.0, RoughnessEstimator.distanceM(47.0, 19.0, 48.0, 19.0), 200.0)
    }
}
