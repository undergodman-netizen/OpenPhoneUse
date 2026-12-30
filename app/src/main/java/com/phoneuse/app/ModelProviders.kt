package com.phoneuse.app

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.phoneuse.i18n.tr
import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.VisionProfile

/**
 * Gemini-only model provider config: keeps Google's full model catalog and automatic model selection intact,
 * while defaulting Tier 2 generative calls to [GEMINI_DEFAULT] and Tier 1 fast decisions to [DECISIONS_DEFAULT].
 */
object ModelProviders {
    const val KEY_GEMINI = "gemini_api_key"

    /** Default Tier 2 generative model (free-tier friendly, fast text + vision + planning). */
    const val GEMINI_DEFAULT = "gemini-3.5-flash-lite"

    /** Default Tier 1 Decisions API model (0 output tokens, calibrated probabilities). */
    const val DECISIONS_DEFAULT = "gemini-decision-1"

    const val GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai/"
    const val DECISIONS_URL = "https://generativelanguage.googleapis.com/v1beta/decisions"

    /** Default fallback presets before Google's model catalog is fetched. */
    val GEMINI_PRESETS = listOf(
        GEMINI_DEFAULT,
        "gemini-flash-latest",
        "gemini-flash-lite-latest",
    )

    /** The Chat Completions backend of Gemini. */
    fun endpoint(mode: AuthMode = AuthMode.GEMINI): ChatCompletionsClient.Endpoint? = when (mode) {
        AuthMode.GEMINI -> ChatCompletionsClient.Endpoint(GEMINI_BASE_URL, tr("Check your Gemini API key", "Gemini API 키를 확인해 주세요"))
    }

    /** The encrypted secret that holds Gemini's API key. */
    fun secretName(mode: AuthMode = AuthMode.GEMINI): String = KEY_GEMINI

    fun modelPref(mode: AuthMode = AuthMode.GEMINI): Preferences.Key<String> = MODEL_GEMINI

    fun defaultModel(mode: AuthMode = AuthMode.GEMINI): String = GEMINI_DEFAULT

    /** Keeps Google automatic model upgrade behavior intact when the user has not pinned a model. */
    fun defaultModel(prefs: Preferences, mode: AuthMode = AuthMode.GEMINI): String {
        val base = defaultModel(mode)
        val saved = prefs[autoPref(mode)] ?: return base
        return saved.takeIf { upgradesFrom(base, it) } ?: base
    }

    /** Light model for helper/side calls (defaults to [GEMINI_DEFAULT] unless the user already runs it). */
    fun lightModel(mode: AuthMode = AuthMode.GEMINI): String? = GEMINI_DEFAULT

    fun lightModel(prefs: Preferences, mode: AuthMode = AuthMode.GEMINI): String? =
        lightModel(mode)?.let { base -> prefs[autoLightPref(mode)]?.takeIf { upgradesFrom(base, it) } ?: base }

    private fun upgradesFrom(base: String, saved: String): Boolean =
        saved.isNotBlank() && ModelUpgrade.newest(base, listOf(saved)) == saved

    fun upgrades(mode: AuthMode = AuthMode.GEMINI, listed: List<String>): Pair<String?, String?> {
        val main = ModelUpgrade.newest(defaultModel(mode), listed)
        return main to lightModel(mode)?.let { ModelUpgrade.newest(it, listed) }
    }

    /** How [model] takes screenshots and names points: Gemini uses 0-1000 normalized coordinates. */
    fun vision(mode: AuthMode = AuthMode.GEMINI, model: String): VisionProfile = VisionProfile.of(model, defaultModel(mode))

    /** Presets shown before the live Google catalog loads; live list includes every Google chat model. */
    fun presets(mode: AuthMode = AuthMode.GEMINI): List<String> = GEMINI_PRESETS

    fun supportsFast(mode: AuthMode = AuthMode.GEMINI): Boolean = false

    fun supportsWebSearch(mode: AuthMode = AuthMode.GEMINI): Boolean = false

    fun pin(prefs: Preferences, mode: AuthMode = AuthMode.GEMINI): String? =
        prefs[modelPref(mode)]?.takeIf { it.isNotBlank() }

    fun chosenModel(prefs: Preferences, mode: AuthMode = AuthMode.GEMINI): String =
        pin(prefs, mode) ?: defaultModel(prefs, mode)

    fun keyHint(mode: AuthMode = AuthMode.GEMINI): String = "AIza…"

    fun label(mode: AuthMode = AuthMode.GEMINI): String = "Gemini"

    /**
     * Lists every chat-capable Gemini model from Google's models endpoint (preserving Google's full model list).
     */
    suspend fun listModels(mode: AuthMode = AuthMode.GEMINI, apiKey: String, http: okhttp3.OkHttpClient, baseUrl: String = ""): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            ChatCompletionsClient.listModels(endpoint(mode)!!, apiKey, http).filter(::chatCapable)
        }

    /**
     * Whether [e] means Google refused the API key (401/403 or 400 API_KEY_INVALID).
     */
    fun keyRejected(e: com.phoneuse.model.ModelException): Boolean {
        if (e.status == 401 || e.status == 403) return true
        val m = e.message.orEmpty()
        return e.status == 400 && (m.contains("API_KEY_INVALID") || m.contains("API key not valid", ignoreCase = true))
    }

    /** Model ids that cannot drive the generative agent (embeddings, image/video, audio, live, decision-only). */
    fun chatCapable(id: String): Boolean {
        val lower = id.lowercase()
        return NOT_CHAT.none { it in lower }
    }

    private val NOT_CHAT = listOf("embedding", "imagen", "imagine", "-image", "veo", "tts", "aqa", "audio", "live", "lyria", "robotics", "decision")

    private val MODEL_GEMINI = stringPreferencesKey("model_gemini")

    fun autoPref(mode: AuthMode = AuthMode.GEMINI): Preferences.Key<String> =
        stringPreferencesKey("auto_model_" + mode.name.lowercase())

    fun autoLightPref(mode: AuthMode = AuthMode.GEMINI): Preferences.Key<String> =
        stringPreferencesKey("auto_light_model_" + mode.name.lowercase())
}
