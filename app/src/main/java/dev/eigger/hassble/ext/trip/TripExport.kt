package dev.eigger.hassble.ext.trip

import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Upload format v1 of one trip (CSV to JSON, then gzip). Pure Kotlin.
 * The HA app `rapid_roads` reads exactly this format. Do not change it alone.
 *
 * - `<id>.track.json.gz`: columnar arrays of the same length, a missing value is null.
 * - `<id>.segments.json.gz`: column names and rows.
 * - `<id>.done`: small JSON, uploaded last.
 *
 * The track speed array is `spd` (km/h x 10, integer). `v` is the version only.
 */
object TripExport {
    const val VERSION = 1
    const val TRACK_SPEED_KEY = "spd"

    val SEGMENT_COLS = listOf("t0", "t1", "lat", "lon", "len_m", "v", "rms", "peak_g", "idx")

    fun trackName(id: String) = "$id.track.json.gz"
    fun segmentsName(id: String) = "$id.segments.json.gz"
    fun doneName(id: String) = "$id.done"

    /** Track JSON of the trip CSV lines (header first), or null when no valid row is there. */
    fun trackJson(id: String, car: String, csvLines: List<String>): String? {
        if (csvLines.isEmpty()) return null
        val col = csvLines[0].split(',').withIndex().associate { it.value to it.index }
        val tI = col["t_ms"] ?: return null
        val latI = col["lat"] ?: return null
        val lonI = col["lon"] ?: return null

        val t = ArrayList<String>()
        val lat = ArrayList<String>()
        val lon = ArrayList<String>()
        val speed = ArrayList<String>()
        val rpm = ArrayList<String>()
        val thr = ArrayList<String>()
        var first = 0L
        var last = 0L
        for (line in csvLines.drop(1)) {
            val c = line.split(',')
            val tMs = c.getOrNull(tI)?.toLongOrNull() ?: continue
            val la = number(c.getOrNull(latI)) ?: continue
            val lo = number(c.getOrNull(lonI)) ?: continue
            if (t.isEmpty()) first = tMs
            last = tMs
            t += tMs.toString()
            lat += fixed(la, 6)
            lon += fixed(lo, 6)
            // OBD speed (km/h) first. The GPS speed (m/s) fills the gaps.
            val kmh10 = number(c.getOrNull(col["obd_speed"] ?: -1))?.let { (it * 10).roundToInt() }
                ?: number(c.getOrNull(col["speed_mps"] ?: -1))?.let { (it * 36).roundToInt() }
            speed += kmh10?.toString() ?: "null"
            rpm += number(c.getOrNull(col["obd_rpm"] ?: -1))?.roundToInt()?.toString() ?: "null"
            thr += number(c.getOrNull(col["obd_throttle"] ?: -1))?.roundToInt()?.toString() ?: "null"
        }
        if (t.isEmpty()) return null
        return buildString {
            append("{\"v\":").append(VERSION)
            append(",\"id\":").append(str(id))
            append(",\"car\":").append(str(car))
            append(",\"start_ms\":").append(first)
            append(",\"end_ms\":").append(last)
            array("t", t)
            array("lat", lat)
            array("lon", lon)
            array(TRACK_SPEED_KEY, speed)
            array("rpm", rpm)
            array("thr", thr)
            append('}')
        }
    }

    /** Segments JSON of the segments CSV lines (header first). No segment gives empty rows. */
    fun segmentsJson(id: String, csvLines: List<String>): String {
        val col = csvLines.firstOrNull()?.split(',')?.withIndex()?.associate { it.value to it.index }.orEmpty()
        val rows = ArrayList<String>()
        if (col.isNotEmpty()) {
            for (line in csvLines.drop(1)) {
                val c = line.split(',')
                fun cell(name: String) = c.getOrNull(col[name] ?: -1)
                val t0 = cell("t_start_ms")?.toLongOrNull() ?: continue
                val t1 = cell("t_end_ms")?.toLongOrNull() ?: continue
                val la = number(cell("lat")) ?: continue
                val lo = number(cell("lon")) ?: continue
                val kmh10 = number(cell("speed_mps"))?.let { (it * 36).roundToLong() }
                rows += listOf(
                    t0.toString(), t1.toString(), fixed(la, 6), fixed(lo, 6),
                    raw(cell("len_m")), kmh10?.toString() ?: "null",
                    raw(cell("rms")), raw(cell("peak_g")), raw(cell("rough_idx")),
                ).joinToString(",", "[", "]")
            }
        }
        return buildString {
            append("{\"v\":").append(VERSION)
            append(",\"id\":").append(str(id))
            append(",\"cols\":").append(SEGMENT_COLS.joinToString(",", "[", "]") { str(it) })
            append(",\"rows\":").append(rows.joinToString(",", "[", "]"))
            append('}')
        }
    }

    /** Done marker JSON. It lists the data files that were uploaded before it. */
    fun doneJson(id: String, files: List<String>): String =
        "{\"v\":$VERSION,\"id\":${str(id)},\"files\":${files.joinToString(",", "[", "]") { str(it) }}}"

    fun gzip(text: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return bytes.toByteArray()
    }

    private fun StringBuilder.array(key: String, items: List<String>) {
        append(',').append(str(key)).append(':').append(items.joinToString(",", "[", "]"))
    }

    private fun str(s: String) = JsonPrimitive(s).toString()

    private fun number(s: String?): Double? = s?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** The CSV text of a number as it is, or null when the cell is empty or not a number. */
    private fun raw(s: String?): String = if (number(s) != null) s!!.trim() else "null"

    private fun fixed(v: Double, decimals: Int) = String.format(Locale.ROOT, "%.${decimals}f", v)
}
