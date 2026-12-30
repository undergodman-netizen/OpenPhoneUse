package com.phoneuse.model

import com.phoneuse.router.DecisionAction
import com.phoneuse.router.DecisionOutcome
import com.phoneuse.router.DecisionPolicy
import com.phoneuse.router.ScreenMode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GeminiDecisionsClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sampleStep() = DecisionStepRequest(
        goal = "Open Keep Notes and delete Groceries",
        packageName = "com.google.android.keep",
        screenMode = ScreenMode.NOTES_CANVAS,
        screenSummary = "[1] Groceries\n[2] Work ideas\n[3] New note",
        elements = listOf(
            DecisionCandidateElement(1, "Groceries"),
            DecisionCandidateElement(2, "Work ideas"),
            DecisionCandidateElement(3, "New note"),
        ),
    )

    @Test
    fun sendsBatchedChoiceAndNoulAndParsesCalibratedDecision() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "answers": {
                        "pick_next_action": {
                          "type": "choice",
                          "choice": "el_001",
                          "confidence": 0.93,
                          "probabilities": {
                            "el_001": 0.93,
                            "el_002": 0.04,
                            "el_003": 0.01,
                            "zz_need_typing": 0.01,
                            "zz_press_back": 0.00,
                            "zz_scroll_down": 0.01,
                            "zz_scroll_up": 0.00,
                            "zz_task_done": 0.00
                          }
                        },
                        "is_risky_action": { "type": "noul", "noul": 0.08, "confidence": 0.92 },
                        "is_task_done": { "type": "noul", "noul": 0.02, "confidence": 0.98 }
                      },
                      "usage": { "total_input_tokens": 140, "total_output_tokens": 0, "total_tokens": 140 }
                    }
                    """.trimIndent(),
                ),
        )

        val client = GeminiDecisionsClient(
            rawApiKey = "AIzaTestKey123",
            modelId = "gemini-decision-1",
            endpointUrl = server.url("/v1beta/decisions").toString(),
            baseHttp = OkHttpClient(),
        )
        val res = client.evaluateStep(sampleStep())
        assertTrue(res is DecisionsApiResult.Ok)
        res as DecisionsApiResult.Ok

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1beta/decisions", recorded.path)
        assertEquals("AIzaTestKey123", recorded.getHeader("x-goog-api-key"))

        val reqJson = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("gemini-decision-1", reqJson["model"]!!.jsonPrimitive.content)
        val questions = reqJson["questions"]!!.jsonObject
        assertEquals("choice", questions["pick_next_action"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("noul", questions["is_risky_action"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("noul", questions["is_task_done"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        val policy = DecisionPolicy.evaluate(res.result, res.candidates)
        assertTrue(policy is DecisionOutcome.Execute)
        assertEquals(DecisionAction.TapElement(1, "Groceries"), (policy as DecisionOutcome.Execute).action)
    }

    @Test
    fun rejectsOutOfBoundsProbability() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "answers": {
                        "pick_next_action": { "type": "choice", "probabilities": { "el_001": 1.25 } },
                        "is_risky_action": { "type": "noul", "noul": 0.05 },
                        "is_task_done": { "type": "noul", "noul": 0.05 }
                      }
                    }
                    """.trimIndent(),
                ),
        )
        val client = GeminiDecisionsClient("AIzaTest", endpointUrl = server.url("/v1beta/decisions").toString())
        val res = client.evaluateStep(sampleStep())
        assertTrue(res is DecisionsApiResult.Unavailable)
    }

    @Test
    fun handles401And429Cleanly() = runTest {
        val client = GeminiDecisionsClient("AIzaTest", endpointUrl = server.url("/v1beta/decisions").toString())

        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        assertTrue(client.evaluateStep(sampleStep()) is DecisionsApiResult.AuthError)

        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "5"))
        val limited = client.evaluateStep(sampleStep())
        assertTrue(limited is DecisionsApiResult.RateLimited)
        assertEquals(5000L, (limited as DecisionsApiResult.RateLimited).retryAfterMs)

        // Second immediate call stays in local cooldown without hitting network.
        assertTrue(client.evaluateStep(sampleStep()) is DecisionsApiResult.RateLimited)
        assertEquals(2, server.requestCount)
    }
}
