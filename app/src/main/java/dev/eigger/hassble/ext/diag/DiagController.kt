package dev.eigger.hassble.ext.diag

import android.content.Context
import dev.eigger.hassble.config.DeviceConfig
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.config.Source
import dev.eigger.hassble.ext.ExtCatalog
import dev.eigger.hassble.ext.ExtDiagConfig
import dev.eigger.hassble.ext.ExtEntityStore
import dev.eigger.hassble.ext.ExtGroup
import dev.eigger.hassble.ext.ExtInfo
import dev.eigger.hassble.net.ConnectionState
import dev.eigger.hassble.net.DeviceRef
import dev.eigger.hassble.net.EntityMsg
import dev.eigger.hassble.net.HaWsClient
import dev.eigger.hassble.service.LiveEventLogger
import dev.eigger.hassble.service.LogType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Diagnostics of the OBD device (docs/FORK.md, P4): HA entities for the fault codes, the
 * discovered PIDs and the mode 22 DIDs, and the "clear codes" button with its fault report.
 * The requests themselves are scheduled by [DiagEngine], which lives for one OBD session.
 * Raw answers, VIN and values never go to the log.
 */
class DiagController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val uploader: ReportUploader = ReportUploader(),
) {
    private class Stamped(val value: Double, val atMs: Long)

    private class ClearAbort(message: String) : Exception(message)

    private var cfg = ExtDiagConfig()
    private var settings = DiagSettings.from(cfg)
    private var carId = "rapid"

    @Volatile
    private var devices: List<DeviceConfig> = emptyList()

    @Volatile
    private var ws: HaWsClient? = null
    private var eventsJob: Job? = null

    private val live = ConcurrentHashMap<String, DiagEngine>()
    private val foundPids = ConcurrentHashMap<String, MutableList<StdPids.Def>>()
    private val fast = ConcurrentHashMap<String, Stamped>()
    private val latest = ConcurrentHashMap<String, Stamped>()
    private val lastStates = ConcurrentHashMap<String, Any>()
    private val clearing = AtomicBoolean(false)

    fun attach(client: HaWsClient?) {
        ws = client
        eventsJob?.cancel()
        eventsJob = client?.let { c -> scope.launch { c.events.collect { onEvent(it) } } }
        declareAll()
    }

    fun configure(config: GatewayConfig) {
        cfg = config.ext.diag
        carId = config.ext.trip.carId
        settings = DiagSettings.from(cfg, ::log)
        devices = if (!cfg.enabled) emptyList() else config.devices
            .filter { it.source == Source.obd && (cfg.device == null || cfg.device == it.id) }
        declareAll()
    }

    /** The bridge (re)connected: HA lost the declarations. */
    fun redeclare() = declareAll()

    fun stop() {
        eventsJob?.cancel()
        eventsJob = null
    }

    /** One decoded value of the fast poll. The fault report holds the newest ones. */
    fun onValue(deviceId: String, key: String, value: Any?) {
        if (value is Number) fast["$deviceId|$key"] = Stamped(value.toDouble(), System.currentTimeMillis())
    }

    /** The poll loop starts a session. Returns the engine, or null when diagnostics are off for the device. */
    fun openSession(device: DeviceConfig, fastPids: Set<Int>): DiagEngine? {
        if (!cfg.enabled || devices.none { it.id == device.id }) return null
        val engine = DiagEngine(settings, fastPids, SessionSink(device.id), log = ::log)
        live[device.id] = engine
        log("diag: session on device=${device.id}, ${settings.dids.size} DIDs, pid discovery=${settings.discoverPids}")
        return engine
    }

    fun closeSession(deviceId: String, engine: DiagEngine) {
        engine.close()
        live.remove(deviceId, engine)
    }

    // -- entities

    private fun uid(deviceId: String, suffix: String) = ExtCatalog.diagUid(deviceId, suffix)

    private fun declareAll() {
        // Before the HA check: the device card shows this while HA is offline.
        for (d in devices) ExtEntityStore.shared.putIfAbsent(uid(d.id, UID_CLEAR_STATUS), "idle")
        val c = ws ?: return
        for (d in devices) {
            val ref = DeviceRef(d.id, d.name)
            fun fixed(suffix: String, platform: String, deviceClass: String? = null, stateClass: String? = null) =
                c.declareEntity(
                    EntityMsg(
                        id = 0, uniqueId = uid(d.id, suffix), platform = platform,
                        name = FAULT_ENTITIES[suffix] ?: CLEAR_BUTTON_NAME, device = ref,
                        deviceClass = deviceClass, stateClass = stateClass,
                    ),
                )
            fixed(UID_COUNT, "sensor", stateClass = "measurement")
            fixed(UID_CODES, "text_sensor")
            fixed(UID_MIL, "binary_sensor", deviceClass = "problem")
            fixed(UID_READINESS, "text_sensor")
            fixed(UID_CLEAR, "button")
            fixed(UID_CLEAR_STATUS, "text_sensor")
            lastStates.putIfAbsent(uid(d.id, UID_CLEAR_STATUS), "idle")
            for (def in foundPids[d.id].orEmpty()) declarePid(c, d.id, d.name, def)
            for (did in settings.dids) {
                c.declareEntity(
                    EntityMsg(
                        id = 0, uniqueId = uid(d.id, did.key), platform = "sensor", name = did.name, device = ref,
                        unit = did.unit, stateClass = "measurement",
                        suggestedDisplayPrecision = did.decimals ?: DEFAULT_DID_DECIMALS,
                    ),
                )
            }
        }
        if (c.connectionState.value == ConnectionState.Connected && lastStates.isNotEmpty()) {
            c.sendStates(lastStates.entries.map { it.key to it.value })
        }
    }

    private fun declarePid(c: HaWsClient, deviceId: String, deviceName: String, def: StdPids.Def) {
        c.declareEntity(
            EntityMsg(
                id = 0, uniqueId = uid(deviceId, DiagEngine.pidKey(def.pid)), platform = "sensor",
                name = pidName(def), device = DeviceRef(deviceId, deviceName),
                unit = def.unit, stateClass = "measurement", suggestedDisplayPrecision = def.decimals,
            ),
        )
    }

    private fun pidName(def: StdPids.Def) = "PID ${StdPids.hex2(def.pid)} ${def.name}"

    private fun sendStates(states: List<Pair<String, Any>>) {
        for ((k, v) in states) {
            lastStates[k] = v
            ExtEntityStore.shared.put(k, v)
        }
        val c = ws ?: return
        if (c.connectionState.value != ConnectionState.Connected) return
        c.sendStates(states)
    }

    private fun round(v: Double, decimals: Int): Double {
        val f = 10.0.pow(decimals)
        return (v * f).roundToLong() / f
    }

    private inner class SessionSink(private val deviceId: String) : DiagSink {
        override fun onPidFound(def: StdPids.Def) {
            val list = foundPids.getOrPut(deviceId) { java.util.Collections.synchronizedList(ArrayList()) }
            if (list.none { it.pid == def.pid }) list += def
            ExtEntityStore.shared.found(
                ExtInfo(
                    uid(deviceId, DiagEngine.pidKey(def.pid)), ExtGroup.PID, pidName(def),
                    def.unit, def.decimals, owner = deviceId,
                ),
            )
            val device = devices.firstOrNull { it.id == deviceId } ?: return
            ws?.let { declarePid(it, deviceId, device.name, def) }
        }

        override fun onValue(key: String, value: Double) {
            latest["$deviceId|$key"] = Stamped(value, System.currentTimeMillis())
            val decimals = when {
                key.startsWith("pid_") -> key.removePrefix("pid_").toIntOrNull(16)?.let { StdPids.def(it)?.decimals }
                else -> settings.dids.firstOrNull { it.key == key }?.decimals
            } ?: DEFAULT_DID_DECIMALS
            sendStates(listOf(uid(deviceId, key) to round(value, decimals)))
        }

        override fun onDtc(state: DtcState) {
            val states = ArrayList<Pair<String, Any>>()
            state.stored?.let { states += uid(deviceId, UID_COUNT) to it.size }
            states += uid(deviceId, UID_CODES) to Dtc.summary(state.stored, state.pending, state.permanent)
            state.status?.let {
                states += uid(deviceId, UID_MIL) to (if (it.mil) "on" else "off")
                states += uid(deviceId, UID_READINESS) to it.readinessText()
            }
            sendStates(states)
            log(
                "diag: dtc stored=${state.stored?.size ?: "n/a"}, pending=${state.pending?.size ?: "n/a"}, " +
                    "permanent=${state.permanent?.size ?: "n/a"}, mil=${state.status?.mil ?: "n/a"}",
            )
        }
    }

    // -- clear button

    private fun onEvent(event: JsonObject) {
        if (event["kind"]?.jsonPrimitive?.contentOrNull != "command") return
        if (event["action"]?.jsonPrimitive?.contentOrNull != "press") return
        val pressed = event["unique_id"]?.jsonPrimitive?.contentOrNull ?: return
        val device = devices.firstOrNull { uid(it.id, UID_CLEAR) == pressed } ?: return
        if (!clearing.compareAndSet(false, true)) {
            setStatus(device.id, "busy: a clear is already running")
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                clearFlow(device)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ClearAbort) {
                setStatus(device.id, "${e.message}: DTC NOT cleared")
            } catch (e: Exception) {
                setStatus(device.id, "error ${e.javaClass.simpleName}: DTC NOT cleared")
            } finally {
                clearing.set(false)
            }
        }
    }

    private fun setStatus(deviceId: String, text: String) {
        log("diag: clear status: $text")
        sendStates(listOf(uid(deviceId, UID_CLEAR_STATUS) to text.take(255)))
    }

    private suspend fun clearFlow(device: DeviceConfig) {
        val engine = live[device.id] ?: throw ClearAbort("OBD link is down")
        setStatus(device.id, "reading codes and building report")
        val data = gather(device, engine)
        if (data.stored == null) throw ClearAbort("ECU did not answer mode 03")
        val base = ReportFiles.baseName(data.atMs)
        val md = FaultReport.toMarkdown(data)
        val json = FaultReport.toJson(data)
        saveLocal(base, md, json)

        val client = ws ?: throw ClearAbort("no HA connection, report saved on the phone")
        setStatus(device.id, "uploading report $base")
        val restBase = client.restBaseUrl()
        val token = client.freshToken()
        val dir = reportDir()
        val failure = uploader.upload(restBase, token, dir, "$base.json", json.toByteArray())
            ?: uploader.upload(restBase, token, dir, "$base.md", md.toByteArray())
        if (failure != null) throw ClearAbort("upload failed ($failure), report saved on the phone")

        setStatus(device.id, "sending clear")
        val raw = withTimeoutOrNull(EXEC_TIMEOUT_MS) { engine.exec(listOf("04")) }?.firstOrNull()
        val reply = DiagReply.parse(raw)
        val ok = (reply as? DiagReply.Frames)?.positive(0x04)?.isNotEmpty() == true
        if (!ok) {
            val neg = (reply as? DiagReply.Frames)?.negative()
            val why = if (neg != null) "ECU refused (7F 04 %02X)".format(neg.nrc) else "ECU gave no answer"
            throw ClearAbort("$why, report $base uploaded")
        }
        engine.requestDtcCycle()
        val time = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date())
        setStatus(device.id, "cleared at $time, report $base")
    }

    private fun reportDir(): String =
        cfg.reportDir.trim().trim('/').takeIf { DIR_NAME.matches(it) } ?: "rapid_reports"

    private fun saveLocal(base: String, md: String, json: String) {
        try {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "reports")
            dir.mkdirs()
            File(dir, "$base.md").writeText(md)
            File(dir, "$base.json").writeText(json)
            for (n in ReportFiles.filesToDelete(dir.list()?.toList().orEmpty(), cfg.keepReports)) File(dir, n).delete()
        } catch (e: Exception) {
            log("diag: report not saved on the phone (${e.javaClass.simpleName})")
        }
    }

    // -- report data

    private suspend fun gather(device: DeviceConfig, engine: DiagEngine): FaultReportData {
        val bases = (0..6).map { it * 0x20 }
        val cmds = ArrayList<String>()
        cmds += listOf("0101", "03", "07", "0A", "ATRV", "ATI", "ATDP")
        val vinIdx = if (cfg.reportVin) {
            cmds += "0902"
            cmds.lastIndex
        } else {
            -1
        }
        val bitmapIdx = cmds.size
        for (b in bases) cmds += "02%02X00".format(b)
        val frameDtcIdx = cmds.size
        cmds += "020200"

        val first = withTimeoutOrNull(EXEC_TIMEOUT_MS) { engine.exec(cmds) } ?: throw ClearAbort("no answer in time")
        val replies = first.map { DiagReply.parse(it) }

        val freezePids = ArrayList<Int>()
        for ((i, base) in bases.withIndex()) {
            val g = (replies[bitmapIdx + i] as? DiagReply.Frames)?.positive(0x02)
                ?.firstOrNull { it.size >= 7 && (it[1].toInt() and 0xFF) == base }
            if (g != null) freezePids += StdPids.supportedIn(base, g.copyOfRange(3, 7))
        }
        val wanted = freezePids.filter { StdPids.has(it) }.take(MAX_FREEZE_PIDS)
        val freezeReplies = if (wanted.isEmpty()) {
            emptyList()
        } else {
            val raw = withTimeoutOrNull(EXEC_TIMEOUT_MS) { engine.exec(wanted.map { "02%02X00".format(it) }) }
                ?: throw ClearAbort("no freeze frame answer in time")
            raw.map { DiagReply.parse(it) }
        }
        val freeze = ArrayList<ReportValue>()
        for ((i, pid) in wanted.withIndex()) {
            val g = (freezeReplies[i] as? DiagReply.Frames)?.positive(0x02)
                ?.firstOrNull { it.size >= 4 && (it[1].toInt() and 0xFF) == pid } ?: continue
            val def = StdPids.def(pid) ?: continue
            val v = StdPids.decode(pid, g.copyOfRange(3, g.size)) ?: continue
            freeze += ReportValue(DiagEngine.pidKey(pid), def.name, def.unit, v)
        }
        val frameDtc = (replies[frameDtcIdx] as? DiagReply.Frames)?.positive(0x02)
            ?.firstOrNull { it.size >= 5 && (it[1].toInt() and 0xFF) == 0x02 }
            ?.let { g ->
                val hi = g[3].toInt() and 0xFF
                val lo = g[4].toInt() and 0xFF
                if (hi == 0 && lo == 0) null else Dtc.code(hi, lo)
            }

        val adapter = listOf(
            "Battery voltage (ATRV)" to cleanText(first[4]),
            "Adapter (ATI)" to cleanText(first[5]),
            "Protocol (ATDP)" to cleanText(first[6]),
        )
        val vin = if (vinIdx >= 0) parseVin(replies[vinIdx]) else null

        return FaultReportData(
            carId = carId,
            atMs = System.currentTimeMillis(),
            stored = Dtc.parseCodes(replies[1], 0x03),
            pending = Dtc.parseCodes(replies[2], 0x07),
            permanent = Dtc.parseCodes(replies[3], 0x0A),
            status = Dtc.parseStatus(replies[0]),
            freezeFrameDtc = frameDtc,
            freezeFrame = freeze,
            snapshot = snapshot(device),
            adapter = adapter,
            vin = vin,
        )
    }

    private fun snapshot(device: DeviceConfig): List<ReportValue> {
        val now = System.currentTimeMillis()
        val prefix = "${device.id}|"
        val units = device.sensors.associate { it.key to it.unit }
        val out = ArrayList<ReportValue>()
        for ((k, st) in fast.entries.sortedBy { it.key }) {
            if (!k.startsWith(prefix) || now - st.atMs > FAST_MAX_AGE_MS) continue
            val key = k.removePrefix(prefix)
            out += ReportValue(key, key, units[key], st.value)
        }
        for ((k, st) in latest.entries.sortedBy { it.key }) {
            if (!k.startsWith(prefix) || now - st.atMs > SLOW_MAX_AGE_MS) continue
            val key = k.removePrefix(prefix)
            val pidDef = if (key.startsWith("pid_")) key.removePrefix("pid_").toIntOrNull(16)?.let { StdPids.def(it) } else null
            val didSpec = settings.dids.firstOrNull { it.key == key }
            when {
                pidDef != null -> out += ReportValue(key, pidDef.name, pidDef.unit, st.value)
                didSpec != null -> out += ReportValue(key, didSpec.name, didSpec.unit, st.value)
            }
        }
        return out
    }

    private fun cleanText(raw: String?): String {
        if (raw == null) return "no answer"
        val text = raw.split('\r', '\n').map { it.replace(">", "").trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        return text.ifEmpty { "no answer" }.take(80)
    }

    private fun parseVin(reply: DiagReply): String? {
        val g = (reply as? DiagReply.Frames)?.positive(0x09)
            ?.firstOrNull { it.size > 3 && (it[1].toInt() and 0xFF) == 0x02 } ?: return null
        val text = String(g, 3, g.size - 3, Charsets.US_ASCII).filter { it.isLetterOrDigit() }
        return text.takeIf { it.isNotEmpty() }
    }

    private fun log(msg: String) = LiveEventLogger.log(LogType.LINK, msg)

    companion object {
        private const val UID_COUNT = "dtc_count"
        private const val UID_CODES = "dtc_codes"
        private const val UID_MIL = "mil"
        private const val UID_READINESS = "readiness"
        private const val UID_CLEAR = "dtc_clear"
        private const val UID_CLEAR_STATUS = "dtc_clear_status"
        private const val CLEAR_BUTTON_NAME = "Clear DTC"
        internal const val DEFAULT_DID_DECIMALS = 2

        /** Read-only fault code entities: suffix to name. The clear button is not one of them. */
        internal val FAULT_ENTITIES = linkedMapOf(
            UID_COUNT to "DTC count",
            UID_CODES to "DTC codes",
            UID_MIL to "MIL",
            UID_READINESS to "Readiness monitors",
            UID_CLEAR_STATUS to "Clear DTC status",
        )
        private const val EXEC_TIMEOUT_MS = 90_000L
        private const val MAX_FREEZE_PIDS = 60
        private const val FAST_MAX_AGE_MS = 60_000L
        private const val SLOW_MAX_AGE_MS = 300_000L
        private val DIR_NAME = Regex("^[A-Za-z0-9_-]+$")
    }
}
