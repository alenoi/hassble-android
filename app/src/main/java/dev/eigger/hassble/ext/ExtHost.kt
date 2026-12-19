package dev.eigger.hassble.ext

import android.content.Context
import dev.eigger.hassble.ble.DeviceLinkStatus
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.ext.obd.ObdMetrics
import dev.eigger.hassble.ext.obd.ObdMetricsPublisher
import dev.eigger.hassble.ext.trip.TripController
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
    private val trip = TripController(context, scope, addLocationType)

    /** The HA client changed (new connection settings) or was removed. */
    fun attach(ws: HaWsClient?) {
        obdPublisher.attach(ws)
        trip.attach(ws)
    }

    /** A config was applied. */
    fun onConfig(config: GatewayConfig) {
        obdPublisher.configure(config.devices, config.ext.obd)
        trip.configure(config)
    }

    /** The bridge (re)connected: HA needs the declarations again. */
    fun onBridgeConnected() {
        obdPublisher.redeclare()
        trip.redeclare()
    }

    /** Link state of any device changed. */
    fun onLinkStatus(status: DeviceLinkStatus) {
        trip.onLinkStatus(status)
    }

    /** One decoded sensor value, before the publish filter. */
    fun onDecodedValue(deviceId: String, key: String, value: Any?) {
        trip.onValue(deviceId, key, value)
    }

    fun stop() {
        obdPublisher.stop()
        trip.stop()
    }
}
