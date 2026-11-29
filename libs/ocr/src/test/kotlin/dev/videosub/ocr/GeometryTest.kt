package dev.videosub.ocr

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GeometryTest {

    @Test
    fun `convex hull drops interior points`() {
        val pts = listOf(
            Pt(0f, 0f), Pt(10f, 0f), Pt(10f, 10f), Pt(0f, 10f),
            Pt(5f, 5f), Pt(2f, 8f),
        )
        val hull = Geometry.convexHull(pts)
        assertEquals(4, hull.size, "hull should keep the four corners and nothing else")
        assertTrue(hull.none { it.x == 5f && it.y == 5f })
    }

    @Test
    fun `min area rect of a rotated rectangle recovers its size`() {
        // a 40x12 rectangle rotated by 20 degrees
        val angle = Math.toRadians(20.0)
        val cos = kotlin.math.cos(angle).toFloat()
        val sin = kotlin.math.sin(angle).toFloat()
        fun rot(x: Float, y: Float) = Pt(x * cos - y * sin + 100f, x * sin + y * cos + 50f)
        val corners = listOf(rot(0f, 0f), rot(40f, 0f), rot(40f, 12f), rot(0f, 12f))
        val pts = ArrayList<Pt>()
        for (i in 0..20) {
            val t = i / 20f
            pts.add(rot(40f * t, 0f))
            pts.add(rot(40f * t, 12f))
        }
        val rect = Geometry.minAreaRect(Geometry.convexHull(pts))!!
        val (w, h) = Geometry.rectSize(rect)
        assertTrue(abs(w - 40f) < 0.5f, "width was $w")
        assertTrue(abs(h - 12f) < 0.5f, "height was $h")
        // and its corners sit on the original rectangle's corners
        for (c in rect) {
            val best = corners.minOf { Geometry.dist(it, c) }
            assertTrue(best < 0.5f, "corner $c is $best px from any true corner")
        }
    }

    @Test
    fun `polygon mean averages the covered pixels only`() {
        val w = 10
        val h = 10
        val values = FloatArray(w * h) { if (it < 50) 1f else 0f }
        // the top five rows are 1.0
        val mean = Geometry.polygonMean(
            values, w, h,
            arrayOf(Pt(1f, 0f), Pt(9f, 0f), Pt(9f, 5f), Pt(1f, 5f)),
        )
        assertEquals(1f, mean, 0.001f)
        val half = Geometry.polygonMean(
            values, w, h,
            arrayOf(Pt(1f, 2f), Pt(9f, 2f), Pt(9f, 8f), Pt(1f, 8f)),
        )
        // rows 2,3,4 are 1.0 and rows 5,6,7 are 0.0
        assertEquals(0.5f, half, 0.02f)
    }

    @Test
    fun `outward offset grows a rectangle by the distance on every side`() {
        val rect = arrayOf(Pt(10f, 10f), Pt(50f, 10f), Pt(50f, 30f), Pt(10f, 30f))
        val grown = Geometry.offsetConvex(rect, 4f)
        assertEquals(4, grown.size)
        val xs = grown.map { it.x }
        val ys = grown.map { it.y }
        assertEquals(6f, xs.min(), 0.01f)
        assertEquals(54f, xs.max(), 0.01f)
        assertEquals(6f, ys.min(), 0.01f)
        assertEquals(34f, ys.max(), 0.01f)
    }

    @Test
    fun `offset works for either winding`() {
        val clockwise = arrayOf(Pt(10f, 10f), Pt(10f, 30f), Pt(50f, 30f), Pt(50f, 10f))
        val grown = Geometry.offsetConvex(clockwise, 4f)
        assertEquals(6f, grown.map { it.x }.min(), 0.01f)
        assertEquals(54f, grown.map { it.x }.max(), 0.01f)
        assertEquals(6f, grown.map { it.y }.min(), 0.01f)
        assertEquals(34f, grown.map { it.y }.max(), 0.01f)
    }

    @Test
    fun `corners come back in tl tr br bl order`() {
        val shuffled = arrayOf(Pt(50f, 30f), Pt(10f, 10f), Pt(50f, 10f), Pt(10f, 30f))
        val ordered = Geometry.orderCorners(shuffled)
        assertEquals(10f, ordered[0].x, 0.01f)
        assertEquals(10f, ordered[0].y, 0.01f)
        assertEquals(50f, ordered[1].x, 0.01f)
        assertEquals(10f, ordered[1].y, 0.01f)
        assertEquals(50f, ordered[2].x, 0.01f)
        assertEquals(30f, ordered[2].y, 0.01f)
        assertEquals(10f, ordered[3].x, 0.01f)
        assertEquals(30f, ordered[3].y, 0.01f)
    }
}
