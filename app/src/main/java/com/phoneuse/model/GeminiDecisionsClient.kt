package com.phoneuse.model

import com.phoneuse.router.DecisionAction
import com.phoneuse.router.DecisionBatchResult
import com.phoneuse.router.ScreenMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Element candidate passed to Tier 1 Gemini Decisions API (`pick_next_action`).
 */
data class DecisionCandidateElement(
    val id: Int,
    val label: String,
    val role: String = "",
)

/** Request payload for one single-pass batched Decisions API evaluation. */
data class DecisionStepRequest(
    val goal: String,
    val packageName: String,
    val screenMode: ScreenMode,
    val screenSummary: String,
    val elements: List<DecisionCandidateElement>,
    val recentActions: List<String> = emptyList(),
)

/** Outcome of calling the Decisions API endpoint. */
sealed interface DecisionsApiResult {
    data class Ok(val result: DecisionBatchResult, val candidates: Map<String, DecisionAction>) : DecisionsApiResult
    data class RateLimited(val retryAfterMs: Long, val message: String) : DecisionsApiResult
    data class AuthError(val status: Int, val message: String) : DecisionsApiResult
    data class Unavailable(val message: String) : DecisionsApiResult
}

/**
 * Client for Google's Gemini Decisions API (`POST https://generativelanguage.googleapis.com/v1beta/decisions`).
 * Evaluates `pick_next_action` (`choice`), `is_risky_action` (`noul`), and `is_task_done` (`noul`) in ONE
 * batched request generating **0 output tokens** (~150 ms).
 *
 * Never logs API keys or raw screen contents.
 */
class GeminiDecisionsClient(
    rawApiKey: String,
    private val modelId: String = DEFAULT_MODEL,
    private val endpointUrl: String = DEFAULT_ENDPOINT,
    baseHttp: OkHttpClient = OkHttpClient(),
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    private val apiKey: String = rawApiKey.filterNot { it.isWhitespace() || it == '\u200B' || it == '\uFEFF' }
    private val json = Json { ignoreUnknownKeys = true }
    private val http: OkHttpClient = baseHttp.newBuilder()
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var rateLimitedUntilMs: Long = 0L

    /** Evaluates the current UI step in one batched single-pass Decisions request. */
    suspend fun evaluateStep(step: DecisionStepRequest, nowMs: Long = System.currentTimeMillis()): DecisionsApiResult {
        if (apiKey.isBlank()) return DecisionsApiResult.AuthError(401, "Missing Gemini API key")
        if (nowMs < rateLimitedUntilMs) {
            return DecisionsApiResult.RateLimited(rateLimitedUntilMs - nowMs, "Decisions API cooling down after 429")
        }

        val (body, candidates) = buildRequest(step)
        val request = Request.Builder()
            .url(endpointUrl)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return withContext(Dispatchers.IO) {
            val startedNs = System.nanoTime()
            try {
                http.newCall(request).execute().use { response ->
                    val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
                    val raw = response.body?.string().orEmpty()
                    when (response.code) {
                        in 200..299 -> parseResponse(raw, candidates, elapsedMs)
                        401, 403 -> DecisionsApiResult.AuthError(response.code, "Gemini Decisions API rejected key (HTTP ${response.code})")
                        429 -> {
                            val retrySec = response.header("Retry-After")?.toLongOrNull() ?: 15L
                            val retryMs = retrySec.coerceIn(1L, 120L) * 1000L
                            rateLimitedUntilMs = System.currentTimeMillis() + retryMs
                            DecisionsApiResult.RateLimited(retryMs, "Gemini Decisions API rate limited (HTTP 429)")
                        }
                        else -> DecisionsApiResult.Unavailable("Gemini Decisions API HTTP ${response.code}")
                    }
                }
            } catch (e: IOException) {
                DecisionsApiResult.Unavailable("Decisions API network error: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Builds the deterministic sorted JSON payload and reverse key-to-[DecisionAction] map. */
    internal fun buildRequest(step: DecisionStepRequest): Pair<String, Map<String, DecisionAction>> {
        val candidates = linkedMapOf<String, DecisionAction>()
        val visible = step.elements.take(MAX_CANDIDATES)
        for (el in visible) {
            val action = DecisionAction.TapElement(el.id, el.label)
            candidates[action.toOptionKey()] = action
        }
        listOf(
            DecisionAction.NeedTyping,
            DecisionAction.PressBack,
            DecisionAction.ScrollDown,
            DecisionAction.ScrollUp,
            DecisionAction.TaskDone,
        ).forEach { act -> candidates[act.toOptionKey()] = act }

        val sharedInput = buildString {
            appendLine("Goal: ${step.goal}")
            appendLine("Active app: ${step.packageName.ifBlank { "unknown" }}")
            appendLine("Screen mode: ${step.screenMode.name}")
            if (step.recentActions.isNotEmpty()) {
                appendLine("Recent actions: ${step.recentActions.takeLast(5).joinToString(" -> ")}")
            }
            if (step.screenSummary.isNotBlank()) {
                appendLine("Screen elements:")
                appendLine(step.screenSummary.take(MAX_SCREEN_CHARS))
            }
        }

        val payload = buildJsonObject {
            put("model", modelId)
            put("input", sharedInput)
            putJsonObject("questions") {
                putJsonObject(Q_PICK_ACTION) {
                    put("type", "choice")
                    put("instructions", "Pick the single best next UI action to progress toward the user's goal.")
                    putJsonObject("criteria") {
                        for ((key, action) in candidates.entries.sortedBy { it.key }) {
                            val desc = when (action) {
                                is DecisionAction.TapElement -> action.label.ifBlank { "Tap element [${action.elementId}]" }.take(120)
                                DecisionAction.ScrollDown -> "Scroll down to reveal more content"
                                DecisionAction.ScrollUp -> "Scroll up to view earlier content"
                                DecisionAction.PressBack -> "Press the system Back button"
                                DecisionAction.NeedTyping -> "Typing text, composing a message, or multi-step reasoning is required"
                                DecisionAction.TaskDone -> "The user's goal is already completed on this screen"
                            }
                            put(key, desc)
                        }
                    }
                }
                putJsonObject(Q_IS_RISKY) {
                    put("type", "noul")
                    put("instructions", "Does the selected action pay money, change security settings, delete data, or send an external message?")
                    putJsonObject("criteria") {
                        put("true_description", "Payments, checkout, passwords/security, deleting notes/files/items, or sending messages/emails/posts.")
                        put("false_description", "Safe read-only navigation, opening apps, searching, scrolling, or selecting a non-destructive item.")
                    }
                }
                putJsonObject(Q_IS_DONE) {
                    put("type", "noul")
                    put("instructions", "Has the user's goal already been completed on this screen?")
                    putJsonObject("criteria") {
                        put("true_description", "The requested search results, opened page, deleted item confirmation, or final state is visibly achieved.")
                        put("false_description", "More taps, typing, scrolling, or confirmation are still needed.")
                    }
                }
            }
        }
        return payload.toString() to candidates
    }

    internal fun parseResponse(
        rawBody: String,
        candidates: Map<String, DecisionAction>,
        latencyMs: Long,
    ): DecisionsApiResult {
        return try {
            val root = json.parseToJsonElement(rawBody).jsonObject
            val answers = root["answers"]?.jsonObject
                ?: return DecisionsApiResult.Unavailable("Decisions response missing 'answers'")

            val pickObj = answers[Q_PICK_ACTION]?.jsonObject
                ?: return DecisionsApiResult.Unavailable("Decisions response missing '$Q_PICK_ACTION'")
            val probObj = pickObj["probabilities"]?.jsonObject
                ?: return DecisionsApiResult.Unavailable("Decisions response missing probabilities")

            val probs = linkedMapOf<String, Double>()
            for ((k, v) in probObj) {
                val p = v.jsonPrimitive.doubleOrNull
                    ?: return DecisionsApiResult.Unavailable("Non-numeric probability for '$k'")
                if (p.isNaN() || p < 0.0 || p > 1.0) {
                    return DecisionsApiResult.Unavailable("Probability out of [0, 1] bounds for '$k': $p")
                }
                probs[k] = p
            }

            val riskyP = readNoul(answers, Q_IS_RISKY)
                ?: return DecisionsApiResult.Unavailable("Invalid or missing '$Q_IS_RISKY'")
            val doneP = readNoul(answers, Q_IS_DONE)
                ?: return DecisionsApiResult.Unavailable("Invalid or missing '$Q_IS_DONE'")

            val inputTokens = root["usage"]?.jsonObject?.get("total_input_tokens")?.jsonPrimitive?.intOrNull ?: 0

            DecisionsApiResult.Ok(
                result = DecisionBatchResult(
                    probabilities = probs,
                    riskyProbability = riskyP,
                    doneProbability = doneP,
                    modelId = modelId,
                    latencyMs = latencyMs,
                    inputTokens = inputTokens,
                ),
                candidates = candidates,
            )
        } catch (e: Exception) {
            DecisionsApiResult.Unavailable("Failed to parse Decisions API response: ${e.javaClass.simpleName}")
        }
    }

    private fun readNoul(answers: JsonObject, key: String): Double? {
        val value = answers[key]?.jsonObject?.get("noul")?.jsonPrimitive?.doubleOrNull ?: return null
        if (value.isNaN() || value < 0.0 || value > 1.0) return null
        return value
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-decision-1"
        const val DEFAULT_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/decisions"
        const val DEFAULT_TIMEOUT_MS = 2500L
        const val MAX_CANDIDATES = 40
        const val MAX_SCREEN_CHARS = 6000
        const val Q_PICK_ACTION = "pick_next_action"
        const val Q_IS_RISKY = "is_risky_action"
        const val Q_IS_DONE = "is_task_done"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
