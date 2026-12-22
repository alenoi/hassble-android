package dev.eigger.hassble.ext

import android.content.Context
import dev.eigger.hassble.ble.DeviceLinkStatus
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.ext.diag.DiagController
import dev.eigger.hassble.ext.obd.ObdMetrics
import dev.eigger.hassble.ext.obd.ObdMetricsPublisher
import dev.eigger.hassble.ext.sensors.SensorsController
import dev.eigger.hassble.ext.trip.TripController
import dev.eigger.hassble.ext.trip.TripUploader
import dev.eigger.hassble.net.HaWsClient
import kotlinx.coroutines.CoroutineScope

/**
 * Single entry point of the fork code into the upstream service (docs/FORK.md).
 * BleGatewayService owns one instance and forwards four events to it.
 */
class ExtHost(context: Context, scope: CoroutineScope, addLocationType: () -> Unit) {
    /** The poll loop of NordicElm327Source writes into this object. */
    val obdMetrics = ObdMetrics()

    private val obdPublisher = ObdMetricsPublisher(scope, obdMetrics)
    private val sensors = SensorsController(context)
    private val uploader = TripUploader(context, scope)
    private val trip = TripController(context, scope, addLocationType, sensors, uploader)

    /** The poll loop of NordicElm327Source opens its diagnostic session here. */
    val diag = DiagController(context, scope)

    /** The HA client changed (new connection settings) or was removed. */
    fun attach(ws: HaWsClient?) {
        obdPublisher.attach(ws)
        trip.attach(ws)
        sensors.attach(ws)
        diag.attach(ws)
        uploader.attach(ws)
    }

    /** A config was applied. */
    fun onConfig(config: GatewayConfig) {
        obdPublisher.configure(config.devices, config.ext.obd)
        trip.configure(config)
        sensors.configure(config)
        diag.configure(config)
        uploader.configure(config)
    }

    /** The bridge (re)connected: HA needs the declarations again. */
    fun onBridgeConnected() {
        obdPublisher.redeclare()
        trip.redeclare()
        sensors.redeclare()
        diag.redeclare()
        uploader.kick()
    }

    /** A default network appeared: queued trips may go up now. */
    fun onNetworkAvailable() = uploader.kick()

    /** Link state of any device changed. */
    fun onLinkStatus(status: DeviceLinkStatus) {
        trip.onLinkStatus(status)
    }

    /** One decoded sensor value, before the publish filter. */
    fun onDecodedValue(deviceId: String, key: String, value: Any?) {
        trip.onValue(deviceId, key, value)
        diag.onValue(deviceId, key, value)
    }

    fun stop() {
        obdPublisher.stop()
        trip.stop()
        diag.stop()
        ExtEntityStore.shared.clear()
    }
}
