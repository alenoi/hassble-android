package dev.eigger.hassble.ext.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObdLatestTest {
    private var now = 1_000L
    private val latest = ObdLatest(mapOf("speed" to "vehicle_speed", "rpm" to "rpm"), clock = { now })

    @Test
    fun `stores numbers by the configured sensor key`() {
        latest.put("vehicle_speed", 52)
        latest.put("rpm", 2100.5)
        assertEquals(52.0, latest.get("speed")!!, 0.0)
        assertEquals(2100.5, latest.get("rpm")!!, 0.0)
    }

    @Test
    fun `ignores unknown keys, text and non-finite numbers`() {
        latest.put("other", 1.0)
        latest.put("rpm", "idle")
        latest.put("rpm", Double.NaN)
        assertNull(latest.get("rpm"))
        assertNull(latest.get("throttle"))
    }

    @Test
    fun `an old value reads as empty`() {
        latest.put("rpm", 900.0)
        now += ObdLatest.MAX_AGE_MS + 1
        assertNull(latest.get("rpm"))
        latest.put("rpm", 950.0)
        assertEquals(950.0, latest.get("rpm")!!, 0.0)
    }
}
