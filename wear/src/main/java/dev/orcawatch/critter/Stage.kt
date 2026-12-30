package dev.orcawatch.critter

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import dev.orcawatch.R
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Where on the screen a character stands: its middle and its radius, in pixels. */
data class Spot(val critter: Critter, val x: Float, val y: Float, val radius: Float)

/**
 * The layer behind everything where the characters live. The graphics chip does nearly all the work, from its
 * own thread, so the words in front are only drawn when they change. It rests whenever nobody can see it.
 */
@SuppressLint("ViewConstructor")
class Stage(context: Context) : GLSurfaceView(context) {
    @Volatile private var spots: List<Spot> = emptyList()

    /** Light along the watch's edge. Off when small, to leave the words alone. */
    @Volatile private var edge = 1f
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private var powerSave = powerManager?.isPowerSaveMode == true
    private var powerSaveReceiverRegistered = false
    private val powerSaveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) return
            powerSave = powerManager?.isPowerSaveMode == true
            if (shouldRescheduleOnPowerSaveChange(powerSave, shouldTick())) next(0)
        }
    }
    private var quickUntil = 0L
    private var running = false
    private var scheduled = false
    private var pendingImmediateFrame = false
    private var needsClear = false
    private val tick = Choreographer.FrameCallback { frame() }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 16, 0)
        preserveEGLContextOnPause = true
        setRenderer(Painter())
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    private fun canRender() = running && isAttachedToWindow && windowVisibility == VISIBLE

    private fun shouldTick() = canRender() && spots.isNotEmpty()

    private fun resumeOrClear() {
        if (shouldTick()) {
            needsClear = false
            next(0)
        } else if (needsClear && canRender()) {
            needsClear = false
            requestRender()
        }
    }

    fun show(spots: List<Spot>, edge: Float) {
        val hadSpots = this.spots.isNotEmpty()
        this.spots = spots
        this.edge = edge
        if (spots.isEmpty()) {
            stopTicking()
            if (hadSpots || needsClear) {
                if (canRender()) {
                    needsClear = false
                    requestRender()
                } else {
                    needsClear = true
                }
            }
        } else {
            needsClear = false
            if (shouldTick() && !scheduled) next(0)
        }
    }

    /** Draws at full speed for a moment, for anything that follows a finger. */
    fun quick() {
        quickUntil = SystemClock.uptimeMillis() + 300
        if (shouldTick() && !pendingImmediateFrame) next(0)
    }

    override fun onResume() {
        super.onResume()
        running = true
        powerSave = powerManager?.isPowerSaveMode == true
        resumeOrClear()
    }

    override fun onPause() {
        running = false
        stopTicking()
        super.onPause()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registerPowerSaveReceiver()
        powerSave = powerManager?.isPowerSaveMode == true
        resumeOrClear()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            powerSave = powerManager?.isPowerSaveMode == true
            resumeOrClear()
        } else {
            stopTicking()
        }
    }

    override fun onDetachedFromWindow() {
        unregisterPowerSaveReceiver()
        stopTicking()
        super.onDetachedFromWindow()
    }

    private fun registerPowerSaveReceiver() {
        if (powerSaveReceiverRegistered) return
        context.registerReceiver(
            powerSaveReceiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            Context.RECEIVER_NOT_EXPORTED,
        )
        powerSaveReceiverRegistered = true
    }

    private fun unregisterPowerSaveReceiver() {
        if (!powerSaveReceiverRegistered) return
        powerSaveReceiverRegistered = false
        runCatching { context.unregisterReceiver(powerSaveReceiver) }
    }

    private fun stopTicking() {
        scheduled = false
        pendingImmediateFrame = false
        Choreographer.getInstance().removeFrameCallback(tick)
    }

    private fun frame() {
        scheduled = false
        pendingImmediateFrame = false
        if (!shouldTick()) return
        requestRender()
        val now = SystemClock.uptimeMillis()
        val rawPace = computeRawPace(spots, width.toFloat(), SMALL) ?: return
        val pace = if (powerSave) minOf(rawPace, POWER_SAVE_FPS) else rawPace
        next(if (now < quickUntil) 0 else 1000L / pace - 8)
    }

    private fun next(delay: Long) {
        val frames = Choreographer.getInstance()
        frames.removeFrameCallback(tick)
        scheduled = true
        pendingImmediateFrame = delay <= 0L
        frames.postFrameCallbackDelayed(tick, delay)
    }

    private class Part(val mesh: Mesh, val place: FloatArray, val colour: Int, val gloss: Float, val fur: Float)

    private class FurUniforms(program: Program) {
        val mvp = program.at("uMvp")
        val model = program.at("uModel")
        val length = program.at("uLength")
        val shells = program.at("uShells")
        val pull = program.at("uPull")
        val dense = program.at("uDense")
        val strands = program.at("uStrands")
        val main = program.at("uMain")
        val second = program.at("uSecond")
        val pattern = program.at("uPattern")
        val furry = program.at("uFurry")
        val gloss = program.at("uGloss")
        val glow = program.at("uGlow")
    }

    private class FaceUniforms(program: Program) {
        val mvp = program.at("uMvp")
        val lid = program.at("uLid")
        val look = program.at("uLook")
        val mouth = program.at("uMouth")
        val brow = program.at("uBrow")
        val iris = program.at("uIris")
        val browColour = program.at("uBrowColour")
        val time = program.at("uTime")
        val wink = program.at("uWink")
    }

    private class FlatUniforms(program: Program) {
        val box = program.at("uBox")
        val cell = program.at("uCell")
        val turn = program.at("uTurn")
        val pictures = program.at("uPictures")
        val tint = program.at("uTint")
        val edge = program.at("uEdge")
    }

    private inner class Painter : Renderer {
        private var width = 1f
        private var height = 1f
        private var last = 0L
        private lateinit var fur: Program
        private lateinit var face: Program
        private lateinit var flat: Program
        private lateinit var furUniforms: FurUniforms
        private lateinit var faceUniforms: FaceUniforms
        private lateinit var flatUniforms: FlatUniforms
        private lateinit var body: Mesh
        private lateinit var flipper: Mesh
        private lateinit var fin: Mesh
        private lateinit var foot: Mesh
        private lateinit var features: Mesh
        private lateinit var square: Mesh
        private lateinit var ball: Mesh
        private lateinit var box: Mesh
        private lateinit var cone: Mesh
        private lateinit var ring: Mesh
        private lateinit var arch: Mesh
        private var strands = 0
        private var pictures = 0
        private val outfits = HashMap<Outfit, List<Part>>()

        private val view = FloatArray(16)
        private val pose = FloatArray(16)
        private val local = FloatArray(16)
        private val model = FloatArray(16)
        private val mvp = FloatArray(16)

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            outfits.clear()
            fur = Program(FUR_VERTEX, FUR_FRAGMENT)
            face = Program(FACE_VERTEX, FACE_FRAGMENT)
            flat = Program(FLAT_VERTEX, FLAT_FRAGMENT)
            furUniforms = FurUniforms(fur)
            faceUniforms = FaceUniforms(face)
            flatUniforms = FlatUniforms(flat)
            body = Mesh.blob(18, Mesh::body)
            flipper = Mesh.blob(8, Mesh::flipper)
            fin = Mesh.blob(8, Mesh::fin)
            foot = Mesh.blob(7, Mesh.ellipsoid(0.27f, 0.13f, 0.30f))
            features = Mesh.face(FUR * 1.02f)
            square = Mesh.square()
            ball = Mesh.blob(7, Mesh.ellipsoid(1f, 1f, 1f))
            box = Mesh.blob(6, Mesh::box)
            cone = Mesh.blob(7, Mesh::cone)
            ring = Mesh.ring(0.13f)
            arch = Mesh.ring(0.13f, part = 0.48f)
            strands = texture(strands(), GL_REPEAT)
            pictures = texture(pictures(), GL_CLAMP_TO_EDGE)
            glClearColor(0f, 0f, 0f, 1f)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glDepthFunc(GL_LEQUAL)
            glEnable(GL_CULL_FACE)
            last = 0
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            glViewport(0, 0, width, height)
            this.width = width.toFloat()
            this.height = height.toFloat()
        }

        override fun onDrawFrame(gl: GL10?) {
            val now = System.nanoTime()
            val seconds = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
            last = now
            glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
            for (spot in spots) {
                if (!isSpotVisible(spot, width)) continue
                // Long gaps in small steps, or springs would fly off.
                val steps = 1 + (seconds / 0.02f).toInt()
                repeat(steps) { spot.critter.step(seconds / steps) }
                draw(spot)
            }
            forgetDepth()
        }

        /** Depth is of no use once a frame is done, so it never has to leave the graphics chip. */
        private fun forgetDepth() = glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, DEPTH, 0)

        private fun draw(spot: Spot) {
            if (width <= 0f || height <= 0f) return
            val c = spot.critter
            val small = spot.radius < SMALL
            glDisable(GL_DEPTH_TEST)
            glUseProgram(flat.id)
            glDisable(GL_CULL_FACE)
            flat(GLOW, spot.x, spot.y + spot.radius * 0.1f, spot.radius * 2.1f, 0f, c.look.accent, 0.26f)
            glEnable(GL_CULL_FACE)

            // Eye-like perspective without a camera to set up: things grow as they come nearer.
            view.fill(0f)
            val x = spot.x / width * 2 - 1
            val y = 1 - spot.y / height * 2
            view[0] = spot.radius * 2 / width
            view[5] = spot.radius * 2 / height
            view[8] = -x / DISTANCE
            view[9] = -y / DISTANCE
            view[10] = -0.25f
            view[11] = -1 / DISTANCE
            view[12] = x
            view[13] = y
            view[15] = 1f

            val breath = 0.012f * sin(c.time * if (c.shown == Mood.ASLEEP) 1.1f else 2f)
            Turns.reset(pose)
            Turns.move(pose, 0f, c.lift.now + c.up * 0.75f - 0.95f, 0f)
            Turns.turnZ(pose, c.roll.now)
            val tall = 1 + c.squash + breath + 0.03f * c.loud.now
            Turns.scale(pose, 1 - (c.squash + breath) * 0.6f, tall, 1 - (c.squash + breath) * 0.6f)
            Turns.move(pose, 0f, 0.95f, 0f)
            Turns.turnY(pose, c.yaw.now)
            Turns.turnX(pose, c.pitch.now)

            glEnable(GL_DEPTH_TEST)
            glUseProgram(fur.id)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, strands)
            glUniform1i(furUniforms.strands, 0)
            colour(furUniforms.glow, c.look.accent)
            val main = c.look.fur
            val sway = sin(c.time * 1.7f)

            // Far parts first, so soft fur tips always have something behind them.
            place(0.02f, 0.86f, -0.22f) { Turns.turnZ(local, 5 * sway - c.drag * 40) }
            part(fin, main, 0.12f, if (small) 6 else 11, 0.5f)
            for (side in SIDES) {
                place(side * 0.35f, -0.86f, 0.36f) {
                    Turns.turnY(local, side * 28f)
                    Turns.turnX(local, -10 + 6 * sin(c.time * 2.3f + side))
                }
                part(foot, main, 0.08f, if (small) 5 else 8, 0.4f)
            }
            limb(c, -1f, small, behind = true)
            limb(c, 1f, small, behind = true)

            glUniform3f(furUniforms.pull, 0.25f * sin(c.time * 1.3f) - c.turn, -0.32f + c.drag * 1.6f, 0f)
            place(0f, 0f, 0f) {}
            glUniform1f(furUniforms.pattern, 1f)
            glUniform3f(furUniforms.second, 1f, 0.965f, 0.92f)
            part(body, main, FUR, if (small) 9 else 18, if (small) 0.5f else 1f)
            glUniform1f(furUniforms.pattern, 0f)

            face(c)
            glUseProgram(fur.id)
            glBindTexture(GL_TEXTURE_2D, strands)
            for (piece in outfits.getOrPut(c.look.outfit) { dress(c.look.outfit) }) {
                piece.place.copyInto(local)
                part(piece.mesh, piece.colour, piece.fur, if (piece.fur == 0f) 1 else 7, 0.5f, piece.gloss)
            }
            if (c.tablet.now > 0.05f) {
                place(0f, -1.10f + 0.68f * c.tablet.now, 1.16f) {
                    Turns.turnX(local, -24f)
                    Turns.scale(local, 0.44f, 0.29f, 0.035f)
                }
                part(box, 0xFFDDE3EE.toInt(), 0f, 1, 1f, 0.5f)
                place(0f, -1.10f + 0.68f * c.tablet.now, 1.20f) {
                    Turns.turnX(local, -24f)
                    val beat = 0.062f + 0.008f * sin(c.time * 6)
                    Turns.scale(local, beat, beat, 0.02f)
                }
                part(ball, c.look.accent, 0f, 1, 1f, 0.8f)
            }
            limb(c, -1f, small, behind = false)
            limb(c, 1f, small, behind = false)

            glDisable(GL_DEPTH_TEST)
            glDisable(GL_CULL_FACE)
            glUseProgram(flat.id)
            pictures(c, spot)
            if (!small && edge > 0.02f) edge(c)
        }

        /** Flippers hang behind the body, and come round in front to do things. */
        private fun limb(c: Critter, side: Float, small: Boolean, behind: Boolean) {
            val angle = if (side < 0) c.left.now else c.right.now
            val reach = if (c.shown == Mood.THINKING && side < 0) 0f else c.reach.now
            val bend = c.bend.now * reach / c.reach.now.coerceAtLeast(1f)
            if ((angle < 62 && reach < 12) != behind) return
            place(side * (0.95f - reach * 0.0062f), -0.08f - reach * 0.0076f, 0.20f + reach * 0.013f) {
                Turns.scale(local, side, 1f, 1f)
                Turns.turnZ(local, angle)
                Turns.turnX(local, -bend)
                Turns.scale(local, 1.08f, 1.08f, 1.08f)
            }
            if (side < 0) glFrontFace(GL_CW)
            part(flipper, c.look.fur, 0.10f, if (small) 6 else 11, 0.45f)
            glFrontFace(GL_CCW)
        }

        private inline fun place(x: Float, y: Float, z: Float, more: () -> Unit) {
            Turns.reset(local)
            Turns.move(local, x, y, z)
            more()
        }

        private fun part(mesh: Mesh, main: Int, length: Float, shells: Int, dense: Float, gloss: Float = 0f) {
            Turns.multiply(model, pose, local)
            Turns.multiply(mvp, view, model)
            glUniformMatrix4fv(furUniforms.mvp, 1, false, mvp, 0)
            glUniformMatrix4fv(furUniforms.model, 1, false, model, 0)
            glUniform1f(furUniforms.length, length)
            glUniform1f(furUniforms.shells, shells.toFloat())
            glUniform1f(furUniforms.furry, if (length > 0) 1f else 0f)
            glUniform1f(furUniforms.dense, dense)
            glUniform1f(furUniforms.gloss, gloss)
            colour(furUniforms.main, main)
            mesh.draw(shells)
        }

        private fun face(c: Critter) {
            glUseProgram(face.id)
            glDepthMask(false)
            Turns.multiply(mvp, view, pose)
            glUniformMatrix4fv(faceUniforms.mvp, 1, false, mvp, 0)
            glUniform4f(faceUniforms.lid, c.openLeft.now, c.openRight.now, c.tilt.now, c.lower.now)
            glUniform4f(faceUniforms.look, c.lookX.now, c.lookY.now, c.pupil.now, c.kind.toFloat())
            glUniform4f(faceUniforms.mouth, c.mouthWide.now, c.mouthOpen.now, c.smile.now, c.round.now)
            glUniform4f(faceUniforms.brow, c.browUp.now, c.browTilt.now, c.brow.now, c.blush.now)
            glUniform1f(faceUniforms.time, c.time)
            glUniform1f(faceUniforms.wink, if (c.wink) 1f else 0f)
            colour(faceUniforms.iris, c.look.accent, 0.72f)
            colour(faceUniforms.browColour, c.look.fur, 0.38f)
            features.draw()
            glDepthMask(true)
        }

        private fun colour(at: Int, colour: Int, by: Float = 1f) =
            glUniform3f(at, Color.red(colour) / 255f * by, Color.green(colour) / 255f * by, Color.blue(colour) / 255f * by)

        // Flat pictures

        private fun flat(kind: Float, x: Float, y: Float, size: Float, turn: Float, tint: Int, alpha: Float, cell: Int = 0) {
            glUniform4f(flatUniforms.box, x / width * 2 - 1, 1 - y / height * 2, size * 2 / width, size * 2 / height)
            glUniform4f(flatUniforms.cell, cell / CELLS.toFloat(), 0f, 1f / CELLS, 1f)
            glUniform1f(flatUniforms.turn, turn)
            glUniform4f(flatUniforms.tint, Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f, alpha)
            glUniform4f(flatUniforms.edge, kind, 0f, 0f, 0f)
            square.draw()
        }

        private fun pictures(c: Critter, spot: Spot) {
            glBindTexture(GL_TEXTURE_2D, pictures)
            glUniform1i(flatUniforms.pictures, 0)
            val r = spot.radius
            val t = c.time
            /** Three of [cell] drifting up from a side of the head, one after another. */
            fun drift(cell: Int, tint: Int, side: Float, size: Float, rate: Float, spread: Float) {
                for (i in 0..2) {
                    val at = (t * rate + i / 3f) % 1f
                    val px = spot.x + r * (side + spread * sin(i * 2.1f) + 0.10f * sin(at * 7 + i))
                    flat(PICTURE, px, spot.y - r * (0.55f + 0.85f * at), r * size * (0.6f + 0.5f * at), 0.25f * sin(at * 6 + i), tint, sin(at * PI.toFloat()), cell)
                }
            }
            when (c.shown) {
                Mood.ASLEEP -> drift(ZED, 0xFFBFD0FF.toInt(), 0.78f, 0.15f, 0.28f, 0.1f)
                Mood.LOVE -> drift(HEART, 0xFFFF6B8B.toInt(), 0f, 0.15f, 0.55f, 0.95f)
                Mood.HAPPY -> {
                    val progress = c.since * 1.1f
                    if (progress < 1f) for (i in 0..6) {
                        val at = progress.coerceAtLeast(0f)
                        val angle = i * 0.9f + 0.3f
                        flat(PICTURE, spot.x + r * (0.9f + 0.7f * at) * cos(angle), spot.y - r * (0.7f + 0.8f * at) * sin(angle), r * 0.13f, at * 3 + i, if (i % 2 == 0) 0xFFFFD35A.toInt() else c.look.accent, 1 - at * at, STAR)
                    }
                }
                Mood.THINKING -> for (i in 0..2) {
                    val beat = max(0f, sin(t * 4.5f - i * 0.8f))
                    flat(PICTURE, spot.x + r * (0.86f + 0.24f * i), spot.y - r * (0.86f + 0.10f * i + 0.09f * beat), r * (0.055f + 0.018f * i), 0f, Color.WHITE, 0.4f + 0.6f * beat, DOT)
                }
                Mood.CONFUSED -> drift(ASK, 0xFFFFC766.toInt(), 0.55f, 0.18f, 0.5f, 0.35f)
                Mood.ALERT -> flat(PICTURE, spot.x + r * 0.98f, spot.y - r * (0.95f + 0.06f * sin(t * 9)), r * 0.24f, 0.2f, 0xFFFF8A5C.toInt(), 1f, BANG)
                Mood.SAD, Mood.WORRIED -> {
                    val at = (t * 0.45f) % 1f
                    flat(PICTURE, spot.x + r * 0.74f, spot.y - r * (0.62f - 0.5f * at), r * 0.11f, 0f, 0xFF8FD0FF.toInt(), sin(at * PI.toFloat()), DROP)
                }
                else -> Unit
            }
        }

        private fun edge(c: Critter) {
            val accent = c.look.accent
            val t = c.time
            when (c.shown) {
                Mood.LISTENING -> rim(accent, 0.45f + 0.55f * c.loud.now, 0.018f + 0.045f * c.loud.now, 0f, 0f)
                Mood.THINKING -> rim(accent, 0.9f, 0.022f, -t * 0.32f, 1f)
                Mood.WORKING -> rim(accent, 0.55f, 0.018f, -t * 0.16f, 1f)
                Mood.ALERT -> rim(0xFFFF8A5C.toInt(), 0.65f + 0.35f * sin(t * 5), 0.026f, 0f, 0f)
                Mood.ASKING -> if (c.since < 5) rim(0xFFFFB84D.toInt(), (0.5f + 0.4f * sin(t * 3.4f)) * (1 - c.since / 5), 0.022f, 0f, 0f)
                Mood.EAGER -> rim(accent, 0.6f, 0.018f, 0f, 0f)
                else -> Unit
            }
        }

        private fun rim(tint: Int, alpha: Float, wide: Float, turn: Float, sweep: Float) {
            glUniform4f(flatUniforms.box, 0f, 0f, 1f, 1f)
            glUniform1f(flatUniforms.turn, 0f)
            glUniform4f(flatUniforms.tint, Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f, alpha * edge)
            glUniform4f(flatUniforms.edge, RIM, turn, wide, sweep)
            square.draw()
        }

        // Clothes

        private fun dress(outfit: Outfit): List<Part> {
            val parts = ArrayList<Part>()
            fun add(mesh: Mesh, colour: Long, x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float, rx: Float = 0f, ry: Float = 0f, rz: Float = 0f, gloss: Float = 0.15f, fur: Float = 0f) {
                val m = FloatArray(16)
                Turns.reset(m)
                Turns.move(m, x, y, z)
                Turns.turnZ(m, rz)
                Turns.turnY(m, ry)
                Turns.turnX(m, rx)
                Turns.scale(m, sx, sy, sz)
                parts += Part(mesh, m, colour.toInt(), gloss, fur)
            }
            when (outfit) {
                Outfit.TIE -> {
                    add(box, 0xFFD8434E, 0f, -0.52f, 1.10f, 0.085f, 0.07f, 0.06f, rx = 25f)
                    add(cone, 0xFFD8434E, 0f, -0.98f, 0.98f, 0.13f, 0.44f, 0.05f, rx = 22f)
                }
                Outfit.DETECTIVE -> {
                    add(ball, 0xFF9A7146, 0f, 0.80f, 0.08f, 0.66f, 0.42f, 0.62f, fur = 0.03f)
                    add(ball, 0xFF7C5936, 0f, 0.78f, 0.62f, 0.46f, 0.05f, 0.30f, rx = 14f)
                    add(ball, 0xFF7C5936, 0f, 1.22f, 0.08f, 0.09f, 0.06f, 0.09f)
                }
                Outfit.HARD_HAT -> {
                    add(ball, 0xFFFFC52E, 0f, 0.80f, 0.10f, 0.68f, 0.46f, 0.66f, gloss = 0.6f)
                    add(ball, 0xFFF2B21B, 0f, 0.80f, 0.34f, 0.74f, 0.05f, 0.66f, rx = 8f, gloss = 0.5f)
                    add(ball, 0xFFFFD65C, 0f, 0.90f, 0.10f, 0.10f, 0.40f, 0.62f, gloss = 0.6f)
                }
                Outfit.REVIEWER -> {
                    for (side in SIDES) add(ring, 0xFF2B2F3D, side * 0.42f, 0.03f, 1.12f, 0.285f, 0.285f, 0.20f, ry = side * 20f, gloss = 0.7f)
                    add(box, 0xFF2B2F3D, 0f, 0.06f, 1.21f, 0.12f, 0.022f, 0.022f, gloss = 0.5f)
                }
                Outfit.NIGHT_SHIFT -> {
                    add(cone, 0xFF5C6BC8, 0.02f, 0.66f, 0.06f, 0.64f, 0.88f, 0.62f, rz = -20f, fur = 0.03f)
                    add(ring, 0xFFF4F1FF, 0f, 0.76f, 0.08f, 0.60f, 0.60f, 0.62f, rx = 90f, fur = 0.05f)
                    add(ball, 0xFFF4F1FF, 0.36f, 1.42f, 0.08f, 0.13f, 0.13f, 0.13f, fur = 0.07f)
                }
                Outfit.ARTIST -> {
                    add(ball, 0xFFD5485B, -0.14f, 0.96f, 0.12f, 0.70f, 0.20f, 0.62f, rz = 14f, fur = 0.03f)
                    add(ball, 0xFFD5485B, -0.18f, 1.18f, 0.12f, 0.05f, 0.09f, 0.05f)
                }
                Outfit.SCIENTIST -> {
                    for (side in SIDES) {
                        add(ring, 0xFF4B5568, side * 0.25f, 0.68f, 0.88f, 0.215f, 0.215f, 0.32f, rx = -38f, ry = side * 10f, gloss = 0.6f)
                        add(ball, 0xFF8FE3FF, side * 0.25f, 0.68f, 0.87f, 0.19f, 0.19f, 0.06f, rx = -38f, ry = side * 10f, gloss = 1f)
                    }
                }
                Outfit.PARTY -> {
                    add(cone, 0xFFFF6FA5, -0.06f, 0.80f, 0.14f, 0.36f, 0.76f, 0.36f, rz = 9f, gloss = 0.3f)
                    add(ring, 0xFFFFE066, -0.10f, 1.02f, 0.14f, 0.265f, 0.265f, 0.30f, rx = 90f, gloss = 0.3f)
                    add(ring, 0xFF6BE0D2, -0.135f, 1.24f, 0.14f, 0.165f, 0.165f, 0.24f, rx = 90f, gloss = 0.3f)
                    add(ball, 0xFFFFE066, -0.18f, 1.56f, 0.14f, 0.10f, 0.10f, 0.10f, fur = 0.09f)
                }
                Outfit.SECURITY -> {
                    add(ball, 0xFF2F3E66, 0f, 0.86f, 0.08f, 0.68f, 0.30f, 0.62f)
                    add(ball, 0xFF1D2740, 0f, 0.74f, 0.66f, 0.46f, 0.045f, 0.26f, rx = 20f, gloss = 0.8f)
                    add(ball, 0xFFFFD35A, 0f, 0.93f, 0.66f, 0.10f, 0.11f, 0.04f, rx = -30f, gloss = 0.9f)
                }
                Outfit.BOW -> {
                    for (side in SIDES) add(ball, 0xFFFF7FA8, -0.46f + side * 0.17f, 0.88f, 0.52f, 0.19f, 0.135f, 0.09f, rx = -20f, rz = 22f + side * 24f, gloss = 0.25f)
                    add(ball, 0xFFFF5C8F, -0.46f, 0.88f, 0.58f, 0.075f, 0.085f, 0.08f, gloss = 0.3f)
                }
                Outfit.SPROUT -> {
                    add(ball, 0xFF5FA84C, -0.10f, 1.20f, 0.18f, 0.035f, 0.22f, 0.035f, rz = 6f)
                    add(ball, 0xFF7ED05F, -0.31f, 1.46f, 0.20f, 0.23f, 0.10f, 0.05f, rz = -28f, rx = 25f, gloss = 0.35f)
                    add(ball, 0xFF8EDB6B, 0.06f, 1.47f, 0.20f, 0.20f, 0.09f, 0.05f, rz = 32f, rx = 25f, gloss = 0.35f)
                }
                Outfit.FLOWER -> {
                    for (i in 0..4) {
                        val a = i * 1.2566f
                        add(ball, 0xFFFFF4F8, -0.52f + 0.125f * cos(a), 0.82f + 0.125f * sin(a), 0.60f, 0.10f, 0.10f, 0.05f, rx = -20f, ry = -20f)
                    }
                    add(ball, 0xFFFFC93C, -0.52f, 0.82f, 0.64f, 0.075f, 0.075f, 0.06f)
                }
                Outfit.BEANIE -> {
                    add(ball, 0xFFF27F6F, 0f, 0.76f, 0.04f, 0.72f, 0.52f, 0.68f, fur = 0.035f)
                    add(ring, 0xFFFFE9D6, 0f, 0.74f, 0.05f, 0.70f, 0.66f, 0.95f, rx = 90f, fur = 0.05f)
                    add(ball, 0xFFFFE9D6, 0f, 1.34f, 0.04f, 0.17f, 0.17f, 0.17f, fur = 0.11f)
                }
                Outfit.HEADPHONES -> {
                    add(arch, 0xFFF1F3FA, 0f, 0.09f, 0.10f, 1.08f, 1.08f, 0.55f, gloss = 0.5f)
                    for (side in SIDES) {
                        add(ball, 0xFFF1F3FA, side * 1.08f, 0.20f, 0.22f, 0.15f, 0.29f, 0.29f, gloss = 0.5f)
                        add(ball, 0xFFFF8FB1, side * 1.20f, 0.20f, 0.25f, 0.07f, 0.18f, 0.18f, gloss = 0.6f)
                    }
                }
                Outfit.NONE -> Unit
            }
            return parts
        }

        // Textures

        private fun texture(bitmap: Bitmap?, wrap: Int): Int {
            if (bitmap == null) return 0
            val id = IntArray(1)
            glGenTextures(1, id, 0)
            glBindTexture(GL_TEXTURE_2D, id[0])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_NEAREST)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
            glGenerateMipmap(GL_TEXTURE_2D)
            bitmap.recycle()
            return id[0]
        }

        /** Four plain numbers a pixel, not a colour, so they must be read as they are. See tools/fur-texture.py. */
        private fun strands(): Bitmap? =
            BitmapFactory.decodeResource(resources, R.drawable.strands, BitmapFactory.Options().apply { inPremultiplied = false })

        private fun pictures(): Bitmap {
            val s = 64f
            val bitmap = Bitmap.createBitmap((s * CELLS).toInt(), s.toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 58f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create("sans-serif-rounded", Typeface.BOLD)
            }
            for ((cell, word) in mapOf(ZED to "z", ASK to "?", BANG to "!")) canvas.drawText(word, s * (cell + 0.5f), 52f, paint)
            canvas.drawCircle(s * (DOT + 0.5f), 32f, 28f, paint)
            fun shape(cell: Int, draw: Path.() -> Unit) {
                val path = Path().apply(draw)
                path.offset(s * cell, 0f)
                canvas.drawPath(path, paint)
            }
            shape(HEART) {
                moveTo(32f, 58f)
                cubicTo(-10f, 30f, 8f, -2f, 32f, 18f)
                cubicTo(56f, -2f, 74f, 30f, 32f, 58f)
            }
            shape(DROP) {
                moveTo(32f, 4f)
                cubicTo(40f, 22f, 52f, 30f, 52f, 42f)
                cubicTo(52f, 64f, 12f, 64f, 12f, 42f)
                cubicTo(12f, 30f, 24f, 22f, 32f, 4f)
            }
            shape(STAR) {
                for (i in 0 until 8) {
                    val r = if (i % 2 == 0) 30f else 11f
                    val a = i * PI.toFloat() / 4
                    if (i == 0) moveTo(32 + r, 32f) else lineTo(32 + r * cos(a), 32 + r * sin(a))
                }
                close()
            }
            return bitmap
        }
    }

    private companion object {
        const val DISTANCE = 6.5f
        const val POWER_SAVE_FPS = 10
        val DEPTH = intArrayOf(GL_DEPTH)
        const val FUR = 0.17f
        const val SMALL = 70f
        val SIDES = floatArrayOf(-1f, 1f)
        const val GLOW = 0f
        const val PICTURE = 1f
        const val RIM = 2f
        const val HEART = 0
        const val STAR = 1
        const val ZED = 2
        const val ASK = 3
        const val BANG = 4
        const val DOT = 5
        const val DROP = 6
        const val CELLS = 8
    }
}

/** Returns true when leaving power-save mode while ticking should reschedule a frame immediately. */
internal fun shouldRescheduleOnPowerSaveChange(powerSave: Boolean, shouldTick: Boolean): Boolean =
    !powerSave && shouldTick

/** Returns true when [spot] intersects the visible horizontal bounds of a stage of width [width]. */
internal fun isSpotVisible(spot: Spot, width: Float): Boolean =
    width > 0f && spot.x > -spot.radius * 1.6f && spot.x < width + spot.radius * 1.6f

/** Highest needed frame rate among visible spots, or null if none are visible. */
internal fun computeRawPace(spots: List<Spot>, width: Float, smallRadius: Float = 70f): Int? =
    spots.asSequence()
        .filter { isSpotVisible(it, width) }
        .maxOfOrNull {
            val p = it.critter.pace
            if (it.radius < smallRadius) minOf(if (p >= 24) 15 else 10, p) else p
        }
