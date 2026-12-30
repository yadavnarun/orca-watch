package dev.orcawatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoMathTest {
    @Test
    fun sampleSizeGuardsNonPositiveAndDoublesSafely() {
        assertEquals(1, Photo.sampleSize(0, 100, 400))
        assertEquals(1, Photo.sampleSize(100, -1, 400))
        assertEquals(1, Photo.sampleSize(100, 100, 0))
        assertEquals(1, Photo.sampleSize(100, 100, -5))

        assertEquals(1, Photo.sampleSize(1200, 800, 400))
        assertEquals(2, Photo.sampleSize(1201, 800, 400))
        assertEquals(4, Photo.sampleSize(4800, 1000, 400))
        assertEquals(4, Photo.sampleSize(4801, 1000, 400))
        assertEquals(1 shl 16, Photo.sampleSize(Int.MAX_VALUE, Int.MAX_VALUE, 1))
        assertEquals(1, Photo.sampleSize(1000, 1000, Int.MAX_VALUE))
    }

    @Test
    fun sampleSizeEnforcesMaxDecodedPixelsForExtremeRatiosAndAbsurdDimensions() {
        assertEquals(32_768, Photo.MAX_IMAGE_DIMENSION)
        assertEquals(2_000_000L, Photo.MAX_DECODED_PIXELS)

        // 20_000 x 1_000 fits screen limit 30_000, so MAX_DECODED_PIXELS forces sample = 4 (5_000 x 250 = 1.25M).
        val wideSample = Photo.sampleSize(20_000, 1_000, 10_000)
        assertEquals(4, wideSample)
        assertEquals(4, Photo.sampleSize(1_000, 20_000, 10_000))
        val sampledWidePixels = ((20_000L + wideSample - 1L) / wideSample) * ((1_000L + wideSample - 1L) / wideSample)
        assertTrue(sampledWidePixels <= Photo.MAX_DECODED_PIXELS)

        // 32_768 x 32_768 with huge screen limit forces sample = 32 (1024 x 1024 = 1_048_576 <= 2M).
        assertEquals(32, Photo.sampleSize(32_768, 32_768, 32_768))

        // Absurd dimensions cap at 1 shl 16 without overflow or throwing.
        assertEquals(1 shl 16, Photo.sampleSize(1_000_000_000, 1_000_000_000, 1_000_000_000))
        assertEquals(1 shl 16, Photo.sampleSize(1_000_000_000, 1_000_000_000, 400))
    }

    @Test
    fun fitPlacementCentersAndGuardsInvalidDimensions() {
        assertNull(Photo.fitPlacement(0, 400, 100, 100))
        assertNull(Photo.fitPlacement(400, -1, 100, 100))
        assertNull(Photo.fitPlacement(400, 400, 0, 100))
        assertNull(Photo.fitPlacement(400, 400, 100, 0))

        assertEquals(Photo.Placement(0f, 100f, 0.5f), Photo.fitPlacement(400, 400, 800, 400))
        assertEquals(Photo.Placement(100f, 0f, 0.5f), Photo.fitPlacement(400, 400, 400, 800))
        assertEquals(Photo.Placement(0f, 0f, 1f), Photo.fitPlacement(400, 300, 400, 300))
        assertEquals(Photo.Placement(100f, 0f, 2f), Photo.fitPlacement(400, 400, 100, 200))
    }

    @Test
    fun zoomPlacementZoomsKeepsTapClampsAndGuardsInvalidInputs() {
        val unit = Photo.Placement(0f, 0f, 1f)
        assertNull(Photo.zoomPlacement(0, 400, 400, 400, unit, 200f, 200f))
        assertNull(Photo.zoomPlacement(400, 400, 0, 400, unit, 200f, 200f))
        assertNull(Photo.zoomPlacement(400, 400, 400, 400, Photo.Placement(0f, 0f, 0f), 200f, 200f))
        assertNull(Photo.zoomPlacement(400, 400, 400, 400, Photo.Placement(0f, 0f, -1f), 200f, 200f))
        assertNull(Photo.zoomPlacement(400, 400, 400, 400, Photo.Placement(0f, 0f, Float.NaN), 200f, 200f))
        assertNull(Photo.zoomPlacement(400, 400, 400, 400, Photo.Placement(Float.POSITIVE_INFINITY, 0f, 1f), 200f, 200f))
        assertNull(Photo.zoomPlacement(400, 400, 400, 400, unit, Float.NaN, 200f))
        assertNull(Photo.zoomPlacement(400, 400, 400, 400, unit, 200f, Float.NEGATIVE_INFINITY))
        assertNull(Photo.zoomPlacement(400, 400, 400, 400, Photo.Placement(0f, 0f, Float.MAX_VALUE), 200f, 200f))

        // Center tap zooms 3x
        assertEquals(Photo.Placement(-400f, -400f, 3f), Photo.zoomPlacement(400, 400, 400, 400, unit, 200f, 200f))

        // Off-center tap keeps tapped bitmap point under the finger
        assertEquals(Photo.Placement(-500f, -440f, 3f), Photo.zoomPlacement(400, 400, 400, 400, unit, 250f, 220f))

        // Clamped when zoomed offset would move past the midpoint
        assertEquals(Photo.Placement(200f, 200f, 3f), Photo.zoomPlacement(400, 400, 400, 400, Photo.Placement(100f, 100f, 1f), 0f, 0f))

        // Narrow image zooms up to fill width, capped at MAX_ZOOM (8f)
        assertEquals(4f, Photo.zoomPlacement(400, 400, 100, 400, Photo.Placement(150f, 0f, 1f), 200f, 200f)!!.size, 1e-5f)
        assertEquals(8f, Photo.zoomPlacement(400, 400, 40, 400, Photo.Placement(180f, 0f, 1f), 200f, 200f)!!.size, 1e-5f)
    }

    @Test
    fun clampOffsetHandlesRangeAndNonFiniteOrEmptyInputs() {
        assertEquals(-100f, Photo.clampOffset(-100f, 400, 100, 6f), 0f)
        assertEquals(-400f, Photo.clampOffset(-999f, 400, 100, 6f), 0f)
        assertEquals(200f, Photo.clampOffset(999f, 400, 100, 6f), 0f)
        assertEquals(200f, Photo.clampOffset(Float.NaN, 400, 100, 6f), 0f)
        assertEquals(200f, Photo.clampOffset(Float.POSITIVE_INFINITY, 400, 100, 6f), 0f)
        assertEquals(200f, Photo.clampOffset(Float.NEGATIVE_INFINITY, 400, 100, 6f), 0f)
        assertEquals(200f, Photo.clampOffset(0f, 400, 100, Float.NaN), 0f)
        assertEquals(200f, Photo.clampOffset(0f, 400, 100, Float.POSITIVE_INFINITY), 0f)
        assertEquals(200f, Photo.clampOffset(0f, 400, 1000, Float.MAX_VALUE), 0f)
        assertEquals(200f, Photo.clampOffset(0f, 400, 100, -1f), 0f)
        assertEquals(200f, Photo.clampOffset(0f, 400, 100, 0f), 0f)
    }

    @Test
    fun exifTransformMapsOrientations() {
        assertNull(Photo.exifTransform(-1))
        assertNull(Photo.exifTransform(0))
        assertNull(Photo.exifTransform(1))
        assertNull(Photo.exifTransform(9))
        assertEquals(Photo.Transform(0f, true), Photo.exifTransform(2))
        assertEquals(Photo.Transform(180f, false), Photo.exifTransform(3))
        assertEquals(Photo.Transform(180f, true), Photo.exifTransform(4))
        assertEquals(Photo.Transform(90f, true), Photo.exifTransform(5))
        assertEquals(Photo.Transform(90f, false), Photo.exifTransform(6))
        assertEquals(Photo.Transform(270f, true), Photo.exifTransform(7))
        assertEquals(Photo.Transform(270f, false), Photo.exifTransform(8))
    }

    @Test
    fun jpegExifOrientationHandlesMissingAndNonJpegInputs() {
        assertEquals(1, Photo.jpegExifOrientation(byteArrayOf()))
        assertEquals(1, Photo.jpegExifOrientation(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertEquals(1, Photo.jpegExifOrientation(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertEquals(
            1,
            Photo.jpegExifOrientation(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            ),
        )
        assertEquals(1, Photo.jpegExifOrientation(jpeg()))
        val app0 = segment(0xE0, "JFIF\u0000\u0001\u0002\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.US_ASCII))
        assertEquals(1, Photo.jpegExifOrientation(jpeg(app0)))
    }

    @Test
    fun jpegExifOrientationParsesLittleAndBigEndianOrientations() {
        for (le in listOf(true, false)) {
            for (orientation in 1..8) {
                val exif = exifSegment(tiffBytes(le, entries = listOf(orientationEntry(orientation, le))))
                assertEquals("le=$le orientation=$orientation", orientation, Photo.jpegExifOrientation(jpeg(exif)))
            }
            val withOtherTags = exifSegment(
                tiffBytes(
                    le,
                    entries = listOf(
                        ifdEntry(0x0100, 4, 1L, u32Bytes(640L, le), le),
                        ifdEntry(0x0101, 4, 1L, u32Bytes(480L, le), le),
                        orientationEntry(6, le),
                    ),
                ),
            )
            assertEquals("le=$le after other tags", 6, Photo.jpegExifOrientation(jpeg(withOtherTags)))

            val missingOrientation = exifSegment(
                tiffBytes(le, entries = listOf(ifdEntry(0x0100, 4, 1L, u32Bytes(640L, le), le))),
            )
            assertEquals("le=$le missing tag", 1, Photo.jpegExifOrientation(jpeg(missingOrientation)))
        }
    }

    @Test
    fun jpegExifOrientationSkipsNonExifApp1FillBytesAndStandaloneMarkers() {
        val exif = exifSegment(tiffBytes(le = false, entries = listOf(orientationEntry(6, le = false))))
        val xmp = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>".toByteArray(Charsets.US_ASCII))
        val tinyApp1 = segment(0xE1, byteArrayOf(0x01, 0x02, 0x03, 0x04))
        assertEquals(6, Photo.jpegExifOrientation(jpeg(xmp, tinyApp1, exif)))

        val fillBytes = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        assertEquals(6, Photo.jpegExifOrientation(jpeg(fillBytes, exif)))

        for (marker in listOf(0x01) + (0xD0..0xD7).toList()) {
            val standalone = byteArrayOf(0xFF.toByte(), marker.toByte())
            assertEquals("marker=0x${marker.toString(16)}", 6, Photo.jpegExifOrientation(jpeg(standalone, exif)))
        }

        for (stopMarker in listOf(0xD9, 0xDA, 0x00, 0xD8)) {
            val stop = byteArrayOf(0xFF.toByte(), stopMarker.toByte())
            assertEquals("stop=0x${stopMarker.toString(16)}", 1, Photo.jpegExifOrientation(jpeg(stop, exif)))
        }
    }

    @Test
    fun jpegExifOrientationRejectsMalformedHeadersOffsetsAndEntries() {
        val badMarkerPrefix = jpeg(byteArrayOf(0x00, 0xE1.toByte(), 0x00, 0x10))
        assertEquals(1, Photo.jpegExifOrientation(badMarkerPrefix))

        val trailingFill = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xFF.toByte())
        assertEquals(1, Photo.jpegExifOrientation(trailingFill))

        val segLen0 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00, 0x00)
        assertEquals(1, Photo.jpegExifOrientation(segLen0))

        val segLen1 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00, 0x01)
        assertEquals(1, Photo.jpegExifOrientation(segLen1))

        val segPastEof = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x00, 0x20, 0x45, 0x78)
        assertEquals(1, Photo.jpegExifOrientation(segPastEof))

        for (le in listOf(true, false)) {
            for (badOffset in listOf(0L, 4L, 0xFFFF_FFFFL, 21L)) {
                val tiff = tiffBytes(le, ifd0Offset = badOffset, entries = listOf(orientationEntry(6, le)))
                assertEquals("le=$le offset=$badOffset", 1, Photo.jpegExifOrientation(jpeg(exifSegment(tiff))))
            }

            val truncatedIfd0 = tiffBytes(le, entryCount = 65535, entries = emptyList())
            assertEquals("le=$le huge entryCount", 1, Photo.jpegExifOrientation(jpeg(exifSegment(truncatedIfd0))))

            val wrongType = tiffBytes(le, entries = listOf(orientationEntry(6, le, type = 4)))
            assertEquals("le=$le wrong type", 1, Photo.jpegExifOrientation(jpeg(exifSegment(wrongType))))

            val wrongCountZero = tiffBytes(le, entries = listOf(orientationEntry(6, le, count = 0L)))
            assertEquals("le=$le count 0", 1, Photo.jpegExifOrientation(jpeg(exifSegment(wrongCountZero))))

            val wrongCountTwo = tiffBytes(le, entries = listOf(orientationEntry(6, le, count = 2L)))
            assertEquals("le=$le count 2", 1, Photo.jpegExifOrientation(jpeg(exifSegment(wrongCountTwo))))

            for (badValue in listOf(0, 9, 65535)) {
                val outOfRange = tiffBytes(le, entries = listOf(orientationEntry(badValue, le)))
                assertEquals("le=$le value=$badValue", 1, Photo.jpegExifOrientation(jpeg(exifSegment(outOfRange))))
            }

            for (badMagic in listOf(0x0000, 0x002B, 0x2A00)) {
                val wrongMagic = tiffBytes(le, magic = badMagic, entries = listOf(orientationEntry(6, le)))
                assertEquals("le=$le magic=0x${badMagic.toString(16)}", 1, Photo.jpegExifOrientation(jpeg(exifSegment(wrongMagic))))
            }
        }

        val badByteOrder = tiffBytes(le = false, entries = listOf(orientationEntry(6, le = false))).apply {
            this[0] = 'I'.code.toByte()
            this[1] = 'M'.code.toByte()
        }
        assertEquals(1, Photo.jpegExifOrientation(jpeg(exifSegment(badByteOrder))))
    }

    private fun u16Bytes(value: Int, le: Boolean): ByteArray = if (le) {
        byteArrayOf((value and 0xFF).toByte(), ((value ushr 8) and 0xFF).toByte())
    } else {
        byteArrayOf(((value ushr 8) and 0xFF).toByte(), (value and 0xFF).toByte())
    }

    private fun u32Bytes(value: Long, le: Boolean): ByteArray = if (le) {
        byteArrayOf(
            (value and 0xFFL).toByte(),
            ((value ushr 8) and 0xFFL).toByte(),
            ((value ushr 16) and 0xFFL).toByte(),
            ((value ushr 24) and 0xFFL).toByte(),
        )
    } else {
        byteArrayOf(
            ((value ushr 24) and 0xFFL).toByte(),
            ((value ushr 16) and 0xFFL).toByte(),
            ((value ushr 8) and 0xFFL).toByte(),
            (value and 0xFFL).toByte(),
        )
    }

    private fun segment(marker: Int, payload: ByteArray): ByteArray =
        byteArrayOf(0xFF.toByte(), marker.toByte()) + u16Bytes(payload.size + 2, le = false) + payload

    private fun exifSegment(tiff: ByteArray): ByteArray =
        segment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff)

    private fun ifdEntry(tag: Int, type: Int, count: Long, valueBytes: ByteArray, le: Boolean): ByteArray =
        u16Bytes(tag, le) + u16Bytes(type, le) + u32Bytes(count, le) + valueBytes

    private fun orientationEntry(orientation: Int, le: Boolean, type: Int = 3, count: Long = 1L): ByteArray =
        ifdEntry(0x0112, type, count, u16Bytes(orientation, le) + byteArrayOf(0, 0), le)

    private fun tiffBytes(
        le: Boolean,
        magic: Int = 0x002A,
        ifd0Offset: Long = 8L,
        entryCount: Int? = null,
        entries: List<ByteArray> = emptyList(),
    ): ByteArray {
        val header = if (le) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4D, 0x4D)
        var out = header + u16Bytes(magic, le) + u32Bytes(ifd0Offset, le) + u16Bytes(entryCount ?: entries.size, le)
        for (entry in entries) out += entry
        return out
    }

    private fun jpeg(vararg chunks: ByteArray): ByteArray {
        var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        for (chunk in chunks) out += chunk
        return out + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }
}
