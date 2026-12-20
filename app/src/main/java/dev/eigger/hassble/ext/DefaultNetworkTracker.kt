package dev.eigger.hassble.ext

/**
 * Decides when a default-network callback must force a WebSocket reconnect.
 * Generic over the network type so it runs in a plain JVM test.
 *
 * - The first callback after registration only records the network in use: no reconnect.
 * - The same network again: no reconnect (no storm).
 * - Another network, or the default network was lost before: reconnect.
 * - The loss of the current default network: reconnect.
 */
class DefaultNetworkTracker<T : Any> {
    private var current: T? = null
    private var seenFirst = false

    /** Returns true when the caller must force a reconnect. */
    @Synchronized
    fun onAvailable(network: T): Boolean {
        if (network == current) return false
        current = network
        val first = !seenFirst
        seenFirst = true
        return !first
    }

    /** Returns true when the caller must force a reconnect. Losses of other networks are ignored. */
    @Synchronized
    fun onLost(network: T): Boolean {
        if (network != current) return false
        current = null
        return true
    }
}
