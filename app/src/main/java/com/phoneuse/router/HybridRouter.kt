package com.phoneuse.router

import com.phoneuse.model.DecisionCandidateElement
import com.phoneuse.model.DecisionStepRequest
import com.phoneuse.model.DecisionsApiResult
import com.phoneuse.model.GeminiDecisionsClient
import com.phoneuse.model.InputItem
import com.phoneuse.screen.CompressedScreen
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Telemetry tag for which intelligence tier handled a step. */
enum class BrainTier(val tag: String) {
    TIER_0_LOCAL("T0"),
    TIER_1_DECISIONS("T1"),
    TIER_2_GENERATIVE("T2"),
}

/** Immediate Tier 0 action resolved before calling any cloud API (0 ms, $0). */
sealed interface InitialRoute {
    data class OpenUri(val uri: String, val appPackage: String?, val query: String?, val label: String) : InitialRoute
    data class OpenApp(val appPackage: String, val appName: String, val structuredTarget: String? = null, val action: String? = null) : InitialRoute
    data class DrawShape(val shape: GestureGeometry.Shape) : InitialRoute
    data class SearchPersonal(val query: String) : InitialRoute
    data class TapOrdinal(val oneBasedIndex: Int) : InitialRoute
    data object ShowNumbers : InitialRoute
    data object PassToCloud : InitialRoute
}

/** Result of evaluating one live UI step through Tier 1 Decisions API. */
sealed interface RouterStep {
    data class Done(val summary: String, val tier: BrainTier, val latencyMs: Long = 0L) : RouterStep

    data class ExecuteCall(
        val call: InputItem.FunctionCall,
        val description: String,
        val tier: BrainTier,
        val requiresConfirmation: Boolean = false,
        val riskyProbability: Double = 0.0,
        val confidence: Double = 1.0,
        val latencyMs: Long = 0L,
    ) : RouterStep

    data class Escalate(
        val reason: String,
        val tier: BrainTier = BrainTier.TIER_2_GENERATIVE,
        val latencyMs: Long = 0L,
    ) : RouterStep
}

/**
 * 3-Tier Hybrid Brain Router:
 * - **Tier 0 (Local Engine, 0 ms, $0)**: Direct Android deep-links (e.g. YouTube search), app launches,
 *   vector drawing, personal search, ordinals, and live `ScreenMode` classification.
 * - **Tier 1 (Gemini Decisions API, ~150 ms, 0 output tokens)**: Single batched call per UI step for
 *   tapping, scrolling, back, risk gating, and task-completion verification.
 * - **Tier 2 (gemini-3.5-flash-lite)**: Full generative planning, typing novel text, and ambiguous UI fallback.
 */
class HybridRouter(
    private val decisionsClient: GeminiDecisionsClient?,
    private val maxTier1Steps: Int = DEFAULT_MAX_TIER1_STEPS,
) {
    /** Optional parsed text payload from Tier 0 (e.g. search query) to avoid Tier 2 calls when typing known text. */
    var parsedQuery: String? = null
        private set

    var parsedAction: String? = null
        private set

    var parsedTarget: String? = null
        private set

    private var tier1StepsUsed = 0
    private var lastDecisionLatencyMs = 0L

    /** Evaluates the initial user command at Tier 0 (0 ms, $0, offline). */
    fun routeInitial(goal: String): InitialRoute {
        tier1StepsUsed = 0
        parsedQuery = null
        parsedAction = null
        parsedTarget = null

        return when (val intent = LocalIntentParser.parse(goal)) {
            is ParsedIntent.SearchInApp -> {
                parsedQuery = intent.query
                val deepLink = intent.deepLinkUri
                if (deepLink != null) {
                    InitialRoute.OpenUri(
                        uri = deepLink,
                        appPackage = intent.packageName,
                        query = intent.query,
                        label = "Search ${intent.appName} for \"${intent.query}\"",
                    )
                } else if (intent.packageName != null) {
                    InitialRoute.OpenApp(intent.packageName, intent.appName)
                } else {
                    InitialRoute.PassToCloud
                }
            }

            is ParsedIntent.OpenAndAct -> {
                parsedAction = intent.action
                parsedTarget = intent.target
                if (intent.packageName != null) {
                    InitialRoute.OpenApp(
                        appPackage = intent.packageName,
                        appName = intent.appName,
                        structuredTarget = intent.target,
                        action = intent.action,
                    )
                } else {
                    InitialRoute.PassToCloud
                }
            }

            is ParsedIntent.OpenApp -> {
                if (intent.packageName != null) {
                    InitialRoute.OpenApp(intent.packageName, intent.appName)
                } else {
                    InitialRoute.PassToCloud
                }
            }

            is ParsedIntent.DrawShape -> InitialRoute.DrawShape(intent.shape)
            is ParsedIntent.SearchPersonal -> InitialRoute.SearchPersonal(intent.query)
            is ParsedIntent.TapOrdinal -> InitialRoute.TapOrdinal(intent.oneBasedIndex)
            ParsedIntent.ShowNumbers -> InitialRoute.ShowNumbers
            is ParsedIntent.SendMessage -> {
                parsedQuery = intent.body
                parsedTarget = intent.recipient
                val pkg = intent.channel.packageName
                if (pkg != null) {
                    InitialRoute.OpenApp(pkg, intent.channel.displayName, structuredTarget = intent.recipient, action = "send")
                } else {
                    InitialRoute.PassToCloud
                }
            }

            is ParsedIntent.Unknown -> InitialRoute.PassToCloud
        }
    }

    /** Classifies a [CompressedScreen] into a [ScreenMode] without needing raw AccessibilityNodeInfo. */
    fun classifyCompressed(screen: CompressedScreen): ScreenMode {
        val nodes = screen.elements.values
        return ScreenClassifier.classifySignals(
            packageName = screen.packageName.orEmpty(),
            hasPasswordNode = nodes.any { it.password },
            hasEditableNode = nodes.any { it.editable },
            hasScrollableList = nodes.any { it.scrollable },
            hasSeekOrPlayer = nodes.any { it.hasRange || it.viewId.orEmpty().lowercase().contains("player") },
            hasCanvas = nodes.any { it.className.orEmpty().lowercase().contains("canvas") },
            labels = screen.labels.values.map { it.lowercase() },
            viewIds = nodes.mapNotNull { it.viewId?.lowercase() },
        )
    }

    /**
     * Evaluates one observed screen via Tier 1 Gemini Decisions API (~150 ms, 0 output tokens).
     * Returns [RouterStep.Escalate] cleanly whenever Tier 1 is off, rate-limited, ambiguous, or needs typing.
     */
    suspend fun decideStep(
        goal: String,
        screen: CompressedScreen,
        screenVersion: Long,
        recentActions: List<String>,
        callId: String,
    ): RouterStep {
        val client = decisionsClient ?: return RouterStep.Escalate("Decisions API disabled")
        if (tier1StepsUsed >= maxTier1Steps) return RouterStep.Escalate("Tier 1 step budget reached ($maxTier1Steps)")
        if (screen.captureBlocked) return RouterStep.Escalate("Screen capture blocked")

        val mode = classifyCompressed(screen)
        if (mode == ScreenMode.PROTECTED) {
            return RouterStep.Escalate("Protected screen requires hand-off or careful Tier 2 review")
        }

        val candidates = screen.elements.entries
            .sortedBy { it.key }
            .take(GeminiDecisionsClient.MAX_CANDIDATES)
            .map { (id, node) ->
                val rawLabel = screen.labels[id]
                    ?: node.text
                    ?: node.contentDescription
                    ?: node.hint
                    ?: node.className?.substringAfterLast('.')
                    ?: "Element $id"
                DecisionCandidateElement(id = id, label = rawLabel.trim().take(120))
            }

        if (candidates.isEmpty()) {
            return RouterStep.Escalate("No accessible UI elements; escalating to Tier 2 vision")
        }

        val req = DecisionStepRequest(
            goal = buildEnrichedGoal(goal),
            packageName = screen.packageName.orEmpty(),
            screenMode = mode,
            screenSummary = screen.text.take(GeminiDecisionsClient.MAX_SCREEN_CHARS),
            elements = candidates,
            recentActions = recentActions,
        )

        val apiResult = client.evaluateStep(req)
        return when (apiResult) {
            is DecisionsApiResult.RateLimited -> RouterStep.Escalate(apiResult.message)
            is DecisionsApiResult.AuthError -> RouterStep.Escalate(apiResult.message)
            is DecisionsApiResult.Unavailable -> RouterStep.Escalate(apiResult.message)
            is DecisionsApiResult.Ok -> {
                tier1StepsUsed++
                lastDecisionLatencyMs = apiResult.result.latencyMs
                val verdict = DecisionPolicy.evaluate(apiResult.result, apiResult.candidates)
                mapVerdictToStep(verdict, callId, screenVersion, apiResult.result.latencyMs, screen)
            }
        }
    }

    private fun buildEnrichedGoal(goal: String): String = buildString {
        append(goal)
        val q = parsedQuery
        val a = parsedAction
        val t = parsedTarget
        if (!q.isNullOrBlank()) append(" [known_text=\"$q\"]")
        if (!a.isNullOrBlank() && !t.isNullOrBlank()) append(" [intent=$a target=\"$t\"]")
    }

    private fun mapVerdictToStep(
        verdict: DecisionOutcome,
        callId: String,
        screenVersion: Long,
        latencyMs: Long,
        screen: CompressedScreen,
    ): RouterStep = when (verdict) {
        is DecisionOutcome.Done -> RouterStep.Done(
            summary = "Done.",
            tier = BrainTier.TIER_1_DECISIONS,
            latencyMs = latencyMs,
        )

        is DecisionOutcome.Execute -> {
            // Fast optimization: if Tier 1 chose an editable field and Tier 0 already parsed the exact query text,
            // type it immediately without spending a generative Tier 2 call!
            val knownText = parsedQuery
            if (verdict.action is DecisionAction.TapElement &&
                !knownText.isNullOrBlank() &&
                screen.elements[verdict.action.elementId]?.editable == true
            ) {
                parsedQuery = null // consume once
                val call = InputItem.FunctionCall(
                    callId = callId,
                    name = "type_text",
                    arguments = buildJsonObject {
                        put("index", verdict.action.elementId)
                        put("text", knownText)
                        put("submit", true)
                        put("screen_version", screenVersion)
                    }.toString(),
                )
                RouterStep.ExecuteCall(
                    call = call,
                    description = "Type \"$knownText\" into [${verdict.action.elementId}]",
                    tier = BrainTier.TIER_1_DECISIONS,
                    confidence = verdict.topProbability,
                    latencyMs = latencyMs,
                )
            } else {
                val (call, desc) = toToolCall(verdict.action, callId, screenVersion, risk = "none")
                RouterStep.ExecuteCall(
                    call = call,
                    description = desc,
                    tier = BrainTier.TIER_1_DECISIONS,
                    confidence = verdict.topProbability,
                    latencyMs = latencyMs,
                )
            }
        }

        is DecisionOutcome.RequireConfirmation -> {
            // Force OpenPhoneUse's safety confirmation gate by tagging the risk declaration!
            val declaredRisk = when (parsedAction) {
                "delete" -> "delete"
                "send" -> "send"
                else -> "send"
            }
            val (call, desc) = toToolCall(verdict.action, callId, screenVersion, risk = declaredRisk)
            RouterStep.ExecuteCall(
                call = call,
                description = desc,
                tier = BrainTier.TIER_1_DECISIONS,
                requiresConfirmation = true,
                riskyProbability = verdict.riskyProbability,
                confidence = verdict.topProbability,
                latencyMs = latencyMs,
            )
        }

        is DecisionOutcome.Ambiguous -> RouterStep.Escalate(
            reason = verdict.reason,
            latencyMs = latencyMs,
        )

        is DecisionOutcome.EscalateToTier2 -> RouterStep.Escalate(
            reason = verdict.reason,
            latencyMs = latencyMs,
        )
    }

    private fun toToolCall(
        action: DecisionAction,
        callId: String,
        screenVersion: Long,
        risk: String,
    ): Pair<InputItem.FunctionCall, String> = when (action) {
        is DecisionAction.TapElement -> InputItem.FunctionCall(
            callId = callId,
            name = "tap",
            arguments = buildJsonObject {
                put("index", action.elementId)
                put("screen_version", screenVersion)
                if (risk != "none") {
                    put("risk", risk)
                    put("risk_reason", "Flagged by Gemini Decisions API safety check")
                }
            }.toString(),
        ) to "Tap ${action.label.ifBlank { "[${action.elementId}]" }}"

        DecisionAction.ScrollDown -> InputItem.FunctionCall(
            callId = callId,
            name = "scroll",
            arguments = buildJsonObject { put("direction", "down") }.toString(),
        ) to "Scroll down"

        DecisionAction.ScrollUp -> InputItem.FunctionCall(
            callId = callId,
            name = "scroll",
            arguments = buildJsonObject { put("direction", "up") }.toString(),
        ) to "Scroll up"

        DecisionAction.PressBack -> InputItem.FunctionCall(
            callId = callId,
            name = "press_key",
            arguments = buildJsonObject { put("key", "back") }.toString(),
        ) to "Press back"

        DecisionAction.NeedTyping, DecisionAction.TaskDone -> error("Handled before toToolCall: $action")
    }

    companion object {
        const val DEFAULT_MAX_TIER1_STEPS = 12
    }
}
