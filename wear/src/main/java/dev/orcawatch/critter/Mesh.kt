package dev.orcawatch.critter

import android.opengl.GLES30.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A shape kept on the graphics chip: position, normal and fur coordinates for each corner. */
internal class Mesh(vertices: FloatArray, indices: ShortArray) {
    private val array: Int
    private val count = indices.size

    init {
        val ids = IntArray(3)
        glGenVertexArrays(1, ids, 0)
        glGenBuffers(2, ids, 1)
        array = ids[0]
        glBindVertexArray(array)
        glBindBuffer(GL_ARRAY_BUFFER, ids[1])
        val floats = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(vertices).flip()
        glBufferData(GL_ARRAY_BUFFER, vertices.size * 4, floats, GL_STATIC_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ids[2])
        val shorts = ByteBuffer.allocateDirect(indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().put(indices).flip()
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, indices.size * 2, shorts, GL_STATIC_DRAW)
        for ((slot, size, at) in listOf(Triple(0, 3, 0), Triple(1, 3, 3), Triple(2, 2, 6))) {
            glEnableVertexAttribArray(slot)
            glVertexAttribPointer(slot, size, GL_FLOAT, false, STRIDE * 4, at * 4)
        }
        glBindVertexArray(0)
    }

    fun draw(copies: Int = 1) {
        glBindVertexArray(array)
        glDrawElementsInstanced(GL_TRIANGLES, count, GL_UNSIGNED_SHORT, 0, copies)
    }

    companion object {
        private const val STRIDE = 8

        /** The body: a mochi, wider below than above. Takes and gives a point on or off the surface. */
        fun body(d: FloatArray): FloatArray {
            val wide = (1f - 0.09f * d[1] - 0.04f * d[1] * d[1])
            return floatArrayOf(d[0] * wide, d[1] * 0.97f, d[2] * wide * 0.93f)
        }

        fun ellipsoid(x: Float, y: Float, z: Float): (FloatArray) -> FloatArray = { floatArrayOf(it[0] * x, it[1] * y, it[2] * z) }

        /** Hangs from the origin, soft and narrowing to its tip. */
        fun flipper(d: FloatArray): FloatArray {
            val along = (1f - d[1]) / 2f
            val wide = 0.2f * (1.12f - 0.5f * along)
            return floatArrayOf(d[0] * wide - 0.1f * along * along, 0.06f - 0.6f * along, d[2] * 0.1f)
        }

        /** Stands on the origin and leans to one side, so it shows from the front. */
        fun fin(d: FloatArray): FloatArray {
            val up = (1f + d[1]) / 2f
            return floatArrayOf(d[0] * 0.27f * (1.05f - 0.8f * up) + 0.2f * up * up, -0.12f + 0.5f * up, d[2] * 0.12f * (1f - 0.5f * up))
        }

        fun cone(d: FloatArray): FloatArray {
            val up = (1f + d[1]) / 2f
            return floatArrayOf(d[0] * (1.02f - up).pow(0.8f), up, d[2] * (1.02f - up).pow(0.8f))
        }

        fun box(d: FloatArray): FloatArray {
            val big = max(abs(d[0]), max(abs(d[1]), abs(d[2])))
            // Between a ball and a cube, for soft corners.
            val k = 0.25f + 0.75f / big
            return floatArrayOf(d[0] * k, d[1] * k, d[2] * k)
        }

        /** A cube blown up to a ball, so fur is spread evenly with no pinched poles, then given [shape]. */
        fun blob(n: Int, shape: (FloatArray) -> FloatArray): Mesh {
            val out = FloatArray(6 * (n + 1) * (n + 1) * STRIDE)
            val index = ShortArray(6 * n * n * 6)
            var o = 0
            var i = 0
            for (face in 0 until 6) {
                val base = o / STRIDE
                val axis = face % 3
                val sign = if (face < 3) 1f else -1f
                fun direction(u: Float, v: Float): FloatArray {
                    val a = kotlin.math.tan(u * PI.toFloat() / 4)
                    val b = kotlin.math.tan(v * PI.toFloat() / 4)
                    val d = FloatArray(3)
                    d[axis] = sign
                    d[(axis + 1) % 3] = a * sign
                    d[(axis + 2) % 3] = b
                    return unit(d)
                }
                for (row in 0..n) for (column in 0..n) {
                    val u = column * 2f / n - 1
                    val v = row * 2f / n - 1
                    val p = shape(direction(u, v))
                    val e = 0.01f
                    val du = minus(shape(direction(u + e, v)), shape(direction(u - e, v)))
                    val dv = minus(shape(direction(u, v + e)), shape(direction(u, v - e)))
                    val normal = unit(cross(du, dv))
                    p.copyInto(out, o)
                    normal.copyInto(out, o + 3)
                    out[o + 6] = (u + 1) / 2 + face * 0.37f
                    out[o + 7] = (v + 1) / 2 + face * 0.61f
                    o += STRIDE
                }
                for (row in 0 until n) for (column in 0 until n) {
                    val a = base + row * (n + 1) + column
                    for (corner in intArrayOf(a, a + 1, a + n + 2, a, a + n + 2, a + n + 1)) index[i++] = corner.toShort()
                }
            }
            return Mesh(out, index)
        }

        /** A ring of radius 1 around the z axis, or only its upper [part]. */
        fun ring(thick: Float, part: Float = 1f): Mesh = grid(36, 10) { u, v ->
            val a = (0.25f + (u - 0.5f) * part) * TURN
            val b = v * TURN
            val r = 1 + thick * cos(b)
            floatArrayOf(r * cos(a), r * sin(a), thick * sin(b), cos(b) * cos(a), cos(b) * sin(a), sin(b), u, v)
        }

        /** A patch over the front of the fur. Its coordinates are angles from straight ahead, across and up. */
        fun face(above: Float): Mesh = grid(14, 14) { u, v ->
            val across = (u * 2 - 1) * FACE_ACROSS
            val up = FACE_LOW + v * (FACE_HIGH - FACE_LOW)
            val d = floatArrayOf(sin(across) * cos(up), sin(up), cos(across) * cos(up))
            val p = body(d)
            floatArrayOf(p[0] + d[0] * above, p[1] + d[1] * above, p[2] + d[2] * above, d[0], d[1], d[2], across, up)
        }

        /** The unit square, for flat pictures. */
        fun square(): Mesh = grid(1, 1) { u, v -> floatArrayOf(u * 2 - 1, v * 2 - 1, 0f, 0f, 0f, 1f, u, 1 - v) }

        private fun grid(columns: Int, rows: Int, corner: (Float, Float) -> FloatArray): Mesh {
            val out = FloatArray((columns + 1) * (rows + 1) * STRIDE)
            val index = ShortArray(columns * rows * 6)
            var o = 0
            for (row in 0..rows) for (column in 0..columns) {
                corner(column / columns.toFloat(), row / rows.toFloat()).copyInto(out, o)
                o += STRIDE
            }
            var i = 0
            for (row in 0 until rows) for (column in 0 until columns) {
                val a = row * (columns + 1) + column
                for (c in intArrayOf(a, a + 1, a + columns + 2, a, a + columns + 2, a + columns + 1)) index[i++] = c.toShort()
            }
            return Mesh(out, index)
        }

        private fun minus(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
        private fun cross(a: FloatArray, b: FloatArray) =
            floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

        private fun unit(d: FloatArray): FloatArray {
            val length = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).coerceAtLeast(1e-6f)
            return floatArrayOf(d[0] / length, d[1] / length, d[2] / length)
        }

        const val FACE_ACROSS = 0.95f
        const val FACE_LOW = -0.68f
        const val FACE_HIGH = 0.62f
        private const val TURN = 6.2831855f
    }
}
