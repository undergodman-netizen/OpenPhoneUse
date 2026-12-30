package com.phoneuse.app

import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.ModelAuth
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

data class ModelSelection(val mode: AuthMode, val main: String, val light: String?, val baseUrl: String = "") {
    val quick: String get() = light ?: main
}

/** Where a run's generative model calls go; [client] builds a Gemini [ModelClient]. */
sealed interface ModelBackend {
    val selection: ModelSelection
    val mode: AuthMode get() = selection.mode

    fun client(options: ModelOptions, http: OkHttpClient): ModelClient

    val lightModel: String? get() = selection.light

    class Chat(
        override val selection: ModelSelection,
        private val endpoint: ChatCompletionsClient.Endpoint,
        val apiKey: String,
    ) : ModelBackend {
        override fun client(options: ModelOptions, http: OkHttpClient): ModelClient =
            ChatCompletionsClient(endpoint, apiKey, options.copy(fast = false, webSearch = false), http)
    }
}

/**
 * Returns the configured Gemini backend, or null when no Gemini API key has been saved.
 */
internal suspend fun SettingsStore.chosenBackend(@Suppress("UNUSED_PARAMETER") planAuth: ModelAuth? = null): ModelBackend? {
    val selected = modelSelection()
    val mode = selected.mode
    return providerKey(mode).first().takeIf { it.isNotBlank() }?.let { key ->
        ModelBackend.Chat(selected, ModelProviders.endpoint(mode)!!, key)
    }
}
