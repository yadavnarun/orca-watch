package dev.orcawatch

import dev.orcawatch.orca.Ask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswersAndShortenTest {
    private val singleAsk = Ask(
        prompt = "Colour?",
        options = listOf(Ask.Option("Red", id = "r"), Ask.Option("Blue", id = "b")),
        multi = false,
        canSpeak = true,
        id = "colour",
    )

    private val multiAsk = Ask(
        prompt = "Checks?",
        options = listOf(Ask.Option("Lint", id = "l"), Ask.Option("Test", id = "t"), Ask.Option("Build", id = "b")),
        multi = true,
        canSpeak = true,
        id = "checks",
    )

    @Test
    fun singleSelectPickReplacesTogglesAndClearsWords() {
        val answers = Answers()
        answers.say(0, singleAsk, "Green")
        assertEquals("Green", answers[0].words)

        answers.pick(0, singleAsk, singleAsk.options[0])
        assertEquals(listOf("r"), answers[0].picks.map { it.id })
        assertNull(answers[0].words)

        answers.pick(0, singleAsk, singleAsk.options[1])
        assertEquals(listOf("b"), answers[0].picks.map { it.id })

        answers.pick(0, singleAsk, singleAsk.options[1])
        assertTrue(answers.given.isEmpty())
    }

    @Test
    fun multiSelectPreservesOptionOrderAndWords() {
        val answers = Answers()
        answers.say(0, multiAsk, "Also smoke")
        answers.pick(0, multiAsk, multiAsk.options[2])
        answers.pick(0, multiAsk, multiAsk.options[0])
        assertEquals(listOf("l", "b"), answers[0].picks.map { it.id })
        assertEquals("Also smoke", answers[0].words)

        answers.pick(0, multiAsk, multiAsk.options[2])
        assertEquals(listOf("l"), answers[0].picks.map { it.id })
        assertEquals("Also smoke", answers[0].words)
    }

    @Test
    fun sayTrimsAndDropsBlankWords() {
        val answers = Answers()
        answers.say(0, singleAsk, "   \t\n  ")
        assertNull(answers[0].words)
        assertTrue(answers.given.isEmpty())

        answers.pick(0, multiAsk, multiAsk.options[1])
        answers.say(0, multiAsk, "  note  ")
        assertEquals("note", answers[0].words)
        answers.say(0, multiAsk, "   ")
        assertNull(answers[0].words)
        assertEquals(listOf("t"), answers[0].picks.map { it.id })
    }

    @Test
    fun startForClearsOnChangedSourceAndInitialNull() {
        val answers = Answers()
        answers.pick(0, singleAsk, singleAsk.options[0])
        answers.startFor(null)
        assertTrue(answers.given.isEmpty())

        answers.pick(0, singleAsk, singleAsk.options[0])
        answers.startFor("q1" to 2)
        assertTrue(answers.given.isEmpty())

        answers.pick(0, singleAsk, singleAsk.options[0])
        answers.startFor("q1" to 2)
        assertEquals(listOf("r"), answers[0].picks.map { it.id })

        answers.startFor("q1" to 3)
        assertTrue(answers.given.isEmpty())
    }

    @Test
    fun clearRemovesAllAnswers() {
        val answers = Answers()
        answers.pick(0, singleAsk, singleAsk.options[0])
        answers.clear()
        assertTrue(answers.given.isEmpty())
    }

    @Test
    fun shortenHandlesWhitespaceLimitsAndBoundaries() {
        assertEquals("", "hello".shorten(0))
        assertEquals("", "hello".shorten(-3))
        assertEquals("hello", "  hello  ".shorten(10))
        assertEquals("Hello world…", "Hello world foo".shorten(11))
        assertEquals("veryLongTo…", "   veryLongTokenHere".shorten(10))
        assertEquals("- https://example.co…", "- https://example.com/path/to/thing".shorten(20))
        assertEquals("one two…", "one two\tthree\nfour".shorten(10))
    }

    @Test
    fun shortenDoesNotLeaveDanglingHighSurrogate() {
        val text = "hello \uD83D\uDE00 world"
        val shortened = text.shorten(7)
        assertFalse(Character.isHighSurrogate(shortened.dropLast(1).last()))
        assertTrue(shortened.endsWith("…"))
    }
}
