package dev.videosub.ocr.ort

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import dev.videosub.ocr.Inference
import dev.videosub.ocr.InferenceFactory
import dev.videosub.ocr.Tensor
import java.nio.FloatBuffer

/**
 * ONNX Runtime behind the engine's [Inference] interface.
 *
 * This file is compiled twice from one copy: by `:jvm` against `onnxruntime` (desktop natives) and
 * by `:android` against `onnxruntime-android`. The Java API is the same, which is the whole reason
 * the pipeline can be benchmarked on a laptop and shipped unchanged.
 */
class OrtInference private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) : Inference {

    private val inputName: String = session.inputNames.first()
    private val outputName: String = session.outputNames.first()

    override fun run(input: FloatArray, dims: IntArray): Tensor {
        val shape = LongArray(dims.size) { dims[it].toLong() }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val value = result.get(0) as OnnxTensor
                val info = value.info as TensorInfo
                val outDims = IntArray(info.shape.size) { info.shape[it].toInt() }
                val buffer = value.floatBuffer
                val data = FloatArray(buffer.remaining())
                buffer.get(data)
                return Tensor(data, outDims)
            }
        }
    }

    override fun metadata(key: String): String? = session.metadata.customMetadata?.get(key)

    override fun close() {
        session.close()
    }

    companion object {
        /** Threads per session; 0 leaves ONNX Runtime's default (one per core). */
        fun factory(intraOpThreads: Int = 0): InferenceFactory = InferenceFactory { bytes ->
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            val session = try {
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (intraOpThreads > 0) options.setIntraOpNumThreads(intraOpThreads)
                env.createSession(bytes, options)
            } finally {
                options.close()
            }
            OrtInference(env, session)
        }
    }
}
