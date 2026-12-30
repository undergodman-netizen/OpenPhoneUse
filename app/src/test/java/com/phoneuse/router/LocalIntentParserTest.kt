package com.phoneuse.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalIntentParserTest {

    @Test
    fun parsesOrderIndependentSendMessageWithStrippedChannel() {
        val p1 = LocalIntentParser.parse("send a message to Amma telling that I am coming tomorrow via WhatsApp")
        assertTrue(p1 is ParsedIntent.SendMessage)
        p1 as ParsedIntent.SendMessage
        assertEquals(MessageChannel.WHATSAPP, p1.channel)
        assertEquals("Amma", p1.recipient)
        assertEquals("I am coming tomorrow", p1.body)

        val p2 = LocalIntentParser.parse("via Telegram message Rahul saying running 10 mins late")
        assertTrue(p2 is ParsedIntent.SendMessage)
        p2 as ParsedIntent.SendMessage
        assertEquals(MessageChannel.TELEGRAM, p2.channel)
        assertEquals("Rahul", p2.recipient)
        assertEquals("running 10 mins late", p2.body)
    }

    @Test
    fun parsesYouTubeSearchFastPathWithDeepLink() {
        val p = LocalIntentParser.parse("open YouTube and search for FIDE Chess 2026")
        assertTrue(p is ParsedIntent.SearchInApp)
        p as ParsedIntent.SearchInApp
        assertEquals("YouTube", p.appName)
        assertEquals("com.google.android.youtube", p.packageName)
        assertEquals("FIDE Chess 2026", p.query)
        assertNotNull(p.deepLinkUri)
        assertTrue(p.deepLinkUri!!.contains("FIDE+Chess+2026"))

        val p2 = LocalIntentParser.parse("search carnatic flute on YouTube")
        assertTrue(p2 is ParsedIntent.SearchInApp)
        assertEquals("carnatic flute", (p2 as ParsedIntent.SearchInApp).query)
    }

    @Test
    fun parsesKeepNotesDeleteIntent() {
        val p = LocalIntentParser.parse("open Keep Notes and delete the note called Groceries")
        assertTrue(p is ParsedIntent.OpenAndAct)
        p as ParsedIntent.OpenAndAct
        assertEquals("com.google.android.keep", p.packageName)
        assertEquals("delete", p.action)
        assertEquals("Groceries", p.target)

        val p2 = LocalIntentParser.parse("delete note named Trip Plan in Keep Notes")
        assertTrue(p2 is ParsedIntent.OpenAndAct)
        assertEquals("Trip Plan", (p2 as ParsedIntent.OpenAndAct).target)
    }

    @Test
    fun parsesDrawShapeOrdinalShowNumbersAndPersonalSearch() {
        assertEquals(ParsedIntent.DrawShape(GestureGeometry.Shape.STAR), LocalIntentParser.parse("draw a star"))
        assertEquals(ParsedIntent.TapOrdinal(2), LocalIntentParser.parse("second one"))
        assertEquals(ParsedIntent.ShowNumbers, LocalIntentParser.parse("show numbers"))
        val ps = LocalIntentParser.parse("search my notes for passport")
        assertTrue(ps is ParsedIntent.SearchPersonal)
        assertEquals("passport", (ps as ParsedIntent.SearchPersonal).query)
    }
}
