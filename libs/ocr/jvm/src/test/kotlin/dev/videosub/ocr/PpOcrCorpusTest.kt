package dev.videosub.ocr

import dev.videosub.ocr.ort.OrtInference
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * End-to-end engine test on four real crops cut from the person's sample video, with the models
 * that ship in `libs/ocr/models`. This is the test that would have caught a wrong resize convention,
 * a wrong dictionary offset or a broken CTC decode: it asserts the actual strings.
 *
 * The engine is pinned to the bundled tier (`ModelPolicy.FAST`) on purpose. A machine that happens to
 * have the downloaded accurate recogniser in its classpath must not change what this test asserts.
 *
 * The crops are in `jvm/src/test/resources/crops`; each was verified to read identically through
 * this engine, through RapidOCR in Python with the same models, and through the larger PP-OCRv6
 * model set, so an expectation here is not one implementation's opinion.
 */
class PpOcrCorpusTest {

    private fun cropOf(name: String): RgbImage {
        val stream = javaClass.getResourceAsStream("/crops/$name.png")
            ?: error("missing test crop $name")
        val img = stream.use { ImageIO.read(it) }
        val pixels = IntArray(img.width * img.height)
        img.getRGB(0, 0, img.width, img.height, pixels, 0, img.width)
        return RgbImage(img.width, img.height, pixels)
    }

    @Test
    fun `reads chinese subtitle crops correctly`() {
        val engine = PpOcr(ClasspathModelSource(), EngineModels.v6Hybrid, OrtInference.factory(1), policy = ModelPolicy.FAST)
        try {
            val expected = linkedMapOf(
                "c0000" to "你好可以跟着一起旅行吗",
                "c0005" to "全程费用你承担",
                "c0016" to "我男朋友在上厕所",
                "c0021" to "不好意思",
            )
            for ((name, text) in expected) {
                val result = engine.recognize(cropOf(name), Script.CHINESE)
                assertEquals(1, result.lines.size, "$name should be one line")
                assertEquals(text, result.lines[0].text, "$name")
                assertTrue(result.lines[0].confidence > 0.85f, "$name confidence was ${result.lines[0].confidence}")
                assertTrue(result.elapsedMs >= 0, "elapsed must be reported")
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun `detector finds the line and not the background`() {
        val engine = PpOcr(ClasspathModelSource(), EngineModels.v6Hybrid, OrtInference.factory(1), policy = ModelPolicy.FAST)
        try {
            val run = engine.run(cropOf("c0000"), Script.CHINESE)
            assertEquals(1, run.cropCount, "one crop in, one detected line")
            assertTrue(run.detMs > 0, "detector time must be reported")
            assertTrue(run.recMs > 0, "recogniser time must be reported")
            assertTrue(run.totalMs >= run.detMs + run.recMs - 2, "total must cover the stages")
        } finally {
            engine.close()
        }
    }

    @Test
    fun `sessions are built lazily and only once`() {
        var built = 0
        val counting = dev.videosub.ocr.InferenceFactory { bytes ->
            built++
            OrtInference.factory(1).create(bytes)
        }
        val engine = PpOcr(ClasspathModelSource(), EngineModels.v6Hybrid, counting, policy = ModelPolicy.FAST)
        try {
            assertEquals(0, built, "nothing loads before it is used")
            engine.preload(Script.CHINESE)
            val afterPreload = built
            assertTrue(afterPreload > 0, "preload builds the detector and the recogniser")
            engine.recognize(cropOf("c0021"), Script.CHINESE)
            assertEquals(afterPreload, built, "recognising again must not rebuild sessions")
            assertTrue(engine.isLoaded(Script.CHINESE))
            assertTrue(!engine.isLoaded(Script.KOREAN), "no korean recogniser is bundled")
        } finally {
            engine.close()
        }
    }

    @Test
    fun `a script with no bundled recogniser fails with a clear message`() {
        val engine = PpOcr(ClasspathModelSource(), EngineModels.v6Hybrid, OrtInference.factory(1), policy = ModelPolicy.FAST)
        try {
            val error = runCatching { engine.recognize(cropOf("c0021"), Script.KOREAN) }.exceptionOrNull()
            assertTrue(error is IllegalStateException, "expected IllegalStateException, got $error")
            assertTrue(error!!.message!!.contains("KOREAN"), error.message!!)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `the models that ship are committed and nothing else is`() {
        val modelsDir = File("models")
        if (!modelsDir.isDirectory) return // running outside the module, e.g. from the app build
        val shipped = EngineModels.v6BundledWithAccurateUpgrade.bundled
        assertTrue(File(modelsDir, shipped.detFile).isFile, "${shipped.detFile} should be committed")
        for (spec in shipped.rec.values) {
            assertTrue(File(modelsDir, spec.modelFile).isFile, "${spec.modelFile} should be committed")
            assertTrue(File(modelsDir, spec.dictFile!!).isFile, "${spec.dictFile} should be committed")
        }
        // the accurate recogniser is a download, never an asset: 21 MB in every APK is not a default
        assertFalse(File(modelsDir, "PP-OCRv6_rec_small.onnx").isFile, "rec_small must not ship inside the APK")
    }

    @Test
    fun `the recogniser reads its dictionary from the model when no dictionary file is given`() {
        // the shape a downloaded model arrives in: one file, dictionary inside the ONNX metadata
        val modelOnly = EngineModels(
            listOf(ModelTier("meta", EngineModels.v6Hybrid.bundled.detFile, mapOf(Script.CHINESE to ScriptModel("PP-OCRv6_rec_tiny.onnx", null)))),
        )
        val fromMetadata = PpOcr(ClasspathModelSource(), modelOnly, OrtInference.factory(1), policy = ModelPolicy.FAST)
        val fromFile = PpOcr(ClasspathModelSource(), EngineModels.v6Hybrid, OrtInference.factory(1), policy = ModelPolicy.FAST)
        try {
            for (name in listOf("c0000", "c0021")) {
                val a = fromMetadata.recognize(cropOf(name), Script.CHINESE)
                val b = fromFile.recognize(cropOf(name), Script.CHINESE)
                assertEquals(b.lines, a.lines, "metadata dictionary must decode identically on $name")
                assertEquals("meta:PP-OCRv6_rec_tiny.onnx", a.modelId)
            }
        } finally {
            fromMetadata.close()
            fromFile.close()
        }
    }
}
