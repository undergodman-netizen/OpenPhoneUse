package com.phoneuse.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenClassifierTest {

    @Test
    fun classifiesAllCoreScreenModes() {
        assertEquals(ScreenMode.PROTECTED, ScreenClassifier.classifySignals("com.example.app", hasPasswordNode = true))
        assertEquals(ScreenMode.PROTECTED, ScreenClassifier.classifySignals("com.google.android.apps.walletnfcrel"))
        assertEquals(ScreenMode.CHAT_THREAD, ScreenClassifier.classifySignals("com.whatsapp", hasEditableNode = true))
        assertEquals(ScreenMode.FEED_LIST, ScreenClassifier.classifySignals("com.whatsapp", hasEditableNode = false, hasScrollableList = true))
        assertEquals(ScreenMode.SEARCH_APP, ScreenClassifier.classifySignals("com.google.android.youtube", hasScrollableList = true))
        assertEquals(ScreenMode.MEDIA_PLAYER, ScreenClassifier.classifySignals("com.google.android.youtube", hasSeekOrPlayer = true))
        assertEquals(ScreenMode.NOTES_CANVAS, ScreenClassifier.classifySignals("com.google.android.keep", hasCanvas = true))
        assertEquals(ScreenMode.TEXT_EDITOR, ScreenClassifier.classifySignals("com.example.editor", hasEditableNode = true, hasScrollableList = false))
        assertEquals(ScreenMode.BROWSER, ScreenClassifier.classifySignals("com.android.chrome"))
        assertEquals(ScreenMode.HOME, ScreenClassifier.classifySignals("com.google.android.apps.nexuslauncher"))
    }

    @Test
    fun bareUtterancesAdaptToScreenMode() {
        val send = ScreenClassifier.interpretBareUtterance(ScreenMode.CHAT_THREAD, "good morning")
        assertTrue(send is ContextualAction.ArmChatSend)
        assertEquals(1500L, (send as ContextualAction.ArmChatSend).cancelDelayMs)
        assertEquals("good morning", send.text)

        val search = ScreenClassifier.interpretBareUtterance(ScreenMode.SEARCH_APP, "carnatic flute")
        assertEquals(ContextualAction.TriggerSearch("carnatic flute"), search)

        val tap = ScreenClassifier.interpretBareUtterance(ScreenMode.FEED_LIST, "second one")
        assertEquals(ContextualAction.TapItem(2), tap)

        assertEquals(ContextualAction.BlockedProtected, ScreenClassifier.interpretBareUtterance(ScreenMode.PROTECTED, "1234"))
    }
}
