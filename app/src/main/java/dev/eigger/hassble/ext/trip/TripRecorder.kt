package dev.eigger.hassble.ext.trip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.HandlerThread
import android.os.PowerManager
import androidx.core.content.ContextCompat
import dev.eigger.hassble.service.LiveEventLogger
import dev.eigger.hassble.service.LogType
import java.io.File

/**
 * One running trip: GPS at 1 Hz from LocationManager (no Play Services), one CSV row
 * for each fix, and a partial wake lock until [stop]. Trip data never goes to the log.
 */
class TripRecorder(
    private val context: Context,
    private val obd: ObdLatest,
    private val keepTrips: Int,
    /** Called on the location thread for each fix. */
    private val onFix: (Fix) -> Unit,
) {
    private var thread: HandlerThread? = null
    private var writer: TripWriter? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var manager: LocationManager? = null

    @Volatile
    var tripId: String? = null
        private set

    /** Folder of the trip files. Set while the trip runs. */
    @Volatile
    var tripDir: File? = null
        private set

    val running: Boolean get() = writer != null

    // The deprecated callbacks stay: they are abstract on API 26 to 29.
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = handle(location)
        @Deprecated("Needed below API 30")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    /** Start the trip. Returns false when the location permission is missing or GPS fails. */
    @SuppressLint("MissingPermission") // checked below
    @Synchronized
    fun start(): Boolean {
        if (running) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            LiveEventLogger.log(LogType.LINK, "trip: no location permission, trip not started")
            return false
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "trips")
        val id = TripFiles.newTripId(System.currentTimeMillis())
        val w = TripWriter(dir, id, keepTrips)
        val t = HandlerThread("trip-gps").also { it.start() }
        try {
            w.open()
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, t.looper)
        } catch (e: Exception) {
            // Message only: the exception text has no position data.
            LiveEventLogger.log(LogType.LINK, "trip: start failed: ${e.javaClass.simpleName}")
            runCatching { lm.removeUpdates(listener) }
            t.quitSafely()
            w.close()
            return false
        }
        manager = lm
        thread = t
        writer = w
        tripId = id
        tripDir = dir
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "harapidble:trip")
            ?.also { it.setReferenceCounted(false); it.acquire(WAKE_LOCK_MAX_MS); wakeLock = it }
        LiveEventLogger.log(LogType.LINK, "trip: started $id")
        return true
    }

    @Synchronized
    fun stop() {
        val w = writer ?: return
        writer = null
        runCatching { manager?.removeUpdates(listener) }
        manager = null
        thread?.quitSafely()
        thread = null
        runCatching { w.close() }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        tripId = null
        tripDir = null
        LiveEventLogger.log(LogType.LINK, "trip: stopped ${w.tripId}, ${w.rows} rows")
    }

    private fun handle(loc: Location) {
        val fix = Fix(
            timeMs = loc.time,
            lat = loc.latitude,
            lon = loc.longitude,
            alt = if (loc.hasAltitude()) loc.altitude else null,
            speedMps = if (loc.hasSpeed()) loc.speed else null,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
            bearing = if (loc.hasBearing()) loc.bearing else null,
        )
        synchronized(this) {
            val w = writer ?: return
            try {
                w.append(fix) { obd.get(it) }
            } catch (e: Exception) {
                LiveEventLogger.log(LogType.LINK, "trip: write failed: ${e.javaClass.simpleName}")
                return
            }
        }
        onFix(fix)
    }

    private companion object {
        /** Safety limit of the wake lock. [stop] releases it earlier. */
        const val WAKE_LOCK_MAX_MS = 8L * 60 * 60 * 1000
    }
}
