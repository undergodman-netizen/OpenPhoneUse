package com.phoneuse.router

import java.net.URLEncoder

/** Known messaging channels for order-independent message parsing. */
enum class MessageChannel(val displayName: String, val packageName: String?) {
    WHATSAPP("WhatsApp", "com.whatsapp"),
    SMS("SMS", null),
    TELEGRAM("Telegram", "org.telegram.messenger"),
    SIGNAL("Signal", "org.thoughtcrime.securesms"),
    INSTAGRAM("Instagram", "com.instagram.android"),
    MESSENGER("Messenger", "com.facebook.orca"),
    GMAIL("Gmail", "com.google.android.gm"),
    DEFAULT("Messages", null),
}

/**
 * Typed result of Tier 0 order-independent local intent parsing (0 ms, $0, offline).
 */
sealed interface ParsedIntent {
    data class SendMessage(
        val channel: MessageChannel,
        val recipient: String,
        val body: String,
    ) : ParsedIntent

    data class SearchInApp(
        val appName: String,
        val packageName: String?,
        val query: String,
        val deepLinkUri: String?,
    ) : ParsedIntent

    data class OpenAndAct(
        val appName: String,
        val packageName: String?,
        val action: String,
        val target: String,
    ) : ParsedIntent

    data class OpenApp(val appName: String, val packageName: String?) : ParsedIntent

    data class DrawShape(val shape: GestureGeometry.Shape) : ParsedIntent

    data class TapOrdinal(val oneBasedIndex: Int) : ParsedIntent

    data object ShowNumbers : ParsedIntent

    data class SearchPersonal(val query: String) : ParsedIntent

    data class Unknown(val raw: String) : ParsedIntent
}

/**
 * Order-independent local natural-English command parser.
 * Extracts fast-path intents, deep links (e.g. YouTube search), structured goals (e.g. Keep note delete),
 * message sends with stripped channel suffixes, ordinals, draw shapes, and personal searches.
 */
object LocalIntentParser {

    private val APP_PACKAGES: Map<String, Pair<String, String>> = linkedMapOf(
        "youtube music" to ("YouTube Music" to "com.google.android.apps.youtube.music"),
        "yt music" to ("YouTube Music" to "com.google.android.apps.youtube.music"),
        "youtube" to ("YouTube" to "com.google.android.youtube"),
        "yt" to ("YouTube" to "com.google.android.youtube"),
        "keep notes" to ("Keep Notes" to "com.google.android.keep"),
        "google keep" to ("Keep Notes" to "com.google.android.keep"),
        "keep" to ("Keep Notes" to "com.google.android.keep"),
        "whatsapp" to ("WhatsApp" to "com.whatsapp"),
        "telegram" to ("Telegram" to "org.telegram.messenger"),
        "gmail" to ("Gmail" to "com.google.android.gm"),
        "google maps" to ("Google Maps" to "com.google.android.apps.maps"),
        "maps" to ("Maps" to "com.google.android.apps.maps"),
        "spotify" to ("Spotify" to "com.spotify.music"),
        "chrome" to ("Chrome" to "com.android.chrome"),
        "settings" to ("Settings" to "com.android.settings"),
        "play store" to ("Play Store" to "com.android.vending"),
        "camera" to ("Camera" to "com.android.camera2"),
        "clock" to ("Clock" to "com.google.android.deskclock"),
        "calendar" to ("Calendar" to "com.google.android.calendar"),
        "samsung notes" to ("Samsung Notes" to "com.samsung.android.app.notes"),
        "notes" to ("Keep Notes" to "com.google.android.keep"),
        "messages" to ("Messages" to "com.google.android.apps.messaging"),
        "phone" to ("Phone" to "com.google.android.dialer"),
        "photos" to ("Photos" to "com.google.android.apps.photos"),
    )

    private val CHANNEL_PATTERNS: List<Pair<Regex, MessageChannel>> = listOf(
        Regex("""\b(?:via|on|in|through|using|over)\s+whatsapp\b""", RegexOption.IGNORE_CASE) to MessageChannel.WHATSAPP,
        Regex("""\bwhatsapp\s+message\b""", RegexOption.IGNORE_CASE) to MessageChannel.WHATSAPP,
        Regex("""\b(?:via|on|in|through|using|over)\s+telegram\b""", RegexOption.IGNORE_CASE) to MessageChannel.TELEGRAM,
        Regex("""\b(?:via|on|in|through|using|over)\s+signal\b""", RegexOption.IGNORE_CASE) to MessageChannel.SIGNAL,
        Regex("""\b(?:via|on|in|through|using|over)\s+instagram\b""", RegexOption.IGNORE_CASE) to MessageChannel.INSTAGRAM,
        Regex("""\b(?:via|on|in|through|using|over)\s+messenger\b""", RegexOption.IGNORE_CASE) to MessageChannel.MESSENGER,
        Regex("""\b(?:via|on|in|through|using|over)\s+gmail\b""", RegexOption.IGNORE_CASE) to MessageChannel.GMAIL,
        Regex("""\b(?:via|on|in|through|using|over)\s+(?:sms|text\s+message|text)\b""", RegexOption.IGNORE_CASE) to MessageChannel.SMS,
    )

    private val ORDINAL_WORDS: Map<String, Int> = mapOf(
        "first" to 1, "1st" to 1, "one" to 1,
        "second" to 2, "2nd" to 2, "two" to 2,
        "third" to 3, "3rd" to 3, "three" to 3,
        "fourth" to 4, "4th" to 4, "four" to 4,
        "fifth" to 5, "5th" to 5, "five" to 5,
        "sixth" to 6, "6th" to 6, "six" to 6,
        "seventh" to 7, "7th" to 7, "seven" to 7,
        "eighth" to 8, "8th" to 8, "eight" to 8,
        "ninth" to 9, "9th" to 9, "nine" to 9,
        "tenth" to 10, "10th" to 10, "ten" to 10,
        "eleventh" to 11, "11th" to 11,
        "twelfth" to 12, "12th" to 12,
    )

    private val SHOW_NUMBERS_REGEX = Regex("""^\s*(?:show|display|turn on)\s+(?:the\s+)?numbers?\s*[.!?]*\s*$""", RegexOption.IGNORE_CASE)
    private val DRAW_SHAPE_REGEX = Regex("""\b(?:draw|sketch|outline|mark)\s+(?:a|an|the)?\s*(circle|square|rectangle|rect|triangle|arrow|star|heart|house|flowchart|underline|check(?:mark)?|cross|x)\b""", RegexOption.IGNORE_CASE)
    private val PERSONAL_SEARCH_REGEX = Regex("""^\s*(?:find|search|look up|check|where is|what did|show me)\s+(?:in\s+)?(?:my\s+)?(?:memories|memory|notes?|files?|documents?|docs?|notifications?|contacts?|saved)\s*(?:for|about|matching|:)?\s*(.+?)\s*[.!?]*\s*$""", RegexOption.IGNORE_CASE)
    private val PERSONAL_MY_REGEX = Regex("""^\s*(?:what(?:'s| is)\s+my|find\s+my|search\s+my|do i have\s+(?:a|any))\s+(.+?)\s*[.!?]*\s*$""", RegexOption.IGNORE_CASE)

    // "open YouTube and search for FIDE Chess 2026" / "search FIDE Chess 2026 on YouTube" / "play carnatic flute in YouTube"
    private val OPEN_AND_SEARCH = Regex(
        """^\s*(?:open|launch|go to)\s+(.+?)\s+(?:and\s+)?(?:search|look up|find|play)\s+(?:for\s+|up\s+)?(.+?)\s*[.!?]*\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SEARCH_ON_APP = Regex(
        """^\s*(?:search|look up|find|play)\s+(?:for\s+)?(.+?)\s+(?:on|in|using|via)\s+([a-zA-Z0-9\s]+?)\s*[.!?]*\s*$""",
        RegexOption.IGNORE_CASE,
    )

    // "open Keep Notes and delete the note called Groceries" / "delete note Groceries in Keep Notes"
    private val OPEN_AND_DELETE = Regex(
        """^\s*(?:open|launch|go to)\s+(.+?)\s+(?:and\s+)?(delete|remove|archive|trash|open|edit|pin)\s+(?:the\s+)?(?:note|item|message|chat|email|draft|file|reminder)?\s*(?:called|named|titled|with\s+(?:the\s+)?name)?\s*["']?(.+?)["']?\s*[.!?]*\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val DELETE_IN_APP = Regex(
        """^\s*(delete|remove|archive|trash)\s+(?:the\s+)?(?:note|item|message|chat|email|draft|file|reminder)?\s*(?:called|named|titled|with\s+(?:the\s+)?name)?\s*["']?(.+?)["']?\s+(?:in|from|on)\s+([a-zA-Z0-9\s]+?)\s*[.!?]*\s*$""",
        RegexOption.IGNORE_CASE,
    )

    private val OPEN_ONLY = Regex("""^\s*(?:open|launch|start)\s+([a-zA-Z0-9\s]+?)\s*[.!?]*\s*$""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): ParsedIntent {
        val text = raw.trim()
        if (text.isEmpty()) return ParsedIntent.Unknown(raw)

        if (SHOW_NUMBERS_REGEX.matches(text)) return ParsedIntent.ShowNumbers

        parseOrdinal(text)?.let { return ParsedIntent.TapOrdinal(it) }

        DRAW_SHAPE_REGEX.find(text)?.let { m ->
            val shape = GestureGeometry.parseShape(m.groupValues[1])
            if (shape != null) return ParsedIntent.DrawShape(shape)
        }

        // Order-independent message sending (check BEFORE generic open/search because "send ... via WhatsApp" is specific).
        parseSendMessage(text)?.let { return it }

        // "open <app> and search for <query>"
        OPEN_AND_SEARCH.matchEntire(text)?.let { m ->
            val app = resolveApp(m.groupValues[1].trim())
            val query = m.groupValues[2].trim().trim('"', '\'')
            if (app != null && query.isNotEmpty()) {
                return ParsedIntent.SearchInApp(app.first, app.second, query, deepLinkFor(app.second, query))
            }
        }

        // "search for <query> on <app>"
        SEARCH_ON_APP.matchEntire(text)?.let { m ->
            val query = m.groupValues[1].trim().trim('"', '\'')
            val app = resolveApp(m.groupValues[2].trim())
            if (app != null && query.isNotEmpty()) {
                return ParsedIntent.SearchInApp(app.first, app.second, query, deepLinkFor(app.second, query))
            }
        }

        // "open Keep Notes and delete the note called Groceries"
        OPEN_AND_DELETE.matchEntire(text)?.let { m ->
            val app = resolveApp(m.groupValues[1].trim())
            val action = m.groupValues[2].lowercase()
            val target = cleanTarget(m.groupValues[3])
            if (app != null && target.isNotEmpty()) {
                return ParsedIntent.OpenAndAct(app.first, app.second, action, target)
            }
        }

        // "delete note called Groceries in Keep Notes"
        DELETE_IN_APP.matchEntire(text)?.let { m ->
            val action = m.groupValues[1].lowercase()
            val target = cleanTarget(m.groupValues[2])
            val app = resolveApp(m.groupValues[3].trim())
            if (app != null && target.isNotEmpty()) {
                return ParsedIntent.OpenAndAct(app.first, app.second, action, target)
            }
        }

        // Personal search across local Memories, files, notifications, contacts.
        PERSONAL_SEARCH_REGEX.matchEntire(text)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty()) return ParsedIntent.SearchPersonal(q)
        }
        if (text.contains(Regex("""\b(my\s+(?:passport|id|pan|aadhaar|address|flight|ticket|receipt|password|wifi|note|memory|document|file|notification|contact|email|phone))\b""", RegexOption.IGNORE_CASE))) {
            PERSONAL_MY_REGEX.matchEntire(text)?.let { m ->
                return ParsedIntent.SearchPersonal(m.groupValues[1].trim())
            }
        }

        // Simple "open <app>"
        OPEN_ONLY.matchEntire(text)?.let { m ->
            val name = m.groupValues[1].trim()
            val app = resolveApp(name)
            if (app != null) return ParsedIntent.OpenApp(app.first, app.second)
        }

        return ParsedIntent.Unknown(text)
    }

    /**
     * Parses natural English message commands in ANY word order, stripping channel suffixes cleanly:
     * - "send a message to Amma telling that I am coming tomorrow via WhatsApp"
     * - "via WhatsApp tell Amma I am coming tomorrow"
     * - "message Rahul saying running late on Telegram"
     * - "text Mom on SMS happy birthday"
     * - "tell Amma that dinner is ready"
     */
    fun parseSendMessage(raw: String): ParsedIntent.SendMessage? {
        val lower = raw.lowercase()
        val hasSendCue = Regex("""\b(send\s+(?:a\s+)?(?:message|msg|text|whatsapp|sms)|message|text|tell|whatsapp|dm)\b""").containsMatchIn(lower)
        if (!hasSendCue) return null

        // 1. Extract and strip channel anywhere in the utterance.
        var channel = MessageChannel.DEFAULT
        var working = raw.trim().trimEnd('.', '!', '?')
        for ((pattern, ch) in CHANNEL_PATTERNS) {
            if (pattern.containsMatchIn(working)) {
                if (channel == MessageChannel.DEFAULT) channel = ch
                working = pattern.replace(working, " ")
            }
        }
        if (channel == MessageChannel.DEFAULT && Regex("""^\s*whatsapp\b""", RegexOption.IGNORE_CASE).containsMatchIn(working)) {
            channel = MessageChannel.WHATSAPP
            working = working.replaceFirst(Regex("""^\s*whatsapp\s+""", RegexOption.IGNORE_CASE), "")
        }
        if (channel == MessageChannel.DEFAULT && Regex("""\b(?:text|sms)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            channel = MessageChannel.SMS
        }
        working = working.replace(Regex("""\s+"""), " ").trim().trim(',', ' ')

        // 2. Try flexible recipient + body orderings.
        val patterns = listOf(
            // "send a message to Amma telling that I am coming tomorrow"
            Regex("""^(?:please\s+)?(?:send\s+(?:a\s+)?(?:message|msg|text)\s+to|message|text|tell|dm)\s+([A-Za-z0-9][A-Za-z0-9\s.'-]{0,40}?)\s+(?:telling(?:\s+her|\s+him|\s+them)?(?:\s+that)?|saying(?:\s+that)?|that|:|,)\s+(.+)$""", RegexOption.IGNORE_CASE),
            // "send 'I am coming tomorrow' to Amma"
            Regex("""^(?:please\s+)?(?:send|text|message)\s+["'](.+?)["']\s+to\s+([A-Za-z0-9][A-Za-z0-9\s.'-]{0,40})$""", RegexOption.IGNORE_CASE),
            // "send I am coming tomorrow to Amma"
            Regex("""^(?:please\s+)?send\s+(?:a\s+)?(?:message|msg|text)?\s*(.+?)\s+to\s+([A-Za-z0-9][A-Za-z0-9\s.'-]{0,40})$""", RegexOption.IGNORE_CASE),
            // "text Amma I am coming tomorrow" / "message Amma running late"
            Regex("""^(?:please\s+)?(?:text|message|tell|dm)\s+([A-Za-z0-9][A-Za-z0-9.'-]{0,24})\s+(.+)$""", RegexOption.IGNORE_CASE),
        )

        for ((idx, pattern) in patterns.withIndex()) {
            val m = pattern.matchEntire(working) ?: continue
            val (recipientRaw, bodyRaw) = if (idx == 1 || idx == 2) {
                m.groupValues[2] to m.groupValues[1]
            } else {
                m.groupValues[1] to m.groupValues[2]
            }
            val recipient = recipientRaw.trim().trim('"', '\'', ',')
            val body = bodyRaw.trim().trim('"', '\'', ',')
                .replace(Regex("""^(?:that|saying|telling)\s+""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (recipient.isNotEmpty() && body.isNotEmpty() && !recipient.equals("a", ignoreCase = true) && !recipient.equals("the", ignoreCase = true)) {
                return ParsedIntent.SendMessage(channel, recipient, body)
            }
        }
        return null
    }

    /** Parses ordinal phrases like "second one", "tap the 3rd", "#2", "number 4". */
    fun parseOrdinal(raw: String): Int? {
        val t = raw.trim().lowercase().trimEnd('.', '!', '?')
        val directNum = Regex("""^(?:tap|click|open|pick|select)?\s*(?:the\s+)?#?(\d{1,2})\s*(?:st|nd|rd|th)?(?:\s+(?:one|item|result|video|link|note|option))?$""").matchEntire(t)
        if (directNum != null) {
            return directNum.groupValues[1].toIntOrNull()?.takeIf { it in 1..20 }
        }
        val numWord = Regex("""^(?:tap|click|open|pick|select)?\s*(?:the\s+)?(?:number\s+)?([a-z0-9]+)(?:\s+(?:one|item|result|video|link|note|option))?$""").matchEntire(t)
        if (numWord != null) {
            val word = numWord.groupValues[1]
            ORDINAL_WORDS[word]?.let { return it }
        }
        return null
    }

    /** Resolves an app label to its canonical display name and package name. */
    fun resolveApp(name: String): Pair<String, String>? {
        val clean = name.lowercase().replace(Regex("""\bapp\b"""), "").replace(Regex("""\s+"""), " ").trim()
        APP_PACKAGES[clean]?.let { return it }
        return APP_PACKAGES.entries.firstOrNull { (k, _) -> clean == k || (k.length >= 4 && clean.contains(k)) }?.value
    }

    /** Returns an instant Tier 0 deep-link URI when the target app supports direct search launch. */
    fun deepLinkFor(packageName: String?, query: String): String? {
        val encoded = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        return when (packageName) {
            "com.google.android.youtube" -> "https://www.youtube.com/results?search_query=$encoded"
            "com.google.android.apps.youtube.music" -> "https://music.youtube.com/search?q=$encoded"
            "com.google.android.apps.maps" -> "geo:0,0?q=$encoded"
            "com.spotify.music" -> "spotify:search:$encoded"
            "com.android.vending" -> "market://search?q=$encoded"
            "com.android.chrome" -> "https://www.google.com/search?q=$encoded"
            else -> null
        }
    }

    private fun cleanTarget(raw: String): String = raw.trim()
        .trim('"', '\'', '.', '!', '?')
        .replace(Regex("""^(?:the\s+)?(?:note|item|message|chat|email|draft|file|reminder)\s+""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^(?:called|named|titled|with\s+(?:the\s+)?name)\s+""", RegexOption.IGNORE_CASE), "")
        .trim('"', '\'', ' ')
}
