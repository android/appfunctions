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
package com.example.chatapp

import android.app.Application
import android.util.Log
import androidx.appfunctions.AppFunctionManager
import androidx.appfunctions.AppFunctionSearchSpec
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.chatapp.appfunctions.BaseChatAppFunctionService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * Information about an app function.
 *
 * @property id The unique identifier of the app function.
 * @property isEnabled Whether the app function is currently enabled.
 * @property description A human-readable description of the app function, if available.
 */
data class AppFunctionInfo(
    val id: String,
    val isEnabled: Boolean,
    val description: String?,
)

/**
 * UI state for the App Functions settings screen.
 *
 * @property functions All available app functions.
 * @property baselineFunctions Low-risk baseline app functions.
 * @property advancedFunctions High-sensitivity advanced app functions.
 */
data class AppFunctionsUiState(
    val functions: List<AppFunctionInfo> = emptyList(),
    val baselineFunctions: List<AppFunctionInfo> = emptyList(),
    val advancedFunctions: List<AppFunctionInfo> = emptyList(),
)

/**
 * ViewModel for the App Functions settings screen.
 *
 * This ViewModel interacts with the [AppFunctionManager] to list and manage the state
 * of app functions within the application.
 */
@HiltViewModel
class AppFunctionsViewModel
    @Inject
    constructor(
        application: Application,
        private val appFunctionManager: AppFunctionManager?,
    ) : AndroidViewModel(application) {
        private val toggleSequence = AtomicLong(0L)
        private val localOverrides = MutableStateFlow<Map<String, Pair<Long, Boolean>>>(emptyMap())

        val uiState: StateFlow<AppFunctionsUiState> =
            combine(
                appFunctionManager?.observeAppFunctions()?.map { Unit }?.onStart { emit(Unit) } ?: flowOf(Unit),
                localOverrides,
            ) { _, overrides ->
                loadAppFunctions(application.packageName, overrides)
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = AppFunctionsUiState(),
            )

        private suspend fun loadAppFunctions(
            packageName: String,
            overrides: Map<String, Pair<Long, Boolean>> = emptyMap(),
        ): AppFunctionsUiState {
            if (appFunctionManager == null) return AppFunctionsUiState()
            val functions =
                appFunctionManager.searchAppFunctions(
                    AppFunctionSearchSpec(packageNames = setOf(packageName)),
                )
            val statesByName =
                appFunctionManager
                    .getAppFunctionStates(functions.map { it.name })
                    .associateBy { it.functionName }

            val functionInfos =
                functions
                    .map {
                        val isDefaultOff = it.id in BaseChatAppFunctionService.ADVANCED_FUNCTION_IDS
                        val osEnabled = statesByName[it.name]?.isEnabled ?: !isDefaultOff
                        val effectiveEnabled = overrides[it.id]?.second ?: osEnabled
                        AppFunctionInfo(
                            id = it.id,
                            isEnabled = effectiveEnabled,
                            description = it.description,
                        )
                    }.sortedBy { it.id }

            val (advanced, baseline) =
                functionInfos.partition { info ->
                    info.id in BaseChatAppFunctionService.ADVANCED_FUNCTION_IDS
                }

            return AppFunctionsUiState(
                functions = functionInfos,
                baselineFunctions = baseline,
                advancedFunctions = advanced,
            )
        }

        /**
         * Toggles the enabled state of an app function.
         *
         * @param id The ID of the function to toggle.
         * @param enabled The new enabled state.
         */
        fun toggleFunction(
            id: String,
            enabled: Boolean,
        ) {
            val token = toggleSequence.incrementAndGet()
            localOverrides.update { it + (id to (token to enabled)) }
            viewModelScope.launch {
                try {
                    val newState =
                        if (enabled) {
                            AppFunctionManager.APP_FUNCTION_STATE_ENABLED
                        } else {
                            AppFunctionManager.APP_FUNCTION_STATE_DISABLED
                        }
                    appFunctionManager?.setAppFunctionEnabled(id, newState)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to set app function enabled state for $id", e)
                } finally {
                    localOverrides.update { current ->
                        if (current[id]?.first == token) current - id else current
                    }
                }
            }
        }

        private companion object {
            const val TAG = "AppFunctionsViewModel"
        }
    }
