package dev.orcawatch

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import dev.orcawatch.critter.Critter
import dev.orcawatch.critter.Spot
import dev.orcawatch.critter.Stage
import dev.orcawatch.critter.isSpotVisible
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** One bot as the row of characters shows it. */
class Agent(val key: String, val critter: Critter, val asks: Boolean, val busy: Boolean)

/**
 * The whole watch screen: the characters on their [stage], the words in front of them, and the gestures.
 * Sideways moves from bot to bot, and reading shrinks the character to the top of the screen.
 */
@SuppressLint("ViewConstructor")
class Screen(context: Context, val view: PageView, private val on: Gestures) : FrameLayout(context) {
    interface Gestures {
        fun switchTo(index: Int)
        fun back()
        fun stopListening()
        fun tapSmall()
        fun stroke()
    }

    private val stage = Stage(context)
    private val dots = Dots(context)
    private val hearing = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 17f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.START
        includeFontPadding = false
        setLineSpacing(0f, 1.08f)
        contentDescription = "Listening. Tap to stop"
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
                info.addAction(
                    AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_CLICK,
                        "Stop listening",
                    ),
                )
            }
        }
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        visibility = GONE
        setOnClickListener { on.stopListening() }
    }

    private var agents: List<Agent> = emptyList()
    private var index = 0

    /** How far the row is from resting on [index], in bots. */
    private var offset = 0f

    /** 0 with the character large, 1 with it small at the top. */
    private var dock = 0f
    private var detail = false
    private var listening = false
    private var docking: ValueAnimator? = null
    private var sliding: ValueAnimator? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val scrollFactor = ViewConfiguration.get(context).scaledVerticalScrollFactor
    private var speed: VelocityTracker? = VelocityTracker.obtain()
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var strokePointerId = MotionEvent.INVALID_POINTER_ID
    private var strokeX = 0f
    private var strokeY = 0f
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var bezel = 0f
    private var scrollRemainder = 0f
    private var lastBezelMs = 0L
    private var lastBezelScrollY = 0
    private var bezelScrolling = false
    private val stroke = Runnable {
        if (dragging) return@Runnable
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        cancelTouch()
        on.stroke()
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        addView(stage)
        addView(view)
        addView(dots)
        addView(hearing)
        view.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (scrollY != oldScrollY && !bezelScrolling) {
                bezel = 0f
                scrollRemainder = 0f
            }
            if (!detail) stage.quick()
            if (!detail && !listening && docking == null) place(scrolled())
        }
    }

    fun onResume() = stage.onResume()

    fun onPause() {
        removeCallbacks(stroke)
        activePointerId = MotionEvent.INVALID_POINTER_ID
        strokePointerId = MotionEvent.INVALID_POINTER_ID
        agents.forEach { it.critter.finger = null }
        docking?.cancel()
        docking = null
        sliding?.cancel()
        sliding = null
        view.animate().cancel()
        if (dragging || view.translationX != 0f || view.alpha != 1f || offset != 0f) {
            dragging = false
            offset = 0f
            view.translationX = 0f
            view.alpha = 1f
            place(dock)
        }
        stage.onPause()
    }

    override fun onDetachedFromWindow() {
        onPause()
        speed?.recycle()
        speed = null
        super.onDetachedFromWindow()
    }

    private fun tracker(): VelocityTracker = speed ?: VelocityTracker.obtain().also { speed = it }

    /** Shows [agents] with [index] in the middle; [detail] is a page opened from it. [heard] are words made out so far. */
    fun update(agents: List<Agent>, index: Int, detail: Boolean, heard: String?) {
        val enteredDetail = detail && !this.detail
        if (index != this.index) this.agents.getOrNull(this.index)?.critter?.finger = null
        this.agents = agents
        this.index = index
        this.detail = detail
        val was = listening
        listening = heard != null
        if (enteredDetail || (!was && listening)) {
            dragging = false
            removeCallbacks(stroke)
            activePointerId = MotionEvent.INVALID_POINTER_ID
            strokePointerId = MotionEvent.INVALID_POINTER_ID
            speed?.clear()
            this.agents.getOrNull(this.index)?.critter?.finger = null
            sliding?.cancel()
            sliding = null
            offset = 0f
            bezel = 0f
            scrollRemainder = 0f
            view.animate().cancel()
            view.translationX = 0f
            view.alpha = 1f
        }
        dots.show(agents, index)
        if (heard != null) {
            hearing.text = heard.ifEmpty { "I'm listening…" }
        }
        if (was != listening) {
            hearing.visibility = if (listening) VISIBLE else GONE
            view.visibility = if (listening) INVISIBLE else VISIBLE
        }
        settle()
    }

    /** Lets the character grow or shrink to where the page wants it. */
    private fun settle() {
        val want = if (listening) 0f else if (detail) 1f else scrolled()
        if (docking == null && abs(want - dock) < 0.02f) return place(want)
        if (docking != null && dockTo == want) return
        dockTo = want
        docking?.cancel()
        val anim = ValueAnimator.ofFloat(dock, want).apply {
            duration = 320
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                stage.quick()
                place(it.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (docking === animation) docking = null
                }

                override fun onAnimationCancel(animation: Animator) {
                    if (docking === animation) docking = null
                }
            })
        }
        docking = anim
        anim.start()
    }

    private var dockTo = 0f

    private fun scrolled() = (view.scrollY / (height * 0.5f).coerceAtLeast(1f)).coerceIn(0f, 1f)

    private fun place(dock: Float) {
        this.dock = dock
        val w = width.toFloat()
        val h = height.toFloat()
        if (w == 0f) return
        view.dock = dock
        dots.alpha = 1 - dock
        dots.syncVisibility()
        dots.move(index + offset)
        val alone = agents.getOrNull(index)
        val x = critterCenterX(w, dock, asks = alone?.asks == true, listening = listening)
        val y = critterCenterY(h, dock, listening = listening)
        val r = w * 0.205f * (1 - dock) + w * 0.078f * dock
        val spots = ArrayList<Spot>(2)
        agents.forEachIndexed { i, agent ->
            val away = i - index - offset
            val inRange = abs(away) < 1.05f && (away == 0f || !detail) && !(offset == 0f && abs(away) >= 1.0f)
            if (inRange) {
                val spot = Spot(agent.critter, x + away * w * 0.86f, y + abs(away) * h * 0.05f, r * (1 - 0.25f * abs(away)))
                if (isSpotVisible(spot, w)) {
                    agent.critter.turn = (-away * 1.4f).coerceIn(-1f, 1f)
                    spots += spot
                } else {
                    agent.critter.turn = 0f
                }
            } else {
                agent.critter.turn = 0f
            }
        }
        stage.show(spots, 1 - dock)
        // Words leave with their bot and the next one's come in.
        if (!detail) {
            view.translationX = -offset * w * 0.6f
            view.alpha = (1 - abs(offset) * 2.2f).coerceIn(0f, 1f)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dots.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, h / 6)
        val isRound = resources.configuration.isScreenRound
        val hearingWidth = (w * if (isRound) 0.62f else 0.68f).toInt()
        val hearingBottom = (h * if (isRound) 0.12f else 0.06f).toInt()
        val minTap = (48 * resources.displayMetrics.density).toInt()
        hearing.minHeight = minTap
        hearing.maxHeight = (h - hearingBottom - (h * 0.08f).toInt()).coerceAtLeast(minTap)
        hearing.layoutParams = LayoutParams(hearingWidth, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = hearingBottom
        }
        post { if (isAttachedToWindow) place(dock) }
    }

    // Fingers

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val critter = agents.getOrNull(index)?.critter
        var fingerPos: Pair<Float, Float>? = null
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stage.quick()
                strokePointerId = event.getPointerId(0)
                strokeX = event.getX(0)
                strokeY = event.getY(0)
                val asks = agents.getOrNull(index)?.asks == true
                if (!listening && isStrokeHit(strokeX, strokeY, width.toFloat(), height.toFloat(), dock, asks = asks)) {
                    postDelayed(stroke, STROKE_MS)
                }
                fingerPos = fingerAt(event, 0)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(stroke)
                val idx = event.findPointerIndex(strokePointerId)
                if (idx >= 0) fingerPos = fingerAt(event, idx)
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(strokePointerId)
                if (idx >= 0) {
                    if (hypot(event.getX(idx) - strokeX, event.getY(idx) - strokeY) > slop) removeCallbacks(stroke)
                    fingerPos = fingerAt(event, idx)
                } else {
                    removeCallbacks(stroke)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(stroke)
                strokePointerId = MotionEvent.INVALID_POINTER_ID
            }
            else -> {
                val idx = event.findPointerIndex(strokePointerId)
                if (idx >= 0) fingerPos = fingerAt(event, idx)
            }
        }
        val lifted = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        critter?.finger = if (lifted || dock >= 0.3f || dragging || listening) null else fingerPos
        return super.dispatchTouchEvent(event)
    }

    private fun fingerAt(event: MotionEvent, pointerIndex: Int): Pair<Float, Float>? =
        if (width <= 0 || height <= 0) null
        else (event.getX(pointerIndex) / width * 2 - 1).coerceIn(-1f, 1f) to (1 - event.getY(pointerIndex) / height * 2).coerceIn(-1f, 1f)

    private fun onPointerUp(event: MotionEvent) {
        val liftedIndex = event.actionIndex
        if (event.getPointerId(liftedIndex) != activePointerId) return
        val newIndex = if (liftedIndex == 0) 1 else 0
        if (newIndex >= event.pointerCount) {
            activePointerId = MotionEvent.INVALID_POINTER_ID
            return
        }
        downX += event.getX(newIndex) - event.getX(liftedIndex)
        downY += event.getY(newIndex) - event.getY(liftedIndex)
        activePointerId = event.getPointerId(newIndex)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downX = event.getX(0)
                downY = event.getY(0)
                dragging = false
                tracker().clear()
                tracker().addMovement(event)
                if (sliding != null) {
                    // Caught in passing: carry on from where it is.
                    sliding?.cancel()
                    sliding = null
                    downX = event.getX(0) + offset * width * 0.86f
                    dragging = true
                }
                return dragging || dock > 0.8f && !listening && event.getY(0) < height * 0.21f
            }
            MotionEvent.ACTION_POINTER_UP -> {
                onPointerUp(event)
                tracker().addMovement(event)
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return false
                tracker().addMovement(event)
                val x = event.getX(idx)
                val y = event.getY(idx)
                val dx = x - downX
                val dy = y - downY
                if (!listening && abs(dx) > slop && abs(dx) > abs(dy) * 1.3f && (!detail || dx > 0)) {
                    dragging = true
                    downX = x
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val v = tracker()
        v.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_UP -> onPointerUp(event)
            MotionEvent.ACTION_MOVE -> {
                if (listening) return true
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                if (!dragging && abs(x - downX) > slop) {
                    dragging = true
                    downX = x
                }
                if (dragging) drag(x - downX)
            }
            MotionEvent.ACTION_UP -> {
                val idx = event.findPointerIndex(activePointerId)
                v.computeCurrentVelocity(1000)
                val xVelocity = if (activePointerId != MotionEvent.INVALID_POINTER_ID) v.getXVelocity(activePointerId) else v.xVelocity
                if (dragging) release(xVelocity)
                else if (idx >= 0 && dock > 0.8f && hypot(event.getX(idx) - downX, event.getY(idx) - downY) <= slop) on.tapSmall()
                dragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    if (detail) view.animate().translationX(0f).alpha(1f).setDuration(160).start()
                    else step(0)
                }
                dragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return true
    }

    private fun drag(dx: Float) {
        if (width <= 0) return
        stage.quick()
        if (detail) {
            view.translationX = dx.coerceAtLeast(0f)
            view.alpha = 1 - (view.translationX / width).coerceIn(0f, 1f)
            return
        }
        val wanted = -dx / (width * 0.86f)
        val end = index == 0 && wanted < 0 || index >= agents.size - 1 && wanted > 0
        offset = (if (end) wanted * 0.25f else wanted).coerceIn(-1f, 1f)
        place(dock)
    }

    private fun release(velocity: Float) {
        if (detail) {
            val leave = view.translationX > width * 0.35f || velocity > FLING && view.translationX > 0
            if (leave) {
                view.translationX = 0f
                view.alpha = 1f
                on.back()
            } else {
                view.animate().translationX(0f).alpha(1f).setDuration(160).start()
            }
            return
        }
        val by = when {
            velocity < -FLING -> 1
            velocity > FLING -> -1
            else -> offset.roundToInt()
        }
        step(by)
    }

    /** Moves [by] bots along, or springs back when there is none there. */
    private fun step(by: Int) {
        val next = (index + by).coerceIn(0, (agents.size - 1).coerceAtLeast(0))
        if (next != index) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            offset += index - next
            index = next
            dots.show(agents, next)
            on.switchTo(next)
        }
        sliding?.cancel()
        val anim = ValueAnimator.ofFloat(offset, 0f).apply {
            duration = 260
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener {
                stage.quick()
                offset = it.animatedValue as Float
                place(dock)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (sliding === animation) sliding = null
                }

                override fun onAnimationCancel(animation: Animator) {
                    if (sliding === animation) sliding = null
                }
            })
        }
        sliding = anim
        anim.start()
    }

    private fun cancelTouch() {
        agents.getOrNull(index)?.critter?.finger = null
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    /** The bezel turns through the bots, or scrolls once there is something to read (or only one bot). */
    fun turned(event: MotionEvent) {
        if (listening) return
        val by = -event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (by == 0f) return
        val now = SystemClock.uptimeMillis()
        val scrollY = view.scrollY
        if (now - lastBezelMs > BEZEL_IDLE_MS || scrollY != lastBezelScrollY) {
            bezel = 0f
            scrollRemainder = 0f
        }
        lastBezelMs = now
        lastBezelScrollY = scrollY
        if (detail || scrollY > 0 || agents.size <= 1) {
            if (scrollRemainder != 0f && (by > 0f) != (scrollRemainder > 0f)) scrollRemainder = 0f
            scrollRemainder += by * scrollFactor
            val wholePx = scrollRemainder.toInt()
            if (wholePx != 0) {
                scrollRemainder -= wholePx
                bezelScrolling = true
                try {
                    view.scrollBy(0, wholePx)
                } finally {
                    bezelScrolling = false
                }
                lastBezelScrollY = view.scrollY
            }
            return
        }
        scrollRemainder = 0f
        if (bezel != 0f && (by > 0f) != (bezel > 0f)) bezel = 0f
        bezel += by
        if (abs(bezel) < 0.9f) return
        val next = if (bezel > 0) 1 else -1
        bezel = 0f
        if (index + next in agents.indices) step(next)
    }

    private companion object {
        const val FLING = 500f
        const val STROKE_MS = 480L
        const val BEZEL_IDLE_MS = 500L
    }
}

/** A dot for each bot along the top edge: long for this one, amber for one that asks something. */
private class Dots(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var agents: List<Agent> = emptyList()
    private var at = 0f

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun syncVisibility() {
        val shown = agents.size >= 2 && alpha > 0.01f
        val nextVisibility = if (shown) VISIBLE else GONE
        if (visibility != nextVisibility) visibility = nextVisibility
        val nextImportance = if (shown) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO
        if (importantForAccessibility != nextImportance) importantForAccessibility = nextImportance
    }

    fun show(agents: List<Agent>, index: Int) {
        this.agents = agents
        contentDescription = if (agents.size < 2) "" else "Bot ${index + 1} of ${agents.size}"
        syncVisibility()
        invalidate()
    }

    fun move(at: Float) {
        if (at == this.at) return
        this.at = at
        if (alpha <= 0.01f || agents.size < 2) return
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (agents.size < 2) return
        val middle = width / 2f
        val r = middle - middle * 0.05f
        val gap = minOf(6.4f, 74f / agents.size)
        val long = gap * 0.75f
        paint.strokeWidth = middle * 0.028f
        var angle = -90f - (gap * (agents.size - 1) + long) / 2
        agents.forEachIndexed { i, agent ->
            val near = (1 - abs(i - at)).coerceIn(0f, 1f)
            val sweep = long * near
            paint.color = when {
                agent.asks -> AMBER
                near > 0.5f -> agent.critter.look.accent
                agent.busy -> Color.LTGRAY
                else -> Color.rgb(98, 102, 118)
            }
            if (sweep < 0.2f) {
                val a = Math.toRadians(angle.toDouble()).toFloat()
                canvas.drawPoint(middle + r * cos(a), middle + r * sin(a), paint)
            } else {
                canvas.drawArc(middle - r, middle - r, middle + r, middle + r, angle, sweep, false, paint)
            }
            angle += gap + sweep
        }
    }

    private companion object {
        val AMBER = Color.rgb(255, 184, 77)
    }
}

internal fun critterCenterX(width: Float, dock: Float, asks: Boolean, listening: Boolean): Float {
    val aside = if (asks && !listening) width * 0.045f else 0f
    return width / 2f - aside * (1f - dock)
}

internal fun critterCenterY(height: Float, dock: Float, listening: Boolean): Float =
    height * (if (listening) 0.40f else 0.355f) * (1f - dock) + height * 0.115f * dock

internal fun isStrokeHit(
    touchX: Float,
    touchY: Float,
    width: Float,
    height: Float,
    dock: Float,
    asks: Boolean,
): Boolean {
    if (width <= 0f || height <= 0f || dock >= 0.3f) return false
    val cx = critterCenterX(width, dock, asks = asks, listening = false)
    val cy = critterCenterY(height, dock, listening = false)
    val radius = width * (0.205f * (1f - dock) + 0.078f * dock)
    return hypot(touchX - cx, touchY - cy) < radius
}
