package dev.eigger.hassble.ext.obd

import dev.eigger.hassble.ext.obd.ObdMetrics.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdMetricsTest {
    private var now = 1_000_000L
    private val metrics = ObdMetrics(windowMs = 10_000L, clock = { now })

    @Test
    fun `counts each outcome and the retries`() {
        metrics.startSession("car")
        metrics.record("car", "rpm", Outcome.OK)
        metrics.record("car", "rpm", Outcome.TIMEOUT)
        metrics.record("car", "speed", Outcome.NO_DATA)
        metrics.record("car", "speed", Outcome.BUFFER_FULL)
        metrics.record("car", "speed", Outcome.NEGATIVE)
        metrics.recordRetry("car")
        val s = metrics.snapshot("car")
        assertEquals(1L, s.ok)
        assertEquals(1L, s.timeouts)
        assertEquals(1L, s.noData)
        assertEquals(1L, s.bufferFull)
        assertEquals(1L, s.negative)
        assertEquals(1L, s.retries)
        assertEquals(5L, s.polls)
    }

    @Test
    fun `rate counts good answers per second in the window`() {
        metrics.startSession("car")
        repeat(20) {
            now += 500
            metrics.record("car", if (it % 2 == 0) "rpm" else "speed", Outcome.OK)
        }
        val s = metrics.snapshot("car")
        // 20 answers in 10 s.
        assertEquals(2.0, s.totalRate, 1e-9)
        assertEquals(1.0, s.keyRates.getValue("rpm"), 1e-9)
        assertEquals(1.0, s.keyRates.getValue("speed"), 1e-9)
    }

    @Test
    fun `old answers leave the window`() {
        metrics.startSession("car")
        metrics.record("car", "rpm", Outcome.OK)
        now += 11_000
        val s = metrics.snapshot("car")
        assertEquals(0.0, s.totalRate, 1e-9)
        assertEquals(1L, s.ok) // the counter keeps the total
    }

    @Test
    fun `an unknown device gives an empty snapshot`() {
        val s = metrics.snapshot("none")
        assertEquals(0L, s.polls)
        assertTrue(s.keyRates.isEmpty())
    }

    @Test
    fun `classify sorts the adapter text`() {
        assertEquals(Outcome.TIMEOUT, ObdMetrics.classify(null, null, null))
        assertEquals(Outcome.NO_DATA, ObdMetrics.classify("NO DATA\r>", null, null))
        assertEquals(Outcome.BUFFER_FULL, ObdMetrics.classify("BUFFER FULL", null, null))
        assertEquals(Outcome.NEGATIVE, ObdMetrics.classify("7F 01 12", "7F0112", "negative"))
        assertEquals(Outcome.OTHER, ObdMetrics.classify("?", null, null))
        assertEquals(Outcome.OK, ObdMetrics.classify("41 0C 1A F8", "410C1AF8", null))
    }

    @Test
    fun `describe names the total and each key`() {
        metrics.startSession("car")
        metrics.record("car", "rpm", Outcome.OK)
        val line = ObdMetrics.describe(metrics.snapshot("car"))
        assertTrue(line.startsWith("obd throughput:"))
        assertTrue(line.contains("rpm="))
        assertNull(Regex("null").find(line))
    }
}
