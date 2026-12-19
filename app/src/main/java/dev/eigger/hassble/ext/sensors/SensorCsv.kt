package dev.eigger.hassble.ext.sensors

import dev.eigger.hassble.ext.trip.TripCsv

/** Columns and rows of `imu_<trip>.csv` and `segments_<trip>.csv`. Pure Kotlin. */
object SensorCsv {
    const val IMU_HEADER = "t_ms,ax,ay,az,lax,lay,laz,gx,gy,gz,az_world"
    const val SEGMENT_HEADER = "t_start_ms,t_end_ms,lat,lon,len_m,speed_mps,rms,peak_g,rough_idx"

    /** Raw accelerometer, linear acceleration and gravity (device frame), then world-frame az. */
    fun imuRow(tMs: Long, a: FloatArray, lin: FloatArray, g: FloatArray, azWorld: Double): String =
        buildString {
            append(tMs)
            for (v in a.take(3) + lin.take(3) + g.take(3)) append(',').append(TripCsv.num(v.toDouble(), 3))
            append(',').append(TripCsv.num(azWorld, 3))
        }

    fun segmentRow(s: RoughnessEstimator.Segment): String = listOf(
        s.startMs.toString(), s.endMs.toString(),
        TripCsv.num(s.lat, 7), TripCsv.num(s.lon, 7),
        TripCsv.num(s.lengthM, 1), TripCsv.num(s.speedMps, 2),
        TripCsv.num(s.rms, 4), TripCsv.num(s.peakG, 4), TripCsv.num(s.roughIdx, 5),
    ).joinToString(",")
}
