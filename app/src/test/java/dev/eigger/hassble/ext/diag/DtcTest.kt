package dev.eigger.hassble.ext.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reply parser and DTC decoding. Modelled on obd/ObdTuningTest: pure functions, no fixtures. */
class DtcTest {
    private fun codes(raw: String?, service: Int) = Dtc.parseCodes(DiagReply.parse(raw), service)

    @Test
    fun `a single frame answer is one group`() {
        val r = DiagReply.parse("41 0C 1A F8\r\r>") as DiagReply.Frames
        assertEquals(1, r.groups.size)
        assertEquals(listOf(0x41, 0x0C, 0x1A, 0xF8), r.groups[0].map { it.toInt() and 0xFF })
    }

    @Test
    fun `two ECUs stay apart`() {
        val r = DiagReply.parse("41 00 BE 3F A8 13\r41 00 80 00 00 01\r>") as DiagReply.Frames
        assertEquals(2, r.positive(0x01).size)
    }

    @Test
    fun `a multi frame answer is joined and cut at the declared length`() {
        val raw = "008\r0: 43 03 03 01 03 02\r1: 03 03 00 00 00 00 00\r>"
        assertEquals(listOf("P0301", "P0302", "P0303"), codes(raw, 0x03))
    }

    @Test
    fun `adapter texts map to the reply kinds`() {
        assertEquals(DiagReply.Timeout, DiagReply.parse(null))
        assertEquals(DiagReply.NoData, DiagReply.parse("NO DATA\r\r>"))
        assertEquals(DiagReply.Error("?"), DiagReply.parse("?\r\r>"))
        assertEquals(DiagReply.NoData, DiagReply.parse("SEARCHING...\rNO DATA\r>"))
    }

    @Test
    fun `negative answer is found and 78 is pending`() {
        val n = (DiagReply.parse("7F 22 31") as DiagReply.Frames).negative()!!
        assertEquals(0x22, n.service)
        assertEquals(0x31, n.nrc)
        assertFalse(n.isPending)
        assertTrue((DiagReply.parse("7F 22 78") as DiagReply.Frames).negative()!!.isPending)
    }

    @Test
    fun `code letters and digits follow SAE J2012`() {
        assertEquals("P0301", Dtc.code(0x03, 0x01))
        assertEquals("P0171", Dtc.code(0x01, 0x71))
        assertEquals("P2000", Dtc.code(0x20, 0x00))
        assertEquals("C0100", Dtc.code(0x41, 0x00))
        assertEquals("B0100", Dtc.code(0x81, 0x00))
        assertEquals("U0100", Dtc.code(0xC1, 0x00))
    }

    @Test
    fun `codes of mode 03 and the padding rule`() {
        assertEquals(listOf("P0171", "P0420"), codes("43 02 01 71 04 20", 0x03))
        assertEquals(emptyList<String>(), codes("43 00 00 00 00 00 00", 0x03))
        assertEquals(listOf("P0300"), codes("47 01 03 00", 0x07))
        assertEquals(listOf("P0420"), codes("4A 01 04 20", 0x0A))
    }

    @Test
    fun `no positive answer gives null and not an empty list`() {
        assertNull(codes("NO DATA", 0x03))
        assertNull(codes(null, 0x03))
        assertNull(codes("7F 03 11", 0x03))
        assertNull(codes("47 01 03 00", 0x03))
    }

    @Test
    fun `every required code has a description and unknown ones say unknown`() {
        val required = listOf(
            "P0300", "P0301", "P0302", "P0303", "P0304", "P0171", "P0172", "P0420", "P0101", "P0234", "P0299",
        )
        for (c in required) assertNotEquals(c, Dtc.UNKNOWN, Dtc.describe(c))
        assertEquals("unknown", Dtc.describe("P9999"))
        assertEquals(Dtc.describe("P0300"), Dtc.describe("p0300"))
    }

    private fun assertNotEquals(code: String, unexpected: String, actual: String) =
        assertFalse("$code has no description", actual == unexpected)

    @Test
    fun `summary stays under the state limit`() {
        val many = (0 until 60).map { "P%04d".format(1000 + it) }
        val s = Dtc.summary(many, emptyList(), null)
        assertTrue(s.length <= 255)
        assertTrue(s.endsWith("..."))
        assertEquals("stored: none | pending: none | permanent: n/a", Dtc.summary(emptyList(), emptyList(), null))
    }

    @Test
    fun `status of 0101 gives MIL count and readiness`() {
        val s = Dtc.parseStatus(DiagReply.parse("41 01 82 07 65 20"))!!
        assertTrue(s.mil)
        assertEquals(2, s.count)
        assertFalse(s.compression)
        assertEquals(listOf("O2 sensor"), s.incomplete)
        assertEquals("incomplete: O2 sensor", s.readinessText())
        assertEquals(7, s.monitors.size)
    }

    @Test
    fun `compression engines use their own monitor names`() {
        val s = Dtc.parseStatus(byteArrayOf(0x00, 0x08, 0x02, 0x00))!!
        assertTrue(s.compression)
        assertFalse(s.mil)
        assertEquals("NOx/SCR aftertreatment", s.monitors.last().name)
        assertEquals("all complete", s.readinessText())
        assertNull(Dtc.parseStatus(DiagReply.parse("NO DATA")))
    }
}
