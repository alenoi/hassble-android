package dev.eigger.hassble.ext.diag

/**
 * Parsed answer of the ELM327 to one diagnostic request (adapter set to ATE0, ATH0, ATCAF1).
 * The text of the adapter can hold the answers of several ECUs. This parser keeps them apart:
 * a three-digit line is the byte count of a multi-frame answer, and the lines `0:`, `1:` ...
 * after it hold its bytes. Any other hex line is one single-frame answer.
 */
sealed interface DiagReply {
    /** No answer at all (adapter did not answer in time). */
    data object Timeout : DiagReply

    /** The adapter says NO DATA: no ECU answered. */
    data object NoData : DiagReply

    /** Other adapter text, such as `?`, `CAN ERROR`, `BUFFER FULL`. */
    data class Error(val text: String) : DiagReply

    /** One byte array per answering ECU. */
    class Frames(val groups: List<ByteArray>) : DiagReply {
        /** Answers that start with the positive-response byte of [service]. */
        fun positive(service: Int): List<ByteArray> =
            groups.filter { it.isNotEmpty() && it[0].toInt() and 0xFF == service + 0x40 }

        /** First negative response (`7F <service> <nrc>`), or null. */
        fun negative(): Negative? {
            val g = groups.firstOrNull { it.size >= 3 && it[0].toInt() and 0xFF == 0x7F } ?: return null
            return Negative(g[1].toInt() and 0xFF, g[2].toInt() and 0xFF)
        }
    }

    data class Negative(val service: Int, val nrc: Int) {
        /** NRC 0x78: the ECU needs more time. It is not a failure. */
        val isPending: Boolean get() = nrc == 0x78
    }

    companion object {
        private val HEX = Regex("^[0-9A-F]+$")
        private val NUMBERED = Regex("^[0-9A-F]:\\s*(.*)$")

        private class Group(val expectedLen: Int?, val text: StringBuilder = StringBuilder())

        fun parse(raw: String?): DiagReply {
            if (raw == null) return Timeout
            val groups = ArrayList<Group>()
            var current: Group? = null
            var noData = false
            var error: String? = null
            for (line in raw.split('\r', '\n')) {
                val text = line.replace(">", "").trim().uppercase()
                if (text.isEmpty() || text.startsWith("SEARCHING")) continue
                if (text == "NO DATA") {
                    noData = true
                    continue
                }
                val numbered = NUMBERED.matchEntire(text)
                if (numbered != null) {
                    current?.text?.append(numbered.groupValues[1].replace(" ", ""))
                    continue
                }
                val compact = text.replace(" ", "")
                if (HEX.matches(compact)) {
                    if (compact.length == 3) {
                        current = Group(compact.toInt(16)).also { groups += it }
                    } else {
                        groups += Group(null, StringBuilder(compact))
                        current = null
                    }
                    continue
                }
                if (error == null) error = text
            }
            val parsed = groups.mapNotNull { g ->
                val bytes = hexBytes(g.text.toString())
                val trimmed = if (g.expectedLen != null && bytes.size > g.expectedLen) {
                    bytes.copyOf(g.expectedLen)
                } else {
                    bytes
                }
                trimmed.takeIf { it.isNotEmpty() }
            }
            return when {
                parsed.isNotEmpty() -> Frames(parsed)
                noData -> NoData
                error != null -> Error(error)
                else -> Error("empty")
            }
        }

        /** Hex text to bytes. A trailing odd digit is dropped. */
        fun hexBytes(hex: String): ByteArray {
            val n = hex.length / 2
            return ByteArray(n) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
