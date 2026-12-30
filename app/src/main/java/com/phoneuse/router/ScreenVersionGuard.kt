package com.phoneuse.router

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Monotonic version guard protecting every tap/gesture from acting on a stale UI snapshot.
 * Increments on every Accessibility tree/screenshot capture; rejects mismatched versions so the
 * loop re-observes and re-decides instead of tapping moved controls.
 */
class ScreenVersionGuard(initialVersion: Long = 0L) {
    private val version = AtomicLong(initialVersion)

    val current: Long get() = version.get()

    /** Advances the screen version on every new observation and returns the new monotonic version. */
    fun nextVersion(): Long = version.incrementAndGet()

    /** Validates that [requestedVersion] matches the current live screen. */
    fun check(requestedVersion: Long): CheckResult {
        val live = version.get()
        return if (requestedVersion == live && live > 0L) {
            CheckResult.Valid(live)
        } else {
            CheckResult.Stale(expected = live, got = requestedVersion)
        }
    }

    /**
     * Validates a primary element tap by ID and screen version.
     */
    fun validateElementTap(elementId: Int, screenVersion: Long): TapValidation {
        if (elementId <= 0) return TapValidation.Invalid("elementId must be > 0 (got $elementId)")
        return when (val r = check(screenVersion)) {
            is CheckResult.Valid -> TapValidation.ElementAllowed(elementId, r.version)
            is CheckResult.Stale -> TapValidation.RejectedStale(r.expected, r.got)
        }
    }

    /**
     * Validates a normalized fallback tap (`0.0..1.0`) and converts it to live display pixels,
     * respecting current display width/height and rotation degrees (`0`, `90`, `180`, `270`).
     */
    fun validateCoordinateTap(
        xNorm: Double,
        yNorm: Double,
        screenVersion: Long,
        displayWidth: Int,
        displayHeight: Int,
        rotationDegrees: Int = 0,
    ): TapValidation {
        if (displayWidth <= 0 || displayHeight <= 0) {
            return TapValidation.Invalid("Invalid display size ${displayWidth}x$displayHeight")
        }
        if (xNorm.isNaN() || yNorm.isNaN() || xNorm !in 0.0..1.0 || yNorm !in 0.0..1.0) {
            return TapValidation.Invalid("Normalized coordinates must be in 0.0..1.0 (got $xNorm, $yNorm)")
        }
        val r = check(screenVersion)
        if (r is CheckResult.Stale) {
            return TapValidation.RejectedStale(r.expected, r.got)
        }
        val (px, py) = normToDisplayPixels(xNorm, yNorm, displayWidth, displayHeight, rotationDegrees)
        return TapValidation.CoordinateAllowed(px, py, (r as CheckResult.Valid).version)
    }

    sealed interface CheckResult {
        data class Valid(val version: Long) : CheckResult
        data class Stale(val expected: Long, val got: Long) : CheckResult
    }

    sealed interface TapValidation {
        data class ElementAllowed(val elementId: Int, val screenVersion: Long) : TapValidation
        data class CoordinateAllowed(val xPx: Int, val yPx: Int, val screenVersion: Long) : TapValidation
        data class RejectedStale(val currentVersion: Long, val requestedVersion: Long) : TapValidation
        data class Invalid(val reason: String) : TapValidation
    }

    companion object {
        /**
         * Converts normalized screen coordinates `[0.0, 1.0]` into live display pixel coordinates,
         * accounting for orientation/rotation if the live display metrics report the rotated frame.
         */
        fun normToDisplayPixels(
            xNorm: Double,
            yNorm: Double,
            displayWidth: Int,
            displayHeight: Int,
            rotationDegrees: Int = 0,
        ): Pair<Int, Int> {
            val nx = xNorm.coerceIn(0.0, 1.0)
            val ny = yNorm.coerceIn(0.0, 1.0)
            val (rx, ry) = when (((rotationDegrees % 360) + 360) % 360) {
                0, 90, 180, 270 -> nx to ny // Android currentWindowMetrics already reflects rotated dimensions.
                else -> nx to ny
            }
            val x = (rx * (displayWidth - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, (displayWidth - 1).coerceAtLeast(0))
            val y = (ry * (displayHeight - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, (displayHeight - 1).coerceAtLeast(0))
            return x to y
        }
    }
}
