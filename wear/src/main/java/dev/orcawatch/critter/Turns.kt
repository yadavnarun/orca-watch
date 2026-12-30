package dev.orcawatch.critter

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 4×4 matrices as OpenGL wants them, column by column. Android's own are plain Java since version 16 and
 * not compiled ahead on the watch, so there they took a good part of the drawing thread's time.
 */
internal object Turns {
    fun reset(m: FloatArray) {
        m.fill(0f)
        for (i in 0..3) m[i * 5] = 1f
    }

    fun move(m: FloatArray, x: Float, y: Float, z: Float) {
        for (i in 0..3) m[12 + i] += m[i] * x + m[4 + i] * y + m[8 + i] * z
    }

    fun scale(m: FloatArray, x: Float, y: Float, z: Float) {
        for (i in 0..3) {
            m[i] *= x
            m[4 + i] *= y
            m[8 + i] *= z
        }
    }

    fun turnX(m: FloatArray, degrees: Float) = mix(m, 4, 8, degrees)
    fun turnY(m: FloatArray, degrees: Float) = mix(m, 8, 0, degrees)
    fun turnZ(m: FloatArray, degrees: Float) = mix(m, 0, 4, degrees)

    /** Turning about one axis only mixes the columns [a] and [b] of the other two. */
    private fun mix(m: FloatArray, a: Int, b: Int, degrees: Float) {
        if (degrees == 0f) return
        val angle = degrees * (PI / 180).toFloat()
        val c = cos(angle)
        val s = sin(angle)
        for (i in 0..3) {
            val one = m[a + i]
            val two = m[b + i]
            m[a + i] = c * one + s * two
            m[b + i] = c * two - s * one
        }
    }

    /** Puts [a] × [b] in [out], which must be neither. */
    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray) {
        require(out !== a && out !== b) { "out must not alias a or b" }
        for (column in 0..12 step 4) {
            val x = b[column]
            val y = b[column + 1]
            val z = b[column + 2]
            val w = b[column + 3]
            for (i in 0..3) out[column + i] = a[i] * x + a[4 + i] * y + a[8 + i] * z + a[12 + i] * w
        }
    }
}
