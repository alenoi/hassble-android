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
        // w is optional in the Android array. It can be a true 0 (turn of 180 degrees).
        val w = if (rotation.size > 3) {
            rotation[3].toDouble()
        } else {
            sqrt((1.0 - x * x - y * y - z * z).coerceAtLeast(0.0))
        }
        // Third row of the rotation matrix of the quaternion (x, y, z, w).
        val r20 = 2 * (x * z - w * y)
        val r21 = 2 * (y * z + w * x)
        val r22 = 1 - 2 * (x * x + y * y)
        return r20 * v[0] + r21 * v[1] + r22 * v[2]
    }
}
