package dev.eigger.hassble.ext.obd

import dev.eigger.hassble.config.ObdConfig
import dev.eigger.hassble.config.parseDurationMs

/**
 * Pure helpers for the faster OBD polling (docs/FORK.md, P1).
 * NordicElm327Source calls these. They hold no state and use no Android API.
 */
object ObdTuning {
    /** Commands that follow BASE_INIT when `obd.fast_init` is on. */
    val FAST_INIT = listOf(
        "ATAT1", // adaptive timing, normal
        "ATST19", // ELM response timeout 0x19 * 4 ms = 100 ms
    )

    /** Timeout for an AT command. Same value as upstream. */
    const val AT_TIMEOUT_MS = 2_000L

    /** Timeout for multi-frame answers (mode 09/21/22 and others). Same value as upstream. */
    const val MULTIFRAME_TIMEOUT_MS = 5_000L

    private const val DEFAULT_MAX_IDLE_WAIT_MS = 5_000L
    private const val DEFAULT_MODE01_TIMEOUT_MS = 300L
    private const val MIN_MODE01_TIMEOUT_MS = 20L
    private const val MAX_MODE01_TIMEOUT_MS = MULTIFRAME_TIMEOUT_MS
    private const val MIN_IDLE_WAIT_MS = 10L
    private const val MAX_MODE01_RETRIES = 3

    /** Single-PID mode 01 request, with or without a response-count digit: `010C`, `010C1`. */
    private val MODE01_SINGLE = Regex("^01[0-9A-Fa-f]{2}[0-9]?$")
    private val PID_BYTE = Regex("^[0-9A-Fa-f]{2}$")

    /** Timeout and number of retries for one command. */
    data class Timing(val timeoutMs: Long, val retries: Int)

    fun fastInitCommands(obd: ObdConfig): List<String> =
        if (obd.fastInit) FAST_INIT else emptyList()

    fun maxIdleWaitMs(obd: ObdConfig): Long =
        parseDurationMs(obd.maxIdleWait, DEFAULT_MAX_IDLE_WAIT_MS).coerceAtLeast(MIN_IDLE_WAIT_MS)

    /**
     * Request string for one poll. With `obd.response_count`, a single-PID mode 01
     * request gets the digit 1 (`010C` becomes `010C1`). The adapter then returns
     * after the first answer and does not wait for its own timeout.
     * Other requests stay unchanged.
     */
    fun pollCommand(mode: String, pid: String, responseCount: Boolean): String {
        val base = "$mode$pid"
        val appendDigit = responseCount && mode == "01" && PID_BYTE.matches(pid)
        return if (appendDigit) base + "1" else base
    }

    /** Timeout and retries by command class: AT, single-PID mode 01, all others. */
    fun timing(cmd: String, obd: ObdConfig): Timing {
        val clean = cmd.filter { !it.isWhitespace() }
        return when {
            clean.uppercase().startsWith("AT") -> Timing(AT_TIMEOUT_MS, 0)
            MODE01_SINGLE.matches(clean) -> Timing(
                parseDurationMs(obd.mode01Timeout, DEFAULT_MODE01_TIMEOUT_MS)
                    .coerceIn(MIN_MODE01_TIMEOUT_MS, MAX_MODE01_TIMEOUT_MS),
                obd.mode01Retries.coerceIn(0, MAX_MODE01_RETRIES),
            )
            else -> Timing(MULTIFRAME_TIMEOUT_MS, 0)
        }
    }
}
