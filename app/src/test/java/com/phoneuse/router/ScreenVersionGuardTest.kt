package com.phoneuse.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenVersionGuardTest {

    @Test
    fun monotonicIncrementsAndStaleRejection() {
        val guard = ScreenVersionGuard()
        assertEquals(0L, guard.current)
        assertTrue(guard.check(0L) is ScreenVersionGuard.CheckResult.Stale)

        val v1 = guard.nextVersion()
        assertEquals(1L, v1)
        assertTrue(guard.validateElementTap(3, v1) is ScreenVersionGuard.TapValidation.ElementAllowed)

        val v2 = guard.nextVersion()
        assertEquals(2L, v2)
        val stale = guard.validateElementTap(3, v1)
        assertTrue(stale is ScreenVersionGuard.TapValidation.RejectedStale)
        assertEquals(2L, (stale as ScreenVersionGuard.TapValidation.RejectedStale).currentVersion)
        assertEquals(1L, stale.requestedVersion)
    }

    @Test
    fun invalidElementIdRejected() {
        val guard = ScreenVersionGuard(1L)
        assertTrue(guard.validateElementTap(0, 1L) is ScreenVersionGuard.TapValidation.Invalid)
        assertTrue(guard.validateElementTap(-2, 1L) is ScreenVersionGuard.TapValidation.Invalid)
    }

    @Test
    fun normalizedCoordinateTapConvertsPortraitAndLandscape() {
        val guard = ScreenVersionGuard()
        val v = guard.nextVersion()

        val portrait = guard.validateCoordinateTap(0.5, 0.25, v, displayWidth = 1080, displayHeight = 2400, rotationDegrees = 0)
        assertTrue(portrait is ScreenVersionGuard.TapValidation.CoordinateAllowed)
        portrait as ScreenVersionGuard.TapValidation.CoordinateAllowed
        assertEquals(540, portrait.xPx)
        assertEquals(600, portrait.yPx)

        val landscape = guard.validateCoordinateTap(1.0, 1.0, v, displayWidth = 2560, displayHeight = 1600, rotationDegrees = 90)
        assertTrue(landscape is ScreenVersionGuard.TapValidation.CoordinateAllowed)
        landscape as ScreenVersionGuard.TapValidation.CoordinateAllowed
        assertEquals(2559, landscape.xPx)
        assertEquals(1599, landscape.yPx)

        assertTrue(guard.validateCoordinateTap(-0.1, 0.5, v, 1080, 2400) is ScreenVersionGuard.TapValidation.Invalid)
        assertTrue(guard.validateCoordinateTap(0.5, 1.2, v, 1080, 2400) is ScreenVersionGuard.TapValidation.Invalid)
        assertFalse(guard.validateCoordinateTap(0.5, 0.5, v + 1, 1080, 2400) is ScreenVersionGuard.TapValidation.CoordinateAllowed)
    }
}
