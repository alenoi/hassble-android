package dev.eigger.hassble.ext.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAE J1979 decoders and support bitmaps. Modelled on obd/ObdTuningTest. */
class StdPidsTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `decoders follow the J1979 formulas`() {
        assertEquals(1726.0, StdPids.decode(0x0C, bytes(0x1A, 0xF8))!!, 0.0)
        assertEquals(83.0, StdPids.decode(0x05, bytes(123))!!, 0.0)
        assertEquals(100.0, StdPids.decode(0x04, bytes(255))!!, 0.0)
        assertEquals(-100.0, StdPids.decode(0x06, bytes(0))!!, 0.0)
        assertEquals(0.0, StdPids.decode(0x06, bytes(128))!!, 0.0)
        assertEquals(12.5, StdPids.decode(0x10, bytes(0x04, 0xE2))!!, 0.0)
        assertEquals(1.0, StdPids.decode(0x24, bytes(0x80, 0x00, 0, 0))!!, 1e-9)
        assertEquals(-4.0, StdPids.decode(0x32, bytes(0xFF, 0xF0))!!, 0.0)
    }

    @Test
    fun `short data and unknown PIDs give null`() {
        assertNull(StdPids.decode(0x0C, bytes(0x1A)))
        assertNull(StdPids.decode(0xFE, bytes(1, 2, 3, 4)))
        assertNull(StdPids.def(0x00))
    }

    @Test
    fun `every defined PID decodes zero bytes to a finite number`() {
        var n = 0
        for (pid in 0..0xFF) {
            val def = StdPids.def(pid) ?: continue
            n++
            val v = StdPids.decode(pid, ByteArray(def.length))
            assertNotNull("pid $pid", v)
            assertTrue("pid $pid", v!!.isFinite())
            assertFalse("pid $pid is a bitmap", StdPids.isBitmapPid(pid))
        }
        assertTrue(n > 50)
    }

    @Test
    fun `bitmap lists the supported PIDs and the next range`() {
        val data = bytes(0xBE, 0x3F, 0xA8, 0x13)
        assertEquals(
            listOf(1, 3, 4, 5, 6, 7, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x13, 0x15, 0x1C, 0x1F, 0x20),
            StdPids.supportedIn(0x00, data),
        )
        assertTrue(StdPids.hasNextRange(data))
        assertFalse(StdPids.hasNextRange(bytes(0, 0, 0, 0x12)))
        assertEquals(listOf(0x21), StdPids.supportedIn(0x20, bytes(0x80, 0, 0, 0)))
        assertTrue(StdPids.supportedIn(0x00, bytes(1, 2)).isEmpty())
        assertTrue(StdPids.isBitmapPid(0x40))
        assertFalse(StdPids.isBitmapPid(0x41))
    }
}
