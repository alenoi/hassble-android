package dev.eigger.hassble.ext.diag

import dev.eigger.hassble.ext.ExtDiagConfig
import dev.eigger.hassble.ext.ExtDidConfig
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scheduling of the extra requests. Modelled on trip/TripWriterTest: fake clock, fake sink, no Android. */
class DiagEngineTest {
    private class FakeSink : DiagSink {
        val found = ArrayList<Int>()
        val values = LinkedHashMap<String, Double>()
        val dtcs = ArrayList<DtcState>()

        override fun onPidFound(def: StdPids.Def) {
            found += def.pid
        }

        override fun onValue(key: String, value: Double) {
            values[key] = value
        }

        override fun onDtc(state: DtcState) {
            dtcs += state
        }
    }

    private var t = 10_000L
    private val sink = FakeSink()
    private val logs = ArrayList<String>()

    private fun engine(cfg: ExtDiagConfig, fast: Set<Int> = emptySet()) =
        DiagEngine(DiagSettings.from(cfg), fast, sink, clock = { t }, log = { logs += it })

    /** Asks for the next requests at [now], answers each one, returns the commands. */
    private fun step(e: DiagEngine, now: Long = t, answer: (String) -> String? = { null }): List<String> {
        t = now
        val reqs = e.next(now, "ATSH7DF")
        for (r in reqs) r.onReply(answer(r.cmd))
        return reqs.map { it.cmd }
    }

    private val did1 = ExtDidConfig(did = "147E", name = "Misfire 1", formula = "a*256+b")
    private val did2 = ExtDidConfig(header = "7E1", did = "1482", name = "Misfire 2", formula = "a*256+b")
    private fun didCfg(vararg d: ExtDidConfig) =
        ExtDiagConfig(enabled = true, discoverPids = false, didInterval = "5s", dids = d.toList())

    @Test
    fun `dtc cycle first, then discovery chain, then discovered PIDs are polled`() {
        val e = engine(ExtDiagConfig(enabled = true), fast = setOf(0x0C, 0x0D))
        val answers = mapOf(
            "0101" to "41 01 82 07 65 20",
            "03" to "43 01 01 71",
            "07" to "NO DATA",
            "0A" to "NO DATA",
            "0100" to "41 00 BE 3F A8 13",
            "0120" to "41 20 00 00 00 00",
            "0104" to "41 04 80",
        )
        assertEquals(listOf("0101", "03", "07", "0A"), step(e) { answers[it] })
        val dtc = sink.dtcs.single()
        assertEquals(listOf("P0171"), dtc.stored)
        assertNull(dtc.pending)
        assertTrue(dtc.status!!.mil)

        assertEquals(listOf("0100"), step(e) { answers[it] })
        assertTrue(sink.found.isEmpty())
        assertEquals(listOf("0120"), step(e) { answers[it] })
        assertEquals(
            listOf(0x04, 0x05, 0x06, 0x07, 0x0B, 0x0E, 0x0F, 0x10, 0x11, 0x15, 0x1F),
            sink.found,
        )
        assertEquals(listOf("0104"), step(e) { answers[it] })
        assertEquals(50.196, sink.values.getValue("pid_04"), 0.01)
    }

    @Test
    fun `mode 0A is dropped after the first refusal`() {
        val e = engine(didCfg())
        assertEquals(listOf("0101", "03", "07", "0A"), step(e))
        assertEquals(listOf("0101", "03", "07", "0A"), step(e, now = t + 310_000L) { if (it == "0A") "NO DATA" else null })
        assertEquals(listOf("0101", "03", "07"), step(e, now = t + 310_000L))
    }

    @Test
    fun `the dtc cycle repeats after its interval and on request`() {
        val e = engine(didCfg())
        step(e)
        assertEquals(emptyList<String>(), step(e, now = t + 1_000L))
        assertEquals(emptyList<String>(), step(e, now = t + 100_000L))
        assertEquals("0101", step(e, now = t + 200_000L).first())
        e.requestDtcCycle()
        assertEquals("0101", step(e, now = t + 1L).first())
    }

    @Test
    fun `DIDs go one per gap in round robin with the header restored`() {
        val e = engine(didCfg(did1, did2))
        step(e)
        val start = t
        assertEquals(listOf("ATSH7E0", "22147E", "ATSH7DF"), step(e, start))
        assertEquals(emptyList<String>(), step(e, start + 500))
        assertEquals(listOf("ATSH7E1", "221482", "ATSH7DF"), step(e, start + 1_000))
        assertEquals(emptyList<String>(), step(e, start + 2_000))
        assertEquals(listOf("ATSH7E0", "22147E", "ATSH7DF"), step(e, start + 5_000))
    }

    @Test
    fun `a DID value goes through the formula`() {
        val e = engine(didCfg(did1))
        step(e)
        step(e) { if (it.startsWith("22")) "62 14 7E 00 05" else null }
        assertEquals(5.0, sink.values.getValue("did_147e"), 0.0)
    }

    private fun failDid(e: DiagEngine, reply: String?, rounds: Int) {
        repeat(rounds) { step(e, now = t + 5_000L) { if (it.startsWith("22")) reply else null } }
    }

    @Test
    fun `a DID with three NO DATA answers is off for the session and logged`() {
        val e = engine(didCfg(did1))
        step(e)
        failDid(e, "NO DATA", 2)
        assertTrue(e.disabledKeys().isEmpty())
        failDid(e, "NO DATA", 1)
        assertEquals(listOf("did_147e"), e.disabledKeys())
        assertTrue(logs.any { it.contains("did_147e") && it.contains("off for this session") })
        assertEquals(emptyList<String>(), step(e, now = t + 60_000L))
    }

    @Test
    fun `negative answers count, timeouts and 78 do not, a value resets`() {
        val e = engine(didCfg(did1))
        step(e)
        failDid(e, "7F 22 31", 2)
        failDid(e, null, 3)
        failDid(e, "7F 22 78", 3)
        assertTrue(e.disabledKeys().isEmpty())
        failDid(e, "62 14 7E 00 01", 1)
        failDid(e, "NO DATA", 2)
        assertTrue(e.disabledKeys().isEmpty())
        failDid(e, "7F 22 31", 1)
        assertEquals(listOf("did_147e"), e.disabledKeys())
    }

    @Test
    fun `an exec batch runs first and a cancelled one never runs`() = runBlocking {
        val e = engine(didCfg(did1))
        step(e)
        val done = async { e.exec(listOf("ATRV", "ATI")) }
        yield()
        assertEquals(listOf("ATRV", "ATI"), step(e, now = t + 10) { "<$it>" })
        assertEquals(listOf<String?>("<ATRV>", "<ATI>"), done.await())

        val cancelled = launch { e.exec(listOf("ATDP")) }
        yield()
        cancelled.cancel()
        cancelled.join()
        assertEquals(listOf("ATSH7E0", "22147E", "ATSH7DF"), step(e, now = t + 10))
    }

    @Test
    fun `closing the engine fails the waiting batch`() = runBlocking {
        val e = engine(didCfg())
        val waiting = async { runCatching { e.exec(listOf("ATRV")) } }
        yield()
        e.close()
        val failure = waiting.await().exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("closed"))
        assertEquals(emptyList<DiagRequest>(), e.next(t + 10, "ATSH7DF"))
    }

    @Test
    fun `settings skip bad entries, build keys and enforce the minimums`() {
        val cfg = ExtDiagConfig(
            pidInterval = "1s",
            didInterval = "1s",
            dtcInterval = "5s",
            dids = listOf(
                ExtDidConfig(did = "ZZ", name = "bad did"),
                ExtDidConfig(header = "XY", did = "1000", name = "bad header"),
                ExtDidConfig(did = "0x202F", name = "Oil"),
                ExtDidConfig(did = "202f", name = "Duplicate"),
                ExtDidConfig(did = "1010", key = "Torque Nm", name = "Torque"),
            ),
        )
        val s = DiagSettings.from(cfg)
        assertEquals(listOf("did_202f", "torque_nm"), s.dids.map { it.key })
        assertEquals(0x202F, s.dids[0].did)
        assertEquals(5_000L, s.pidIntervalMs)
        assertEquals(5_000L, s.didIntervalMs)
        assertEquals(30_000L, s.dtcIntervalMs)
        assertEquals(1_000L, s.minGapMs)
    }
}
