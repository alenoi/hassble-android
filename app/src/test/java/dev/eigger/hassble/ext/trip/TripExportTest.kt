package dev.eigger.hassble.ext.trip

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/** Synthetic coordinates only (near 10.0, 10.0), never a real place. */
class TripExportTest {
    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun ints(a: JsonArray) = a.map { if (it is JsonNull) null else it.jsonPrimitive.int }

    private val tripCsv = listOf(
        TripCsv.HEADER,
        // t_ms,lat,lon,alt,speed_mps,acc_m,bearing,obd_speed,obd_rpm,obd_throttle,obd_load,obd_map
        "1000,10.0010000,10.0020000,120.5,13.90,4.0,90.0,50.04,2150.40,12.60,30.00,40.00",
        "2000,10.0010100,10.0020100,120.5,13.90,4.0,90.0,,,,,",
        "3000,10.0010200,10.0020200,,,,,52.00,2200.00,13.00,,",
        "bad,row",
    )

    @Test
    fun `track json has the v1 keys, equal arrays, nulls and 6 decimals`() {
        val o = obj(TripExport.trackJson("trip_20261219_153012", "rapid", tripCsv)!!)
        assertEquals(1, o["v"]!!.jsonPrimitive.int)
        assertEquals("trip_20261219_153012", o["id"]!!.jsonPrimitive.content)
        assertEquals("rapid", o["car"]!!.jsonPrimitive.content)
        assertEquals(1000L, o["start_ms"]!!.jsonPrimitive.long)
        assertEquals(3000L, o["end_ms"]!!.jsonPrimitive.long)
        for (k in listOf("t", "lat", "lon", "spd", "rpm", "thr")) assertEquals(k, 3, o[k]!!.jsonArray.size)
        assertEquals(listOf(1000, 2000, 3000), ints(o["t"]!!.jsonArray))
        assertEquals(10.001, o["lat"]!!.jsonArray[0].jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals("10.001000", o["lat"]!!.jsonArray[0].jsonPrimitive.content)
        // OBD speed (x10) first, then GPS speed (m/s x 36), else null.
        assertEquals(listOf(500, 500, 520), ints(o["spd"]!!.jsonArray))
        assertEquals(listOf(2150, null, 2200), ints(o["rpm"]!!.jsonArray))
        assertEquals(listOf(13, null, 13), ints(o["thr"]!!.jsonArray))
    }

    @Test
    fun `the version key stays a number and the speed key is spd`() {
        assertEquals("spd", TripExport.TRACK_SPEED_KEY)
        val text = TripExport.trackJson("trip_20261219_153012", "rapid", tripCsv)!!
        assertEquals(1, Regex("\"v\":").findAll(text).count())
    }

    @Test
    fun `track speed falls back to the GPS speed and then to null`() {
        val csv = listOf(
            TripCsv.HEADER,
            "1000,10.0,10.0,,10.00,,,,,,,",
            "2000,10.0,10.0,,,,,,,,,",
        )
        val o = obj(TripExport.trackJson("trip_20261219_153012", "rapid", csv)!!)
        assertEquals(listOf(360, null), ints(o["spd"]!!.jsonArray))
    }

    @Test
    fun `no valid row gives no track`() {
        assertNull(TripExport.trackJson("trip_20261219_153012", "rapid", listOf(TripCsv.HEADER)))
        assertNull(TripExport.trackJson("trip_20261219_153012", "rapid", emptyList()))
        assertNull(TripExport.trackJson("trip_20261219_153012", "rapid", listOf("a,b", "1,2")))
    }

    @Test
    fun `segments json has the columns and one row for each segment`() {
        val csv = listOf(
            "t_start_ms,t_end_ms,lat,lon,len_m,speed_mps,rms,peak_g,rough_idx",
            "1000,8000,10.0010000,10.0020000,101.2,14.90,0.3000,0.0500,0.02000",
            "x,y",
        )
        val o = obj(TripExport.segmentsJson("trip_20261219_153012", csv))
        assertEquals(1, o["v"]!!.jsonPrimitive.int)
        assertEquals(
            listOf("t0", "t1", "lat", "lon", "len_m", "v", "rms", "peak_g", "idx"),
            o["cols"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        val rows = o["rows"]!!.jsonArray
        assertEquals(1, rows.size)
        val r = rows[0].jsonArray
        assertEquals(TripExport.SEGMENT_COLS.size, r.size)
        assertEquals(1000L, r[0].jsonPrimitive.long)
        assertEquals(8000L, r[1].jsonPrimitive.long)
        assertEquals("10.001000", r[2].jsonPrimitive.content)
        assertEquals(101.2, r[4].jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(536, r[5].jsonPrimitive.int) // 14.90 m/s = 53.64 km/h = 536 (x10)
        assertEquals(0.02, r[8].jsonPrimitive.content.toDouble(), 1e-9)
    }

    @Test
    fun `no segment gives an empty rows array`() {
        val o = obj(TripExport.segmentsJson("trip_20261219_153012", emptyList()))
        assertEquals(0, o["rows"]!!.jsonArray.size)
        assertEquals(9, o["cols"]!!.jsonArray.size)
    }

    @Test
    fun `done json lists the files and gzip round trips`() {
        val o = obj(TripExport.doneJson("trip_20261219_153012", listOf("a.track.json.gz", "a.segments.json.gz")))
        assertEquals(2, o["files"]!!.jsonArray.size)
        assertEquals("trip_20261219_153012", o["id"]!!.jsonPrimitive.content)

        val text = TripExport.trackJson("trip_20261219_153012", "rapid", tripCsv)!!
        val packed = TripExport.gzip(text)
        assertEquals(0x1f, packed[0].toInt() and 0xff)
        assertEquals(0x8b, packed[1].toInt() and 0xff)
        assertEquals(text, GZIPInputStream(ByteArrayInputStream(packed)).readBytes().toString(Charsets.UTF_8))
        assertFalse(text.contains('\n'))
        assertTrue(TripExport.trackName("t") == "t.track.json.gz" && TripExport.segmentsName("t") == "t.segments.json.gz")
    }
}
