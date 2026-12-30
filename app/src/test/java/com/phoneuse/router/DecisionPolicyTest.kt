package com.phoneuse.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionPolicyTest {

    private val candidates = mapOf(
        "el_001" to DecisionAction.TapElement(1, "Search"),
        "el_002" to DecisionAction.TapElement(2, "Home"),
        "zz_scroll_down" to DecisionAction.ScrollDown,
        "zz_need_typing" to DecisionAction.NeedTyping,
        "zz_task_done" to DecisionAction.TaskDone,
    )

    @Test
    fun doneThresholdFinishesImmediately() {
        val outcome = DecisionPolicy.evaluate(
            DecisionBatchResult(
                probabilities = mapOf("el_001" to 0.92),
                riskyProbability = 0.05,
                doneProbability = 0.88,
                modelId = "gemini-decision-1",
            ),
            candidates,
        )
        assertTrue(outcome is DecisionOutcome.Done)
    }

    @Test
    fun riskyActionForcesConfirmationEvenWithHighConfidence() {
        val outcome = DecisionPolicy.evaluate(
            DecisionBatchResult(
                probabilities = mapOf("el_001" to 0.95, "el_002" to 0.03),
                riskyProbability = 0.62,
                doneProbability = 0.05,
                modelId = "gemini-decision-1",
            ),
            candidates,
        )
        assertTrue(outcome is DecisionOutcome.RequireConfirmation)
        assertEquals(DecisionAction.TapElement(1, "Search"), (outcome as DecisionOutcome.RequireConfirmation).action)
    }

    @Test
    fun highConfidenceWideMarginExecutesImmediately() {
        val outcome = DecisionPolicy.evaluate(
            DecisionBatchResult(
                probabilities = mapOf("el_001" to 0.91, "el_002" to 0.07),
                riskyProbability = 0.02,
                doneProbability = 0.02,
                modelId = "gemini-decision-1",
            ),
            candidates,
        )
        assertTrue(outcome is DecisionOutcome.Execute)
        assertEquals(DecisionAction.TapElement(1, "Search"), (outcome as DecisionOutcome.Execute).action)
    }

    @Test
    fun narrowMarginReturnsAmbiguous() {
        val outcome = DecisionPolicy.evaluate(
            DecisionBatchResult(
                probabilities = mapOf("el_001" to 0.86, "el_002" to 0.70),
                riskyProbability = 0.02,
                doneProbability = 0.02,
                modelId = "gemini-decision-1",
            ),
            candidates,
        )
        assertTrue(outcome is DecisionOutcome.Ambiguous)
        assertEquals(2, (outcome as DecisionOutcome.Ambiguous).topCandidates.size)
    }

    @Test
    fun needTypingAndLowConfidenceEscalateToTier2() {
        val typing = DecisionPolicy.evaluate(
            DecisionBatchResult(
                probabilities = mapOf("zz_need_typing" to 0.94, "el_001" to 0.04),
                riskyProbability = 0.02,
                doneProbability = 0.01,
                modelId = "gemini-decision-1",
            ),
            candidates,
        )
        assertTrue(typing is DecisionOutcome.EscalateToTier2)

        val low = DecisionPolicy.evaluate(
            DecisionBatchResult(
                probabilities = mapOf("el_001" to 0.42, "el_002" to 0.35),
                riskyProbability = 0.02,
                doneProbability = 0.01,
                modelId = "gemini-decision-1",
            ),
            candidates,
        )
        assertTrue(low is DecisionOutcome.EscalateToTier2)
    }
}
