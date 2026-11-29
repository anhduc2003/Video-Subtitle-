package dev.videosub.ocr

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

enum class LimitType { MIN, MAX }

/**
 * Detector settings. Defaults are PP-OCR's own, except [limitSideLen] and [limitType]: PaddleOCR
 * and RapidOCR default to "scale the short side up to 736", which is right for a full scanned page
 * and wrong for a subtitle crop that is already tightly framed — a 520x64 crop becomes a
 * 5984x736 input, forty times the pixels, for no extra accuracy on a single text line. [MAX] with a
 * 960 cap never upscales past the crop's own size and never runs wider than 960.
 */
data class DetConfig(
    val limitSideLen: Int = 960,
    val limitType: LimitType = LimitType.MAX,
    val thresh: Float = 0.3f,
    val boxThresh: Float = 0.5f,
    val unclipRatio: Float = 1.6f,
    val useDilation: Boolean = true,
    val maxCandidates: Int = 1000,
    val minSize: Float = 3f,
)

/** A detected text line: four corners in source-image coordinates, ordered tl, tr, br, bl. */
data class TextQuad(val corners: Array<Pt>, val score: Float)

/**
 * PP-OCR's differentiable-binarisation detector: resize to a multiple of 32, run the network,
 * threshold the probability map, grow each connected region into a full line box, and sort the
 * boxes top-to-bottom then left-to-right.
 */
class TextDetector(private val session: Inference, private val config: DetConfig = DetConfig()) : AutoCloseable {

    override fun close() = session.close()

    fun detect(image: RgbImage): List<TextQuad> {
        val detW: Int
        val detH: Int
        run {
            val h = image.height
            val w = image.width
            val ratio = when (config.limitType) {
                LimitType.MAX -> {
                    val long = max(h, w)
                    if (long > config.limitSideLen) config.limitSideLen.toFloat() / long else 1f
                }
                LimitType.MIN -> {
                    val short = min(h, w)
                    if (short < config.limitSideLen) config.limitSideLen.toFloat() / short else 1f
                }
            }
            // Python's round() is half-to-even; rint matches it, Math.round does not
            detH = max(32, (round(h * ratio / 32.0) * 32.0).toInt())
            detW = max(32, (round(w * ratio / 32.0) * 32.0).toInt())
        }
        val resized = ImageOps.resizeBilinear(image, detW, detH)
        val tensor = FloatArray(3 * detH * detW)
        ImageOps.writeNormalizedChw(resized, tensor, detW, detH)
        val out = session.run(tensor, intArrayOf(1, 3, detH, detW))
        // expected [1, 1, H, W]; H/W can differ from the request when the model fixes its size
        val mapH = out.dims[out.dims.size - 2]
        val mapW = out.dims[out.dims.size - 1]
        val prob = out.data

        val mask = BooleanArray(mapW * mapH)
        for (i in mask.indices) mask[i] = prob[i] > config.thresh
        val bitmap = if (config.useDilation) dilate2x2(mask, mapW, mapH) else mask

        val boxes = ArrayList<TextQuad>()
        for (component in components(bitmap, mapW, mapH)) {
            if (boxes.size >= config.maxCandidates) break
            val hull = component.hull ?: continue
            val rect = Geometry.minAreaRect(hull) ?: continue
            val (rw, rh) = Geometry.rectSize(rect)
            if (min(rw, rh) < config.minSize) continue
            val score = Geometry.polygonMean(prob, mapW, mapH, rect)
            if (score < config.boxThresh) continue

            val distance = Geometry.quadArea(rect) * config.unclipRatio / Geometry.quadPerimeter(rect)
            val expanded = Geometry.offsetConvex(rect, distance)
            val grown = Geometry.minAreaRect(expanded.map { it }) ?: expanded
            val (gw, gh) = Geometry.rectSize(grown)
            if (min(gw, gh) < config.minSize + 2f) continue

            // map back to source-image pixels, then clip and drop slivers
            val scaled = Array(4) { i ->
                Pt(
                    (grown[i].x / mapW * image.width).coerceIn(0f, image.width.toFloat()),
                    (grown[i].y / mapH * image.height).coerceIn(0f, image.height.toFloat()),
                )
            }
            val ordered = Geometry.orderCorners(scaled)
            val clipped = Array(4) { i ->
                Pt(
                    ordered[i].x.coerceIn(0f, (image.width - 1).toFloat()),
                    ordered[i].y.coerceIn(0f, (image.height - 1).toFloat()),
                )
            }
            val (cw, ch) = Geometry.rectSize(clipped)
            if (cw <= 3f || ch <= 3f) continue
            boxes.add(TextQuad(clipped, score))
        }
        return sortBoxes(boxes)
    }

    /** Top-to-bottom, then left-to-right within a line, as PaddleOCR orders boxes. */
    private fun sortBoxes(boxes: List<TextQuad>): List<TextQuad> {
        val byY = boxes.sortedBy { it.corners[0].y }
        val out = ArrayList<TextQuad>(byY.size)
        var lineStart = 0
        for (i in 1..byY.size) {
            val newLine = i == byY.size || (byY[i].corners[0].y - byY[i - 1].corners[0].y) >= SORT_Y_THRESHOLD
            if (newLine) {
                out.addAll(byY.subList(lineStart, i).sortedBy { it.corners[0].x })
                lineStart = i
            }
        }
        return out
    }

    private fun dilate2x2(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        // cv2.dilate with a 2x2 kernel anchors at the bottom-right, so the window is (x-1..x, y-1..y)
        val out = BooleanArray(mask.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!mask[y * w + x]) continue
                out[y * w + x] = true
                if (x + 1 < w) out[y * w + x + 1] = true
                if (y + 1 < h) out[(y + 1) * w + x] = true
                if (x + 1 < w && y + 1 < h) out[(y + 1) * w + x + 1] = true
            }
        }
        return out
    }

    private class Component(val hull: List<Pt>?)

    /**
     * 8-connected components of the binary mask. For each one only the row extremes are kept: every
     * pixel of a row lies on the segment between that row's leftmost and rightmost pixel, so the
     * convex hull of those extremes is the convex hull of the whole component — the same hull
     * `cv2.findContours` + `cv2.minAreaRect` work from, at a fraction of the cost.
     */
    private fun components(mask: BooleanArray, w: Int, h: Int): List<Component> {
        val label = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val rowext = HashMap<Int, Int>() // row -> packed minX shl 16 or maxX
        val out = ArrayList<Component>()
        for (start in mask.indices) {
            if (!mask[start] || label[start]) continue
            var sp = 0
            stack[sp++] = start
            label[start] = true
            rowext.clear()
            while (sp > 0) {
                val idx = stack[--sp]
                val y = idx / w
                val x = idx - y * w
                val cur = rowext[y]
                if (cur == null) {
                    rowext[y] = (x shl 16) or x
                } else {
                    val mn = min((cur shr 16) and 0xFFFF, x)
                    val mx = max(cur and 0xFFFF, x)
                    rowext[y] = (mn shl 16) or mx
                }
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        val n = ny * w + nx
                        if (mask[n] && !label[n]) {
                            label[n] = true
                            stack[sp++] = n
                        }
                    }
                }
            }
            val pts = ArrayList<Pt>(rowext.size * 2)
            for ((y, packed) in rowext) {
                pts.add(Pt(((packed shr 16) and 0xFFFF).toFloat(), y.toFloat()))
                pts.add(Pt((packed and 0xFFFF).toFloat(), y.toFloat()))
            }
            out.add(Component(Geometry.convexHull(pts)))
        }
        return out
    }

    private companion object {
        const val SORT_Y_THRESHOLD = 10f
    }
}
