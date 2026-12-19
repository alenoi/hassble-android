package dev.eigger.hassble.ext

import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.ext.obd.ObdMetrics
import dev.eigger.hassble.ext.obd.ObdMetricsPublisher
import dev.eigger.hassble.net.HaWsClient
import kotlinx.coroutines.CoroutineScope

/**
 * Single entry point of the fork code into the upstream service (docs/FORK.md).
 * BleGatewayService owns one instance and forwards four events to it.
 */
class ExtHost(scope: CoroutineScope) {
    /** The poll loop of NordicElm327Source writes into this object. */
    val obdMetrics = ObdMetrics()

    private val obdPublisher = ObdMetricsPublisher(scope, obdMetrics)

    /** The HA client changed (new connection settings) or was removed. */
    fun attach(ws: HaWsClient?) {
        obdPublisher.attach(ws)
    }

    /** A config was applied. */
    fun onConfig(config: GatewayConfig) {
        obdPublisher.configure(config.devices, config.ext.obd)
    }

    /** The bridge (re)connected: HA needs the declarations again. */
    fun onBridgeConnected() {
        obdPublisher.redeclare()
    }

    fun stop() {
        obdPublisher.stop()
    }
}
