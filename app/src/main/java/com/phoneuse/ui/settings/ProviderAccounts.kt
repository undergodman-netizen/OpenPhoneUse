package com.phoneuse.ui.settings

import com.phoneuse.app.AppGraph
import com.phoneuse.app.AuthMode
import com.phoneuse.app.ModelProviders
import com.phoneuse.app.SettingsStore
import com.phoneuse.i18n.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Model provider list (Gemini-only in OpenSkyPhone). */
val PROVIDER_ORDER = listOf(AuthMode.GEMINI)

/** What Gemini has on this phone: an API key and the selected/automatic model. */
data class ProviderState(
    val mode: AuthMode,
    val connected: Boolean,
    val detail: String = "",
    val model: String = "",
    val auto: Boolean = true,
    val needsPlanConsent: Boolean = false,
)

fun providerName(@Suppress("UNUSED_PARAMETER") mode: AuthMode): String = "Gemini"

fun providerBlurb(@Suppress("UNUSED_PARAMETER") mode: AuthMode): String =
    tr("Google's Gemini models.", "Google의 Gemini 모델.")

enum class ProviderCompany(val modes: List<AuthMode>) {
    GOOGLE(listOf(AuthMode.GEMINI));

    val title: String get() = "Google (Gemini)"

    val blurb: String get() = tr("Gemini models, with an API key.", "Gemini 모델. API 키로 써요.")

    val noPlanNote: String? get() = tr(
        "Signing in with a Gemini plan isn't allowed in other apps under Google's policy.",
        "Gemini 요금제 로그인은 Google 정책상 다른 앱에서 쓸 수 없어요.",
    )

    companion object {
        fun of(mode: AuthMode): ProviderCompany = GOOGLE
    }
}

fun methodName(@Suppress("UNUSED_PARAMETER") mode: AuthMode): String = tr("API key", "API 키")

fun methodBlurb(mode: AuthMode): String = providerBlurb(mode)

enum class ConnectMethod { SIGN_IN, API_KEY, SERVER }

fun connectMethod(@Suppress("UNUSED_PARAMETER") mode: AuthMode): ConnectMethod = ConnectMethod.API_KEY

fun ConnectMethod.label(): String = when (this) {
    ConnectMethod.SIGN_IN -> tr("Sign in", "로그인")
    ConnectMethod.API_KEY -> tr("API key", "API 키")
    ConnectMethod.SERVER -> tr("Server address", "서버 주소")
}

fun keyPageUrl(@Suppress("UNUSED_PARAMETER") mode: AuthMode): String = "https://aistudio.google.com/apikey"

fun keyPageHost(mode: AuthMode): String = keyPageUrl(mode).removePrefix("https://").substringBefore('/')

/** "AIza…a1b2": enough to tell keys apart, never the key. */
fun maskKey(key: String): String {
    val k = key.trim()
    if (k.length < 12) return tr("Saved key", "저장된 키")
    val dash = k.indexOf('-').takeIf { it in 1..6 }
    val head = if (dash != null) k.substring(0, dash + 1) else ""
    return head + "…" + k.takeLast(4)
}

suspend fun loadProviders(settings: SettingsStore): List<ProviderState> = withContext(Dispatchers.Default) {
    PROVIDER_ORDER.map { mode ->
        val model = settings.modelFor(mode).first()
        val auto = settings.modelAutoFor(mode).first()
        val key = settings.providerKey(mode).first()
        ProviderState(mode, key.isNotBlank(), if (key.isBlank()) "" else maskKey(key), model, auto)
    }
}

internal fun canRun(p: ProviderState): Boolean = p.connected

internal fun nextDefault(providers: List<ProviderState>, removed: AuthMode): AuthMode? =
    providers.firstOrNull { it.mode != removed && canRun(it) }?.mode

suspend fun moveDefaultOff(settings: SettingsStore, removed: AuthMode) {
    try {
        if (settings.authMode.first() != removed) return
        nextDefault(loadProviders(settings), removed)?.let { settings.setAuthMode(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
}

sealed class StoredCredential {
    abstract val id: String
    abstract val title: String
    abstract val detail: String

    data class Plan(override val detail: String) : StoredCredential() {
        override val id = "plan"
        override val title get() = tr("Plan sign-in", "요금제 로그인")
    }
    data class Key(val mode: AuthMode, override val detail: String) : StoredCredential() {
        override val id = "key.${mode.name}"
        override val title get() = providerName(mode).removeSuffix(" API") + tr(" API key", " API 키")
    }
    data class Server(override val detail: String) : StoredCredential() {
        override val id = "compatible"
        override val title get() = "Server"
    }
    data class Skydive(override val detail: String) : StoredCredential() {
        override val id = "skydive"
        override val title get() = tr("Live Orb", "라이브 오브")
    }
    data class Google(override val detail: String) : StoredCredential() {
        override val id = "google"
        override val title get() = tr("Google connector", "Google 커넥터")
    }
    data class Mcp(val serverId: String, val name: String, override val detail: String) : StoredCredential() {
        override val id = "mcp.$serverId"
        override val title get() = name
    }
}

suspend fun loadCredentials(settings: SettingsStore): List<StoredCredential> = withContext(Dispatchers.Default) {
    val out = mutableListOf<StoredCredential>()
    for (p in loadProviders(settings)) {
        if (!p.connected) continue
        out += StoredCredential.Key(p.mode, p.detail)
    }
    runCatching {
        val store = AppGraph.connectors.store
        store.load()
        store.google.value?.takeIf { it.connected }?.let { out += StoredCredential.Google(it.email ?: tr("Connected", "연결됨")) }
        for (s in store.servers.value) {
            val how = when {
                s.oauth != null -> tr("Signed in · MCP", "로그인됨 · MCP")
                s.token != null -> tr("Access token · MCP", "액세스 토큰 · MCP")
                else -> continue
            }
            out += StoredCredential.Mcp(s.id, s.name, how)
        }
    }
    out
}

suspend fun removeCredential(settings: SettingsStore, @Suppress("UNUSED_PARAMETER") http: OkHttpClient, credential: StoredCredential): Boolean = withContext(NonCancellable) {
    try {
        when (credential) {
            is StoredCredential.Key -> {
                if (settings.authMode.first() == credential.mode) AppGraph.runner.stop()
                settings.setProviderKey(credential.mode, "")
                ModelCatalogs.forget(credential.mode)
                moveDefaultOff(settings, credential.mode)
                true
            }
            is StoredCredential.Google -> {
                AppGraph.connectors.google.disconnect()
                true
            }
            is StoredCredential.Mcp -> {
                AppGraph.connectors.setToken(credential.serverId, null)
                true
            }
            else -> true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}

fun credentialOf(p: ProviderState): StoredCredential = StoredCredential.Key(p.mode, p.detail)

fun providerShort(mode: AuthMode): String = providerName(mode)
