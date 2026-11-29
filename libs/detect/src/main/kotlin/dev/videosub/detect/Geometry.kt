package dev.videosub.detect

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal fun Box.area(): Int = if (width <= 0 || height <= 0) 0 else width * height

internal fun Box.intersectionArea(other: Box): Int {
    val l = max(left, other.left)
    val t = max(top, other.top)
    val r = min(right, other.right)
    val b = min(bottom, other.bottom)
    return if (r <= l || b <= t) 0 else (r - l) * (b - t)
}

/** Intersection over union, 0..1. */
internal fun Box.iou(other: Box): Float {
    val inter = intersectionArea(other)
    if (inter == 0) return 0f
    return inter.toFloat() / (area() + other.area() - inter).toFloat()
}

/** Intersection over the smaller box: 1.0 when one box contains the other. */
internal fun Box.overlapOfSmaller(other: Box): Float {
    val inter = intersectionArea(other)
    if (inter == 0) return 0f
    val smaller = min(area(), other.area())
    return if (smaller <= 0) 0f else inter.toFloat() / smaller
}

internal fun Box.union(other: Box): Box = Box(
    min(left, other.left),
    min(top, other.top),
    max(right, other.right),
    max(bottom, other.bottom),
)

internal fun Box.centerDistanceTo(other: Box): Float {
    val cx = (left + right) * 0.5f
    val cy = (top + bottom) * 0.5f
    val ox = (other.left + other.right) * 0.5f
    val oy = (other.top + other.bottom) * 0.5f
    return hypot(cx - ox, cy - oy)
}

internal fun Box.padAll(dx: Int, dy: Int): Box = Box(left - dx, top - dy, right + dx, bottom + dy)

internal fun Box.clampTo(width: Int, height: Int): Box = Box(
    left.coerceIn(0, width),
    top.coerceIn(0, height),
    right.coerceIn(0, width),
    bottom.coerceIn(0, height),
)

internal fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v

internal fun absInt(v: Int): Int = if (v < 0) -v else v

internal fun Float.isFiniteValue(): Boolean = !isNaN() && !isInfinite()

internal fun meanAbsDiff(a: ByteArray, b: ByteArray): Float {
    val n = min(a.size, b.size)
    if (n == 0) return 255f
    var sum = 0
    for (i in 0 until n) {
        sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
    }
    return sum.toFloat() / n
}

/**
 * Grid signatures are ink coverage per cell (0..255), so their scale depends on how much ink a
 * caption carries. Compare relative to that scale: two samples of one caption differ by a couple
 * of coverage points, two different lines by a large share of the ink level.
 */
internal fun sameSignature(a: ByteArray, b: ByteArray, absCap: Float): Boolean {
    val n = min(a.size, b.size)
    if (n == 0) return false
    var diff = 0
    var sumA = 0
    var sumB = 0
    for (i in 0 until n) {
        val x = a[i].toInt() and 0xFF
        val y = b[i].toInt() and 0xFF
        diff += abs(x - y)
        sumA += x
        sumB += y
    }
    val meanDiff = diff.toFloat() / n
    val scale = (sumA + sumB) / (2f * n)
    val limit = minOf(absCap, maxOf(3f, scale * 0.45f))
    return meanDiff <= limit
}
