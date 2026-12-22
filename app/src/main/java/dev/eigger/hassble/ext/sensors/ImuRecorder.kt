package dev.eigger.hassble.ext.sensors

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.eigger.hassble.config.parseDurationMs
import dev.eigger.hassble.ext.ExtSensorsConfig
import dev.eigger.hassble.ext.trip.Fix
import dev.eigger.hassble.ext.trip.TripCsv
import dev.eigger.hassble.service.LiveEventLogger
import dev.eigger.hassble.service.LogType
import java.io.File

/**
 * Motion sensors during one trip (accelerometer, linear acceleration, gravity, rotation
 * vector, about 50 Hz, batched). Writes `imu_<trip>.csv` and, with the GPS fixes,
 * `segments_<trip>.csv` through [RoughnessEstimator]. Linear acceleration and the GPS
 * course give the car acceleration through [CarAcceleration]. Sensor data never goes to the log.
 */
class ImuRecorder(
    private val context: Context,
    dir: File,
    tripId: String,
    private val cfg: ExtSensorsConfig,
    /** Called for each closed segment, on the thread of the GPS fix. */
    private val onSegment: (RoughnessEstimator.Segment) -> Unit,
    /** Called for each window of car acceleration, on the sensor thread. */
    private val onAcceleration: (CarAcceleration.Mean) -> Unit,
) {
    private val imuFile = File(dir, "imu_$tripId.csv")
    private val segFile = File(dir, "segments_$tripId.csv")
    private val estimator = RoughnessEstimator(
        segmentM = cfg.segmentM,
        minSpeedMps = cfg.minSpeedKmh / 3.6,
        speedExponent = cfg.speedExponent,
        onDropped = { reason, lengthM, speedMps ->
            LiveEventLogger.log(LogType.LINK, "imu: segment dropped (${reason.text}), ${fmt(lengthM)} m, ${fmt(speedMps)} m/s")
        },
    )
    private val carAccel = CarAcceleration(
        parseDurationMs(cfg.accelPublishInterval, MIN_ACCEL_MS).coerceAtLeast(MIN_ACCEL_MS),
    )
    private var thread: HandlerThread? = null
    private var manager: SensorManager? = null
    private var imu: CsvSink? = null
    private var segments: CsvSink? = null

    // Latest value of each sensor. Only the sensor thread touches them.
    private var rotation: FloatArray? = null
    private var linear = FloatArray(3)
    private var gravity = FloatArray(3)
    private var hasGravity = false

    /** Set in [start] before the listener is registered. */
    private var hasLinearSensor = false

    /** Elapsed-realtime clock to epoch milliseconds. */
    private var clockOffsetMs = 0L

    @Synchronized
    fun start(): Boolean {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val rot = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (accel == null || rot == null) {
            LiveEventLogger.log(LogType.LINK, "imu: accelerometer or rotation vector missing")
            return false
        }
        imuFile.parentFile?.mkdirs()
        val t = HandlerThread("trip-imu").also { it.start() }
        try {
            imu = CsvSink(imuFile, SensorCsv.IMU_HEADER, flushEvery = 100)
            segments = CsvSink(segFile, SensorCsv.SEGMENT_HEADER, flushEvery = 1)
            clockOffsetMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            val handler = Handler(t.looper)
            val periodUs = 1_000_000 / cfg.rateHz.coerceIn(5, 100)
            val lin = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            val grav = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
            hasLinearSensor = lin != null
            if (lin == null && grav == null) {
                LiveEventLogger.log(LogType.LINK, "imu: no linear acceleration or gravity sensor, no car acceleration")
            }
            for (s in listOfNotNull(accel, rot, lin, grav)) {
                sm.registerListener(listener, s, periodUs, BATCH_LATENCY_US, handler)
            }
        } catch (e: Exception) {
            LiveEventLogger.log(LogType.LINK, "imu: start failed: ${e.javaClass.simpleName}")
            runCatching { sm.unregisterListener(listener) }
            t.quitSafely()
            imu?.close()
            segments?.close()
            return false
        }
        manager = sm
        thread = t
        LiveEventLogger.log(LogType.LINK, "imu: started")
        return true
    }

    @Synchronized
    fun stop() {
        val sm = manager ?: return
        manager = null
        sm.unregisterListener(listener)
        thread?.quitSafely()
        thread = null
        LiveEventLogger.log(LogType.LINK, "imu: stopped, ${imu?.rows ?: 0} rows, ${segments?.rows ?: 0} segments")
        imu?.close()
        segments?.close()
    }

    /** GPS fix of the same trip. Called on the location thread. */
    fun onFix(fix: Fix) {
        val declination = GeomagneticField(
            fix.lat.toFloat(), fix.lon.toFloat(), (fix.alt ?: 0.0).toFloat(), fix.timeMs,
        ).declination
        // Arrival time, on the clock of the sensor samples. The GPS time can differ from it.
        val nowMs = clockOffsetMs + SystemClock.elapsedRealtime()
        synchronized(carAccel) { carAccel.onFix(nowMs, fix.speedMps, fix.bearing, declination) }
        val seg = synchronized(estimator) { estimator.onFix(fix) } ?: return
        segments?.write(SensorCsv.segmentRow(seg))
        // Length and speed only: the log never gets a position.
        LiveEventLogger.log(LogType.LINK, "imu: segment closed, ${fmt(seg.lengthM)} m, ${fmt(seg.speedMps)} m/s")
        onSegment(seg)
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> rotation = e.values.copyOf()
                Sensor.TYPE_LINEAR_ACCELERATION -> {
                    linear = e.values.copyOf(3)
                    onLinear(sampleTimeMs(e), linear)
                }
                Sensor.TYPE_GRAVITY -> {
                    gravity = e.values.copyOf(3)
                    hasGravity = true
                }
                Sensor.TYPE_ACCELEROMETER -> onAccelerometer(e)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun onAccelerometer(e: SensorEvent) {
        val q = rotation ?: return // no orientation yet: the first rows would have no world az
        val tMs = sampleTimeMs(e)
        val a = e.values
        if (!hasLinearSensor && hasGravity) {
            onLinear(tMs, floatArrayOf(a[0] - gravity[0], a[1] - gravity[1], a[2] - gravity[2]))
        }
        val azWorld = Orientation.verticalComponent(q, a)
        imu?.write(SensorCsv.imuRow(tMs, a, linear, gravity, azWorld))
        synchronized(estimator) { estimator.onSample(tMs, azWorld) }
    }

    private fun sampleTimeMs(e: SensorEvent) = clockOffsetMs + e.timestamp / 1_000_000L

    private fun onLinear(tMs: Long, v: FloatArray) {
        val q = rotation ?: return
        val (east, north) = Orientation.horizontalComponents(q, v)
        synchronized(carAccel) { carAccel.onSample(tMs, east, north) }?.let(onAcceleration)
    }

    private fun fmt(v: Double) = TripCsv.num(v, 1)

    private companion object {
        /** Longest time the hardware may hold events before it delivers them. */
        const val BATCH_LATENCY_US = 200_000
        const val MIN_ACCEL_MS = 1_000L
    }
}
