package dev.videosub.ocr

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The fingerprint against four captions cut from the person's own video, rather than against synthetic
 * glyphs.
 *
 * It answers the two questions a synthetic test cannot: do two *real* captions from this video sit far
 * enough apart to be told apart, and does the fingerprint survive the damage that a real frame suffers
 * between one sample and the next — JPEG re-encoding, a shift of a pixel or two, a different background
 * behind the same glyphs.
 *
 * The crops are the ones the engine regression test already asserts on, so a failure here cannot be
 * blamed on a bad crop.
 */
class FingerprintRealCropTest {

    private fun cropOf(name: String): RgbImage {
        val stream = FingerprintRealCropTest::class.java.getResourceAsStream("/crops/$name.png")
            ?: error("missing test crop $name")
        val img = stream.use { ImageIO.read(it) }
        val pixels = IntArray(img.width * img.height)
        img.getRGB(0, 0, img.width, img.height, pixels, 0, img.width)
        return RgbImage(img.width, img.height, pixels)
    }

    private val crops = listOf("c0000", "c0005", "c0016", "c0021")

    @Test
    fun `real captions from the video are far apart`() {
        val masks = crops.associateWith { TextFingerprint.maskOf(cropOf(it)) }
        for (a in crops) {
            for (b in crops) {
                if (a >= b) continue
                val distance = TextFingerprint.distance(masks.getValue(a), masks.getValue(b))
                println("DIST $a/$b = $distance")
                assertTrue(
                    distance >= TextFingerprint.DEFAULT_THRESHOLD,
                    "$a and $b scored $distance, under the threshold - the gate would skip a real caption",
                )
            }
        }
    }

    @Test
    fun `a caption is still the same caption after a lossy re-encode`() {
        // Every sampled frame is decoded and re-encoded by the pipeline; JPEG noise must not move the
        // mask across the threshold.
        for (name in crops) {
            val original = cropOf(name)
            val recompressed = jpegRoundTrip(original, quality = 0.55f)
            val distance = TextFingerprint.distance(
                TextFingerprint.maskOf(original),
                TextFingerprint.maskOf(recompressed),
            )
            println("JPEG $name = $distance")
            assertTrue(distance < TextFingerprint.DEFAULT_THRESHOLD, "$name scored $distance after re-encoding")
        }
    }

    @Test
    fun `a one-pixel box shift needs the tolerance to stay under the threshold`() {
        // On real captions a single pixel of movement scores 0.28-0.34 with exact comparison and lands
        // under the threshold with one pixel of slack. Both halves are asserted because both are the
        // reason FrameGate carries a tolerance.
        for (name in crops) {
            val original = TextFingerprint.maskOf(cropOf(name))
            val shifted = TextFingerprint.maskOf(shift(cropOf(name), dx = 1, dy = 1))
            val exact = TextFingerprint.distance(original, shifted)
            val slacked = TextFingerprint.distance(original, shifted, tolerance = 1)
            println("SHIFT $name = exact $exact, tolerance 1 = $slacked")
            assertTrue(exact > TextFingerprint.DEFAULT_THRESHOLD, "$name scored $exact exactly")
            assertTrue(slacked < TextFingerprint.DEFAULT_THRESHOLD, "$name scored $slacked with slack")
        }
    }

    @Test
    fun `a real caption crop is not blank and its background is worth dimming`() {
        for (name in crops) {
            val crop = cropOf(name)
            val mask = TextFingerprint.maskOf(crop)
            println("MASK $name = ${mask.activePixels}/${mask.bits.size} px, blank=${BlankRegion.isBlank(crop)}")
            assertTrue(mask.activePixels > 100, "$name has ${mask.activePixels} caption pixels")
            val metrics = BlankRegion.metrics(crop)
            assertTrue(!BlankRegion.isBlank(metrics), "$name was called blank")
            val prepared = CropPrep.prepareForOcr(crop)
            assertEquals(crop.width, prepared.width, "a subtitle crop is narrower than the 960 px cap")
            // The glyphs survive the dimming untouched; that is the property the recogniser depends on.
            val after = TextFingerprint.maskOf(prepared)
            assertTrue(after.activePixels >= mask.activePixels * 0.9, "$name kept ${after.activePixels} of ${mask.activePixels}")
        }
    }

    @Test
    fun `the same caption over a different background keeps its fingerprint`() {
        // The mechanism the whole utility exists for: replace everything outside the mask with a
        // different scene and the distance stays near zero, because the mask did not move.
        for (name in crops) {
            val crop = cropOf(name)
            val mask = TextFingerprint.maskOf(crop)
            val repainted = RgbImage(crop.width, crop.height, IntArray(crop.pixels.size) { index ->
                if (mask.bits[index]) crop.pixels[index] else sceneColour(index)
            })
            val distance = TextFingerprint.distance(mask, TextFingerprint.maskOf(repainted))
            assertEquals(0f, distance, "$name changed when only its background did")
        }
    }

    /** A dark, non-caption-coloured scene: no pixel of it can enter the text mask. */
    private fun sceneColour(index: Int): Int {
        val shade = 0x10 + (index * 7) % 0x40
        return (0xFF shl 24) or (shade shl 16) or ((shade / 2) shl 8) or 0x60
    }

    private fun shift(source: RgbImage, dx: Int, dy: Int): RgbImage {
        val pixels = IntArray(source.pixels.size) { index ->
            val x = index % source.width + dx
            val y = index / source.width + dy
            if (x in 0 until source.width && y in 0 until source.height) {
                source.pixels[y * source.width + x]
            } else {
                0xFF000000.toInt()
            }
        }
        return RgbImage(source.width, source.height, pixels)
    }

    private fun jpegRoundTrip(source: RgbImage, quality: Float): RgbImage {
        val image = java.awt.image.BufferedImage(source.width, source.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, source.width, source.height, source.pixels, 0, source.width)
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val params = writer.defaultWriteParam.apply {
            compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT
            compressionQuality = quality
        }
        val bytes = ByteArrayOutputStream().also { out ->
            ImageIO.createImageOutputStream(out).use { stream ->
                writer.output = stream
                writer.write(null, javax.imageio.IIOImage(image, null, null), params)
            }
        }.toByteArray()
        writer.dispose()
        val decoded = ImageIO.read(ByteArrayInputStream(bytes))
        val pixels = IntArray(decoded.width * decoded.height)
        decoded.getRGB(0, 0, decoded.width, decoded.height, pixels, 0, decoded.width)
        return RgbImage(decoded.width, decoded.height, pixels)
    }
}
