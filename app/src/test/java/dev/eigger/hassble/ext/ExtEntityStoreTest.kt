package dev.eigger.hassble.ext

import com.charleskorn.kaml.Yaml
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.config.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtEntityStoreTest {
    /** Two OBD devices, `rapid` and `second`, plus the ext block [ext]. */
    private fun config(ext: String): GatewayConfig {
        val devices = """
            devices:
              - id: rapid
                name: "Rapid"
                source: obd
                obd: { mac: "AA:BB:CC:DD:EE:FF" }
        """.trimIndent()
        val c = Yaml.default.decodeFromString(GatewayConfig.serializer(), ext + devices)
        return c.copy(devices = c.devices + c.devices[0].copy(id = "second"))
    }

    private val full = """
        ext:
          trip: { enabled: true, car_id: car }
          sensors: { enabled: true }
          diag:
            enabled: true
            device: rapid
            dids:
              - { did: "1001", key: boost, name: "Charge pressure", unit: "kPa" }
              - { did: "1002", key: misfire_1, name: "Misfire cyl 1" }
              - { did: "1003", key: knock_1, name: "Knock retard", accuracy_decimals: 1 }
    """.trimIndent() + "\n"

    private fun names(c: GatewayConfig, device: Int, snapshot: ExtSnapshot = ExtSnapshot()) =
        ExtCatalog.rows(ExtCatalog.expected(c, c.devices[device]), c.devices[device].id, snapshot).map { it.info.name }

    @Test
    fun `placeholders come from the config, in display order and without values`() {
        val c = config(full)
        assertEquals(
            listOf(
                "GPS", "Longitudinal acceleration", "Lateral acceleration", "Road roughness", "Knock retard",
                "Misfire cyl 1", "Charge pressure", "DTC count", "DTC codes", "MIL", "Readiness monitors",
                "Clear DTC status",
            ),
            names(c, 0),
        )
        assertTrue(ExtCatalog.rows(ExtCatalog.expected(c, c.devices[0]), "rapid", ExtSnapshot()).all { it.last == null })
        // The diag device also gets the car rows, so the other OBD card gets nothing.
        assertEquals(emptyList<String>(), names(c, 1))
    }

    @Test
    fun `without a car device every OBD card gets the car rows`() {
        val c = config("ext:\n  trip: { enabled: true }\n")
        assertEquals(listOf("GPS"), names(c, 0))
        assertEquals(listOf("GPS"), names(c, 1))
        assertEquals(emptyList<String>(), ExtCatalog.expected(c, c.devices[0].copy(source = Source.gatt_notify)))
        assertEquals(emptyList<String>(), names(config(""), 0))
        assertEquals(emptyList<String>(), names(config("ext:\n  trip: { enabled: true, device: second }\n"), 0))
    }

    @Test
    fun `values and discovered PIDs show on the card of their device`() {
        val c = config(full)
        var now = 1_000L
        val store = ExtEntityStore { now }
        store.put("car_accel_long", 1.5)
        store.putIfAbsent("rapid_diag_dtc_clear_status", "idle")
        now = 2_000L
        store.putIfAbsent("rapid_diag_dtc_clear_status", "other")
        store.put("car_accel_long", 2.5)
        store.found(ExtInfo("rapid_diag_pid_42", ExtGroup.PID, "PID 42 Voltage", "V", owner = "rapid"))
        store.found(ExtInfo("second_diag_pid_42", ExtGroup.PID, "PID 42 Other", "V", owner = "second"))
        store.put("rapid_diag_pid_42", 14.1)

        val snapshot = store.snapshot.value
        val rows = ExtCatalog.rows(ExtCatalog.expected(c, c.devices[0]), "rapid", snapshot)
        val byUid = rows.associateBy { it.info.uid }
        assertEquals(ExtValue(2.5, 2_000L), byUid.getValue("car_accel_long").last)
        assertEquals(ExtValue("idle", 1_000L), byUid.getValue("rapid_diag_dtc_clear_status").last)
        assertNull(byUid.getValue("car_accel_lat").last)
        assertEquals(ExtValue(14.1, 2_000L), byUid.getValue("rapid_diag_pid_42").last)
        // PIDs sit between the DIDs and the fault codes.
        assertEquals(
            listOf("Charge pressure", "PID 42 Voltage", "DTC count"),
            rows.map { it.info.name }.drop(6).take(3),
        )
        assertEquals(listOf("PID 42 Other"), names(c, 1, snapshot))

        store.clear()
        assertEquals(ExtSnapshot(), store.snapshot.value)
    }
}
