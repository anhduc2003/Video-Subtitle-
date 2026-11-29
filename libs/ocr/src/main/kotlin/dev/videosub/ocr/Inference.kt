package dev.videosub.ocr

/** A single-output tensor as returned by the runtime. */
class Tensor(val data: FloatArray, val dims: IntArray) {
    val elementCount: Int get() = dims.fold(1) { a, b -> a * b }
    override fun toString() = "Tensor(${dims.joinToString("x")})"
}

/**
 * The only thing this library needs from a neural-network runtime: run one float tensor and give
 * back one float tensor.
 *
 * Keeping the dependency behind this interface is what lets the maths live in plain Kotlin with no
 * Android classes, so the whole detector and recogniser post-processing is unit-testable on a JVM
 * and identical on a phone. `libs/ocr/ort` implements it over ONNX Runtime for the desktop JVM and
 * `libs/ocr/android` over onnxruntime-android; the app never sees this interface.
 */
interface Inference : AutoCloseable {
    fun run(input: FloatArray, dims: IntArray): Tensor
    override fun close() {}
}
