package dev.eigger.hassble.ext.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.eigger.hassble.ext.ExtSensorsConfig
import dev.eigger.hassble.ext.trip.Fix
import dev.eigger.hassble.ext.trip.TripCsv
import dev.eigger.hassble.service.LiveEventLogger
import dev.eigger.hassble.service.LogType
import java.io.File

/**
 * Motion sensors during one trip (accelerometer, linear acceleration, gravity, rotation
 * vector, about 50 Hz, batched). Writes `imu_<trip>.csv` and, with the GPS fixes,
 * `segments_<trip>.csv` through [RoughnessEstimator]. Sensor data never goes to the log.
 */
class ImuRecorder(
    private val context: Context,
    dir: File,
    tripId: String,
    private val cfg: ExtSensorsConfig,
    /** Called for each closed segment, on the thread of the GPS fix. */
    private val onSegment: (RoughnessEstimator.Segment) -> Unit,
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
    private var thread: HandlerThread? = null
    private var manager: SensorManager? = null
    private var imu: CsvSink? = null
    private var segments: CsvSink? = null

    // Latest value of each sensor. Only the sensor thread touches them.
    private var rotation: FloatArray? = null
    private var linear = FloatArray(3)
    private var gravity = FloatArray(3)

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
            for (s in listOfNotNull(accel, rot, sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION),
                sm.getDefaultSensor(Sensor.TYPE_GRAVITY))) {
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
                Sensor.TYPE_LINEAR_ACCELERATION -> linear = e.values.copyOf(3)
                Sensor.TYPE_GRAVITY -> gravity = e.values.copyOf(3)
                Sensor.TYPE_ACCELEROMETER -> onAccelerometer(e)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun onAccelerometer(e: SensorEvent) {
        val q = rotation ?: return // no orientation yet: the first rows would have no world az
        val tMs = clockOffsetMs + e.timestamp / 1_000_000L
        val a = e.values
        val azWorld = Orientation.verticalComponent(q, a)
        imu?.write(SensorCsv.imuRow(tMs, a, linear, gravity, azWorld))
        synchronized(estimator) { estimator.onSample(tMs, azWorld) }
    }

    private fun fmt(v: Double) = TripCsv.num(v, 1)

    private companion object {
        /** Longest time the hardware may hold events before it delivers them. */
        const val BATCH_LATENCY_US = 200_000
    }
}
