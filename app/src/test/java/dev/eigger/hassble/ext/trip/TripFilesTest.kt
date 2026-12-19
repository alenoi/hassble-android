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
    fun `rotation never drops the only trip`() {
        assertTrue(TripFiles.filesToDelete(listOf("trip_20261201_080000.csv"), keep = 0).isEmpty())
    }
}
