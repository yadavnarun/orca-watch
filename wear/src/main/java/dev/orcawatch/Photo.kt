package dev.orcawatch

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

/** A picture to look into: whole at first, a tap brings that spot closer, and a finger then moves it about. */
@SuppressLint("ViewConstructor")
class Photo(context: Context, private val bitmap: Bitmap) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val place = Matrix()
    private var close = false
    private var x = 0f
    private var y = 0f
    private var size = 1f
    private var baseLabel: String? = null

    init {
        isClickable = true
        updateDescription()
    }

    override fun setContentDescription(contentDescription: CharSequence?) {
        val raw = contentDescription?.toString()?.trim().orEmpty()
        val stripped = raw
            .removeSuffix(". Zoomed in. Tap to zoom out.")
            .removeSuffix(". Tap to zoom out.")
            .removeSuffix(". Tap to look closer.")
            .trim()
        baseLabel = stripped.ifEmpty { null }
        super.setContentDescription(zoomDescription())
    }

    private fun zoomDescription(): String {
        val base = baseLabel?.takeIf { it.isNotEmpty() } ?: "Picture"
        return if (close) "$base. Zoomed in. Tap to zoom out." else "$base. Tap to look closer."
    }

    private fun updateDescription() {
        super.setContentDescription(zoomDescription())
    }

    private fun zoomAt(tapX: Float, tapY: Float) {
        val zoomed = zoomPlacement(width, height, bitmap.width, bitmap.height, Placement(x, y, size), tapX, tapY) ?: return
        x = zoomed.x
        y = zoomed.y
        size = zoomed.size
        close = true
        updateDescription()
        invalidate()
    }

    private fun hasSize(): Boolean = !bitmap.isRecycled && width > 0 && height > 0 && bitmap.width > 0 && bitmap.height > 0

    private val touches = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true

        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (!hasSize() || !size.isFinite() || size <= 0f) return true
            if (close) {
                fit()
            } else {
                zoomAt(event.x, event.y)
            }
            return true
        }

        override fun onScroll(first: MotionEvent?, now: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!close || !hasSize() || !size.isFinite() || size <= 0f || !dx.isFinite() || !dy.isFinite()) return false
            x -= dx
            y -= dy
            keepIn()
            return true
        }
    })

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = fit()

    private fun fit() {
        if (!hasSize()) return
        val fitted = fitPlacement(width, height, bitmap.width, bitmap.height) ?: return
        close = false
        x = fitted.x
        y = fitted.y
        size = fitted.size
        updateDescription()
        invalidate()
    }

    /** No edge comes further in than the middle, so corners can be brought out of the watch's round ones. */
    private fun keepIn() {
        if (!hasSize() || !size.isFinite() || size <= 0f) return
        x = clampOffset(x, width, bitmap.width, size)
        y = clampOffset(y, height, bitmap.height, size)
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (!hasSize() || !size.isFinite() || size <= 0f) return true
        if (close) {
            fit()
        } else {
            zoomAt(width / 2f, height / 2f)
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Close up, a sideways finger moves the picture; otherwise it goes back as on any page.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && close) parent?.requestDisallowInterceptTouchEvent(true)
        return touches.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        if (!hasSize() || !size.isFinite() || size <= 0f || !x.isFinite() || !y.isFinite()) return
        place.setScale(size, size)
        place.postTranslate(x, y)
        canvas.drawBitmap(bitmap, place, paint)
    }

    internal data class Placement(val x: Float, val y: Float, val size: Float)
    internal data class Transform(val degrees: Float, val flipX: Boolean)

    companion object {
        private const val CLOSER = 3f
        private const val MAX_ZOOM = 8f
        internal const val MAX_IMAGE_DIMENSION = 32_768
        internal const val MAX_DECODED_PIXELS = 2_000_000L

        internal fun sampleSize(outWidth: Int, outHeight: Int, screen: Int): Int {
            if (outWidth <= 0 || outHeight <= 0 || screen <= 0) return 1
            val limit = screen.toLong() * CLOSER.toLong()
            val largest = maxOf(outWidth, outHeight).toLong()
            var sample = 1
            while (sample < (1 shl 16) && (
                    largest / sample > limit ||
                        ((outWidth.toLong() + sample - 1L) / sample) *
                        ((outHeight.toLong() + sample - 1L) / sample) > MAX_DECODED_PIXELS
                    )
            ) {
                sample = sample shl 1
            }
            return sample
        }

        internal fun fitPlacement(viewW: Int, viewH: Int, bmpW: Int, bmpH: Int): Placement? {
            if (viewW <= 0 || viewH <= 0 || bmpW <= 0 || bmpH <= 0) return null
            val size = minOf(viewW / bmpW.toFloat(), viewH / bmpH.toFloat())
            if (!size.isFinite() || size <= 0f) return null
            return Placement(
                x = (viewW - bmpW * size) / 2f,
                y = (viewH - bmpH * size) / 2f,
                size = size,
            )
        }

        internal fun zoomPlacement(
            viewW: Int,
            viewH: Int,
            bmpW: Int,
            bmpH: Int,
            current: Placement,
            tapX: Float,
            tapY: Float,
        ): Placement? {
            if (viewW <= 0 || viewH <= 0 || bmpW <= 0 || bmpH <= 0) return null
            if (!current.size.isFinite() || current.size <= 0f ||
                !current.x.isFinite() || !current.y.isFinite() ||
                !tapX.isFinite() || !tapY.isFinite()
            ) return null
            val by = maxOf(CLOSER, viewW / (bmpW * current.size)).coerceAtMost(MAX_ZOOM)
            val size = current.size * by
            if (!size.isFinite() || size <= 0f) return null
            val x = clampOffset(tapX - (tapX - current.x) * by, viewW, bmpW, size)
            val y = clampOffset(tapY - (tapY - current.y) * by, viewH, bmpH, size)
            return Placement(x, y, size)
        }

        internal fun clampOffset(offset: Float, viewSpan: Int, bmpSpan: Int, size: Float): Float {
            val half = viewSpan / 2f
            val drawn = bmpSpan * size
            if (!drawn.isFinite() || !offset.isFinite()) return half
            val min = half - drawn
            if (min > half) return half
            return offset.coerceIn(min, half)
        }

        internal fun jpegExifOrientation(bytes: ByteArray): Int {
            if (bytes.size < 4 ||
                (bytes[0].toInt() and 0xFF) != 0xFF ||
                (bytes[1].toInt() and 0xFF) != 0xD8
            ) {
                return 1
            }

            fun u16(offset: Int, le: Boolean): Int {
                val b0 = bytes[offset].toInt() and 0xFF
                val b1 = bytes[offset + 1].toInt() and 0xFF
                return if (le) b0 or (b1 shl 8) else (b0 shl 8) or b1
            }

            fun u32(offset: Int, le: Boolean): Long {
                val b0 = bytes[offset].toLong() and 0xFFL
                val b1 = bytes[offset + 1].toLong() and 0xFFL
                val b2 = bytes[offset + 2].toLong() and 0xFFL
                val b3 = bytes[offset + 3].toLong() and 0xFFL
                return if (le) {
                    b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
                } else {
                    (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
                }
            }

            var pos = 2
            while (pos < bytes.size) {
                if ((bytes[pos].toInt() and 0xFF) != 0xFF) return 1
                while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
                if (pos >= bytes.size) return 1
                val marker = bytes[pos++].toInt() and 0xFF
                if (marker == 0xD9 || marker == 0xDA || marker == 0x00 || marker == 0xD8) return 1
                if (marker == 0x01 || marker in 0xD0..0xD7) continue

                if (bytes.size - pos < 2) return 1
                val segLen = u16(pos, false)
                if (segLen < 2) return 1
                val payloadStart = pos + 2
                val payloadLen = segLen - 2
                if (payloadLen > bytes.size - payloadStart) return 1
                val next = payloadStart + payloadLen

                if (marker == 0xE1 && payloadLen >= 14 &&
                    (bytes[payloadStart].toInt() and 0xFF) == 0x45 &&
                    (bytes[payloadStart + 1].toInt() and 0xFF) == 0x78 &&
                    (bytes[payloadStart + 2].toInt() and 0xFF) == 0x69 &&
                    (bytes[payloadStart + 3].toInt() and 0xFF) == 0x66 &&
                    bytes[payloadStart + 4].toInt() == 0 &&
                    bytes[payloadStart + 5].toInt() == 0
                ) {
                    val tiffStart = payloadStart + 6
                    val tiffEnd = next
                    val tiffLen = tiffEnd - tiffStart
                    if (tiffLen < 8) return 1

                    val bo0 = bytes[tiffStart].toInt() and 0xFF
                    val bo1 = bytes[tiffStart + 1].toInt() and 0xFF
                    val le = when {
                        bo0 == 0x49 && bo1 == 0x49 -> true
                        bo0 == 0x4D && bo1 == 0x4D -> false
                        else -> return 1
                    }
                    if (u16(tiffStart + 2, le) != 0x002A) return 1

                    val ifd0Offset = u32(tiffStart + 4, le)
                    if (ifd0Offset < 8L || ifd0Offset > (tiffLen - 2).toLong()) return 1

                    val ifd0 = tiffStart + ifd0Offset.toInt()
                    val entryCount = u16(ifd0, le)
                    var entry = ifd0 + 2
                    for (i in 0 until entryCount) {
                        if (12 > tiffEnd - entry) return 1
                        if (u16(entry, le) == 0x0112) {
                            val type = u16(entry + 2, le)
                            val count = u32(entry + 4, le)
                            if (type != 3 || count != 1L) return 1
                            val value = u16(entry + 8, le)
                            return if (value in 1..8) value else 1
                        }
                        entry += 12
                    }
                    return 1
                }

                pos = next
            }
            return 1
        }

        internal fun exifTransform(orientation: Int): Transform? = when (orientation) {
            2 -> Transform(0f, true)
            3 -> Transform(180f, false)
            4 -> Transform(180f, true)
            5 -> Transform(90f, true)
            6 -> Transform(90f, false)
            7 -> Transform(270f, true)
            8 -> Transform(270f, false)
            else -> null
        }

        /** Null when these are not a picture. No larger than a close look on [screen] needs. */
        fun decode(bytes: ByteArray, screen: Int): Bitmap? {
            if (bytes.isEmpty() || screen <= 0) return null
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: OutOfMemoryError) {
                return null
            }
            if (options.outWidth <= 0 || options.outHeight <= 0 ||
                options.outWidth > MAX_IMAGE_DIMENSION || options.outHeight > MAX_IMAGE_DIMENSION
            ) {
                return null
            }
            options.inJustDecodeBounds = false
            options.inSampleSize = sampleSize(options.outWidth, options.outHeight, screen)
            if (options.outMimeType == "image/jpeg") options.inPreferredConfig = Bitmap.Config.RGB_565
            val decoded = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: OutOfMemoryError) {
                null
            } ?: return null
            val orientation = jpegExifOrientation(bytes)
            val transform = exifTransform(orientation) ?: return decoded
            val matrix = Matrix().apply {
                if (transform.degrees != 0f) postRotate(transform.degrees)
                if (transform.flipX) postScale(-1f, 1f)
            }
            val rotated = try {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, false)
            } catch (_: OutOfMemoryError) {
                return decoded
            }
            if (rotated !== decoded && !decoded.isRecycled) decoded.recycle()
            return rotated
        }
    }
}
