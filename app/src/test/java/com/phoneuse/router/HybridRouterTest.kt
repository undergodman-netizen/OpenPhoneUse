package com.phoneuse.router

import com.phoneuse.model.GeminiDecisionsClient
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HybridRouterTest {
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

    private fun keepScreen(elements: Map<Int, UiNode>, labels: Map<Int, String>) = CompressedScreen(
        text = labels.entries.joinToString("\n") { "[${it.key}] ${it.value}" },
        elements = elements,
        labels = labels,
        packageName = "com.google.android.keep",
        fullLabels = labels,
        displayWidth = 1080,
        displayHeight = 2400,
    )

    @Test
    fun youtubeSearchUsesTier0InstantDeepLink() {
        val router = HybridRouter(decisionsClient = null)
        val initial = router.routeInitial("open YouTube and search for FIDE Chess 2026")
        assertTrue(initial is InitialRoute.OpenUri)
        initial as InitialRoute.OpenUri
        assertEquals("com.google.android.youtube", initial.appPackage)
        assertEquals("FIDE Chess 2026", initial.query)
        assertTrue(initial.uri.contains("youtube.com/results"))
        assertTrue(initial.uri.contains("FIDE+Chess+2026"))
    }

    @Test
    fun keepNotesDeleteUsesTier0OpenThenTier1SafetyConfirmation() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "answers": {
                    "pick_next_action": {
                      "type": "choice",
                      "probabilities": { "el_001": 0.94, "el_002": 0.04, "zz_need_typing": 0.01, "zz_task_done": 0.01 }
                    },
                    "is_risky_action": { "type": "noul", "noul": 0.06 },
                    "is_task_done": { "type": "noul", "noul": 0.02 }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "answers": {
                    "pick_next_action": {
                      "type": "choice",
                      "probabilities": { "el_001": 0.96, "el_002": 0.02, "zz_need_typing": 0.01, "zz_task_done": 0.01 }
                    },
                    "is_risky_action": { "type": "noul", "noul": 0.88 },
                    "is_task_done": { "type": "noul", "noul": 0.02 }
                  }
                }
                """.trimIndent(),
            ),
        )

        val client = GeminiDecisionsClient("AIzaTest", endpointUrl = server.url("/v1beta/decisions").toString())
        val router = HybridRouter(client)

        val initial = router.routeInitial("open Keep Notes and delete the note called Groceries")
        assertTrue(initial is InitialRoute.OpenApp)
        assertEquals("com.google.android.keep", (initial as InitialRoute.OpenApp).appPackage)

        // Step 1: pick Groceries note (safe)
        val noteNode = UiNode(1, listOf(0), "TextView", "Groceries", null, null, null, Bounds(0, 100, 500, 220), clickable = true)
        val otherNode = UiNode(1, listOf(1), "TextView", "Work", null, null, null, Bounds(500, 100, 1000, 220), clickable = true)
        val step1 = router.decideStep(
            goal = "open Keep Notes and delete the note called Groceries",
            screen = keepScreen(mapOf(1 to noteNode, 2 to otherNode), mapOf(1 to "Groceries", 2 to "Work")),
            screenVersion = 1L,
            recentActions = listOf("open_app com.google.android.keep"),
            callId = "t1_1",
        )
        assertTrue(step1 is RouterStep.ExecuteCall)
        assertEquals(BrainTier.TIER_1_DECISIONS, (step1 as RouterStep.ExecuteCall).tier)
        assertEquals(false, step1.requiresConfirmation)
        assertTrue(step1.call.arguments.contains("\"screen_version\":1"))

        // Step 2: pick Delete menu item -> Decisions API flags risky=0.88 -> mandatory confirmation!
        val delNode = UiNode(1, listOf(0), "TextView", "Delete", null, null, null, Bounds(100, 900, 600, 1020), clickable = true)
        val step2 = router.decideStep(
            goal = "open Keep Notes and delete the note called Groceries",
            screen = keepScreen(mapOf(1 to delNode, 2 to otherNode), mapOf(1 to "Delete", 2 to "Cancel")),
            screenVersion = 2L,
            recentActions = listOf("open_app com.google.android.keep", "tap Groceries"),
            callId = "t1_2",
        )
        assertTrue(step2 is RouterStep.ExecuteCall)
        step2 as RouterStep.ExecuteCall
        assertTrue(step2.requiresConfirmation)
        assertTrue(step2.call.arguments.contains("\"risk\":\"delete\""))
        assertTrue(step2.call.arguments.contains("\"screen_version\":2"))
    }
}
