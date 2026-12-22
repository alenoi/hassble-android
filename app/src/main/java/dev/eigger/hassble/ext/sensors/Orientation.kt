package dev.eigger.hassble.ext.sensors

import kotlin.math.sqrt

/** Phone orientation math. Pure Kotlin, no Android API. */
object Orientation {
    /**
     * Vertical part (world Z, up) of a device-frame vector, from the Android rotation vector.
     * [rotation] is `values` of TYPE_ROTATION_VECTOR: x, y, z and optional w of the unit
     * quaternion that turns device axes into world axes (ENU). The phone can lie in any pose.
     * The result for the accelerometer includes gravity (about +9.81 m/s2 at rest).
     */
    fun verticalComponent(rotation: FloatArray, v: FloatArray): Double {
        val x = rotation[0].toDouble()
        val y = rotation[1].toDouble()
        val z = rotation[2].toDouble()
        val w = scalarPart(rotation, x, y, z)
        // Third row of the rotation matrix of the quaternion (x, y, z, w).
        val r20 = 2 * (x * z - w * y)
        val r21 = 2 * (y * z + w * x)
        val r22 = 1 - 2 * (x * x + y * y)
        return r20 * v[0] + r21 * v[1] + r22 * v[2]
    }

    /** Horizontal part of a device-frame vector: world X (east) and Y (magnetic north). */
    fun horizontalComponents(rotation: FloatArray, v: FloatArray): Pair<Double, Double> {
        val x = rotation[0].toDouble()
        val y = rotation[1].toDouble()
        val z = rotation[2].toDouble()
        val w = scalarPart(rotation, x, y, z)
        // First and second row of the rotation matrix.
        val east = (1 - 2 * (y * y + z * z)) * v[0] + 2 * (x * y - w * z) * v[1] + 2 * (x * z + w * y) * v[2]
        val north = 2 * (x * y + w * z) * v[0] + (1 - 2 * (x * x + z * z)) * v[1] + 2 * (y * z - w * x) * v[2]
        return east to north
    }

    /** w is optional in the Android array. It can be a true 0 (turn of 180 degrees). */
    private fun scalarPart(rotation: FloatArray, x: Double, y: Double, z: Double): Double =
        if (rotation.size > 3) rotation[3].toDouble() else sqrt((1.0 - x * x - y * y - z * z).coerceAtLeast(0.0))
}
