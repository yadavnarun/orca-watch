package dev.orcawatch.critter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CritterTest {
    private fun Critter.allEases(): List<Pair<String, Critter.Ease>> = listOf(
        "yaw" to yaw,
        "pitch" to pitch,
        "roll" to roll,
        "lift" to lift,
        "left" to left,
        "right" to right,
        "reach" to reach,
        "bend" to bend,
        "openLeft" to openLeft,
        "openRight" to openRight,
        "tilt" to tilt,
        "lower" to lower,
        "lookX" to lookX,
        "lookY" to lookY,
        "pupil" to pupil,
        "mouthWide" to mouthWide,
        "mouthOpen" to mouthOpen,
        "smile" to smile,
        "round" to round,
        "browUp" to browUp,
        "browTilt" to browTilt,
        "brow" to brow,
        "blush" to blush,
        "tablet" to tablet,
        "loud" to loud,
    )

    private fun assertFiniteState(critter: Critter, label: String) {
        assertTrue("$label time finite", critter.time.isFinite())
        assertTrue("$label since finite", critter.since.isFinite())
        assertTrue("$label up finite", critter.up.isFinite())
        assertTrue("$label up >= 0", critter.up >= 0f)
        assertTrue("$label squash finite", critter.squash.isFinite())
        assertTrue("$label squash clamped", critter.squash in -0.25f..0.25f)
        assertTrue("$label drag finite", critter.drag.isFinite())
        for ((name, ease) in critter.allEases()) {
            assertTrue("$label $name.now finite", ease.now.isFinite())
            assertTrue("$label $name.target finite", ease.target.isFinite())
        }
    }

    @Test
    fun allSixteenMoodsStepTenSecondsWithFiniteState() {
        assertEquals(16, Mood.entries.size)
        for (mood in Mood.entries) {
            val critter = Critter(Look.WATCH)
            critter.mood = mood
            repeat(200) { i ->
                if (mood == Mood.LISTENING && i == 100) critter.level = 0.7f
                if (mood == Mood.TALKING && i % 10 == 0) critter.word()
                critter.step(0.05f)
                assertFiniteState(critter, "$mood@$i")
            }
            assertEquals(mood, critter.shown)
            assertEquals(if (mood == Mood.IDLE) 10f else 9.95f, critter.since, 0.02f)
        }
    }

    @Test
    fun paceReflectsMoodActivityAndCalmDown() {
        val idle = Critter(Look.WATCH)
        idle.step(0.016f)
        assertEquals(6, idle.pace)

        idle.mood = Mood.HAPPY
        assertEquals(30, idle.pace)

        idle.mood = Mood.IDLE
        idle.finger = 0.2f to -0.3f
        assertEquals(30, idle.pace)
        idle.finger = null

        val listening = Critter(Look.WATCH)
        listening.mood = Mood.LISTENING
        repeat(120) {
            listening.step(0.05f)
            assertEquals(30, listening.pace)
        }

        val thinking = Critter(Look.WATCH)
        thinking.mood = Mood.THINKING
        thinking.step(0.05f)
        assertEquals(30, thinking.pace)
        repeat(24) { thinking.step(0.05f) } // since ~= 1.25s, past enter lively(1f)
        val midMinPace = (0 until 56).minOf {
            thinking.step(0.05f)
            thinking.pace
        }
        assertEquals(24, midMinPace)
        repeat(40) { thinking.step(0.05f) } // since > CALM (5s)
        val calmMinPace = (0 until 40).minOf {
            thinking.step(0.05f)
            thinking.pace
        }
        assertEquals(12, calmMinPace)

        val asleep = Critter(Look.WATCH)
        asleep.mood = Mood.ASLEEP
        repeat(24) { asleep.step(0.05f) }
        val asleepMinPace = (0 until 40).minOf {
            asleep.step(0.05f)
            asleep.pace
        }
        assertEquals(8, asleepMinPace)
    }

    @Test
    fun happyAlertAndAskingHopAndSettle() {
        for (mood in listOf(Mood.HAPPY, Mood.ALERT, Mood.ASKING)) {
            val critter = Critter(Look.WATCH)
            critter.mood = mood
            critter.step(0.05f)
            assertTrue("$mood should hop on entry", critter.up > 0f)
            assertTrue("$mood drag should reflect upward velocity", critter.drag < 0f)
        }

        val happy = Critter(Look.WATCH)
        happy.mood = Mood.HAPPY
        val minSquash = (0 until 40).minOf {
            happy.step(0.05f)
            happy.squash
        }
        assertTrue("Landing should squash the body", minSquash < 0f)
        assertEquals(0f, happy.up, 0f)
    }

    @Test
    fun talkingWordOpensMouthAndDecays() {
        val critter = Critter(Look.WATCH)
        critter.mood = Mood.TALKING
        repeat(20) { critter.step(0.05f) }
        val quietMouth = critter.mouthOpen.now

        critter.word()
        val peak = (0 until 6).maxOf {
            critter.step(0.02f)
            critter.mouthOpen.now
        }
        assertTrue("Expected mouth to open after word(): peak=$peak quiet=$quietMouth", peak > quietMouth + 0.15f)

        repeat(40) { critter.step(0.05f) }
        assertTrue("Expected mouth to close after syllable decays", critter.mouthOpen.now < peak - 0.10f)
        assertEquals(0.10f, critter.mouthOpen.now, 0.03f)
    }

    @Test
    fun fingerAndTurnSteerTargetsAndBlinkChangesEyeKind() {
        val critter = Critter(Look.WATCH)
        critter.finger = 1f to -0.5f
        critter.turn = 0.5f
        critter.step(0.05f)
        assertEquals(0.11f, critter.lookX.target, 1e-5f)
        assertEquals(-0.05f, critter.lookY.target, 1e-5f)
        assertEquals(37f, critter.yaw.target, 1e-4f)
        assertEquals(6f, critter.pitch.target, 1e-5f)

        val sleeper = Critter(Look.WATCH)
        sleeper.mood = Mood.ASLEEP
        sleeper.step(0.01f)
        assertEquals(Critter.PLAIN, sleeper.kind)
        sleeper.step(0.04f)
        assertEquals(Critter.PLAIN, sleeper.kind)
        assertTrue(sleeper.openLeft.now < 1f)
        sleeper.step(0.10f)
        assertEquals(Critter.SHUT, sleeper.kind)
    }

    @Test
    fun initialIdleDoesNotTriggerTrickBlinkOrGlanceOnFrameOne() {
        repeat(50) { attempt ->
            val critter = Critter(Look.WATCH)
            critter.step(0.016f)
            assertEquals("attempt $attempt shown", Mood.IDLE, critter.shown)
            assertEquals("attempt $attempt up", 0f, critter.up, 0f)
            assertFalse("attempt $attempt wink", critter.wink)
            assertEquals("attempt $attempt roll.target", 0f, critter.roll.target, 1e-5f)
            assertEquals("attempt $attempt yaw.target", 0f, critter.yaw.target, 1e-5f)
            assertEquals("attempt $attempt pitch.target", 0f, critter.pitch.target, 1e-5f)
            assertEquals("attempt $attempt lookX.target", 0f, critter.lookX.target, 1e-5f)
            assertEquals("attempt $attempt lookY.target", 0f, critter.lookY.target, 1e-5f)
            assertEquals("attempt $attempt openLeft.now", 1f, critter.openLeft.now, 1e-5f)
            assertEquals("attempt $attempt openRight.now", 1f, critter.openRight.now, 1e-5f)
            assertEquals("attempt $attempt pace", 6, critter.pace)
        }
    }

    @Test
    fun resistsNonFiniteAndNonPositiveStepsAndInputs() {
        val critter = Critter(Look.WATCH)
        val startTime = critter.time
        val startSince = critter.since

        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0.5f)) {
            critter.step(bad)
        }
        assertEquals(startTime, critter.time, 0f)
        assertEquals(startSince, critter.since, 0f)

        critter.mood = Mood.LISTENING
        critter.level = Float.NaN
        critter.turn = Float.POSITIVE_INFINITY
        critter.finger = Float.NaN to 0.5f
        critter.step(0.05f)
        assertFiniteState(critter, "nan-inputs")
        assertEquals(0f, critter.loud.target, 0f)

        critter.level = Float.POSITIVE_INFINITY
        critter.turn = Float.NaN
        critter.finger = 0.5f to Float.NEGATIVE_INFINITY
        critter.step(0.05f)
        assertFiniteState(critter, "inf-inputs")
        assertEquals(0f, critter.loud.target, 0f)

        critter.yaw.now = Float.NaN
        critter.yaw.target = Float.POSITIVE_INFINITY
        critter.yaw.step(0.05f)
        assertTrue(critter.yaw.now.isFinite())
        assertTrue(critter.yaw.target.isFinite())
    }
}
