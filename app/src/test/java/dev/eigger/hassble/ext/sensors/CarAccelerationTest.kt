package dev.eigger.hassble.ext.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class CarAccelerationTest {
    private fun assertMean(longitudinal: Double, lateral: Double, m: CarAcceleration.Mean, delta: Double = 1e-9) {
        assertEquals("longitudinal", longitudinal, m.longitudinal, delta)
        assertEquals("lateral", lateral, m.lateral, delta)
    }

    /** Samples of one vector every 100 ms, [fromMs] to [toMs]. Returns close time and mean of each window. */
    private fun CarAcceleration.feed(fromMs: Long, toMs: Long, east: Double, north: Double) =
        (fromMs..toMs step 100).mapNotNull { t -> onSample(t, east, north)?.let { t to it } }

    @Test
    fun `heading north, speeding up and a right turn are positive`() {
        // Speeding up pushes north. In a right turn the acceleration points east.
        assertMean(2.0, 0.0, CarAcceleration.project(0.0, 2.0, 0.0, 0.0))
        assertMean(-2.0, 0.0, CarAcceleration.project(0.0, -2.0, 0.0, 0.0))
        assertMean(0.0, 3.0, CarAcceleration.project(3.0, 0.0, 0.0, 0.0))
        assertMean(0.0, -3.0, CarAcceleration.project(-3.0, 0.0, 0.0, 0.0))
    }

    @Test
    fun `heading east, the right side is south`() {
        assertMean(2.0, 0.0, CarAcceleration.project(2.0, 0.0, 90.0, 0.0))
        assertMean(0.0, 3.0, CarAcceleration.project(0.0, -3.0, 90.0, 0.0))
        assertMean(0.0, -3.0, CarAcceleration.project(0.0, 3.0, 90.0, 0.0))
    }

    @Test
    fun `declination turns the magnetic frame to true north`() {
        // A vector to magnetic north has a true course equal to the declination.
        assertMean(1.0, 0.0, CarAcceleration.project(0.0, 1.0, 5.0, 5.0))
        val d = Math.toRadians(5.0)
        assertMean(cos(d), sin(d), CarAcceleration.project(0.0, 1.0, 0.0, 5.0))
    }

    @Test
    fun `the phone pose does not change the result`() {
        // Flat, upright in portrait, and tilted. Axis and angle of the turn from world to device.
        val poses = listOf(
            doubleArrayOf(0.0, 0.0, 1.0, 0.0),
            doubleArrayOf(1.0, 0.0, 0.0, PI / 2),
            doubleArrayOf(1.0, 2.0, 3.0, 2.2),
        )
        for ((ax, ay, az, angle) in poses) {
            val n = sqrt(ax * ax + ay * ay + az * az)
            val h = sin(angle / 2) / n
            val q = floatArrayOf((ax * h).toFloat(), (ay * h).toFloat(), (az * h).toFloat(), cos(angle / 2).toFloat())
            // World (east 1, north 2, up 0) in the device frame: the turn by -angle (Rodrigues).
            val v = doubleArrayOf(1.0, 2.0, 0.0)
            val k = doubleArrayOf(ax / n, ay / n, az / n)
            val cross = doubleArrayOf(k[1] * v[2] - k[2] * v[1], k[2] * v[0] - k[0] * v[2], k[0] * v[1] - k[1] * v[0])
            val dot = k[0] * v[0] + k[1] * v[1] + k[2] * v[2]
            val device = FloatArray(3) {
                (v[it] * cos(angle) - cross[it] * sin(angle) + k[it] * dot * (1 - cos(angle))).toFloat()
            }
            val (east, north) = Orientation.horizontalComponents(q, device)
            assertEquals(1.0, east, 1e-5)
            assertEquals(2.0, north, 1e-5)
            // The same result without w in the array, as some phones give it.
            val (east3, north3) = Orientation.horizontalComponents(q.copyOf(3), device)
            assertEquals(1.0, east3, 1e-3)
            assertEquals(2.0, north3, 1e-3)
        }
    }

    @Test
    fun `each window gives the mean of its samples`() {
        val car = CarAcceleration(1_000L)
        car.onFix(0, speedMps = 10f, bearing = 0f, declination = 0f)
        assertNull(car.onSample(0, 0.0, 1.0))
        assertNull(car.onSample(400, 1.0, 2.0))
        assertNull(car.onSample(999, 2.0, 6.0))
        // The first sample after the window closes it and belongs to the next one.
        assertMean(3.0, 1.0, car.onSample(1_000, 4.0, 8.0)!!)
        assertMean(8.0, 4.0, car.onSample(2_000, 0.0, 0.0)!!)
        // A gap of a full window: the old mean is out of date and is not published.
        assertNull(car.onSample(5_000, 1.0, 2.0))
        assertMean(2.0, 1.0, car.onSample(6_000, 0.0, 0.0)!!)
    }

    @Test
    fun `no output before a course at 3 m per s or faster`() {
        val car = CarAcceleration(1_000L)
        car.onFix(0, speedMps = 2.9f, bearing = 0f, declination = 0f)
        car.onFix(0, speedMps = 10f, bearing = null, declination = 0f)
        car.onFix(0, speedMps = null, bearing = 0f, declination = 0f)
        assertEquals(emptyList<Pair<Long, CarAcceleration.Mean>>(), car.feed(0, 3_000, 0.0, 1.0))
        car.onFix(3_000, speedMps = 3.0f, bearing = 0f, declination = 0f)
        assertMean(1.0, 0.0, car.feed(3_100, 4_000, 0.0, 1.0).single().second)
    }

    @Test
    fun `the course holds for 10 s and then nothing is published`() {
        val car = CarAcceleration(1_000L)
        car.onFix(0, speedMps = 10f, bearing = 90f, declination = 0f)
        // Slower fixes do not replace the course and do not extend the hold.
        car.onFix(5_000, speedMps = 1f, bearing = 180f, declination = 0f)
        val out = car.feed(0, 20_000, 1.0, 0.0)
        assertEquals((1..11).map { it * 1_000L }, out.map { it.first })
        for ((_, m) in out) assertMean(1.0, 0.0, m)

        car.onFix(20_000, speedMps = 10f, bearing = 90f, declination = 0f)
        assertEquals(listOf(21_000L), car.feed(20_100, 21_000, 1.0, 0.0).map { it.first })
    }
}
