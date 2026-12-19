package dev.eigger.hassble.ext.sensors

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

/** Small CSV file writer with a header and a flush every [flushEvery] rows. Thread safe. */
class CsvSink(
    private val file: File,
    header: String,
    private val flushEvery: Int,
) {
    private val out: BufferedWriter =
        BufferedWriter(OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8)).also {
            it.write(header)
            it.newLine()
            it.flush()
        }
    private var pending = 0
    private var closed = false

    var rows = 0
        private set

    @Synchronized
    fun write(line: String) {
        if (closed) return
        out.write(line)
        out.newLine()
        rows++
        if (++pending >= flushEvery) {
            out.flush()
            pending = 0
        }
    }

    /** Close the file. An empty file (header only) is deleted. */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        runCatching { out.close() }
        if (rows == 0) file.delete()
    }
}
