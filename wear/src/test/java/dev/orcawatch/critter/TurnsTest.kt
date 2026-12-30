package dev.orcawatch.critter

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class TurnsTest {
    private val identity = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun matrix(work: (FloatArray) -> Unit) = FloatArray(16).also { Turns.reset(it); work(it) }

    private fun FloatArray.at(x: Float, y: Float, z: Float) = FloatArray(3) { this[it] * x + this[4 + it] * y + this[8 + it] * z + this[12 + it] }

    @Test
    fun turnsTheRightWayAndInOrder() {
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), matrix { Turns.turnX(it, 90f) }.at(0f, 1f, 0f), 1e-5f)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f), matrix { Turns.turnY(it, 90f) }.at(0f, 0f, 1f), 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f), matrix { Turns.turnZ(it, 90f) }.at(1f, 0f, 0f), 1e-5f)
        // The last step given applies to the shape first.
        val placed = matrix { Turns.move(it, 1f, 2f, 3f); Turns.turnZ(it, 90f); Turns.scale(it, 2f, 1f, 1f) }
        assertArrayEquals(floatArrayOf(1f, 4f, 3f), placed.at(1f, 0f, 0f), 1e-5f)
        val both = FloatArray(16)
        Turns.multiply(both, matrix { Turns.move(it, 1f, 2f, 3f) }, matrix { Turns.turnZ(it, 90f); Turns.scale(it, 2f, 1f, 1f) })
        assertArrayEquals(placed, both, 1e-5f)
    }

    @Test
    fun resetClearsDirtyArrayToIdentity() {
        val dirty = FloatArray(16) { if (it % 3 == 0) Float.NaN else 99f }
        Turns.reset(dirty)
        assertArrayEquals(identity, dirty, 0f)
    }

    @Test
    fun multiplyIdentityNonCommutativePerspectiveRowAndAliasing() {
        val sample = floatArrayOf(
            1f, 0f, 0f, 1f,
            0f, 1f, 0f, 2f,
            0f, 0f, 2f, -1f,
            0f, 0f, 3f, 4f,
        )
        val out = FloatArray(16)
        Turns.multiply(out, identity, sample)
        assertArrayEquals(sample, out, 0f)
        Turns.multiply(out, sample, identity)
        assertArrayEquals(sample, out, 0f)

        val moveThenTurn = FloatArray(16)
        val turnThenMove = FloatArray(16)
        val move = matrix { Turns.move(it, 2f, 0f, 0f) }
        val turn = matrix { Turns.turnZ(it, 90f) }
        Turns.multiply(moveThenTurn, move, turn)
        Turns.multiply(turnThenMove, turn, move)
        assertFalse(moveThenTurn.contentEquals(turnThenMove))
        assertArrayEquals(floatArrayOf(2f, 1f, 0f), moveThenTurn.at(1f, 0f, 0f), 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 3f, 0f), turnThenMove.at(1f, 0f, 0f), 1e-5f)

        val b = floatArrayOf(
            1f, 0f, 0f, 1f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 5f, 2f,
        )
        val expected = floatArrayOf(
            1f, 0f, 3f, 5f,
            0f, 1f, 0f, 2f,
            0f, 0f, 2f, -1f,
            0f, 0f, 16f, 3f,
        )
        Turns.multiply(out, sample, b)
        assertArrayEquals(expected, out, 1e-5f)

        assertThrows(IllegalArgumentException::class.java) { Turns.multiply(sample, sample, b) }
        assertThrows(IllegalArgumentException::class.java) { Turns.multiply(b, sample, b) }
        assertThrows(IllegalArgumentException::class.java) { Turns.multiply(sample, sample, sample) }
    }

    @Test
    fun zeroNegativeZeroAndFullRotationsLeaveIdentity() {
        val axes: List<(FloatArray, Float) -> Unit> = listOf(Turns::turnX, Turns::turnY, Turns::turnZ)
        for (turn in axes) {
            assertArrayEquals(identity, matrix { turn(it, 0f) }, 0f)
            assertArrayEquals(identity, matrix { turn(it, -0f) }, 0f)
            assertArrayEquals(identity, matrix { turn(it, 360f) }, 1e-5f)
            assertArrayEquals(identity, matrix { turn(it, -360f) }, 1e-5f)
        }
    }

    @Test
    fun scaleAndMoveRespectCallOrder() {
        val moveThenScale = matrix { Turns.move(it, 2f, 3f, 4f); Turns.scale(it, 5f, 6f, 7f) }
        val scaleThenMove = matrix { Turns.scale(it, 5f, 6f, 7f); Turns.move(it, 2f, 3f, 4f) }
        assertArrayEquals(floatArrayOf(7f, 9f, 11f), moveThenScale.at(1f, 1f, 1f), 1e-5f)
        assertArrayEquals(floatArrayOf(15f, 24f, 35f), scaleThenMove.at(1f, 1f, 1f), 1e-5f)
    }
}
