/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.example.appfunctions.agent.data

import kotlinx.coroutines.flow.Flow

/** Repository to manage user settings like API keys and provider selection. */
interface SettingsRepository {
    /** Flow of the Gemini API key. */
    val geminiApiKey: Flow<String?>

    /** Returns the API key flow configured for [provider]. */
    fun getApiKey(provider: LlmProviderName): Flow<String?> =
        when (provider) {
            LlmProviderName.GEMINI -> geminiApiKey
        }

    /** Flow of the selected LLM provider. */
    val selectedProvider: Flow<LlmProviderName>

    /** Sets the Gemini API key. */
    suspend fun setGeminiApiKey(apiKey: String)

    /** Sets the selected LLM provider. */
    suspend fun setSelectedProvider(provider: LlmProviderName)

    /** Flow of the service tier requested for LLM API calls. */
    val serviceTier: Flow<ServiceTier>

    /** Sets the service tier requested for LLM API calls. */
    suspend fun setServiceTier(tier: ServiceTier)

    /**
     * Flow of whether progressive disclosure is enabled for tool selection. When enabled, the model
     * loads app functions on demand: with the LLM provider's tool search when the model supports
     * it, otherwise it first sees one-line app descriptions and expands app and function details.
     */
    val progressiveToolDisclosure: Flow<Boolean>

    /** Sets whether progressive disclosure is enabled for tool selection. */
    suspend fun setProgressiveToolDisclosure(enabled: Boolean)

    /** Flow of the prebuilt voice selected for Gemini Live sessions. */
    val geminiLiveVoice: Flow<GeminiLiveVoice>

    /** Sets the prebuilt voice selected for Gemini Live sessions. */
    suspend fun setGeminiLiveVoice(voice: GeminiLiveVoice)

    /** Flow of pinned app package names. */
    val pinnedApps: Flow<Set<String>>

    /** Sets the pin status of an app. */
    suspend fun setAppPinned(
        packageName: String,
        pinned: Boolean,
    )

    /** Flow of disconnected app package names. */
    val disconnectedApps: Flow<Set<String>>

    /** Sets the connection status of an app. */
    suspend fun setAppConnected(
        packageName: String,
        connected: Boolean,
    )
}
