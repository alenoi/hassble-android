package dev.eigger.hassble.ext.diag

/**
 * Mode 01 PIDs of SAE J1979 that give one number, and the PID support bitmaps.
 * Pure Kotlin, no Android API.
 */
object StdPids {
    class Def(
        val pid: Int,
        val name: String,
        val unit: String?,
        /** Number of data bytes the formula reads. */
        val length: Int,
        /** Decimals for HA display. */
        val decimals: Int,
        val formula: (ByteArray) -> Double,
    )

    private val defs = LinkedHashMap<Int, Def>()

    private fun ByteArray.u(i: Int): Int = this[i].toInt() and 0xFF
    private fun ByteArray.u16(i: Int): Int = u(i) * 256 + u(i + 1)

    private fun d(pid: Int, name: String, unit: String?, length: Int, decimals: Int, f: (ByteArray) -> Double) {
        defs[pid] = Def(pid, name, unit, length, decimals, f)
    }

    private fun percent(pid: Int, name: String) = d(pid, name, "%", 1, 1) { it.u(0) * 100.0 / 255.0 }
    private fun temp(pid: Int, name: String) = d(pid, name, "\u00B0C", 1, 0) { it.u(0) - 40.0 }

    init {
        percent(0x04, "Calculated engine load")
        temp(0x05, "Coolant temperature")
        d(0x06, "Short term fuel trim bank 1", "%", 1, 1) { it.u(0) * 100.0 / 128.0 - 100.0 }
        d(0x07, "Long term fuel trim bank 1", "%", 1, 1) { it.u(0) * 100.0 / 128.0 - 100.0 }
        d(0x08, "Short term fuel trim bank 2", "%", 1, 1) { it.u(0) * 100.0 / 128.0 - 100.0 }
        d(0x09, "Long term fuel trim bank 2", "%", 1, 1) { it.u(0) * 100.0 / 128.0 - 100.0 }
        d(0x0A, "Fuel pressure", "kPa", 1, 0) { it.u(0) * 3.0 }
        d(0x0B, "Intake manifold pressure", "kPa", 1, 0) { it.u(0).toDouble() }
        d(0x0C, "Engine speed", "rpm", 2, 0) { it.u16(0) / 4.0 }
        d(0x0D, "Vehicle speed", "km/h", 1, 0) { it.u(0).toDouble() }
        d(0x0E, "Timing advance", "\u00B0", 1, 1) { it.u(0) / 2.0 - 64.0 }
        temp(0x0F, "Intake air temperature")
        d(0x10, "Mass air flow", "g/s", 2, 2) { it.u16(0) / 100.0 }
        percent(0x11, "Throttle position")
        val o2Names = listOf("B1S1", "B1S2", "B1S3", "B1S4", "B2S1", "B2S2", "B2S3", "B2S4")
        for ((i, n) in o2Names.withIndex()) {
            d(0x14 + i, "O2 $n voltage", "V", 1, 3) { it.u(0) / 200.0 }
        }
        d(0x1F, "Run time since start", "s", 2, 0) { it.u16(0).toDouble() }
        d(0x21, "Distance with MIL on", "km", 2, 0) { it.u16(0).toDouble() }
        d(0x22, "Fuel rail pressure (relative)", "kPa", 2, 1) { it.u16(0) * 0.079 }
        d(0x23, "Fuel rail pressure (gauge)", "kPa", 2, 0) { it.u16(0) * 10.0 }
        for (i in 0 until 8) {
            d(0x24 + i, "O2 sensor ${i + 1} lambda", null, 4, 3) { it.u16(0) * 2.0 / 65536.0 }
            d(0x34 + i, "O2 sensor ${i + 1} lambda (current type)", null, 4, 3) { it.u16(0) * 2.0 / 65536.0 }
        }
        percent(0x2C, "Commanded EGR")
        d(0x2D, "EGR error", "%", 1, 1) { it.u(0) * 100.0 / 128.0 - 100.0 }
        percent(0x2E, "Commanded evaporative purge")
        percent(0x2F, "Fuel tank level")
        d(0x30, "Warm-ups since codes cleared", null, 1, 0) { it.u(0).toDouble() }
        d(0x31, "Distance since codes cleared", "km", 2, 0) { it.u16(0).toDouble() }
        d(0x32, "Evap system vapor pressure", "Pa", 2, 1) { it.u16(0).toShort() / 4.0 }
        d(0x33, "Barometric pressure", "kPa", 1, 0) { it.u(0).toDouble() }
        d(0x3C, "Catalyst temperature B1S1", "\u00B0C", 2, 1) { it.u16(0) / 10.0 - 40.0 }
        d(0x3D, "Catalyst temperature B2S1", "\u00B0C", 2, 1) { it.u16(0) / 10.0 - 40.0 }
        d(0x3E, "Catalyst temperature B1S2", "\u00B0C", 2, 1) { it.u16(0) / 10.0 - 40.0 }
        d(0x3F, "Catalyst temperature B2S2", "\u00B0C", 2, 1) { it.u16(0) / 10.0 - 40.0 }
        d(0x42, "Control module voltage", "V", 2, 2) { it.u16(0) / 1000.0 }
        d(0x43, "Absolute load value", "%", 2, 1) { it.u16(0) * 100.0 / 255.0 }
        d(0x44, "Commanded air-fuel equivalence ratio", null, 2, 3) { it.u16(0) * 2.0 / 65536.0 }
        percent(0x45, "Relative throttle position")
        temp(0x46, "Ambient air temperature")
        percent(0x47, "Absolute throttle position B")
        percent(0x48, "Absolute throttle position C")
        percent(0x49, "Accelerator pedal position D")
        percent(0x4A, "Accelerator pedal position E")
        percent(0x4B, "Accelerator pedal position F")
        percent(0x4C, "Commanded throttle actuator")
        d(0x4D, "Time run with MIL on", "min", 2, 0) { it.u16(0).toDouble() }
        d(0x4E, "Time since codes cleared", "min", 2, 0) { it.u16(0).toDouble() }
        percent(0x52, "Ethanol fuel percentage")
        d(0x53, "Absolute evap system vapor pressure", "kPa", 2, 2) { it.u16(0) / 200.0 }
        d(0x54, "Evap system vapor pressure (alt)", "Pa", 2, 0) { it.u16(0).toShort().toDouble() }
        d(0x55, "Short term secondary O2 trim bank 1", "%", 1, 1) { (it.u(0) - 128) * 100.0 / 128.0 }
        d(0x56, "Long term secondary O2 trim bank 1", "%", 1, 1) { (it.u(0) - 128) * 100.0 / 128.0 }
        d(0x57, "Short term secondary O2 trim bank 2", "%", 1, 1) { (it.u(0) - 128) * 100.0 / 128.0 }
        d(0x58, "Long term secondary O2 trim bank 2", "%", 1, 1) { (it.u(0) - 128) * 100.0 / 128.0 }
        d(0x59, "Fuel rail absolute pressure", "kPa", 2, 0) { it.u16(0) * 10.0 }
        percent(0x5A, "Relative accelerator pedal position")
        percent(0x5B, "Hybrid battery remaining life")
        temp(0x5C, "Engine oil temperature")
        d(0x5D, "Fuel injection timing", "\u00B0", 2, 2) { it.u16(0) / 128.0 - 210.0 }
        d(0x5E, "Engine fuel rate", "L/h", 2, 2) { it.u16(0) / 20.0 }
        d(0x61, "Driver demand engine torque", "%", 1, 0) { it.u(0) - 125.0 }
        d(0x62, "Actual engine torque", "%", 1, 0) { it.u(0) - 125.0 }
        d(0x63, "Engine reference torque", "Nm", 2, 0) { it.u16(0).toDouble() }
    }

    fun def(pid: Int): Def? = defs[pid]

    fun has(pid: Int): Boolean = pid in defs

    /** Value of a PID from the data bytes after `41 <pid>`, or null if the data are too short or the PID is unknown. */
    fun decode(pid: Int, data: ByteArray): Double? {
        val def = defs[pid] ?: return null
        if (data.size < def.length) return null
        return def.formula(data)
    }

    /** True for the PIDs that carry a support bitmap: 00, 20, 40 ... E0. */
    fun isBitmapPid(pid: Int): Boolean = pid and 0x1F == 0

    /** PIDs set in a support bitmap. [base] is the PID that was asked (00, 20 ...). [data] has 4 bytes. */
    fun supportedIn(base: Int, data: ByteArray): List<Int> {
        if (data.size < 4) return emptyList()
        val out = ArrayList<Int>()
        for (i in 0 until 32) {
            if (data.u(i / 8) and (0x80 shr (i % 8)) != 0) out += base + 1 + i
        }
        return out
    }

    /** The last bit of a bitmap says that the next range (base + 0x20) is supported. */
    fun hasNextRange(data: ByteArray): Boolean = data.size >= 4 && (data.u(3) and 1) != 0

    /** Two-digit upper-case hex of a PID. */
    fun hex2(pid: Int): String = "%02X".format(pid)
}
