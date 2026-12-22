package dev.eigger.hassble.ext.trip

import java.io.File
import kotlin.math.min

/**
 * Upload queue of finished trips, kept as marker files `<id>.up` in the trips folder.
 * A marker stays until the trip is uploaded, so a restart or a lost network loses nothing.
 * Pure Kotlin (files and a callback only).
 */
object TripQueue {
    sealed interface Outcome {
        data object Done : Outcome
        /** The trip cannot be uploaded and never will be (no file, no row). */
        data class Drop(val reason: String) : Outcome
        /** Try again later. */
        data class Retry(val reason: String) : Outcome
    }

    fun enqueue(dir: File, id: String) {
        dir.mkdirs()
        File(dir, TripFiles.markerName(id)).createNewFile()
    }

    fun complete(dir: File, id: String) {
        File(dir, TripFiles.markerName(id)).delete()
    }

    /** Queued trip ids, oldest first. */
    fun pending(dir: File): List<String> =
        dir.list()?.mapNotNull { TripFiles.pendingIdOf(it) }?.distinct()?.sorted().orEmpty()

    /** Ids of the finished trips in [names] (a CSV file), except [skip], oldest first. */
    fun backfillIds(names: List<String>, skip: String?): List<String> =
        names.mapNotNull { TripFiles.csvIdOf(it) }.distinct().filter { it != skip }.sorted()

    /**
     * Upload one trip. [put] sends one file and returns null on success, else a reason.
     * The done marker goes last, and only after both data files went up.
     */
    fun upload(dir: File, id: String, car: String, put: (name: String, bytes: ByteArray) -> String?): Outcome {
        val csv = File(dir, "$id.csv")
        if (!csv.isFile) return Outcome.Drop("no trip file")
        val csvLines = try {
            csv.readLines()
        } catch (e: java.io.IOException) {
            return Outcome.Retry(e.javaClass.simpleName)
        }
        val track = TripExport.trackJson(id, car, csvLines) ?: return Outcome.Drop("no valid row")
        val segFile = File(dir, "segments_$id.csv")
        val segLines = try {
            if (segFile.isFile) segFile.readLines() else emptyList()
        } catch (e: java.io.IOException) {
            return Outcome.Retry(e.javaClass.simpleName)
        }
        val files = listOf(TripExport.trackName(id), TripExport.segmentsName(id))
        put(files[0], TripExport.gzip(track))?.let { return Outcome.Retry(it) }
        put(files[1], TripExport.gzip(TripExport.segmentsJson(id, segLines)))?.let { return Outcome.Retry(it) }
        put(TripExport.doneName(id), TripExport.doneJson(id, files).toByteArray(Charsets.UTF_8))
            ?.let { return Outcome.Retry(it) }
        return Outcome.Done
    }
}

/** Waiting time after a failed upload: doubles with each failure, up to a limit. */
class UploadBackoff(
    private val baseMs: Long = 30_000L,
    private val maxMs: Long = 30 * 60_000L,
) {
    private var failures = 0

    /** Records a failure. Returns the time to wait before the next try. */
    @Synchronized
    fun onFailure(): Long {
        val delay = min(maxMs, baseMs shl min(failures, MAX_SHIFT))
        failures++
        return delay
    }

    @Synchronized
    fun onSuccess() {
        failures = 0
    }

    private companion object {
        const val MAX_SHIFT = 16
    }
}
