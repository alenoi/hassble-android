package dev.eigger.hassble.ext.trip

import android.content.Context
import dev.eigger.hassble.config.GatewayConfig
import dev.eigger.hassble.ext.ExtUploadConfig
import dev.eigger.hassble.ext.diag.ReportUploader
import dev.eigger.hassble.net.HaWsClient
import dev.eigger.hassble.service.LiveEventLogger
import dev.eigger.hassble.service.LogType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends each finished trip to the HA media source: the track, the roughness segments,
 * then a done marker (format in [TripExport]). The queue is a marker file for each trip
 * ([TripQueue]), so a failed or missed upload goes on at the next try. A try starts
 * after a trip ends, at app start (config), when the HA bridge connects, when a default
 * network appears, and after a backoff time. Mobile data counts like Wi-Fi.
 * One drain runs at a time. The log gets trip ids and short reasons, never an address.
 */
class TripUploader(
    private val context: Context,
    private val scope: CoroutineScope,
    private val uploader: ReportUploader = ReportUploader(),
) {
    private var cfg = ExtUploadConfig()
    private var carId = "rapid"

    @Volatile
    private var ws: HaWsClient? = null

    /** The trip that records now. Its files are not complete: the queue skips it. */
    @Volatile
    private var activeTripId: String? = null

    private val running = AtomicBoolean(false)

    /** A kick came while a drain ran: the drain may have missed the new trip. */
    private val again = AtomicBoolean(false)
    private val backoff = UploadBackoff()
    private var retryJob: Job? = null

    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    fun attach(client: HaWsClient?) {
        ws = client
    }

    fun configure(config: GatewayConfig) {
        cfg = config.ext.upload
        carId = config.ext.trip.carId
        kick()
    }

    fun onTripStarted(id: String) {
        activeTripId = id
    }

    /** The trip files are closed. Queue the trip and try now. */
    fun onTripEnded(id: String?) {
        activeTripId = null
        if (id == null || !cfg.enabled) return
        if (!File(tripsDir(), "$id.csv").isFile) return
        TripQueue.enqueue(tripsDir(), id)
        kick()
    }

    /** Try now: a trip ended, the bridge connected, or a network appeared. */
    fun kick() {
        if (!cfg.enabled) return
        synchronized(this) {
            retryJob?.cancel()
            retryJob = null
        }
        launchDrain()
    }

    private fun launchDrain() {
        if (!running.compareAndSet(false, true)) {
            again.set(true)
            return
        }
        again.set(false)
        scope.launch(Dispatchers.IO) {
            var failed = false
            try {
                failed = !drain()
            } finally {
                running.set(false)
            }
            if (!failed && again.getAndSet(false)) launchDrain()
        }
    }

    /** Uploads the queued trips, oldest first. Returns false after a failure (retry is set). */
    private suspend fun drain(): Boolean {
        val dir = tripsDir()
        backfillOnce(dir)
        val handled = HashSet<String>() // a marker that cannot be deleted must not loop
        while (true) {
            val id = TripQueue.pending(dir).firstOrNull { it != activeTripId && it !in handled } ?: return true
            handled += id
            val client = ws
            val outcome = if (client == null) {
                TripQueue.Outcome.Retry("no HA client")
            } else {
                try {
                    val base = client.restBaseUrl()
                    val token = client.freshToken()
                    val mediaDir = mediaDir()
                    TripQueue.upload(dir, id, carId) { name, bytes -> uploader.upload(base, token, mediaDir, name, bytes) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    TripQueue.Outcome.Retry(e.javaClass.simpleName)
                }
            }
            when (outcome) {
                is TripQueue.Outcome.Done -> {
                    TripQueue.complete(dir, id)
                    backoff.onSuccess()
                    log("trip upload: $id done")
                }
                is TripQueue.Outcome.Drop -> {
                    TripQueue.complete(dir, id)
                    log("trip upload: $id dropped (${outcome.reason})")
                }
                is TripQueue.Outcome.Retry -> {
                    scheduleRetry(id, outcome.reason)
                    return false
                }
            }
        }
    }

    private fun scheduleRetry(id: String, reason: String) {
        val waitMs = backoff.onFailure()
        log("trip upload: $id failed ($reason), retry in ${waitMs / 1000} s")
        synchronized(this) {
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(waitMs)
                launchDrain()
            }
        }
    }

    /** Queues the trips that were on the phone before this feature, once. */
    private fun backfillOnce(dir: File) {
        if (prefs.getBoolean(KEY_BACKFILLED, false)) return
        val ids = TripQueue.backfillIds(dir.list()?.toList().orEmpty(), activeTripId)
        for (id in ids) TripQueue.enqueue(dir, id)
        prefs.edit().putBoolean(KEY_BACKFILLED, true).apply()
        if (ids.isNotEmpty()) log("trip upload: ${ids.size} older trips queued")
    }

    private fun tripsDir() = File(context.getExternalFilesDir(null) ?: context.filesDir, "trips")

    private fun mediaDir(): String =
        cfg.dir.trim().trim('/').takeIf { DIR_NAME.matches(it) } ?: "rapid_trips"

    private fun log(message: String) = LiveEventLogger.log(LogType.LINK, message)

    private companion object {
        const val PREFS = "harapidble_trip_upload"
        const val KEY_BACKFILLED = "backfilled"
        val DIR_NAME = Regex("^[A-Za-z0-9_-]+$")
    }
}
