package dev.eigger.hassble.ext.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripGateTest {
    private var now = 1_000L

    private fun gate(needsRpm: Boolean = true) = TripGate(clock = { now }).apply {
        configure(needsRpm, stopGraceMs = 30_000, engineOffGraceMs = 180_000)
    }

    @Test
    fun `a trip needs an engine speed above zero on this link session`() {
        val g = gate()
        assertFalse(g.onRpm(800.0)) // before the link came up
        assertTrue(g.onLink(true))
        assertFalse(g.beginsWithLink)
        assertFalse(g.onRpm(0.0))
        assertTrue(g.onRpm(800.0))
        assertTrue(g.onLink(false))
        assertFalse(g.onRpm(800.0))
    }

    @Test
    fun `the trip ends after the engine off grace and a new engine speed starts again`() {
        val g = gate()
        g.onLink(true)
        g.onRpm(800.0)
        now += 100_000 // stop at a traffic light
        assertEquals(80_000L, g.msUntilEnd())
        g.onRpm(750.0)
        assertEquals(180_000L, g.msUntilEnd())
        now += 180_000
        g.onRpm(0.0)
        assertEquals(0L, g.msUntilEnd())
        assertTrue(g.onRpm(900.0))
        assertEquals(180_000L, g.msUntilEnd())
    }

    @Test
    fun `a link loss ends the trip after the stop grace`() {
        val g = gate()
        g.onLink(true)
        g.onRpm(800.0)
        now += 10_000
        g.onLink(false)
        assertEquals(30_000L, g.msUntilEnd())
        now += 20_000
        assertFalse(g.onLink(false)) // a repeated status does not restart the grace
        assertEquals(10_000L, g.msUntilEnd())
        g.onLink(true)
        assertEquals(150_000L, g.msUntilEnd()) // counted from the last engine speed
        g.onLink(false)
        now += 30_000
        assertEquals(0L, g.msUntilEnd())
    }

    @Test
    fun `without an rpm sensor the link alone runs the trip`() {
        val g = gate(needsRpm = false)
        assertFalse(g.beginsWithLink)
        g.onLink(true)
        assertTrue(g.beginsWithLink)
        now += 3_600_000
        assertNull(g.msUntilEnd())
        g.onLink(false)
        assertEquals(30_000L, g.msUntilEnd())
    }

    @Test
    fun `a running trip gets the whole grace when the rpm rule comes on`() {
        val g = gate(needsRpm = false)
        g.onLink(true)
        now += 3_600_000
        g.configure(needsRpm = true, stopGraceMs = 30_000, engineOffGraceMs = 180_000)
        assertEquals(180_000L, g.msUntilEnd())
    }
}
