package dev.orcawatch.critter

import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.Host
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    private val host = Host(id = "h", name = "Host")
    private val extras = setOf(Outfit.BOW, Outfit.SPROUT, Outfit.FLOWER, Outfit.BEANIE, Outfit.HEADPHONES)

    private fun bot(id: String, colour: String? = null, outfit: String? = null) =
        Bot(host, id, id, paused = false, asksBeforeActing = false, colour = colour, outfit = outfit)

    @Test
    fun parseHexColorAcceptsValidFormatsAndTrimsWhitespace() {
        assertEquals(0xFFFF00AA.toInt(), parseHexColor("#f0a"))
        assertEquals(0xFF0088FF.toInt(), parseHexColor("#08F"))
        assertEquals(0xFF000000.toInt(), parseHexColor("#000"))
        assertEquals(0xFFFFFFFF.toInt(), parseHexColor("#FFF"))
        assertEquals(0xFF4F7FD6.toInt(), parseHexColor("#4f7fd6"))
        assertEquals(0xFF000000.toInt(), parseHexColor("#000000"))
        assertEquals(0xFF112233.toInt(), parseHexColor("#ff112233"))
        assertEquals(0x80112233.toInt(), parseHexColor("#80112233"))
        assertEquals(0x00112233, parseHexColor("#00112233"))
        assertEquals(0xFF1A2B3C.toInt(), parseHexColor("  #1a2b3c\n\t "))
        assertEquals(0xFFAA5500.toInt(), parseHexColor("  #a50 "))
    }

    @Test
    fun parseHexColorRejectsInvalidInputs() {
        val invalid = listOf(
            "",
            "   ",
            "#",
            "112233",
            "#1",
            "#12",
            "#1234",
            "#12345",
            "#1234567",
            "#123456789",
            "#ggg",
            "#12345g",
            "#+12",
            "#-12",
            "#+12345",
            "#-12345",
            "#12 345",
            "red",
        )
        for (raw in invalid) {
            assertNull("Expected null for '$raw'", parseHexColor(raw))
        }
    }

    @Test
    fun rgbToHsvMatchesPrimariesGreysAndIgnoresAlpha() {
        val hsv = FloatArray(3)
        val cases = listOf(
            0xFFFF0000.toInt() to floatArrayOf(0f, 1f, 1f),
            0xFFFFFF00.toInt() to floatArrayOf(60f, 1f, 1f),
            0xFF00FF00.toInt() to floatArrayOf(120f, 1f, 1f),
            0xFF00FFFF.toInt() to floatArrayOf(180f, 1f, 1f),
            0xFF0000FF.toInt() to floatArrayOf(240f, 1f, 1f),
            0xFFFF00FF.toInt() to floatArrayOf(300f, 1f, 1f),
            0xFF000000.toInt() to floatArrayOf(0f, 0f, 0f),
            0xFF808080.toInt() to floatArrayOf(0f, 0f, 128f / 255f),
            0xFFFFFFFF.toInt() to floatArrayOf(0f, 0f, 1f),
            0x00FF0000 to floatArrayOf(0f, 1f, 1f),
            0x80FF0000.toInt() to floatArrayOf(0f, 1f, 1f),
        )
        for ((color, expected) in cases) {
            rgbToHsv(color, hsv)
            assertEquals("h for 0x${color.toUInt().toString(16)}", expected[0], hsv[0], 1e-4f)
            assertEquals("s for 0x${color.toUInt().toString(16)}", expected[1], hsv[1], 1e-4f)
            assertEquals("v for 0x${color.toUInt().toString(16)}", expected[2], hsv[2], 1e-4f)
            assertTrue(hsv[0] >= 0f && hsv[0] < 360f)
        }
    }

    @Test
    fun hsvToColorWrapsClampsHandlesNonFiniteAndRoundTrips() {
        assertEquals(0xFFFF00FF.toInt(), hsvToColor(floatArrayOf(-60f, 1f, 1f)))
        assertEquals(hsvToColor(floatArrayOf(359f, 0.8f, 0.7f)), hsvToColor(floatArrayOf(-1f, 0.8f, 0.7f)))
        assertEquals(0xFFFF0000.toInt(), hsvToColor(floatArrayOf(360f, 1f, 1f)))
        assertEquals(0xFFFFFF00.toInt(), hsvToColor(floatArrayOf(420f, 1f, 1f)))
        assertEquals(0xFFFF0000.toInt(), hsvToColor(floatArrayOf(720f, 1f, 1f)))
        assertEquals(0xFFFF0000.toInt(), hsvToColor(floatArrayOf(-1e-20f, 1f, 1f)))

        // Saturation and value clamping
        assertEquals(0xFFFFFFFF.toInt(), hsvToColor(floatArrayOf(120f, -0.5f, 2f)))
        assertEquals(0xFF000000.toInt(), hsvToColor(floatArrayOf(120f, 2f, -0.5f)))
        assertEquals(0xFF00FF00.toInt(), hsvToColor(floatArrayOf(120f, 5f, 5f)))

        // Non-finite inputs coerced to 0f and output stays opaque
        assertEquals(0xFF808080.toInt(), hsvToColor(floatArrayOf(Float.NaN, Float.NaN, 128f / 255f)))
        assertEquals(0xFF000000.toInt(), hsvToColor(floatArrayOf(Float.POSITIVE_INFINITY, 1f, Float.NaN)))
        assertEquals(0xFF000000.toInt(), hsvToColor(floatArrayOf(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)))
        assertEquals(0xFF, hsvToColor(floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.NaN)) ushr 24)

        // Round-trip across all hue sectors, greys, and near-360 hue
        val hsv = FloatArray(3)
        val colors = listOf(
            0xFF4F7FD6.toInt(),
            0xFFE8776B.toInt(),
            0xFF4FA98A.toInt(),
            0xFF8E6BD0.toInt(),
            0xFFE0A03C.toInt(),
            0xFFDB6FA3.toInt(),
            0xFF3FA3BF.toInt(),
            0xFFFF0001.toInt(),
            0xFF010203.toInt(),
            0xFFFEFCFA.toInt(),
            0xFF000000.toInt(),
            0xFF808080.toInt(),
            0xFFFFFFFF.toInt(),
            hsvToColor(floatArrayOf(30f, 0.5f, 0.8f)),
            hsvToColor(floatArrayOf(90f, 0.5f, 0.8f)),
            hsvToColor(floatArrayOf(150f, 0.5f, 0.8f)),
            hsvToColor(floatArrayOf(210f, 0.5f, 0.8f)),
            hsvToColor(floatArrayOf(270f, 0.5f, 0.8f)),
            hsvToColor(floatArrayOf(330f, 0.5f, 0.8f)),
        )
        for (color in colors) {
            rgbToHsv(color, hsv)
            assertEquals("Round-trip failed for 0x${color.toUInt().toString(16)}", color, hsvToColor(hsv))
        }
    }

    @Test
    fun watchAccentIsBrightAndOpaqueAndGreyStaysGrey() {
        val accent = Look.WATCH.accent
        assertEquals(0xFF, accent ushr 24)
        val furHsv = FloatArray(3)
        val accentHsv = FloatArray(3)
        rgbToHsv(Look.WATCH.fur, furHsv)
        rgbToHsv(accent, accentHsv)
        assertEquals(furHsv[0], accentHsv[0], 2f)
        assertTrue(accentHsv[1] in 0.48f..0.67f)
        assertTrue(accentHsv[2] >= 0.945f)

        val greyAccent = Look(0xFF808080.toInt(), Outfit.NONE).accent
        rgbToHsv(greyAccent, accentHsv)
        assertEquals(0f, accentHsv[1], 1e-4f)
        assertTrue(accentHsv[2] >= 0.945f)
    }

    @Test
    fun lookOfPreservesExplicitAndPreSeedsAgainstFallbackStealing() {
        assertTrue(Look.of(emptyList()).isEmpty())

        // Duplicate explicit values are preserved for both bots
        val dupes = Look.of(
            listOf(
                bot("a", colour = "#4F7FD6", outfit = "tie"),
                bot("b", colour = "#4F7FD6", outfit = "tie"),
            ),
        )
        assertEquals(0xFF4F7FD6.toInt(), dupes.getValue("h/a").fur)
        assertEquals(0xFF4F7FD6.toInt(), dupes.getValue("h/b").fur)
        assertEquals(Outfit.TIE, dupes.getValue("h/a").outfit)
        assertEquals(Outfit.TIE, dupes.getValue("h/b").outfit)

        // Pre-seeding: 6 fallback bots cannot steal the 7th bot's explicit fur (#4F7FD6 is in FURS and a fixed point of tuned)
        val bots = (0 until 6).map { bot("fallback-$it") } + bot("explicit", colour = "#4F7FD6", outfit = "detective")
        val looks = Look.of(bots)
        assertEquals(0xFF4F7FD6.toInt(), looks.getValue("h/explicit").fur)
        assertEquals(Outfit.DETECTIVE, looks.getValue("h/explicit").outfit)
        val fallbackFurs = (0 until 6).map { looks.getValue("h/fallback-$it").fur }.toSet()
        assertEquals(6, fallbackFurs.size)
        assertTrue(0xFF4F7FD6.toInt() !in fallbackFurs)
    }

    @Test
    fun lookOfDeduplicatesInvalidValuesAndWrapsBeyondPaletteSizes() {
        val invalid = (0 until 7).map { bot("bad-$it", colour = "not-a-color", outfit = "pirate") }
        val invalidLooks = Look.of(invalid)
        assertEquals(7, invalidLooks.values.map { it.fur }.toSet().size)
        val firstFiveOutfits = (0 until 5).map { invalidLooks.getValue("h/bad-$it").outfit }
        assertEquals(5, firstFiveOutfits.toSet().size)
        assertTrue(firstFiveOutfits.all { it in extras })

        val many = (0 until 10).map { bot("bot-$it") }
        val manyLooks = Look.of(many)
        assertEquals(10, manyLooks.size)
        assertEquals(7, (0 until 7).map { manyLooks.getValue("h/bot-$it").fur }.toSet().size)
        assertEquals(7, manyLooks.values.map { it.fur }.toSet().size)
        assertEquals(5, (0 until 5).map { manyLooks.getValue("h/bot-$it").outfit }.toSet().size)
        assertTrue(manyLooks.values.all { it.outfit in extras && (it.fur ushr 24) == 0xFF })
        assertNotEquals(Outfit.NONE, manyLooks.getValue("h/bot-0").outfit)
    }

    @Test
    fun listNextHandlesNormalWrapAllTakenMissingAndEmpty() {
        val items = listOf("a", "b", "c")
        assertEquals("a", items.next("a", emptySet()))
        assertEquals("b", items.next("a", setOf("a")))
        assertEquals("a", items.next("c", setOf("c")))
        assertEquals("b", items.next("c", setOf("c", "a")))
        assertEquals("b", items.next("b", setOf("a", "b", "c")))
        assertEquals("b", items.next("z", setOf("a")))
        assertEquals("z", items.next("z", setOf("a", "b", "c")))
        assertEquals("x", emptyList<String>().next("x", emptySet()))
        assertEquals("x", emptyList<String>().next("x", setOf("x")))
    }
}
