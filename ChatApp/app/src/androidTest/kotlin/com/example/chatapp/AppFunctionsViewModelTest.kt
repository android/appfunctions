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
import android.os.UserManager
import androidx.appfunctions.AppFunctionManager
import androidx.appfunctions.AppFunctionName
import androidx.appfunctions.AppFunctionSearchSpec
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.chatapp.appfunctions.ChatAppFunctionService
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.fail

@RunWith(AndroidJUnit4::class)
class AppFunctionsViewModelTest {
    private lateinit var viewModel: AppFunctionsViewModel
    private lateinit var application: Application
    private lateinit var appFunctionManager: AppFunctionManager

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        appFunctionManager = checkNotNull(AppFunctionManager.getInstance(application))
        runBlocking { awaitAppFunctionsReady() }
        viewModel = AppFunctionsViewModel(application, appFunctionManager)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) {
            runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
        }
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) {
            runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
        }
    }

    @Test
    fun uiState_isInitiallyEmptyOrPopulated() =
        runTest {
            val state = viewModel.uiState.value
            assertNotNull(state)
        }

    @Test
    fun toggleFunction_disablesAndEnablesFunction() =
        runBlocking<Unit> {
            try {
                viewModel.toggleFunction(FUNCTION_ID, false)
                awaitEnabledState(expected = false)
                val state = viewModel.uiState.first { it.functions.isNotEmpty() }
                assertThat(state.functions.single { it.id == FUNCTION_ID }.isEnabled).isFalse()

                viewModel.toggleFunction(FUNCTION_ID, true)
                awaitEnabledState(expected = true)
            } finally {
                appFunctionManager.setAppFunctionEnabled(
                    FUNCTION_ID,
                    AppFunctionManager.APP_FUNCTION_STATE_DEFAULT,
                )
            }
        }

    @Test
    fun observeUiState_completes() =
        runTest {
            // Just verify we can collect from the flow
            val state = viewModel.uiState.first()
            assertNotNull(state)
        }

    @Test
    fun uiState_categorizesFunctionsCorrectly() =
        runTest {
            val state = viewModel.uiState.first { it.functions.isNotEmpty() }
            val baselineShortNames = state.baselineFunctions.map { it.id.substringAfterLast("#").substringAfterLast(".") }
            val advancedShortNames = state.advancedFunctions.map { it.id.substringAfterLast("#").substringAfterLast(".") }

            assertThat(baselineShortNames).containsAtLeast("searchContacts", "fetchSendMessageDetails")
            assertThat(advancedShortNames).containsAtLeast("sendMessage", "makeCall")
            assertThat(state.functions.size).isEqualTo(state.baselineFunctions.size + state.advancedFunctions.size)
            assertThat(baselineShortNames).containsNoneIn(advancedShortNames)
        }

    /**
     * Right after boot the platform rejects AppFunctions calls until the user is unlocked, and after
     * install it indexes the app's functions asynchronously. The ViewModel makes these calls in
     * the background, where a failure would surface in a later test, so wait until they succeed.
     */
    private suspend fun awaitAppFunctionsReady() {
        val userManager = checkNotNull(application.getSystemService(UserManager::class.java))
        val searchSpec = AppFunctionSearchSpec(packageNames = setOf(application.packageName))
        var unmet = "no check finished"
        var lastError: Exception? = null
        val ready =
            withTimeoutOrNull(READY_TIMEOUT_MS) {
                while (true) {
                    try {
                        unmet =
                            when {
                                !userManager.isUserUnlocked -> "user is not unlocked"
                                appFunctionManager.searchAppFunctions(searchSpec).none { it.id == FUNCTION_ID } ->
                                    "$FUNCTION_ID is not indexed"
                                appFunctionManager.getAppFunctionStates(listOf(functionName)).isEmpty() ->
                                    "$FUNCTION_ID has no state"
                                else -> {
                                    // Collecting registers an observer, which the platform can also reject.
                                    withTimeoutOrNull(OBSERVER_PROBE_MS) { appFunctionManager.observeAppFunctions().first() }
                                    break
                                }
                            }
                        lastError = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalStateException) {
                        lastError = e
                    } catch (e: IllegalArgumentException) {
                        lastError = e
                    }
                    delay(POLL_INTERVAL_MS)
                }
            }
        if (ready == null) fail("AppFunctions not ready after $READY_TIMEOUT_MS ms: ${lastError ?: unmet}", lastError)
    }

    private suspend fun awaitEnabledState(expected: Boolean) {
        val reached =
            withTimeoutOrNull(STATE_TIMEOUT_MS) {
                while (appFunctionManager.getAppFunctionStates(listOf(functionName)).single().isEnabled != expected) {
                    delay(POLL_INTERVAL_MS)
                }
            }
        assertWithMessage("$FUNCTION_ID isEnabled not $expected after $STATE_TIMEOUT_MS ms")
            .that(reached)
            .isNotNull()
    }

    private val functionName: AppFunctionName
        get() = AppFunctionName(application.packageName, FUNCTION_ID)

    private companion object {
        const val FUNCTION_ID = ChatAppFunctionService.FUNCTION_ID_SEARCH_CONTACTS
        const val READY_TIMEOUT_MS = 60_000L
        const val STATE_TIMEOUT_MS = 10_000L
        const val OBSERVER_PROBE_MS = 500L
        const val POLL_INTERVAL_MS = 200L
    }
}
