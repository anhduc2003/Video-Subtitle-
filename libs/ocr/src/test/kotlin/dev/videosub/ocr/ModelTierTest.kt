package dev.videosub.ocr

import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tier resolution: which model answers, and what the caller is told about it.
 *
 * This is the logic that decides whether a fresh install with no network still reads subtitles, so
 * it is tested against a fake [ModelSource] rather than against whatever happens to be installed.
 */
class ModelTierTest {

    private class FakeSource(vararg names: String) : ModelSource {
        val present = names.toHashSet()
        override fun open(name: String): ByteArray =
            if (name in present) ByteArray(16) else throw java.io.FileNotFoundException(name)
        override fun exists(name: String): Boolean = name in present
    }

    private val engine = EngineModels.v6BundledWithAccurateUpgrade
    private val bundledDet = engine.bundled.detFile
    private val bundledRec = "PP-OCRv6_rec_tiny.onnx"
    private val bundledDict = "pp-ocrv6_rec_tiny_dict.txt"
    private val accurateRec = "PP-OCRv6_rec_small.onnx"

    @Test
    fun `a fresh install resolves to the bundled tier`() {
        val source = FakeSource(bundledDet, bundledRec, bundledDict)
        val pp = PpOcr(source, engine, InferenceFactory { FakeInference() })
        assertEquals("v6-bundled:$bundledRec", pp.activeModelId(Script.CHINESE))
        assertEquals("v6-bundled:$bundledRec", pp.activeModelId(Script.LATIN), "one recogniser serves both")
    }

    @Test
    fun `installing the accurate recogniser upgrades the tier`() {
        val source = FakeSource(bundledDet, bundledRec, bundledDict, accurateRec)
        val pp = PpOcr(source, engine, InferenceFactory { FakeInference() })
        assertEquals("v6-accurate:$accurateRec", pp.activeModelId(Script.CHINESE))
        assertTrue(pp.resolve(Script.CHINESE)!!.dictFile == null, "the accurate tier reads its dictionary from the model")
    }

    @Test
    fun `fast policy pins the bundled tier even when the accurate one is installed`() {
        val source = FakeSource(bundledDet, bundledRec, bundledDict, accurateRec)
        val pp = PpOcr(source, engine, InferenceFactory { FakeInference() }, policy = ModelPolicy.FAST)
        assertEquals("v6-bundled:$bundledRec", pp.activeModelId(Script.CHINESE))
        pp.policy = ModelPolicy.AUTO
        pp.reload()
        assertEquals("v6-accurate:$accurateRec", pp.activeModelId(Script.CHINESE), "flipping the policy needs no rebuild")
    }

    @Test
    fun `a half-copied upgrade leaves the bundled tier in charge`() {
        // detector and recogniser present, but the tier's dictionary file missing where one is needed
        val source = FakeSource(bundledDet, bundledRec)
        val pp = PpOcr(source, engine, InferenceFactory { FakeInference() })
        assertEquals("none", pp.activeModelId(Script.CHINESE), "no dictionary, so no tier can answer")

        // and the accurate tier alone, without the recogniser, is not chosen either
        val partial = FakeSource(bundledDet, bundledRec, bundledDict)
        val engineOnlyAccurate = EngineModels(listOf(engine.tiers[1]))
        val pp2 = PpOcr(partial, engineOnlyAccurate, InferenceFactory { FakeInference() })
        assertEquals("none", pp2.activeModelId(Script.CHINESE))
    }

    @Test
    fun `a script no tier carries says so instead of returning nothing`() {
        val source = FakeSource(bundledDet, bundledRec, bundledDict)
        val pp = PpOcr(source, engine, InferenceFactory { FakeInference() })
        assertEquals("none", pp.activeModelId(Script.KOREAN))
        val error = runCatching { pp.preload(Script.KOREAN) }.exceptionOrNull()
        assertTrue(error is IllegalStateException, "expected IllegalStateException, got $error")
        assertTrue(error!!.message!!.contains("KOREAN"))
        assertTrue(error.message!!.contains("tiers tried"), error.message!!)
    }

    @Test
    fun `resolution is cached until reload`() {
        val source = FakeSource(bundledDet, bundledRec, bundledDict)
        val pp = PpOcr(source, engine, InferenceFactory { FakeInference() })
        assertEquals("v6-bundled:$bundledRec", pp.activeModelId(Script.CHINESE))
        // the model arrives after the engine was built, which is what an install looks like
        source.present.add(accurateRec)
        assertEquals("v6-bundled:$bundledRec", pp.activeModelId(Script.CHINESE), "still cached")
        pp.reload(Script.CHINESE)
        assertEquals("v6-accurate:$accurateRec", pp.activeModelId(Script.CHINESE), "picked up after reload")
    }

    @Test
    fun `an engine with no tiers is refused at construction`() {
        val error = runCatching { EngineModels(emptyList()) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException, "got $error")
    }


    @Test
    fun `a build whose bundled set was never packaged names the file it lacks`() {
        // det_small + rec_tiny is what the APK carries; an engine built for det_tiny finds no
        // detector at all, and the message has to say so instead of reading as an empty install.
        val shipped = FakeSource("PP-OCRv6_det_small.onnx", bundledRec, bundledDict)
        val tiny = PpOcr(shipped, EngineModels.v6Tiny, InferenceFactory { FakeInference() })
        val detError = assertFailsWith<IllegalStateException> {
            tiny.run(RgbImage(8, 8, IntArray(64)))
        }
        assertTrue("PP-OCRv6_det_tiny.onnx" in detError.message!!, "got ${detError.message}")

        // and when only the upgrade's recogniser is absent, that is the file it names
        val accurate = PpOcr(shipped, EngineModels.v6Small, InferenceFactory { FakeInference() })
        val recError = assertFailsWith<IllegalStateException> {
            accurate.run(RgbImage(8, 8, IntArray(64)))
        }
        assertTrue(accurateRec in recError.message!!, "got ${recError.message}")
    }

    private class FakeInference : Inference {
        override fun run(input: FloatArray, dims: IntArray) = Tensor(FloatArray(2), intArrayOf(1, 1, 2))
        override fun metadata(key: String) = null
    }
}
