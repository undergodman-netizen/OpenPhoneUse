package com.phoneuse.router

/** Candidate actions evaluated by Gemini Decisions API (`pick_next_action`). */
sealed interface DecisionAction {
    data class TapElement(val elementId: Int, val label: String = "") : DecisionAction
    data object ScrollDown : DecisionAction
    data object ScrollUp : DecisionAction
    data object PressBack : DecisionAction
    data object NeedTyping : DecisionAction
    data object TaskDone : DecisionAction

    /** Deterministic UTF-8 sorted option key for the Gemini Decisions API `choice` schema. */
    fun toOptionKey(): String = when (this) {
        is TapElement -> "el_%03d".format(elementId)
        NeedTyping -> "zz_need_typing"
        PressBack -> "zz_press_back"
        ScrollDown -> "zz_scroll_down"
        ScrollUp -> "zz_scroll_up"
        TaskDone -> "zz_task_done"
    }
}

/** Calibrated output from a single batched Gemini Decisions API call. */
data class DecisionBatchResult(
    val probabilities: Map<String, Double>,
    val riskyProbability: Double,
    val doneProbability: Double,
    val modelId: String,
    val latencyMs: Long = 0L,
    val inputTokens: Int = 0,
)

/** Action verdict produced by [DecisionPolicy.evaluate]. */
sealed interface DecisionOutcome {
    data class Done(val probability: Double) : DecisionOutcome
    data class RequireConfirmation(val action: DecisionAction, val riskyProbability: Double, val topProbability: Double) : DecisionOutcome
    data class Execute(val action: DecisionAction, val topProbability: Double, val margin: Double) : DecisionOutcome
    data class Ambiguous(val topCandidates: List<Pair<DecisionAction, Double>>, val reason: String) : DecisionOutcome
    data class EscalateToTier2(val reason: String) : DecisionOutcome
}

/**
 * Pure probability-to-action policy for Tier 1 Gemini Decisions API.
 * Thresholds sit safely within the API's `[0.01, 0.99]` `noul` probability range.
 */
object DecisionPolicy {
    const val DONE_THRESHOLD = 0.85
    const val RISKY_THRESHOLD = 0.50
    const val EXECUTE_THRESHOLD = 0.85
    const val MIN_MARGIN = 0.20
    const val AMBIGUOUS_FLOOR = 0.55

    fun evaluate(
        result: DecisionBatchResult,
        candidates: Map<String, DecisionAction>,
    ): DecisionOutcome {
        val pDone = result.doneProbability.coerceIn(0.0, 1.0)
        val pRisky = result.riskyProbability.coerceIn(0.0, 1.0)

        // 1. Verified completion wins immediately.
        if (pDone >= DONE_THRESHOLD) {
            return DecisionOutcome.Done(pDone)
        }

        // 2. Rank known candidate actions by calibrated probability (ties broken deterministically by key).
        val ranked = result.probabilities.entries
            .mapNotNull { (key, rawP) ->
                val action = candidates[key] ?: return@mapNotNull null
                Triple(key, action, rawP.coerceIn(0.0, 1.0))
            }
            .sortedWith(compareByDescending<Triple<String, DecisionAction, Double>> { it.third }.thenBy { it.first })

        if (ranked.isEmpty()) {
            return DecisionOutcome.EscalateToTier2("No valid action probabilities returned")
        }

        val (_, topAction, pTop) = ranked[0]
        val pSecond = ranked.getOrNull(1)?.third ?: 0.0
        val margin = pTop - pSecond

        // 3. Explicit task_done choice with strong confidence.
        if (topAction is DecisionAction.TaskDone && pTop >= EXECUTE_THRESHOLD) {
            return DecisionOutcome.Done(pTop)
        }

        // 4. Risky action NEVER auto-executes without confirmation (OpenPhoneUse safety rule).
        if (pRisky >= RISKY_THRESHOLD) {
            return if (topAction is DecisionAction.NeedTyping) {
                DecisionOutcome.EscalateToTier2("Risky step requires text input/planning")
            } else {
                DecisionOutcome.RequireConfirmation(topAction, pRisky, pTop)
            }
        }

        // 5. Typing/text generation cannot be done by 0-output-token Decisions API.
        if (topAction is DecisionAction.NeedTyping) {
            return DecisionOutcome.EscalateToTier2("Action requires text generation or typing")
        }

        // 6. High-confidence, wide-margin safe step -> execute immediately (~150 ms).
        if (pTop >= EXECUTE_THRESHOLD && margin >= MIN_MARGIN) {
            return DecisionOutcome.Execute(topAction, pTop, margin)
        }

        // 7. Medium confidence or narrow margin -> surface top 2-3 options or escalate once to Tier 2.
        if (pTop >= AMBIGUOUS_FLOOR) {
            val top3 = ranked.take(3).map { it.second to it.third }
            val reason = if (margin < MIN_MARGIN) {
                "Narrow confidence margin (${"%.2f".format(margin)})"
            } else {
                "Moderate confidence (${"%.2f".format(pTop)})"
            }
            return DecisionOutcome.Ambiguous(top3, reason)
        }

        // 8. Low confidence -> escalate to Tier 2 (gemini-3.5-flash-lite).
        return DecisionOutcome.EscalateToTier2("Low top confidence (${"%.2f".format(pTop)})")
    }
}
