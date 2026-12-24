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

import android.content.Context
import android.os.UserManager
import androidx.appfunctions.AppFunctionManager
import androidx.appfunctions.AppFunctionName
import androidx.appfunctions.AppFunctionSearchSpec
import com.example.chatapp.appfunctions.ChatAppFunctionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.fail

private const val READY_TIMEOUT_MS = 60_000L
private const val OBSERVER_PROBE_MS = 500L
private const val POLL_INTERVAL_MS = 200L

/**
 * Right after boot the platform rejects AppFunctions calls until the user is unlocked, and after
 * install it indexes the app's functions asynchronously. Wait until queries and observer
 * registration succeed to prevent flaky initialization failures on fresh emulator runs.
 */
internal suspend fun awaitAppFunctionsReady(
    context: Context,
    appFunctionManager: AppFunctionManager,
    functionId: String = ChatAppFunctionService.FUNCTION_ID_SEARCH_CONTACTS,
) {
    val userManager = checkNotNull(context.getSystemService(UserManager::class.java))
    val searchSpec = AppFunctionSearchSpec(packageNames = setOf(context.packageName))
    val functionName = AppFunctionName(context.packageName, functionId)
    var unmet = "no check finished"
    var lastError: Exception? = null
    val ready =
        withTimeoutOrNull(READY_TIMEOUT_MS) {
            while (true) {
                try {
                    unmet =
                        when {
                            !userManager.isUserUnlocked -> "user is not unlocked"
                            appFunctionManager.searchAppFunctions(searchSpec).none { it.id == functionId } ->
                                "$functionId is not indexed"
                            appFunctionManager.getAppFunctionStates(listOf(functionName)).isEmpty() ->
                                "$functionId has no state"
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
