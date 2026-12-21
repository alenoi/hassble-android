package dev.eigger.hassble.ext.diag

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Report text, JSON and file rotation. The rotation tests follow trip/TripFilesTest. */
class FaultReportTest {
    private val status = Dtc.parseStatus(byteArrayOf(0x81.toByte(), 0x07, 0x65, 0x20))
    private fun data(vin: String? = null) = FaultReportData(
        carId = "rapid",
        atMs = 1_766_000_000_000L,
        stored = listOf("P0171", "P9999"),
        pending = emptyList(),
        permanent = null,
        status = status,
        freezeFrameDtc = "P0171",
        freezeFrame = listOf(ReportValue("pid_0c", "Engine speed", "rpm", 1726.0)),
        snapshot = listOf(ReportValue("did_202f", "Oil temp", "\u00B0C", 92.35)),
        adapter = listOf("Battery voltage (ATRV)" to "12.4V"),
        vin = vin,
    )

    @Test
    fun `markdown holds the codes with descriptions, MIL and values`() {
        val md = FaultReport.toMarkdown(data())
        assertTrue(md.contains("| P0171 | System too lean bank 1 |"))
        assertTrue(md.contains("| P9999 | unknown |"))
        assertTrue(md.contains("- MIL: on (1 code(s)"))
        assertTrue(md.contains("Permanent codes (mode 0A)\n\nNo answer."))
        assertTrue(md.contains("| Engine speed | 1726 rpm |"))
        assertTrue(md.contains("| Oil temp | 92.35 \u00B0C |"))
        assertTrue(md.contains("O2 sensor | not complete"))
        assertFalse(md.contains("VIN"))
        assertTrue(FaultReport.toMarkdown(data(vin = "TESTVIN123")).contains("- VIN: TESTVIN123"))
    }

    @Test
    fun `json keeps null for no answer and an empty list for no codes`() {
        val o = Json.parseToJsonElement(FaultReport.toJson(data())).jsonObject
        assertEquals("rapid", o.getValue("car").jsonPrimitive.content)
        assertEquals("P0171", o.getValue("stored").jsonArray[0].jsonObject.getValue("code").jsonPrimitive.content)
        assertEquals("unknown", o.getValue("stored").jsonArray[1].jsonObject.getValue("description").jsonPrimitive.content)
        assertEquals(0, o.getValue("pending").jsonArray.size)
        assertEquals(JsonNull, o.getValue("permanent"))
        assertEquals("true", o.getValue("mil").jsonPrimitive.content)
        assertEquals("1726.0", o.getValue("freeze_frame").jsonObject.getValue("pid_0c").jsonObject.getValue("value").jsonPrimitive.content)
        assertNull(o["vin"])
    }

    @Test
    fun `numbers print without trailing zeros`() {
        assertEquals("5", FaultReport.formatValue(5.0))
        assertEquals("1.5", FaultReport.formatValue(1.5))
        assertEquals("0.123", FaultReport.formatValue(0.1234))
        assertEquals("-40", FaultReport.formatValue(-40.0))
    }

    @Test
    fun `report names have the stamp format and group both files`() {
        assertTrue(Regex("fault_report_\\d{8}_\\d{6}").matches(ReportFiles.baseName(1_766_000_000_000L)))
        assertEquals("fault_report_20261219_153012", ReportFiles.reportIdOf("fault_report_20261219_153012.md"))
        assertEquals("fault_report_20261219_153012", ReportFiles.reportIdOf("fault_report_20261219_153012.json"))
        assertNull(ReportFiles.reportIdOf("notes.txt"))
        assertNull(ReportFiles.reportIdOf("fault_report_2026.md"))
    }

    @Test
    fun `rotation keeps the newest reports with both files and leaves foreign files`() {
        val names = listOf(
            "fault_report_20261201_080000.md", "fault_report_20261201_080000.json",
            "fault_report_20261202_080000.md", "fault_report_20261202_080000.json",
            "fault_report_20261203_080000.md", "fault_report_20261203_080000.json",
            "readme.txt",
        )
        assertEquals(
            listOf("fault_report_20261201_080000.md", "fault_report_20261201_080000.json"),
            ReportFiles.filesToDelete(names, keep = 2),
        )
    }

    @Test
    fun `rotation never drops the only report`() {
        assertTrue(ReportFiles.filesToDelete(listOf("fault_report_20261201_080000.md"), keep = 0).isEmpty())
    }
}
