package dev.eigger.hassble.ext.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SensorCsvTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `imu row has one value for each header column and uses a dot`() {
        val row = SensorCsv.imuRow(
            5, floatArrayOf(0.1f, 0.2f, 9.81f), floatArrayOf(0f, 0f, 0.5f), floatArrayOf(0f, 0f, 9.81f), 9.5,
        )
        assertEquals("5,0.100,0.200,9.810,0.000,0.000,0.500,0.000,0.000,9.810,9.500", row)
        assertEquals(SensorCsv.IMU_HEADER.split(',').size, row.split(',').size)
    }

    @Test
    fun `segment row has one value for each header column`() {
        val seg = RoughnessEstimator.Segment(1, 2, 47.5, 19.04, 101.23, 14.9, 0.3, 0.05, 0.02)
        val row = SensorCsv.segmentRow(seg)
        assertEquals("1,2,47.5000000,19.0400000,101.2,14.90,0.3000,0.0500,0.02000", row)
        assertEquals(SensorCsv.SEGMENT_HEADER.split(',').size, row.split(',').size)
    }

    @Test
    fun `sink writes the header and rows and deletes an empty file`() {
        val full = File(tmp.root, "a.csv")
        CsvSink(full, "h", flushEvery = 2).also { it.write("1"); it.write("2"); it.write("3"); it.close() }
        assertEquals(listOf("h", "1", "2", "3"), full.readLines())

        val empty = File(tmp.root, "b.csv")
        CsvSink(empty, "h", flushEvery = 2).close()
        assertFalse(empty.exists())
        assertTrue(full.exists())
    }
}
