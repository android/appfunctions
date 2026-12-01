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
import androidx.appfunctions.AppFunctionManager
import androidx.appfunctions.AppFunctionName
import androidx.appfunctions.AppFunctionSearchSpec
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.chatapp.appfunctions.ChatAppFunctionService
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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

@RunWith(AndroidJUnit4::class)
class AppFunctionsViewModelTest {
    private lateinit var viewModel: AppFunctionsViewModel
    private lateinit var application: Application
    private lateinit var appFunctionManager: AppFunctionManager

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        appFunctionManager = checkNotNull(AppFunctionManager.getInstance(application))
        viewModel = AppFunctionsViewModel(application)
    }

    @After
    fun tearDown() {
        runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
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
            val functionId = ChatAppFunctionService.FUNCTION_ID_SEARCH_CONTACTS
            awaitIndexed(functionId)
            try {
                viewModel.toggleFunction(functionId, false)
                awaitEnabledState(functionId, expected = false)
                val state = viewModel.uiState.first { it.functions.isNotEmpty() }
                assertThat(state.functions.single { it.id == functionId }.isEnabled).isFalse()

                viewModel.toggleFunction(functionId, true)
                awaitEnabledState(functionId, expected = true)
            } finally {
                appFunctionManager.setAppFunctionEnabled(
                    functionId,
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

    /**
     * AppFunctions indexes the app's functions asynchronously after install, so on a fresh device
     * the first test can run before they exist.
     */
    private suspend fun awaitIndexed(functionId: String) {
        val searchSpec = AppFunctionSearchSpec(packageNames = setOf(application.packageName))
        val indexed =
            withTimeoutOrNull(INDEXING_TIMEOUT_MS) {
                while (appFunctionManager.searchAppFunctions(searchSpec).none { it.id == functionId }) {
                    delay(POLL_INTERVAL_MS)
                }
            }
        assertWithMessage("$functionId not indexed after $INDEXING_TIMEOUT_MS ms")
            .that(indexed)
            .isNotNull()
    }

    private suspend fun awaitEnabledState(
        functionId: String,
        expected: Boolean,
    ) {
        val name = AppFunctionName(application.packageName, functionId)
        val reached =
            withTimeoutOrNull(STATE_TIMEOUT_MS) {
                while (appFunctionManager.getAppFunctionStates(listOf(name)).single().isEnabled != expected) {
                    delay(POLL_INTERVAL_MS)
                }
            }
        assertWithMessage("$functionId isEnabled not $expected after $STATE_TIMEOUT_MS ms")
            .that(reached)
            .isNotNull()
    }

    private companion object {
        const val INDEXING_TIMEOUT_MS = 60_000L
        const val STATE_TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 200L
    }
}
