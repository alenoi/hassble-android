package dev.eigger.hassble.ext

import com.charleskorn.kaml.Yaml
import dev.eigger.hassble.config.ConfigValidator
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.config.ValidationLevel
import dev.eigger.hassble.config.parseDurationMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtConfigTest {
    private fun parse(text: String) = Yaml.default.decodeFromString(GatewayConfig.serializer(), text)

    private fun errors(c: GatewayConfig) =
        ConfigValidator.validate(c).filter { it.level == ValidationLevel.ERROR }

    private val obdDevice = """
        devices:
          - id: rapid
            name: "Rapid"
            source: obd
            obd:
              mac: "AA:BB:CC:DD:EE:FF"
              max_idle_wait: 200ms
              fast_init: true
              response_count: true
              mode01_timeout: 250ms
              mode01_retries: 2
            sensors:
              - { key: rpm, mode: "01", pid: "0C", update_interval: 200ms, unit: "rpm", state_class: measurement, formula: "(a*256+b)/4" }
    """.trimIndent()

    @Test
    fun `a config without the ext block gets the defaults`() {
        val c = parse(obdDevice)
        assertEquals(ExtConfig(), c.ext)
        assertTrue(c.ext.obd.metrics)
        assertEquals("10s", c.ext.obd.metricsInterval)
    }

    @Test
    fun `the ext block parses and the strict parser accepts it`() {
        val c = parse("ext:\n  obd:\n    metrics: false\n    metrics_interval: 30s\n" + obdDevice)
        assertFalse(c.ext.obd.metrics)
        assertEquals("30s", c.ext.obd.metricsInterval)
    }

    @Test
    fun `the new obd keys parse and have upstream-safe defaults`() {
        val o = parse(obdDevice).devices[0].obd!!
        assertEquals("200ms", o.maxIdleWait)
        assertTrue(o.fastInit)
        assertTrue(o.responseCount)
        assertEquals("250ms", o.mode01Timeout)
        assertEquals(2, o.mode01Retries)

        val plain = parse(obdDevice.lines().filterNot {
            it.contains("max_idle_wait") || it.contains("fast_init") || it.contains("response_count") ||
                it.contains("mode01_")
        }.joinToString("\n")).devices[0].obd!!
        assertEquals("5s", plain.maxIdleWait)
        assertFalse(plain.fastInit)
        assertFalse(plain.responseCount)
        assertEquals("300ms", plain.mode01Timeout)
        assertEquals(1, plain.mode01Retries)
    }

    @Test
    fun `a sub-second update interval passes validation`() {
        val c = parse(obdDevice)
        assertEquals(200L, parseDurationMs(c.devices[0].sensors[0].updateInterval, 60_000L))
        assertTrue(errors(c).isEmpty())
    }

    @Test
    fun `trip block has safe defaults and parses`() {
        val d = parse(obdDevice).ext.trip
        assertFalse(d.enabled)
        assertEquals("rapid", d.carId)
        assertEquals("10s", d.publishInterval)
        assertEquals(50, d.keepFiles)
        assertEquals("3m", d.engineOffGrace)
        assertEquals("speed", d.obdKeys.getValue("speed"))

        val c = parse(
            "ext:\n  trip:\n    enabled: true\n    car_id: rapid\n    device: rapid\n" +
                "    publish_interval: 5s\n    keep_files: 10\n    stop_grace: 45s\n" +
                "    engine_off_grace: 5m\n" +
                "    obd_keys: { speed: vehicle_speed, rpm: rpm }\n" + obdDevice,
        ).ext.trip
        assertTrue(c.enabled)
        assertEquals("rapid", c.device)
        assertEquals(10, c.keepFiles)
        assertEquals("45s", c.stopGrace)
        assertEquals("5m", c.engineOffGrace)
        assertEquals("vehicle_speed", c.obdKeys.getValue("speed"))
    }

    @Test
    fun `sensors block is off by default and parses`() {
        val d = parse(obdDevice).ext.sensors
        assertFalse(d.enabled)
        assertEquals(50, d.rateHz)
        assertEquals(100.0, d.segmentM, 0.0)
        assertEquals(15.0, d.minSpeedKmh, 0.0)
        assertEquals(1.0, d.speedExponent, 0.0)
        assertEquals("1s", d.accelPublishInterval)

        val c = parse(
            "ext:\n  sensors:\n    enabled: true\n    rate_hz: 25\n    segment_m: 50\n" +
                "    min_speed_kmh: 20\n    speed_exponent: 1.5\n    accel_publish_interval: 2s\n" + obdDevice,
        ).ext.sensors
        assertTrue(c.enabled)
        assertEquals(25, c.rateHz)
        assertEquals(50.0, c.segmentM, 0.0)
        assertEquals(20.0, c.minSpeedKmh, 0.0)
        assertEquals(1.5, c.speedExponent, 0.0)
        assertEquals("2s", c.accelPublishInterval)
    }

    @Test
    fun `upload block is on by default and parses`() {
        val d = parse(obdDevice).ext.upload
        assertTrue(d.enabled)
        assertEquals("rapid_trips", d.dir)

        val c = parse("ext:\n  upload:\n    enabled: false\n    dir: my_trips\n" + obdDevice).ext.upload
        assertFalse(c.enabled)
        assertEquals("my_trips", c.dir)
    }

    @Test
    fun `diag block is off by default and parses with DIDs`() {
        val d = parse(obdDevice).ext.diag
        assertFalse(d.enabled)
        assertTrue(d.discoverPids)
        assertEquals("30s", d.pidInterval)
        assertEquals("60s", d.didInterval)
        assertEquals("rapid_reports", d.reportDir)
        assertFalse(d.reportVin)
        assertTrue(d.dids.isEmpty())

        val c = parse(
            "ext:\n  diag:\n    enabled: true\n    device: rapid\n    pid_interval: 20s\n" +
                "    report_dir: my_reports\n    keep_reports: 5\n    dids:\n" +
                "      - { did: \"147E\", name: \"Misfire cyl 1\", formula: \"a*256+b\" }\n" +
                "      - { header: \"7E1\", did: \"202F\", key: oil_temp, name: \"Oil\", unit: \"C\", accuracy_decimals: 1 }\n" +
                obdDevice,
        ).ext.diag
        assertTrue(c.enabled)
        assertEquals("rapid", c.device)
        assertEquals("20s", c.pidInterval)
        assertEquals(5, c.keepReports)
        assertEquals(2, c.dids.size)
        assertEquals("7E0", c.dids[0].header)
        assertEquals("a", c.dids[1].formula)
        assertEquals("7E1", c.dids[1].header)
        assertEquals("oil_temp", c.dids[1].key)
        assertEquals(1, c.dids[1].accuracyDecimals)
    }
}
