package com.phoneuse.router

import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode

/**
 * Live semantic classification of the active app screen so bare utterances in Live Mode
 * behave intuitively without round-tripping to a generative model.
 */
enum class ScreenMode {
    PROTECTED,
    CHAT_THREAD,
    SEARCH_APP,
    NOTES_CANVAS,
    TEXT_EDITOR,
    FEED_LIST,
    MEDIA_PLAYER,
    BROWSER,
    HOME,
}

/** Contextual hint for how a bare utterance should be handled in [ScreenMode]. */
sealed interface ContextualAction {
    data class ArmChatSend(val text: String, val cancelDelayMs: Long = 1500L) : ContextualAction
    data class TriggerSearch(val query: String) : ContextualAction
    data class TapItem(val oneBasedIndex: Int) : ContextualAction
    data class InsertText(val text: String) : ContextualAction
    data object BlockedProtected : ContextualAction
    data object None : ContextualAction
}

object ScreenClassifier {
    private val CHAT_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.facebook.orca",
        "com.discord",
        "com.slack",
        "jp.naver.line.android",
        "com.kakao.talk",
    )

    private val SEARCH_APP_PACKAGES = setOf(
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.spotify.music",
        "com.google.android.apps.maps",
        "com.amazon.mShop.android.shopping",
        "com.android.vending",
        "com.flipkart.android",
        "in.amazon.mShop.android.shopping",
    )

    private val NOTES_PACKAGES = setOf(
        "com.google.android.keep",
        "com.samsung.android.app.notes",
        "md.obsidian",
        "notion.id",
        "com.evernote",
        "com.microsoft.office.onenote",
    )

    private val BROWSER_PACKAGES = setOf(
        "com.android.chrome",
        "org.mozilla.firefox",
        "com.sec.android.app.sbrowser",
        "com.microsoft.emmx",
        "com.brave.browser",
        "com.opera.browser",
        "com.duckduckgo.mobile.android",
    )

    private val HOME_PACKAGES = setOf(
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        "com.android.launcher3",
        "com.miui.home",
        "com.oneplus.launcher",
        "com.oppo.launcher",
        "com.teslacoilsw.launcher",
        "com.microsoft.launcher",
    )

    private val PROTECTED_KEYWORDS = listOf(
        "password", "passcode", "pin", "upi", "cvv", "card number", "otp",
        "one-time password", "biometric", "fingerprint", "bank", "pay", "checkout",
    )

    private val PROTECTED_PACKAGES = setOf(
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "com.android.settings.password",
        "com.samsung.android.spay",
        "com.lastpass.lpandroid",
        "com.x8bit.bitwarden",
        "com.onepassword.android",
    )

    fun classify(snapshot: ScreenSnapshot): ScreenMode {
        val pkg = snapshot.packageName.orEmpty().lowercase()
        val nodes = flatten(snapshot.appRoots)
        return classifySignals(
            packageName = pkg,
            hasPasswordNode = nodes.any { it.password },
            hasEditableNode = nodes.any { it.editable },
            hasScrollableList = nodes.any { it.scrollable },
            hasSeekOrPlayer = nodes.any { it.hasRange || it.viewId.orEmpty().lowercase().containsAny("player", "seek", "exo_", "play_pause") },
            hasCanvas = nodes.any {
                val cls = it.className.orEmpty().lowercase()
                val id = it.viewId.orEmpty().lowercase()
                cls.contains("canvas") || cls.contains("drawing") || id.containsAny("canvas", "drawing", "sketch", "ink")
            },
            labels = nodes.flatMap { listOfNotNull(it.text, it.contentDescription, it.hint) }.map { it.lowercase() },
            viewIds = nodes.mapNotNull { it.viewId?.lowercase() },
        )
    }

    /** Pure signal-based classifier usable directly from JVM unit tests without building full Accessibility trees. */
    fun classifySignals(
        packageName: String,
        hasPasswordNode: Boolean = false,
        hasEditableNode: Boolean = false,
        hasScrollableList: Boolean = false,
        hasSeekOrPlayer: Boolean = false,
        hasCanvas: Boolean = false,
        labels: List<String> = emptyList(),
        viewIds: List<String> = emptyList(),
    ): ScreenMode {
        val pkg = packageName.lowercase()
        if (hasPasswordNode || pkg in PROTECTED_PACKAGES) return ScreenMode.PROTECTED
        if (viewIds.any { it.containsAny("password", "pin_entry", "otp_input") } ||
            labels.any { l -> l.length <= 48 && PROTECTED_KEYWORDS.any { k -> k == l || l.startsWith("enter $k") || l.contains("verification code") } }
        ) {
            return ScreenMode.PROTECTED
        }

        if (pkg in HOME_PACKAGES || pkg.contains("launcher")) return ScreenMode.HOME

        if (pkg in CHAT_PACKAGES) {
            val looksLikeComposer = hasEditableNode || viewIds.any { it.containsAny("entry", "message", "compose", "chat_input", "send") }
            return if (looksLikeComposer) ScreenMode.CHAT_THREAD else ScreenMode.FEED_LIST
        }

        if (pkg in NOTES_PACKAGES) {
            return if (hasCanvas) ScreenMode.NOTES_CANVAS else if (hasEditableNode) ScreenMode.TEXT_EDITOR else ScreenMode.NOTES_CANVAS
        }

        if (pkg in BROWSER_PACKAGES) return ScreenMode.BROWSER

        if (pkg in SEARCH_APP_PACKAGES) {
            if (hasSeekOrPlayer) return ScreenMode.MEDIA_PLAYER
            return ScreenMode.SEARCH_APP
        }

        if (hasSeekOrPlayer) return ScreenMode.MEDIA_PLAYER
        if (hasCanvas) return ScreenMode.NOTES_CANVAS
        if (hasEditableNode && !hasScrollableList) return ScreenMode.TEXT_EDITOR
        if (hasScrollableList) return ScreenMode.FEED_LIST
        if (hasEditableNode) return ScreenMode.TEXT_EDITOR
        return ScreenMode.HOME
    }

    /** Maps a bare utterance (when no explicit command verb was used) based on the active [ScreenMode]. */
    fun interpretBareUtterance(mode: ScreenMode, utterance: String): ContextualAction {
        val clean = utterance.trim()
        if (clean.isEmpty()) return ContextualAction.None
        if (mode == ScreenMode.PROTECTED) return ContextualAction.BlockedProtected

        LocalIntentParser.parseOrdinal(clean)?.let { ordinal ->
            if (mode == ScreenMode.FEED_LIST || mode == ScreenMode.SEARCH_APP || mode == ScreenMode.BROWSER) {
                return ContextualAction.TapItem(ordinal)
            }
        }

        return when (mode) {
            ScreenMode.CHAT_THREAD -> ContextualAction.ArmChatSend(clean, cancelDelayMs = 1500L)
            ScreenMode.SEARCH_APP -> ContextualAction.TriggerSearch(clean)
            ScreenMode.TEXT_EDITOR, ScreenMode.NOTES_CANVAS -> ContextualAction.InsertText(clean)
            ScreenMode.PROTECTED -> ContextualAction.BlockedProtected
            else -> ContextualAction.None
        }
    }

    private fun flatten(roots: List<UiNode>): List<UiNode> {
        val out = ArrayList<UiNode>(64)
        val stack = ArrayDeque<UiNode>()
        roots.forEach { stack.addLast(it) }
        while (stack.isNotEmpty() && out.size < 400) {
            val n = stack.removeLast()
            out.add(n)
            n.children.forEach { stack.addLast(it) }
        }
        return out
    }

    private fun String.containsAny(vararg needles: String): Boolean = needles.any { it in this }
}
