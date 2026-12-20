package dev.eigger.hassble.ext

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultNetworkTrackerTest {

    @Test
    fun `first callback after registration does not reconnect`() {
        val t = DefaultNetworkTracker<String>()
        assertFalse(t.onAvailable("wifi"))
    }

    @Test
    fun `same network twice does not reconnect`() {
        val t = DefaultNetworkTracker<String>()
        t.onAvailable("wifi")
        assertFalse(t.onAvailable("wifi"))
    }

    @Test
    fun `switch to another network reconnects once`() {
        val t = DefaultNetworkTracker<String>()
        t.onAvailable("wifi")
        assertTrue(t.onAvailable("mobile"))
        assertFalse(t.onAvailable("mobile"))
    }

    @Test
    fun `loss of the default network reconnects, loss of another does not`() {
        val t = DefaultNetworkTracker<String>()
        t.onAvailable("wifi")
        assertFalse(t.onLost("mobile"))
        assertTrue(t.onLost("wifi"))
        assertFalse(t.onLost("wifi"))
    }

    @Test
    fun `network available after a loss reconnects`() {
        val t = DefaultNetworkTracker<String>()
        t.onAvailable("wifi")
        t.onLost("wifi")
        assertTrue(t.onAvailable("mobile"))
    }

    @Test
    fun `switch with lost callback of the old network afterwards does not reconnect again`() {
        val t = DefaultNetworkTracker<String>()
        t.onAvailable("wifi")
        assertTrue(t.onAvailable("mobile"))
        assertFalse(t.onLost("wifi"))
    }
}
