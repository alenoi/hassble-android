package dev.eigger.hassble.ext.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TripQueueTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val id = "trip_20261219_153012"

    private fun writeTrip(withSegments: Boolean = true, rows: Int = 2) {
        File(tmp.root, "$id.csv").writeText(
            (listOf(TripCsv.HEADER) + (1..rows).map { "${it * 1000},10.0010000,10.0020000,,5.00,,,,,,," })
                .joinToString("\n") + "\n",
        )
        if (withSegments) {
            File(tmp.root, "segments_$id.csv").writeText(
                "t_start_ms,t_end_ms,lat,lon,len_m,speed_mps,rms,peak_g,rough_idx\n" +
                    "1000,8000,10.0010000,10.0020000,101.2,14.90,0.3000,0.0500,0.02000\n",
            )
        }
    }

    @Test
    fun `markers are queued oldest first and removed when complete`() {
        TripQueue.enqueue(tmp.root, "trip_20261220_080000")
        TripQueue.enqueue(tmp.root, id)
        TripQueue.enqueue(tmp.root, id) // twice is safe
        File(tmp.root, "notes.up").writeText("") // not a trip marker
        assertEquals(listOf(id, "trip_20261220_080000"), TripQueue.pending(tmp.root))
        TripQueue.complete(tmp.root, id)
        assertEquals(listOf("trip_20261220_080000"), TripQueue.pending(tmp.root))
    }

    @Test
    fun `backfill takes only finished trip CSVs and skips the running trip`() {
        val names = listOf(
            "trip_20261201_080000.csv", "trip_20261201_080000.gpx", "segments_trip_20261201_080000.csv",
            "trip_20261202_080000.csv", "imu_trip_20261202_080000.csv", "trip_20261203_080000.csv", "x.txt",
        )
        assertEquals(
            listOf("trip_20261201_080000", "trip_20261202_080000"),
            TripQueue.backfillIds(names, skip = "trip_20261203_080000"),
        )
    }

    @Test
    fun `upload sends track, segments and done last, and only then reports Done`() {
        writeTrip()
        val sent = mutableListOf<String>()
        val out = TripQueue.upload(tmp.root, id, "rapid") { name, _ -> sent += name; null }
        assertEquals(TripQueue.Outcome.Done, out)
        assertEquals(listOf("$id.track.json.gz", "$id.segments.json.gz", "$id.done"), sent)
    }

    @Test
    fun `a failed data file stops the upload before the done marker`() {
        writeTrip()
        val sent = mutableListOf<String>()
        val out = TripQueue.upload(tmp.root, id, "rapid") { name, _ ->
            sent += name
            if (name.endsWith(".segments.json.gz")) "HTTP 500" else null
        }
        assertEquals(TripQueue.Outcome.Retry("HTTP 500"), out)
        assertFalse(sent.any { it.endsWith(".done") })
        assertEquals(2, sent.size)
    }

    @Test
    fun `a failed done marker is a retry and the whole trip goes again`() {
        writeTrip()
        val first = TripQueue.upload(tmp.root, id, "rapid") { name, _ -> if (name.endsWith(".done")) "timeout" else null }
        assertEquals(TripQueue.Outcome.Retry("timeout"), first)
        val sent = mutableListOf<String>()
        assertEquals(TripQueue.Outcome.Done, TripQueue.upload(tmp.root, id, "rapid") { n, _ -> sent += n; null })
        assertEquals(3, sent.size)
    }

    @Test
    fun `a trip without segments still uploads, with empty rows`() {
        writeTrip(withSegments = false)
        val bodies = HashMap<String, ByteArray>()
        assertEquals(TripQueue.Outcome.Done, TripQueue.upload(tmp.root, id, "rapid") { n, b -> bodies[n] = b; null })
        val text = java.util.zip.GZIPInputStream(bodies.getValue("$id.segments.json.gz").inputStream())
            .readBytes().toString(Charsets.UTF_8)
        assertTrue(text.contains("\"rows\":[]"))
    }

    @Test
    fun `a trip that can never upload is dropped`() {
        assertTrue(TripQueue.upload(tmp.root, id, "rapid") { _, _ -> null } is TripQueue.Outcome.Drop)
        writeTrip(rows = 0)
        assertTrue(TripQueue.upload(tmp.root, id, "rapid") { _, _ -> null } is TripQueue.Outcome.Drop)
    }

    @Test
    fun `backoff doubles up to the limit and resets on success`() {
        val b = UploadBackoff(baseMs = 1_000, maxMs = 8_000)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L), List(5) { b.onFailure() })
        b.onSuccess()
        assertEquals(1_000L, b.onFailure())
    }
}
