package com.phoneuse.ui.settings

import androidx.compose.runtime.Composable
import com.phoneuse.app.SettingsStore
import okhttp3.OkHttpClient

/** Stubs kept minimal so existing Compose layouts compile without ChatGPT/OpenAI-compatible backend code. */
@Composable
internal fun ChatGptSignInSection(
    @Suppress("UNUSED_PARAMETER") settings: SettingsStore,
    @Suppress("UNUSED_PARAMETER") http: OkHttpClient,
    @Suppress("UNUSED_PARAMETER") account: AccountInfo,
    @Suppress("UNUSED_PARAMETER") onChanged: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onSignedIn: () -> Unit,
) = Unit

@Composable
internal fun CompatibleServerFields(
    @Suppress("UNUSED_PARAMETER") settings: SettingsStore,
    @Suppress("UNUSED_PARAMETER") http: OkHttpClient,
    @Suppress("UNUSED_PARAMETER") account: AccountInfo,
    @Suppress("UNUSED_PARAMETER") onSaved: () -> Unit,
) = Unit
