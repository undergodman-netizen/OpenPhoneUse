package com.phoneuse.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureGeometryTest {

    @Test
    fun allTwelvePrimitivesGenerateValidBoundedPixelStrokes() {
        assertEquals(12, GestureGeometry.Shape.entries.size)
        for (shape in GestureGeometry.Shape.entries) {
            val raw = GestureGeometry.strokes(shape)
            assertTrue("$shape should have strokes", raw.isNotEmpty())
            val scaled = GestureGeometry.scaleToBounds(raw, left = 100, top = 200, right = 900, bottom = 1400)
            for (stroke in scaled) {
                assertTrue("$shape stroke needs >= 2 points", stroke.points.size >= 2)
                for ((x, y) in stroke.points) {
                    assertTrue("$shape x=$x out of bounds", x in 100f..900f)
                    assertTrue("$shape y=$y out of bounds", y in 200f..1400f)
                }
            }
        }
    }
}
