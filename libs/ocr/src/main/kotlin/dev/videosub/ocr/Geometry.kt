package dev.videosub.ocr

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Plane geometry for the DB detector's post-processing: connected components to candidate boxes,
 * minimum-area rectangles, polygon-area scoring, and the outward offset that turns a shrunk text
 * region back into a full line box.
 *
 * This mirrors what PaddleOCR does with `cv2.findContours`, `cv2.minAreaRect`, `cv2.fillPoly` and
 * `pyclipper` — the same four operations, written out so the pipeline runs on a plain JVM with no
 * native geometry library and no Android graphics classes.
 */
object Geometry {

    /** Convex hull by Andrew's monotone chain, counter-clockwise, without collinear points. */
    fun convexHull(points: List<Pt>): List<Pt> {
        if (points.size < 3) return points
        val sorted = points.sortedWith(compareBy({ it.x }, { it.y }))
        val hull = ArrayList<Pt>(sorted.size * 2)
        for (p in sorted) {
            while (hull.size >= 2 && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0f) {
                hull.removeAt(hull.size - 1)
            }
            hull.add(p)
        }
        val lower = hull.size + 1
        for (i in sorted.size - 2 downTo 0) {
            val p = sorted[i]
            while (hull.size >= lower && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0f) {
                hull.removeAt(hull.size - 1)
            }
            hull.add(p)
        }
        if (hull.isNotEmpty()) hull.removeAt(hull.size - 1)
        return hull
    }

    private fun cross(o: Pt, a: Pt, b: Pt): Float =
        (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    /**
     * Minimum-area rectangle around [hull] (rotating calipers over hull edges), returned as the
     * four corners in top-left, top-right, bottom-right, bottom-left order.
     */
    fun minAreaRect(hull: List<Pt>): Array<Pt>? {
        if (hull.size < 3) return null
        var bestArea = Float.MAX_VALUE
        var best: Array<Pt>? = null
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val ex = b.x - a.x
            val ey = b.y - a.y
            val len = sqrt(ex * ex + ey * ey)
            if (len < 1e-6f) continue
            val ux = ex / len
            val uy = ey / len
            val vx = -uy
            val vy = ux
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (p in hull) {
                val u = p.x * ux + p.y * uy
                val v = p.x * vx + p.y * vy
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val area = (maxU - minU) * (maxV - minV)
            if (area < bestArea) {
                bestArea = area
                val p0 = Pt(ux * minU + vx * minV, uy * minU + vy * minV)
                val p1 = Pt(ux * maxU + vx * minV, uy * maxU + vy * minV)
                val p2 = Pt(ux * maxU + vx * maxV, uy * maxU + vy * maxV)
                val p3 = Pt(ux * minU + vx * maxV, uy * minU + vy * maxV)
                best = orderCorners(arrayOf(p0, p1, p2, p3))
            }
        }
        return best
    }

    /** Sorts four corners into top-left, top-right, bottom-right, bottom-left. */
    fun orderCorners(pts: Array<Pt>): Array<Pt> {
        val cx = pts.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = pts.sumOf { it.y.toDouble() }.toFloat() / 4f
        return pts.sortedBy { atan2(it.y - cy, it.x - cx) }
            .let { sorted ->
                // atan2 order starts anywhere; rotate so the corner nearest the origin is first
                val start = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: 0
                (0 until 4).map { sorted[(start + it) % 4] }.toTypedArray()
            }
    }

    /**
     * Mean of [values] (one plane, [w] x [h]) over the pixels inside convex [poly], which is what
     * `cv2.mean(region, fillPoly(mask))` computes for the detector's box score.
     */
    fun polygonMean(values: FloatArray, w: Int, h: Int, poly: Array<Pt>): Float {
        val ys = poly.map { it.y }
        val y0 = max(0, floor(ys.min()).toInt())
        val y1 = min(h - 1, ceil(ys.max()).toInt())
        if (y1 < y0) return 0f
        var sum = 0.0
        var count = 0
        for (y in y0..y1) {
            val scanY = y + 0.5f
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            for (i in poly.indices) {
                val a = poly[i]
                val b = poly[(i + 1) % poly.size]
                if ((a.y <= scanY && b.y > scanY) || (b.y <= scanY && a.y > scanY)) {
                    val t = (scanY - a.y) / (b.y - a.y)
                    val x = a.x + t * (b.x - a.x)
                    if (x < lo) lo = x
                    if (x > hi) hi = x
                }
            }
            if (lo > hi) continue
            val xs = max(0, ceil(lo - 0.5f).toInt())
            val xe = min(w - 1, floor(hi - 0.5f).toInt())
            if (xe < xs) continue
            val row = y * w
            for (x in xs..xe) {
                sum += values[row + x]
                count++
            }
        }
        return if (count == 0) 0f else (sum / count).toFloat()
    }

    /** Width and height of the rectangle spanned by [quad]. */
    fun rectSize(quad: Array<Pt>): Pair<Float, Float> {
        val w = max(dist(quad[0], quad[1]), dist(quad[2], quad[3]))
        val h = max(dist(quad[0], quad[3]), dist(quad[1], quad[2]))
        return w to h
    }

    fun dist(a: Pt, b: Pt): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * Offset a convex polygon outward by [distance], mitred at the corners — the round-join offset
     * `pyclipper` performs, whose bounding rectangle is the rectangle grown by [distance] on every
     * side, which is the only part the detector uses.
     */
    fun offsetConvex(quad: Array<Pt>, distance: Float): Array<Pt> {
        val n = quad.size
        // orientation: positive means counter-clockwise in screen coordinates
        var area2 = 0f
        for (i in 0 until n) {
            val a = quad[i]
            val b = quad[(i + 1) % n]
            area2 += a.x * b.y - b.x * a.y
        }
        val sign = if (area2 >= 0f) 1f else -1f
        val out = Array(n) { i ->
            val prev = quad[(i - 1 + n) % n]
            val cur = quad[i]
            val next = quad[(i + 1) % n]
            val n1 = edgeNormal(prev, cur, sign)
            val n2 = edgeNormal(cur, next, sign)
            var mx = n1.first + n2.first
            var my = n1.second + n2.second
            val mlen = sqrt(mx * mx + my * my)
            if (mlen < 1e-6f) return@Array cur
            mx /= mlen
            my /= mlen
            val cosHalf = max(0.2f, mx * n1.first + my * n1.second)
            Pt(cur.x + mx * distance / cosHalf, cur.y + my * distance / cosHalf)
        }
        return out
    }

    private fun edgeNormal(a: Pt, b: Pt, sign: Float): Pair<Float, Float> {
        val ex = b.x - a.x
        val ey = b.y - a.y
        val len = sqrt(ex * ex + ey * ey)
        if (len < 1e-6f) return 0f to 0f
        // outward normal for counter-clockwise winding is (ey, -ex)/len
        return (sign * ey / len) to (sign * -ex / len)
    }

    /** Rectangle area and perimeter of a quad, used for the offset distance. */
    fun quadArea(quad: Array<Pt>): Float {
        var s = 0f
        for (i in quad.indices) {
            val a = quad[i]
            val b = quad[(i + 1) % quad.size]
            s += a.x * b.y - b.x * a.y
        }
        return abs(s) / 2f
    }

    fun quadPerimeter(quad: Array<Pt>): Float {
        var p = 0f
        for (i in quad.indices) p += dist(quad[i], quad[(i + 1) % quad.size])
        return p
    }
}
