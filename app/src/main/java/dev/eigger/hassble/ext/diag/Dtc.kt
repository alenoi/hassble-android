package dev.eigger.hassble.ext.diag

/** Diagnostic trouble codes: decode, describe, and the monitor status of PID 0101. Pure Kotlin. */
object Dtc {
    private val DESCRIPTIONS = mapOf(
        "P0016" to "Crankshaft/camshaft position correlation bank 1 sensor A",
        "P0087" to "Fuel rail/system pressure too low",
        "P0088" to "Fuel rail/system pressure too high",
        "P0101" to "Mass air flow circuit range/performance",
        "P0102" to "Mass air flow circuit low input",
        "P0103" to "Mass air flow circuit high input",
        "P0106" to "Manifold pressure circuit range/performance",
        "P0107" to "Manifold pressure circuit low input",
        "P0108" to "Manifold pressure circuit high input",
        "P0112" to "Intake air temperature circuit low input",
        "P0113" to "Intake air temperature circuit high input",
        "P0117" to "Coolant temperature circuit low input",
        "P0118" to "Coolant temperature circuit high input",
        "P0121" to "Throttle position sensor A range/performance",
        "P0122" to "Throttle position sensor A circuit low input",
        "P0123" to "Throttle position sensor A circuit high input",
        "P0128" to "Coolant thermostat below regulating temperature",
        "P0131" to "O2 sensor bank 1 sensor 1 circuit low voltage",
        "P0132" to "O2 sensor bank 1 sensor 1 circuit high voltage",
        "P0133" to "O2 sensor bank 1 sensor 1 slow response",
        "P0134" to "O2 sensor bank 1 sensor 1 no activity",
        "P0135" to "O2 sensor heater bank 1 sensor 1 circuit",
        "P0141" to "O2 sensor heater bank 1 sensor 2 circuit",
        "P0171" to "System too lean bank 1",
        "P0172" to "System too rich bank 1",
        "P0174" to "System too lean bank 2",
        "P0175" to "System too rich bank 2",
        "P0201" to "Injector circuit cylinder 1",
        "P0202" to "Injector circuit cylinder 2",
        "P0203" to "Injector circuit cylinder 3",
        "P0204" to "Injector circuit cylinder 4",
        "P0234" to "Turbocharger/supercharger overboost condition",
        "P0235" to "Turbocharger boost sensor A circuit",
        "P0299" to "Turbocharger/supercharger underboost",
        "P0300" to "Random/multiple cylinder misfire detected",
        "P0301" to "Cylinder 1 misfire detected",
        "P0302" to "Cylinder 2 misfire detected",
        "P0303" to "Cylinder 3 misfire detected",
        "P0304" to "Cylinder 4 misfire detected",
        "P0325" to "Knock sensor 1 circuit bank 1",
        "P0335" to "Crankshaft position sensor A circuit",
        "P0340" to "Camshaft position sensor A circuit bank 1",
        "P0420" to "Catalyst system efficiency below threshold bank 1",
        "P0430" to "Catalyst system efficiency below threshold bank 2",
        "P0441" to "Evaporative emission system incorrect purge flow",
        "P0442" to "Evaporative emission system leak detected (small)",
        "P0455" to "Evaporative emission system leak detected (large)",
        "P0456" to "Evaporative emission system leak detected (very small)",
        "P0480" to "Cooling fan 1 control circuit",
        "P0500" to "Vehicle speed sensor",
        "P0505" to "Idle control system",
        "P0562" to "System voltage low",
        "P0563" to "System voltage high",
        "P0606" to "Control module processor",
    )

    const val UNKNOWN = "unknown"

    /** Text of a code, or [UNKNOWN]. */
    fun describe(code: String): String = DESCRIPTIONS[code.uppercase()] ?: UNKNOWN

    /** Two bytes of a DTC to its text form: 0x03 0x01 gives P0301. */
    fun code(hi: Int, lo: Int): String {
        val system = "PCBU"[(hi shr 6) and 3]
        val digit = (hi shr 4) and 3
        return "%c%d%X%02X".format(system, digit, hi and 0x0F, lo and 0xFF)
    }

    /**
     * Codes of an answer to mode 03, 07 or 0A. [service] is the request mode.
     * The answer is `<mode+0x40> <count> <hi> <lo> ...` (CAN, ISO 15765-4). Pairs 0000 are padding.
     * Returns null when no ECU gave a positive answer, so the caller can tell "no codes" from "no answer".
     */
    fun parseCodes(reply: DiagReply, service: Int): List<String>? {
        val frames = reply as? DiagReply.Frames ?: return null
        val positive = frames.positive(service)
        if (positive.isEmpty()) return null
        val out = LinkedHashSet<String>()
        for (g in positive) {
            val count = if (g.size > 1) g[1].toInt() and 0xFF else 0
            val pairs = minOf(count, (g.size - 2) / 2)
            for (i in 0 until pairs) {
                val hi = g[2 + i * 2].toInt() and 0xFF
                val lo = g[3 + i * 2].toInt() and 0xFF
                if (hi == 0 && lo == 0) continue
                out += code(hi, lo)
            }
        }
        return out.toList()
    }

    /** One line for the HA text sensor, at most 255 characters. */
    fun summary(stored: List<String>?, pending: List<String>?, permanent: List<String>?): String {
        fun part(label: String, list: List<String>?): String = label + ": " + when {
            list == null -> "n/a"
            list.isEmpty() -> "none"
            else -> list.joinToString("; ") { "$it ${describe(it)}" }
        }
        val text = listOf(part("stored", stored), part("pending", pending), part("permanent", permanent))
            .joinToString(" | ")
        return if (text.length <= MAX_STATE_LENGTH) text else text.take(MAX_STATE_LENGTH - 3) + "..."
    }

    private const val MAX_STATE_LENGTH = 255

    class Monitor(val name: String, val complete: Boolean)

    /** Content of PID 0101. */
    class Status(val mil: Boolean, val count: Int, val compression: Boolean, val monitors: List<Monitor>) {
        /** Names of the supported monitors that have not finished. */
        val incomplete: List<String> get() = monitors.filter { !it.complete }.map { it.name }

        /** One line for the HA text sensor. */
        fun readinessText(): String = when {
            monitors.isEmpty() -> "no monitors"
            incomplete.isEmpty() -> "all complete"
            else -> "incomplete: " + incomplete.joinToString(", ")
        }
    }

    private val SPARK = listOf(
        0 to "Catalyst", 1 to "Heated catalyst", 2 to "Evaporative system", 3 to "Secondary air system",
        5 to "O2 sensor", 6 to "O2 sensor heater", 7 to "EGR system",
    )
    private val COMPRESSION = listOf(
        0 to "NMHC catalyst", 1 to "NOx/SCR aftertreatment", 3 to "Boost pressure",
        5 to "Exhaust gas sensor", 6 to "PM filter", 7 to "EGR/VVT system",
    )

    /** [data] holds the four bytes A B C D after `41 01`. */
    fun parseStatus(data: ByteArray): Status? {
        if (data.size < 4) return null
        val a = data[0].toInt() and 0xFF
        val b = data[1].toInt() and 0xFF
        val c = data[2].toInt() and 0xFF
        val d = data[3].toInt() and 0xFF
        val compression = (b and 0x08) != 0
        val monitors = ArrayList<Monitor>()
        // Continuous monitors: support in bits 0-2 of B, "not complete" in bits 4-6.
        listOf(0 to "Misfire", 1 to "Fuel system", 2 to "Components").forEach { (bit, name) ->
            if ((b shr bit) and 1 != 0) monitors += Monitor(name, (b shr (bit + 4)) and 1 == 0)
        }
        for ((bit, name) in if (compression) COMPRESSION else SPARK) {
            if ((c shr bit) and 1 != 0) monitors += Monitor(name, (d shr bit) and 1 == 0)
        }
        return Status(mil = (a and 0x80) != 0, count = a and 0x7F, compression = compression, monitors = monitors)
    }

    /** The status of the first positive answer to 0101, or null. */
    fun parseStatus(reply: DiagReply): Status? {
        val g = (reply as? DiagReply.Frames)?.positive(0x01)?.firstOrNull { it.size >= 6 && it[1].toInt() == 0x01 }
            ?: return null
        return parseStatus(g.copyOfRange(2, 6))
    }
}
