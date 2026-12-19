package dev.eigger.hassble.ext.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TripWriterTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun fix(t: Long, lat: Double = 47.5, lon: Double = 19.04) =
        Fix(t, lat, lon, alt = 120.46, speedMps = 13.9f, accuracyM = 4.0f, bearing = null)

    @Test
    fun `header has the GPS columns then the OBD columns`() {
        assertEquals(
            "t_ms,lat,lon,alt,speed_mps,acc_m,bearing," +
                "obd_speed,obd_rpm,obd_throttle,obd_load,obd_map",
            TripCsv.HEADER,
        )
    }

    @Test
    fun `row uses a dot and leaves missing values empty`() {
        val row = TripCsv.row(fix(1_000)) { if (it == "rpm") 2150.0 else null }
        assertEquals("1000,47.5000000,19.0400000,120.5,13.90,4.0,,,2150.00,,,", row)
    }

    @Test
    fun `writer makes the CSV and the GPX and then closes`() {
        val w = TripWriter(tmp.root, "trip_20261219_153012", keepTrips = 5)
        w.open()
        w.append(fix(1_766_000_000_000L)) { null }
        w.append(fix(1_766_000_001_000L, lat = 47.6)) { 50.0 }
        w.close()
        w.close() // second call is safe

        val lines = w.csvFile.readLines()
        assertEquals(3, lines.size)
        assertEquals(TripCsv.HEADER, lines[0])
        val gpx = w.gpxFile.readText()
        assertTrue(gpx.contains("<trkpt lat=\"47.6000000\" lon=\"19.0400000\">"))
        assertTrue(gpx.contains("<ele>120.5</ele>"))
        assertTrue(gpx.contains("<time>2025-12-17T"))
        assertEquals(2, Regex("<trkpt ").findAll(gpx).count())
        assertTrue(gpx.trimEnd().endsWith("</gpx>"))
    }

    @Test
    fun `a trip without a fix leaves no files`() {
        val w = TripWriter(tmp.root, "trip_20261219_160000", keepTrips = 5)
        w.open()
        w.close()
        assertFalse(w.csvFile.exists())
        assertFalse(w.gpxFile.exists())
    }

    @Test
    fun `opening a new trip deletes the oldest ones`() {
        for (day in 1..3) {
            val w = TripWriter(tmp.root, "trip_2026120${day}_080000", keepTrips = 2)
            w.open()
            w.append(fix(1_766_000_000_000L + day)) { null }
            w.close()
        }
        val left = tmp.root.list()!!.sorted()
        assertEquals(
            listOf(
                "trip_20261202_080000.csv", "trip_20261202_080000.gpx",
                "trip_20261203_080000.csv", "trip_20261203_080000.gpx",
            ),
            left,
        )
    }

    @Test
    fun `GPX escapes the name and skips broken rows`() {
        val csv = sequenceOf("t_ms,lat,lon,alt", "1000,1.0,2.0,", "x,1.0,2.0,", "2000,3.0,4.0,5.0")
        val gpx = GpxWriter.fromCsv(csv, "a<b&c")
        assertTrue(gpx.contains("<name>a&lt;b&amp;c</name>"))
        assertEquals(2, Regex("<trkpt ").findAll(gpx).count())
        assertEquals(1, Regex("<ele>").findAll(gpx).count())
    }
}
