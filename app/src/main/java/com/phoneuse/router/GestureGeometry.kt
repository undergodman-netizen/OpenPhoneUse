package com.phoneuse.router

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** A point in normalized `0..1000` canvas space. */
data class NormPoint(val x: Float, val y: Float)

/** A stroke is a connected polyline of points. */
data class GestureStroke(val points: List<NormPoint>, val durationMs: Long = 360L)

/** A pixel-space stroke ready for `AccessibilityService.dispatchGesture()`. */
data class PixelStroke(val points: List<Pair<Float, Float>>, val durationMs: Long)

/**
 * Pure normalized `0..1000` vector primitive generator for drawing and annotating via Accessibility gestures.
 */
object GestureGeometry {
    enum class Shape {
        CIRCLE,
        SQUARE,
        RECT,
        TRIANGLE,
        ARROW,
        STAR,
        HEART,
        HOUSE,
        FLOWCHART,
        UNDERLINE,
        CHECK,
        CROSS,
    }

    fun parseShape(name: String): Shape? = when (name.trim().lowercase()) {
        "circle", "ring", "oval" -> Shape.CIRCLE
        "square", "box" -> Shape.SQUARE
        "rect", "rectangle" -> Shape.RECT
        "triangle" -> Shape.TRIANGLE
        "arrow", "pointer" -> Shape.ARROW
        "star" -> Shape.STAR
        "heart" -> Shape.HEART
        "house", "home" -> Shape.HOUSE
        "flowchart", "flow", "diagram" -> Shape.FLOWCHART
        "underline", "line" -> Shape.UNDERLINE
        "check", "checkmark", "tick" -> Shape.CHECK
        "cross", "x" -> Shape.CROSS
        else -> null
    }

    /** Returns normalized `0..1000` strokes centered in the canvas. */
    fun strokes(shape: Shape): List<GestureStroke> = when (shape) {
        Shape.CIRCLE -> listOf(circle(500f, 500f, 260f, 28))
        Shape.SQUARE -> listOf(poly(300f to 300f, 700f to 300f, 700f to 700f, 300f to 700f, 300f to 300f))
        Shape.RECT -> listOf(poly(200f to 330f, 800f to 330f, 800f to 670f, 200f to 670f, 200f to 330f))
        Shape.TRIANGLE -> listOf(poly(500f to 220f, 780f to 740f, 220f to 740f, 500f to 220f))
        Shape.ARROW -> listOf(
            poly(220f to 500f, 760f to 500f, durationMs = 260L),
            poly(620f to 360f, 760f to 500f, 620f to 640f, durationMs = 240L),
        )
        Shape.STAR -> listOf(star(500f, 500f, outer = 300f, inner = 125f, points = 5))
        Shape.HEART -> listOf(heart(500f, 500f, scale = 16f))
        Shape.HOUSE -> listOf(
            poly(260f to 480f, 500f to 230f, 740f to 480f),
            poly(300f to 460f, 300f to 770f, 700f to 770f, 700f to 460f),
            poly(450f to 770f, 450f to 600f, 550f to 600f, 550f to 770f, durationMs = 260L),
        )
        Shape.FLOWCHART -> listOf(
            // Top node
            poly(350f to 160f, 650f to 160f, 650f to 300f, 350f to 300f, 350f to 160f, durationMs = 280L),
            // Connector 1
            poly(500f to 300f, 500f to 420f, durationMs = 180L),
            poly(465f to 385f, 500f to 420f, 535f to 385f, durationMs = 160L),
            // Decision diamond
            poly(500f to 420f, 670f to 530f, 500f to 640f, 330f to 530f, 500f to 420f, durationMs = 300L),
            // Connector 2
            poly(500f to 640f, 500f to 750f, durationMs = 180L),
            // Bottom node
            poly(350f to 750f, 650f to 750f, 650f to 880f, 350f to 880f, 350f to 750f, durationMs = 280L),
        )
        Shape.UNDERLINE -> listOf(poly(200f to 540f, 800f to 540f, durationMs = 240L))
        Shape.CHECK -> listOf(poly(250f to 520f, 430f to 700f, 760f to 320f, durationMs = 260L))
        Shape.CROSS -> listOf(
            poly(280f to 280f, 720f to 720f, durationMs = 220L),
            poly(720f to 280f, 280f to 720f, durationMs = 220L),
        )
    }

    /** Scales normalized `0..1000` strokes to any active canvas rectangle `[left, top, right, bottom]`. */
    fun scaleToBounds(
        strokes: List<GestureStroke>,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): List<PixelStroke> {
        val w = (right - left).coerceAtLeast(1)
        val h = (bottom - top).coerceAtLeast(1)
        return strokes.map { stroke ->
            PixelStroke(
                points = stroke.points.map { p ->
                    val px = left + (p.x.coerceIn(0f, 1000f) / 1000f) * w
                    val py = top + (p.y.coerceIn(0f, 1000f) / 1000f) * h
                    px.roundToInt().toFloat().coerceIn(left.toFloat(), right.toFloat()) to
                        py.roundToInt().toFloat().coerceIn(top.toFloat(), bottom.toFloat())
                },
                durationMs = stroke.durationMs,
            )
        }
    }

    private fun poly(vararg coords: Pair<Float, Float>, durationMs: Long = 360L): GestureStroke =
        GestureStroke(coords.map { NormPoint(it.first.coerceIn(0f, 1000f), it.second.coerceIn(0f, 1000f)) }, durationMs)

    private fun circle(cx: Float, cy: Float, r: Float, segments: Int): GestureStroke {
        val pts = (0..segments).map { i ->
            val theta = 2.0 * PI * i / segments
            NormPoint(
                (cx + r * cos(theta)).toFloat().coerceIn(0f, 1000f),
                (cy + r * sin(theta)).toFloat().coerceIn(0f, 1000f),
            )
        }
        return GestureStroke(pts, durationMs = 420L)
    }

    private fun star(cx: Float, cy: Float, outer: Float, inner: Float, points: Int): GestureStroke {
        val total = points * 2
        val pts = (0..total).map { i ->
            val r = if (i % 2 == 0) outer else inner
            val theta = -PI / 2.0 + PI * i / points
            NormPoint(
                (cx + r * cos(theta)).toFloat().coerceIn(0f, 1000f),
                (cy + r * sin(theta)).toFloat().coerceIn(0f, 1000f),
            )
        }
        return GestureStroke(pts, durationMs = 520L)
    }

    private fun heart(cx: Float, cy: Float, scale: Float): GestureStroke {
        val steps = 32
        val pts = (0..steps).map { i ->
            val t = 2.0 * PI * i / steps
            val x = 16.0 * sin(t) * sin(t) * sin(t)
            val y = -(13.0 * cos(t) - 5.0 * cos(2 * t) - 2.0 * cos(3 * t) - cos(4 * t))
            NormPoint(
                (cx + x * scale).toFloat().coerceIn(0f, 1000f),
                (cy + y * scale).toFloat().coerceIn(0f, 1000f),
            )
        }
        return GestureStroke(pts, durationMs = 480L)
    }
}
