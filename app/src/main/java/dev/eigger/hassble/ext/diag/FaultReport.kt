package dev.eigger.hassble.ext.diag

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/** One number in a report. */
class ReportValue(val key: String, val name: String, val unit: String?, val value: Double)

/**
 * Everything the fault report holds. A null code list means that no ECU answered that mode.
 * [vin] stays null unless `diag.report_vin` is on.
 */
class FaultReportData(
    val carId: String,
    val atMs: Long,
    val stored: List<String>?,
    val pending: List<String>?,
    val permanent: List<String>?,
    val status: Dtc.Status?,
    val freezeFrameDtc: String?,
    val freezeFrame: List<ReportValue>,
    val snapshot: List<ReportValue>,
    val adapter: List<Pair<String, String>>,
    val vin: String?,
)

/** File names of the fault reports and the rotation rule. A report is one `.md` and one `.json`. */
object ReportFiles {
    private val NAME = Regex("^(fault_report_\\d{8}_\\d{6})\\.(?:md|json)$")

    fun baseName(nowMs: Long): String =
        "fault_report_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(nowMs))

    fun reportIdOf(fileName: String): String? = NAME.matchEntire(fileName)?.groupValues?.get(1)

    /** Names to delete so that only the newest [keep] reports stay. Foreign files stay. */
    fun filesToDelete(names: List<String>, keep: Int): List<String> {
        val ids = names.mapNotNull { reportIdOf(it) }.distinct().sortedDescending()
        val drop = ids.drop(keep.coerceAtLeast(1)).toSet()
        return names.filter { reportIdOf(it) in drop }
    }
}

/** Builds the two report formats. Pure Kotlin. */
object FaultReport {
    fun formatValue(v: Double): String =
        if (v == floor(v) && abs(v) < 1e9) {
            v.toLong().toString()
        } else {
            "%.3f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.')
        }

    private fun stamp(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date(ms))

    private fun withUnit(v: ReportValue): String =
        formatValue(v.value) + (v.unit?.takeIf { it.isNotBlank() }?.let { " $it" } ?: "")

    fun toMarkdown(d: FaultReportData): String {
        val sb = StringBuilder()
        sb.append("# Fault report\n\n")
        sb.append("- Car: ${d.carId}\n")
        sb.append("- Time: ${stamp(d.atMs)}\n")
        d.status?.let { sb.append("- MIL: ${if (it.mil) "on" else "off"} (${it.count} code(s) counted by the engine ECU)\n") }
            ?: sb.append("- MIL: unknown (no answer to 0101)\n")
        d.vin?.let { sb.append("- VIN: $it\n") }
        sb.append("\n")
        codeSection(sb, "Stored codes (mode 03)", d.stored)
        codeSection(sb, "Pending codes (mode 07)", d.pending)
        codeSection(sb, "Permanent codes (mode 0A)", d.permanent)

        sb.append("## Readiness monitors\n\n")
        val st = d.status
        if (st == null || st.monitors.isEmpty()) {
            sb.append("No data.\n\n")
        } else {
            sb.append("| Monitor | State |\n|---|---|\n")
            for (m in st.monitors) sb.append("| ${m.name} | ${if (m.complete) "complete" else "not complete"} |\n")
            sb.append("\n")
        }

        sb.append("## Freeze frame\n\n")
        if (d.freezeFrame.isEmpty() && d.freezeFrameDtc == null) {
            sb.append("No freeze frame answered.\n\n")
        } else {
            d.freezeFrameDtc?.let { sb.append("Code that caused the frame: $it (${Dtc.describe(it)})\n\n") }
            valueTable(sb, d.freezeFrame)
        }

        sb.append("## Values at report time\n\n")
        if (d.snapshot.isEmpty()) sb.append("No values.\n\n") else valueTable(sb, d.snapshot)

        sb.append("## Adapter\n\n")
        if (d.adapter.isEmpty()) sb.append("No data.\n") else for ((k, v) in d.adapter) sb.append("- $k: $v\n")
        return sb.toString()
    }

    private fun codeSection(sb: StringBuilder, title: String, codes: List<String>?) {
        sb.append("## $title\n\n")
        when {
            codes == null -> sb.append("No answer.\n\n")
            codes.isEmpty() -> sb.append("None.\n\n")
            else -> {
                sb.append("| Code | Description |\n|---|---|\n")
                for (c in codes) sb.append("| $c | ${Dtc.describe(c)} |\n")
                sb.append("\n")
            }
        }
    }

    private fun valueTable(sb: StringBuilder, values: List<ReportValue>) {
        sb.append("| Name | Value |\n|---|---|\n")
        for (v in values) sb.append("| ${v.name} | ${withUnit(v)} |\n")
        sb.append("\n")
    }

    fun toJson(d: FaultReportData): String = buildJsonObject {
        put("car", d.carId)
        put("time_ms", d.atMs)
        put("time", stamp(d.atMs))
        d.status?.let {
            put("mil", it.mil)
            put("ecu_dtc_count", it.count)
        }
        d.vin?.let { put("vin", it) }
        put("stored", codes(d.stored))
        put("pending", codes(d.pending))
        put("permanent", codes(d.permanent))
        d.status?.let { st ->
            put("monitors", buildJsonArray {
                for (m in st.monitors) add(buildJsonObject {
                    put("name", m.name)
                    put("complete", m.complete)
                })
            })
        }
        d.freezeFrameDtc?.let { put("freeze_frame_dtc", it) }
        put("freeze_frame", values(d.freezeFrame))
        put("values", values(d.snapshot))
        put("adapter", buildJsonObject { for ((k, v) in d.adapter) put(k, v) })
    }.toString()

    private fun codes(list: List<String>?): kotlinx.serialization.json.JsonElement =
        if (list == null) {
            kotlinx.serialization.json.JsonNull
        } else {
            buildJsonArray {
                for (c in list) add(buildJsonObject {
                    put("code", c)
                    put("description", Dtc.describe(c))
                })
            }
        }

    private fun values(list: List<ReportValue>): JsonObject = buildJsonObject {
        for (v in list) put(v.key, buildJsonObject {
            put("name", v.name)
            put("value", JsonPrimitive(v.value))
            v.unit?.let { put("unit", it) }
        })
    }
}
