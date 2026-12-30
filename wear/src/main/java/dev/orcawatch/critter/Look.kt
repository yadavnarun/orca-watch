package dev.orcawatch.critter

import dev.orcawatch.orca.Bot
import kotlin.math.pow
import kotlin.math.roundToInt

/** Parses `#RGB`, `#RRGGBB`, or `#AARRGGBB` (ASCII hex only, ignoring surrounding whitespace). */
internal fun parseHexColor(raw: String): Int? {
    val trimmed = raw.trim()
    if (!trimmed.startsWith('#')) return null
    val hex = trimmed.substring(1)
    if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    return when (hex.length) {
        3 -> {
            val r = hex[0].digitToInt(16) * 17
            val g = hex[1].digitToInt(16) * 17
            val b = hex[2].digitToInt(16) * 17
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        6 -> (0xFF000000L or hex.toLong(16)).toInt()
        8 -> hex.toLong(16).toInt()
        else -> null
    }
}

/** Converts packed ARGB integer RGB channels (ignoring alpha) to HSV (`h` in `[0, 360)`, `s`/`v` in `[0, 1]`). */
internal fun rgbToHsv(color: Int, hsv: FloatArray) {
    val r = (color ushr 16) and 0xFF
    val g = (color ushr 8) and 0xFF
    val b = color and 0xFF
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    hsv[0] = if (delta == 0) {
        0f
    } else {
        val raw = when (max) {
            r -> (g - b).toFloat() / delta
            g -> 2f + (b - r).toFloat() / delta
            else -> 4f + (r - g).toFloat() / delta
        } * 60f
        val wrapped = if (raw < 0f) raw + 360f else raw
        if (wrapped >= 360f || wrapped == 0f) 0f else wrapped
    }
    hsv[1] = if (max == 0) 0f else delta.toFloat() / max
    hsv[2] = max / 255f
}

/** Converts HSV to an opaque ARGB colour, coercing non-finite inputs to `0f` and wrapping/clamping components. */
internal fun hsvToColor(hsv: FloatArray): Int {
    val rawH = if (hsv[0].isFinite()) hsv[0] else 0f
    var h = rawH % 360f
    if (h < 0f) h += 360f
    if (h >= 360f || h == 0f) h = 0f
    val s = (if (hsv[1].isFinite()) hsv[1] else 0f).coerceIn(0f, 1f)
    val v = (if (hsv[2].isFinite()) hsv[2] else 0f).coerceIn(0f, 1f)
    val sector = h / 60f
    val i = sector.toInt()
    val f = sector - i
    val p = v * (1f - s)
    val q = v * (1f - s * f)
    val t = v * (1f - s * (1f - f))
    val r: Float
    val g: Float
    val b: Float
    when (i) {
        0 -> { r = v; g = t; b = p }
        1 -> { r = q; g = v; b = p }
        2 -> { r = p; g = v; b = t }
        3 -> { r = p; g = q; b = v }
        4 -> { r = t; g = p; b = v }
        else -> { r = v; g = p; b = q }
    }
    val ri = (r * 255f).roundToInt().coerceIn(0, 255)
    val gi = (g * 255f).roundToInt().coerceIn(0, 255)
    val bi = (b * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
}

/** Computes WCAG 2.1 contrast ratio between two packed ARGB colours (ignoring alpha) using pure sRGB math. */
internal fun wcagContrast(fg: Int, bg: Int): Double {
    fun channel(c: Int): Double {
        val s = (c and 0xFF) / 255.0
        return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    fun luminance(color: Int): Double =
        0.2126 * channel(color ushr 16) + 0.7152 * channel(color ushr 8) + 0.0722 * channel(color)
    val l1 = luminance(fg)
    val l2 = luminance(bg)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

/** [first], or the one after it that is not [taken]; [first] again once all are (or if empty). */
internal fun <T> List<T>.next(first: T, taken: Set<T>): T {
    if (isEmpty()) return first
    val start = indexOf(first).coerceAtLeast(0)
    for (offset in indices) {
        val candidate = this[(start + offset) % size]
        if (candidate !in taken) return candidate
    }
    return first
}

/** What a character wears. The first nine are Orca's own outfits; the rest are for bots without one. */
enum class Outfit(val id: String) {
    TIE("tie"), DETECTIVE("detective"), HARD_HAT("hard-hat"), REVIEWER("reviewer"), NIGHT_SHIFT("night-shift"),
    ARTIST("artist"), SCIENTIST("scientist"), PARTY("party"), SECURITY("security"),
    BOW(""), SPROUT(""), FLOWER(""), BEANIE(""), HEADPHONES(""), NONE(""),
}

/** How one bot's character looks: its fur, and what it wears. */
data class Look(val fur: Int, val outfit: Outfit) {
    /** The fur's colour, bright enough to read on black. */
    val accent: Int = tuned(fur, saturation = 0.5f, least = 0.95f)

    companion object {
        /** The watch's own, before any bot is known. */
        val WATCH = Look(0xFF4F7FD6.toInt(), Outfit.NONE)

        private val FURS = listOf(0xFFE8776B.toInt(), 0xFF4FA98A.toInt(), 0xFF8E6BD0.toInt(), 0xFFE0A03C.toInt(), 0xFF4F7FD6.toInt(), 0xFFDB6FA3.toInt(), 0xFF3FA3BF.toInt())
        private val EXTRAS = listOf(Outfit.BOW, Outfit.SPROUT, Outfit.FLOWER, Outfit.BEANIE, Outfit.HEADPHONES)

        /**
         * Orca's own colours and outfits for [bots]. One without gets its own by its key, or the next that no
         * other bot has, so that they are told apart at a glance.
         */
        fun of(bots: List<Bot>): Map<String, Look> {
            val parsed = bots.map { bot ->
                val explicitFur = bot.colour?.let(::parseHexColor)?.let { tuned(it, saturation = 0.62f, least = 0.55f) }
                val explicitOutfit = bot.outfit?.let { id -> Outfit.entries.find { it.id.isNotEmpty() && it.id == id } }
                Triple(bot, explicitFur, explicitOutfit)
            }
            val furs = HashSet<Int>()
            val outfits = HashSet<Outfit>()
            for ((_, explicitFur, explicitOutfit) in parsed) {
                if (explicitFur != null) furs += explicitFur
                if (explicitOutfit != null) outfits += explicitOutfit
            }
            val result = LinkedHashMap<String, Look>(parsed.size)
            for ((bot, explicitFur, explicitOutfit) in parsed) {
                val hash = bot.key.hashCode()
                val fur = explicitFur ?: FURS.next(FURS[Math.floorMod(hash, FURS.size)], furs)
                val outfit = explicitOutfit ?: EXTRAS.next(EXTRAS[Math.floorMod(Math.floorDiv(hash, 7), EXTRAS.size)], outfits)
                furs += fur
                outfits += outfit
                result[bot.key] = Look(fur, outfit)
            }
            return result
        }

        private const val DARK = 0xFF0E0F16.toInt()
        private const val CARD = 0xFF202129.toInt()
        private const val MIN_ACCENT_CONTRAST = 4.5

        /** Orca's tile colours are pale, and white fur would hide the white face, so deepen them. Greys stay grey. */
        private fun tuned(colour: Int, saturation: Float, least: Float): Int {
            val hsv = FloatArray(3)
            rgbToHsv(colour, hsv)
            if (hsv[1] > 0.1f) hsv[1] = hsv[1].coerceAtLeast(saturation).coerceAtMost(saturation + 0.15f)
            hsv[2] = if (least > 0.9f) hsv[2].coerceAtLeast(least) else hsv[2].coerceIn(least, 0.84f)
            var result = hsvToColor(hsv)
            if (least > 0.9f) {
                var step = 0
                while (step < 20 && (wcagContrast(result, CARD) < MIN_ACCENT_CONTRAST || wcagContrast(result, DARK) < MIN_ACCENT_CONTRAST)) {
                    hsv[2] = (hsv[2] + 0.05f).coerceAtMost(1f)
                    hsv[1] = (hsv[1] - 0.05f).coerceAtLeast(0f)
                    result = hsvToColor(hsv)
                    step++
                }
            }
            return result
        }
    }
}
