package dev.orcawatch.critter

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** What a bot, or the watch, is doing. Each has its own face and way of moving. */
enum class Mood {
    IDLE,

    /** Nothing has happened for long. */
    DOZY,

    /** The bot is paused. */
    ASLEEP,

    /** Being read for the first time. */
    WAKING,
    LISTENING,

    /** Has your words and waits for you to send them. */
    EAGER,

    /** Writing a reply. */
    THINKING,

    /** Its workers are busy. */
    WORKING,
    TALKING,

    /** Has a question for you. */
    ASKING,

    /** Can't go on without your approval. */
    ALERT,
    HAPPY,

    /** Something it did failed. */
    SAD,

    /** Did not make out what you said. */
    CONFUSED,

    /** Can't be reached. */
    WORRIED,

    /** Being stroked. */
    LOVE,
}

/** One bot's character: it turns a [mood] into a pose, bit by bit. Set from the screen, moved on the drawing thread. */
class Critter(val look: Look) {
    @Volatile var mood = Mood.IDLE

    /** How loud the voice being heard is, from 0 to 1. */
    @Volatile var level = 0f

    /** Turned towards where it is being swiped, from -1 to 1. */
    @Volatile var turn = 0f

    /** Where a finger is, from -1 to 1 each way, or null. */
    @Volatile var finger: Pair<Float, Float>? = null

    @Volatile private var spoke = false

    /** Opens the mouth for one spoken word. */
    fun word() {
        spoke = true
    }

    internal class Ease(var now: Float, private val speed: Float = 9f) {
        private val fallback = if (now.isFinite()) now else 0f
        var target = fallback
        fun step(seconds: Float) {
            if (!seconds.isFinite() || seconds <= 0f) return
            if (!target.isFinite()) target = fallback
            if (!now.isFinite()) now = target
            val next = now + (target - now) * (1 - exp(-seconds * speed))
            now = if (next.isFinite()) next else target
        }
    }

    internal val yaw = Ease(0f, 7f)
    internal val pitch = Ease(0f, 7f)
    internal val roll = Ease(0f, 7f)
    internal val lift = Ease(0f)
    internal val left = Ease(REST, 12f)
    internal val right = Ease(REST, 12f)
    /** How far round to the front the flippers come, and how far forward they point. */
    internal val reach = Ease(0f)
    internal val bend = Ease(0f)
    internal val openLeft = Ease(1f, 16f)
    internal val openRight = Ease(1f, 16f)
    internal val tilt = Ease(0f)
    internal val lower = Ease(0f)
    internal val lookX = Ease(0f, 11f)
    internal val lookY = Ease(0f, 11f)
    internal val pupil = Ease(1f)
    internal val mouthWide = Ease(0.12f, 14f)
    internal val mouthOpen = Ease(0f, 26f)
    internal val smile = Ease(0.8f)
    internal val round = Ease(0f, 14f)
    internal val browUp = Ease(0f)
    internal val browTilt = Ease(0f)
    internal val brow = Ease(0f)
    internal val blush = Ease(0.7f)
    internal val tablet = Ease(0f)
    internal val loud = Ease(0f, 14f)
    private val eases = arrayOf(
        yaw, pitch, roll, lift, left, right, reach, bend, openLeft, openRight, tilt, lower, lookX, lookY, pupil,
        mouthWide, mouthOpen, smile, round, browUp, browTilt, brow, blush, tablet, loud,
    )

    @Volatile
    internal var time = Random.nextFloat() * 10
        private set

    /** Seconds since the mood changed. */
    @Volatile
    internal var since = 0f
        private set
    private var prevSince = 0f
    @Volatile
    internal var shown = Mood.IDLE
        private set
    internal var kind = PLAIN
        private set
    private var nextKind = PLAIN
    internal var wink = false
        private set
    internal var squash = 0f
        private set
    internal var up = 0f
        private set
    private var upSpeed = 0f
    private var squashSpeed = 0f
    private var syllable = 0f
    private var blinkAt = time + 1.6f + Random.nextFloat() * 3.4f
    private var glanceAt = time + 1.2f + Random.nextFloat() * 3f
    private var glanceX = 0f
    private var glanceY = 0f
    private var trickAt = time + 4f + Random.nextFloat() * 4f
    private var trick = 0
    private var trickFrom = -9f

    /** How fast it moves up, for the fur to trail behind. */
    internal val drag: Float get() = -upSpeed * 0.12f

    /** Until when it moves quickly enough to need every frame. */
    @Volatile private var livelyUntil = 0f

    private fun lively(seconds: Float) {
        livelyUntil = max(livelyUntil, time + seconds)
    }

    /**
     * Frames a second worth drawing. Handing over a frame costs the watch far more than what is in it, so
     * between blinks and glances, when only its breath moves, a few are enough.
     */
    val pace: Int
        get() = when {
            mood != shown || finger != null -> 30
            time < livelyUntil -> if (mood == Mood.IDLE || mood == Mood.DOZY) 24 else 30
            mood == Mood.IDLE || mood == Mood.DOZY -> 6
            // Listening and talking follow a voice; anything else calms down once it has been seen.
            mood == Mood.LISTENING || mood == Mood.TALKING -> 30
            mood == Mood.THINKING || mood == Mood.WORKING -> if (since > CALM) 12 else 24
            since > CALM || mood == Mood.ASLEEP -> 8
            mood == Mood.SAD || mood == Mood.ASKING || mood == Mood.WAKING -> 15
            mood == Mood.WORRIED -> 24
            else -> 30
        }

    internal fun step(seconds: Float) {
        if (!seconds.isFinite() || seconds <= 0f) return
        time += seconds
        prevSince = since
        since += seconds
        if (mood != shown) enter(mood)
        if (time > glanceAt) {
            val away = glanceX == 0f && Random.nextFloat() < 0.7f
            glanceX = if (away) Random.nextFloat() * 2 - 1 else 0f
            glanceY = if (away) Random.nextFloat() * 1.2f - 0.6f else 0f
            glanceAt = time + 1.2f + Random.nextFloat() * 3f
            lively(0.35f)
        }
        pose()
        finger?.takeIf { (x, y) -> x.isFinite() && y.isFinite() }?.let { (x, y) ->
            val fx = x.coerceIn(-1f, 1f)
            val fy = y.coerceIn(-1f, 1f)
            lookX.target = fx * 0.11f
            lookY.target = fy * 0.10f
            yaw.target = fx * 18
            pitch.target = -fy * 12
        }
        if (turn.isFinite()) yaw.target += turn.coerceIn(-1f, 1f) * 38
        if (spoke) {
            spoke = false
            syllable = 1f
        }
        syllable *= exp(-seconds * 5.5f)
        blink()
        for (ease in eases) ease.step(seconds)
        // Jumps land softly, squashing the body like jelly.
        if (up > 0 || upSpeed > 0) {
            upSpeed -= 9.5f * seconds
            up += upSpeed * seconds
            if (up <= 0) {
                squashSpeed -= abs(upSpeed) * 1.5f
                up = 0f
                upSpeed = 0f
            }
        }
        if (!up.isFinite()) up = 0f
        if (!upSpeed.isFinite()) upSpeed = 0f
        squashSpeed += (-squash * 190 - squashSpeed * 11) * seconds
        if (!squashSpeed.isFinite()) squashSpeed = 0f
        val nextSquash = squash + squashSpeed * seconds
        squash = if (nextSquash.isFinite()) nextSquash.coerceIn(-0.25f, 0.25f) else 0f
    }

    private fun enter(next: Mood) {
        shown = next
        lively(1f)
        prevSince = 0f
        since = 0f
        trickFrom = -9f
        trickAt = time + 4 + Random.nextFloat() * 4
        wink = false
        want(PLAIN)
        when (next) {
            Mood.HAPPY -> hop(2.1f)
            Mood.ALERT -> hop(1.7f)
            Mood.ASKING -> hop(1.4f)
            Mood.LISTENING, Mood.EAGER -> squashSpeed += 1.6f
            Mood.LOVE -> squashSpeed -= 1.4f
            else -> Unit
        }
    }

    private fun hop(speed: Float) {
        if (up == 0f) {
            upSpeed = speed
            lively(1.6f)
            squashSpeed += 1.2f
        }
    }

    private fun want(kind: Int) {
        if (nextKind == kind) return
        nextKind = kind
        blinkAt = time // eyes change behind a blink
        lively(0.3f)
    }

    private fun blink() {
        val at = (time - blinkAt) / BLINK
        if (at >= 0.5f) kind = nextKind
        if (at in 0f..1f) {
            lively(0.1f)
            val shut = 1 - abs(at * 2 - 1)
            openLeft.now *= 1 - shut
            openRight.now *= 1 - shut
        }
        if (at > 1) blinkAt = time + if (Random.nextFloat() < 0.18f) 0.12f else 1.6f + Random.nextFloat() * 3.4f
    }

    private fun pose() {
        val t = time
        val breath = sin(t * 2f)
        aim(yaw = glanceX * 9, pitch = -glanceY * 5, lookX = glanceX * 0.07f, lookY = glanceY * 0.05f)
        left.target = REST + 4 * breath
        right.target = REST - 4 * sin(t * 2f + 0.6f)
        when (shown) {
            Mood.IDLE -> tricks()
            Mood.DOZY -> {
                aim(pitch = 7 + 3 * sin(t * 0.7f), roll = 4 * sin(t * 0.5f), open = 0.66f + 0.10f * sin(t * 0.6f), tilt = -0.36f, brow = 0.6f, browUp = 0.03f, browTilt = 0.35f, smile = 0.6f, lookY = -0.03f)
                if (since % 9f in 5f..6.8f) yawn((since % 9f - 5f) / 1.8f)
            }
            Mood.ASLEEP -> {
                want(SHUT)
                aim(pitch = 11 + 2 * sin(t * 1.1f), roll = 6f, smile = 0.45f, lift = -0.05f, blush = 0.85f)
                left.target = 18f + 3 * sin(t * 1.1f)
                right.target = 18f + 3 * sin(t * 1.1f)
            }
            Mood.WAKING -> {
                val awake = (since / 1.6f).coerceAtMost(1f)
                aim(pitch = 6 - 6 * awake, open = 0.35f + 0.65f * awake, roll = 3 * sin(t * 3), smile = 0.5f, lookX = 0.05f * sin(t * 2.2f))
                if (since > 2.5f && since % 5f < 1.5f) yawn(since % 5f / 1.5f)
            }
            Mood.LISTENING -> {
                aim(roll = 8f, pitch = -5f, yaw = 8f, open = 1f, lookY = 0.035f, pupil = 1.16f, smile = 0.7f, wide = 0.10f, brow = 0.8f, browUp = 0.05f + 0.05f * loud.now)
                right.target = 158f // a flipper to its ear
                left.target = REST + 26 * loud.now
            }
            Mood.EAGER -> {
                aim(pitch = -4f, roll = 3 * sin(t * 5), pupil = 1.2f, smile = 1f, open = 1f, wide = 0.13f, mouth = 0.32f, blush = 0.9f)
                left.target = 74 + 10 * sin(t * 10)
                right.target = 74 - 10 * sin(t * 10)
            }
            Mood.THINKING -> {
                val slow = sin(t * 0.8f)
                aim(yaw = 13 * slow, pitch = -7f, roll = 6 * slow, lookX = 0.075f * slow, lookY = 0.085f, smile = 0.25f, wide = 0.075f, brow = 0.9f, browUp = 0.03f, browTilt = 0.35f * slow, pupil = 0.95f)
                right.target = 186f + 5 * sin(t * 4) // to its chin
                reach.target = 62f
                bend.target = 14f
            }
            Mood.WORKING -> {
                aim(pitch = 9f, yaw = 5 * sin(t * 1.3f), lookX = 0.055f * sin(t * 2.6f), lookY = -0.085f, open = 0.86f, smile = 0.55f, wide = 0.085f, brow = 0.75f, browUp = -0.035f, browTilt = -0.35f, tablet = 1f)
                reach.target = 62f
                bend.target = 62f
                left.target = -32 + 9 * max(0f, sin(t * 13))
                right.target = -32 + 9 * max(0f, sin(t * 13 + 2.2f))
                if (since % 6f > 5.2f) lookY.target = 0f // a glance up at you
            }
            Mood.TALKING -> {
                aim(yaw = 7 * sin(t * 1.7f), roll = 4 * sin(t * 2.3f), pitch = -2 + 3 * syllable, mouth = 0.10f + 0.75f * syllable * (0.7f + 0.3f * sin(t * 21)), wide = 0.125f - 0.03f * sin(t * 9), smile = 0.9f, brow = 0.5f, browUp = 0.05f * syllable, blush = 0.8f)
                left.target = REST + 26 + 24 * sin(t * 3.1f)
                right.target = REST + 26 - 24 * sin(t * 2.7f)
            }
            Mood.ASKING -> {
                // Now and then looks over at its bubble.
                val at = if (since % 5f < 2.4f) 1f else 0f
                aim(yaw = 14 * at, roll = -7f + 2 * sin(t * 2.4f), pitch = -3f, lookX = 0.085f * at, lookY = 0.05f * at, pupil = 1.14f, smile = 0.6f, wide = 0.09f, brow = 0.9f, browUp = 0.06f, browTilt = 0.3f)
                if (since % 5f < 2.4f) lively(0.5f)
                right.target = if (since % 5f < 2.4f) 128 + 16 * sin(t * 8.5f) else REST
            }
            Mood.ALERT -> {
                aim(roll = 3 * sin(t * 7), pitch = -5f, pupil = 0.78f, mouth = 0.32f, round = 1f, wide = 0.065f, brow = 1f, browUp = 0.10f, blush = 0.4f)
                left.target = 140 + 16 * sin(t * 9)
                right.target = 140 - 16 * sin(t * 9)
                if (crossedRepeatWindow(prevSince, since, 3f)) hop(1.1f)
            }
            Mood.HAPPY -> {
                want(if (since < 1.3f) STARS else SMILING)
                aim(roll = 7 * sin(t * 6), smile = 1f, mouth = 0.62f, wide = 0.145f, blush = 1f)
                left.target = 138 + 22 * sin(t * 12)
                right.target = 138 - 22 * sin(t * 12)
                if (crossedTime(prevSince, since, 0.7f)) hop(1.6f)
            }
            Mood.SAD -> {
                aim(pitch = 9f, roll = -5f + sin(t), open = 0.80f, tilt = -0.42f, lookY = -0.07f, pupil = 1.18f, smile = -0.9f, wide = 0.08f, brow = 1f, browUp = 0.0f, browTilt = 0.85f, blush = 0.35f, lift = -0.04f)
                left.target = 12f
                right.target = 12f
            }
            Mood.CONFUSED -> {
                want(if (since < 1.4f) DIZZY else PLAIN)
                aim(roll = 15 * sin(t * 1.9f), yaw = 5 * sin(t * 1.4f), smile = -0.35f, wide = 0.095f, brow = 1f, browUp = 0.05f, browTilt = 0.5f * sin(t * 1.9f), pupil = 0.9f)
                right.target = 146 + 8 * sin(t * 11) // scratching its head
            }
            Mood.WORRIED -> {
                aim(yaw = 17 * sin(t * 0.9f), pitch = 3f, lookX = 0.09f * sin(t * 0.9f), pupil = 0.82f, tilt = -0.25f, smile = -0.6f, wide = 0.075f, brow = 1f, browUp = 0.04f, browTilt = 0.8f, blush = 0.35f)
                left.target = 168f + 2 * sin(t * 17) // both to its cheeks
                right.target = 168f - 2 * sin(t * 17)
                reach.target = 50f
                bend.target = 12f
            }
            Mood.LOVE -> {
                want(if (since < 2.2f) HEARTS else SMILING)
                aim(roll = 10 * sin(t * 2.4f), pitch = -4f, smile = 1f, mouth = 0.22f, wide = 0.12f, blush = 1f)
                left.target = 160 + 8 * sin(t * 5)
                right.target = 160 - 8 * sin(t * 5)
                reach.target = 44f
                bend.target = 12f
            }
        }
        loud.target = if (shown == Mood.LISTENING && level.isFinite()) level.coerceIn(0f, 1f) else 0f
    }

    /** Small things it does when nothing is going on. */
    private fun tricks() {
        if (time > trickAt) {
            trick = Random.nextInt(5)
            trickFrom = time
            lively(2f)
            trickAt = time + 5 + Random.nextFloat() * 6
            if (trick == 0) hop(1.5f)
        }
        val trickTime = time - trickFrom
        wink = trick == 1 && trickTime < 0.5f
        when {
            trick == 1 && trickTime < 0.8f -> roll.target = -9f
            trick == 2 && trickTime < 1.6f -> {
                left.target = 120 + 18 * sin(time * 11)
                smile.target = 1f
                mouthOpen.target = 0.3f
            }
            trick == 3 && trickTime < 1.5f -> yaw.target = 32 * sin(trickTime / 1.5f * 2 * PI.toFloat())
            trick == 4 && trickTime < 1.4f -> {
                roll.target = 9 * sin(time * 7)
                left.target = 70f
                right.target = 70f
            }
        }
    }

    private fun yawn(at: Float) {
        lively(0.3f)
        val wide = sin(at * PI.toFloat())
        mouthOpen.target = 0.85f * wide
        round.target = 1f
        mouthWide.target = 0.085f
        openLeft.target *= 1 - 0.8f * wide
        openRight.target = openLeft.target
        pitch.target -= 10 * wide
    }

    private fun aim(
        yaw: Float = 0f, pitch: Float = 0f, roll: Float = 0f, lift: Float = 0f, open: Float = 1f, tilt: Float = 0f,
        lookX: Float = 0f, lookY: Float = 0f, pupil: Float = 1f, wide: Float = 0.105f, mouth: Float = 0f, smile: Float = 0.8f,
        round: Float = 0f, brow: Float = 0f, browUp: Float = 0f, browTilt: Float = 0f, blush: Float = 0.7f, tablet: Float = 0f,
    ) {
        this.yaw.target = yaw
        this.pitch.target = pitch
        this.roll.target = roll
        this.lift.target = lift
        openLeft.target = open
        openRight.target = open
        this.tilt.target = tilt
        lower.target = if (smile > 0.95f) 0.35f else 0f
        this.lookX.target = lookX
        this.lookY.target = lookY
        this.pupil.target = pupil
        mouthWide.target = wide
        mouthOpen.target = mouth
        this.smile.target = smile
        this.round.target = round
        this.brow.target = brow
        this.browUp.target = browUp
        this.browTilt.target = browTilt
        this.blush.target = blush
        this.tablet.target = tablet
        reach.target = 0f
        bend.target = 0f
    }

    internal companion object {
        const val REST = 40f
        const val BLINK = 0.17f

        /** Seconds in one mood after which it draws less often. */
        const val CALM = 5f
        const val PLAIN = 0
        const val SMILING = 1
        const val SHUT = 2
        const val HEARTS = 3
        const val STARS = 4
        const val DIZZY = 5
    }
}

/** True when advancing from [prev] to [now] crosses a positive multiple of [period]. */
internal fun crossedRepeatWindow(prev: Float, now: Float, period: Float): Boolean {
    if (!prev.isFinite() || !now.isFinite() || !period.isFinite() || period <= 0f || prev < 0f || now <= prev) return false
    return floor(now.toDouble() / period.toDouble()) > floor(prev.toDouble() / period.toDouble())
}

/** True when advancing from [prev] to [now] crosses [target] (`prev < target <= now`). */
internal fun crossedTime(prev: Float, now: Float, target: Float): Boolean {
    if (!prev.isFinite() || !now.isFinite() || !target.isFinite() || now <= prev) return false
    return prev < target && now >= target
}
