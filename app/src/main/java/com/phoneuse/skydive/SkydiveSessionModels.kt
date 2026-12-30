package com.phoneuse.skydive

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Local helper replacing the removed `com.phoneuse.skydive.auth.str`. */
internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal class SkydiveRejected(message: String) : IllegalArgumentException(message)

internal class SkydiveFailure(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

enum class SessionPhase { CONNECTING, LISTENING, WORKING, DONE }

enum class SessionOutcome { COMPLETED, CANCELLED, FAILED, UNKNOWN }

data class PhoneActionStep(
    val number: Int,
    val type: String,
    val detail: String,
    val status: String,
)

data class SessionProgress(
    val phase: SessionPhase,
    val detail: String,
    val reply: String? = null,
    val steps: List<PhoneActionStep> = emptyList(),
    val actionCount: Int = 0,
    val replies: List<String> = emptyList(),
)

data class SessionResult(
    val outcome: SessionOutcome,
    val summary: String,
    val actionCount: Int,
    val steps: List<PhoneActionStep>,
    val reply: String? = null,
    val replies: List<String> = emptyList(),
)

/** Maps normalized/stream coordinates to physical display coordinates. */
data class SkydiveDisplay(
    val videoWidth: Int,
    val videoHeight: Int,
    val width: Int,
    val height: Int,
) {
    fun toScreen(x: Float, y: Float): Pair<Float, Float> {
        val sx = if (videoWidth > 0) x * width / videoWidth else x
        val sy = if (videoHeight > 0) y * height / videoHeight else y
        return sx to sy
    }

    fun fitting(newWidth: Int, newHeight: Int): SkydiveDisplay {
        if (newWidth <= 0 || newHeight <= 0) return this
        val landscape = newWidth > newHeight
        val vw = if (landscape) maxOf(videoWidth, videoHeight) else minOf(videoWidth, videoHeight)
        val vh = if (landscape) minOf(videoWidth, videoHeight) else maxOf(videoWidth, videoHeight)
        return SkydiveDisplay(vw, vh, newWidth, newHeight)
    }
}
