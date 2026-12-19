package dev.eigger.hassble.ext.trip

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

/**
 * Writes one trip CSV. On [close] it writes the GPX file from the CSV and deletes old trips.
 * It uses no Android API. Not thread safe: one thread must call it.
 */
class TripWriter(
    private val dir: File,
    val tripId: String,
    private val keepTrips: Int,
) {
    val csvFile = File(dir, "$tripId.csv")
    val gpxFile = File(dir, "$tripId.gpx")
    private var out: BufferedWriter? = null

    var rows = 0
        private set

    fun open() {
        dir.mkdirs()
        val w = BufferedWriter(OutputStreamWriter(FileOutputStream(csvFile), Charsets.UTF_8))
        w.write(TripCsv.HEADER)
        w.newLine()
        w.flush()
        out = w
        rotate()
    }

    fun append(fix: Fix, obd: (String) -> Double?) {
        val w = out ?: return
        w.write(TripCsv.row(fix, obd))
        w.newLine()
        // A flush per row (1 Hz) keeps the file complete after a crash.
        w.flush()
        rows++
    }

    /** Close the CSV and export the GPX. Safe to call twice. */
    fun close() {
        val w = out ?: return
        out = null
        runCatching { w.close() }
        if (rows > 0) {
            val gpx = csvFile.useLines { GpxWriter.fromCsv(it, tripId) }
            gpxFile.writeText(gpx, Charsets.UTF_8)
        } else {
            csvFile.delete() // no fix came: nothing to keep
        }
        rotate()
    }

    private fun rotate() {
        val names = dir.list()?.toList() ?: return
        for (n in TripFiles.filesToDelete(names, keepTrips)) File(dir, n).delete()
    }
}
