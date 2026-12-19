package dev.eigger.hassble.ext.obd

import dev.eigger.hassble.config.ObdConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdTuningTest {
    private val defaults = ObdConfig()

    @Test
    fun `response count adds the digit to a single PID mode 01 request only`() {
        assertEquals("010C1", ObdTuning.pollCommand("01", "0C", responseCount = true))
        assertEquals("010C", ObdTuning.pollCommand("01", "0C", responseCount = false))
        // Other modes and long PIDs stay unchanged.
        assertEquals("2103", ObdTuning.pollCommand("21", "03", responseCount = true))
        assertEquals("0902", ObdTuning.pollCommand("09", "02", responseCount = true))
        assertEquals("01", ObdTuning.pollCommand("01", "", responseCount = true))
    }

    @Test
    fun `fast init is empty by default and adds ATAT1 and ATST19 when on`() {
        assertTrue(ObdTuning.fastInitCommands(defaults).isEmpty())
        assertEquals(listOf("ATAT1", "ATST19"), ObdTuning.fastInitCommands(ObdConfig(fastInit = true)))
    }

    @Test
    fun `max idle wait parses the duration and keeps the default for bad text`() {
        assertEquals(5_000L, ObdTuning.maxIdleWaitMs(defaults))
        assertEquals(200L, ObdTuning.maxIdleWaitMs(ObdConfig(maxIdleWait = "200ms")))
        assertEquals(5_000L, ObdTuning.maxIdleWaitMs(ObdConfig(maxIdleWait = "soon")))
        assertEquals(10L, ObdTuning.maxIdleWaitMs(ObdConfig(maxIdleWait = "1ms")))
    }

    @Test
    fun `single frame mode 01 uses the short timeout with one retry`() {
        val t = ObdTuning.timing("010C1", defaults)
        assertEquals(300L, t.timeoutMs)
        assertEquals(1, t.retries)
        assertEquals(ObdTuning.timing("010C", defaults), t)
    }

    @Test
    fun `AT commands and multi frame requests keep the upstream timeouts`() {
        assertEquals(ObdTuning.Timing(2_000L, 0), ObdTuning.timing("ATZ", defaults))
        assertEquals(ObdTuning.Timing(2_000L, 0), ObdTuning.timing("at st19", defaults))
        assertEquals(ObdTuning.Timing(5_000L, 0), ObdTuning.timing("2103", defaults))
        assertEquals(ObdTuning.Timing(5_000L, 0), ObdTuning.timing("0902", defaults))
    }

    @Test
    fun `mode 01 timeout and retries follow the config and stay in range`() {
        val cfg = ObdConfig(mode01Timeout = "150ms", mode01Retries = 9)
        assertEquals(ObdTuning.Timing(150L, 3), ObdTuning.timing("010D", cfg))
        val low = ObdConfig(mode01Timeout = "1ms", mode01Retries = -2)
        assertEquals(ObdTuning.Timing(20L, 0), ObdTuning.timing("010D", low))
        // A huge timeout would hold the device lock for minutes: it stops at the multi frame value.
        val high = ObdConfig(mode01Timeout = "1h")
        assertEquals(ObdTuning.Timing(5_000L, 1), ObdTuning.timing("010D", high))
    }
}
