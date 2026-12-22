package dev.eigger.hassble.ext.trip

/**
 * Decides when a trip may begin and when it must end. The BLE dongle stays powered with the engine
 * off, so the link alone does not show that the car runs: the engine speed does.
 * No Android and no timer. Not thread safe: TripController calls it under its lock.
 */
class TripGate(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var needsRpm = true
    private var stopGraceMs = 0L
    private var engineOffGraceMs = 0L
    private var linkUp = false
    private var downAtMs = 0L
    private var rpmAtMs = 0L

    /** [needsRpm] is false when the config names no rpm sensor. Then the link alone runs the trip. */
    fun configure(needsRpm: Boolean, stopGraceMs: Long, engineOffGraceMs: Long) {
        // A trip that the link started gets the whole engine-off grace from now.
        if (needsRpm && !this.needsRpm) rpmAtMs = clock()
        this.needsRpm = needsRpm
        this.stopGraceMs = stopGraceMs
        this.engineOffGraceMs = engineOffGraceMs
    }

    /** Store the link state. Returns true when it changed. */
    fun onLink(up: Boolean): Boolean {
        if (up == linkUp) return false
        linkUp = up
        if (!up) downAtMs = clock()
        return true
    }

    /** One engine speed value. Returns true when the engine runs, so a trip may begin. */
    fun onRpm(rpm: Double): Boolean {
        // A value that arrives while the link is down does not count.
        if (!needsRpm || !linkUp || rpm <= 0.0) return false
        rpmAtMs = clock()
        return true
    }

    /** True when the link alone may begin a trip. */
    val beginsWithLink: Boolean get() = !needsRpm && linkUp

    /**
     * Time until a running trip must end. Zero or less means now. Null means that no end is due.
     * A new rpm value only moves the end later. A change of the link can move it earlier.
     */
    fun msUntilEnd(): Long? {
        val now = clock()
        val linkLost = if (linkUp) null else downAtMs + stopGraceMs - now
        val engineOff = if (needsRpm) rpmAtMs + engineOffGraceMs - now else null
        return listOfNotNull(linkLost, engineOff).minOrNull()
    }
}
