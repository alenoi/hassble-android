package dev.eigger.hassble.ext.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripFilesTest {
    @Test
    fun `trip id has the stamp format`() {
        assertTrue(Regex("trip_\\d{8}_\\d{6}").matches(TripFiles.newTripId(1_766_000_000_000L)))
    }

    @Test
    fun `trip id of a file name covers all file kinds`() {
        assertEquals("trip_20261219_153012", TripFiles.tripIdOf("trip_20261219_153012.csv"))
        assertEquals("trip_20261219_153012", TripFiles.tripIdOf("trip_20261219_153012.gpx"))
        assertEquals("trip_20261219_153012", TripFiles.tripIdOf("imu_trip_20261219_153012.csv"))
        assertEquals("trip_20261219_153012", TripFiles.tripIdOf("segments_trip_20261219_153012.csv"))
        assertNull(TripFiles.tripIdOf("notes.txt"))
        assertNull(TripFiles.tripIdOf("trip_2026.csv"))
    }

    @Test
    fun `rotation keeps the newest trips with all their files`() {
        val names = listOf(
            "trip_20261201_080000.csv", "trip_20261201_080000.gpx",
            "trip_20261202_080000.csv", "imu_trip_20261202_080000.csv",
            "trip_20261203_080000.csv", "trip_20261203_080000.gpx",
            "readme.txt",
        )
        val drop = TripFiles.filesToDelete(names, keep = 2)
        assertEquals(
            listOf("trip_20261201_080000.csv", "trip_20261201_080000.gpx"),
            drop,
        )
    }

    @Test
    fun `rotation keeps a trip that waits for its upload`() {
        val names = listOf(
            "trip_20261201_080000.csv", "trip_20261201_080000.gpx", "trip_20261201_080000.up",
            "trip_20261202_080000.csv", "trip_20261202_080000.gpx",
            "trip_20261203_080000.csv", "trip_20261203_080000.gpx",
        )
        assertEquals(
            listOf("trip_20261202_080000.csv", "trip_20261202_080000.gpx"),
            TripFiles.filesToDelete(names, keep = 1),
        )
        assertEquals("trip_20261201_080000", TripFiles.tripIdOf("trip_20261201_080000.up"))
        assertEquals("trip_20261201_080000", TripFiles.pendingIdOf("trip_20261201_080000.up"))
        assertNull(TripFiles.pendingIdOf("trip_20261201_080000.csv"))
        assertEquals("trip_20261201_080000", TripFiles.csvIdOf("trip_20261201_080000.csv"))
        assertNull(TripFiles.csvIdOf("segments_trip_20261201_080000.csv"))
    }

    @Test
    fun `rotation keeps at most MAX_PENDING queued trips`() {
        val ids = (1..TripFiles.MAX_PENDING + 5).map { "trip_20260101_%06d".format(it) }
        val names = ids.flatMap { listOf("$it.csv", "$it.up") }
        val drop = TripFiles.filesToDelete(names, keep = 1)
        // The newest MAX_PENDING queued trips stay (this includes the newest trip). The 5 oldest go.
        assertEquals(5 * 2, drop.size)
        assertTrue("${ids.first()}.up" in drop)
    }

    @Test
    fun `rotation never drops the only trip`() {
        assertTrue(TripFiles.filesToDelete(listOf("trip_20261201_080000.csv"), keep = 0).isEmpty())
    }
}
