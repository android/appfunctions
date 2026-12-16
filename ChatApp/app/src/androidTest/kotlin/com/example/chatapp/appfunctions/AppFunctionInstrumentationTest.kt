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
package com.example.chatapp.appfunctions

import android.content.Context
import androidx.appfunctions.AppFunctionData
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionManager
import androidx.appfunctions.AppFunctionSearchSpec
import androidx.appfunctions.ExecuteAppFunctionRequest
import androidx.appfunctions.ExecuteAppFunctionResponse
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.chatapp.data.DisplayMessage
import com.example.chatapp.data.MessageRepository
import com.example.chatapp.data.RecipientsRepository
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject
import kotlin.test.assertIs

/**
 * Instrumented test for AppFunctions executing via AppFunctionManager. Stubs are left for the user
 * to fill out.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AppFunctionInstrumentationTest {
    @get:Rule val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var messageRepository: MessageRepository

    @Inject lateinit var recipientsRepository: RecipientsRepository

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val appFunctionManager: AppFunctionManager =
        checkNotNull(AppFunctionManager.getInstance(context))

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun testSend_success() =
        runBlocking<Unit> {
            val sendMessageFunctionMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_SEND_MESSAGE }
            val testRecipient = recipientsRepository.getAllRecipients().first()
            val request =
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    ChatAppFunctionService.FUNCTION_ID_SEND_MESSAGE,
                    AppFunctionData.Builder(
                        sendMessageFunctionMetadata.parameters,
                        sendMessageFunctionMetadata.components,
                    )
                        .setString("endpointValue", testRecipient.id)
                        .setString("messageBody", "Hello!")
                        .build(),
                )

            val response = appFunctionManager.executeAppFunction(request)
            val successResponse = assertIs<ExecuteAppFunctionResponse.Success>(response)
            assertThat(
                successResponse.returnValue
                    .getString(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE),
            )
                .isEqualTo("Message sent to: Alice Smith.")
            val messages = messageRepository.getMessages(testRecipient.id).first()
            assertThat(messages).isNotEmpty()
            assertThat(messages.first().content).isEqualTo("Hello!")
        }

    @Test
    fun testSend_emptyContent_fails() =
        runBlocking<Unit> {
            val sendMessageFunctionMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_SEND_MESSAGE }
            val testRecipient = recipientsRepository.getAllRecipients().first()
            val request =
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    ChatAppFunctionService.FUNCTION_ID_SEND_MESSAGE,
                    AppFunctionData.Builder(
                        sendMessageFunctionMetadata.parameters,
                        sendMessageFunctionMetadata.components,
                    )
                        .setString("endpointValue", testRecipient.id)
                        .setString("messageBody", "")
                        .build(),
                )

            val response = appFunctionManager.executeAppFunction(request)
            val errorResponse = assertIs<ExecuteAppFunctionResponse.Error>(response)
            val error = assertIs<AppFunctionInvalidArgumentException>(errorResponse.error)
            assertThat(error).hasMessageThat().contains("Message body cannot be empty")
        }

    @Test
    fun testSearchContacts_success() =
        runBlocking<Unit> {
            val getRecipientsFunctionMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_SEARCH_CONTACTS }

            val request =
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    ChatAppFunctionService.FUNCTION_ID_SEARCH_CONTACTS,
                    AppFunctionData.Builder(
                        getRecipientsFunctionMetadata.parameters,
                        getRecipientsFunctionMetadata.components,
                    )
                        .setString("query", "Alice")
                        .setString("contactType", "INDIVIDUAL")
                        .build(),
                )

            val response = appFunctionManager.executeAppFunction(request)
            val successResponse = assertIs<ExecuteAppFunctionResponse.Success>(response)
            assertThat(
                successResponse.returnValue
                    .getAppFunctionDataList(
                        ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE,
                    )
                    ?.map { it.deserialize(ContactSearchResult::class.java) },
            )
                .containsExactly(
                    ContactSearchResult(
                        contactDisplayName = "Alice Smith",
                        contactType = "INDIVIDUAL",
                        endpointValue = "1",
                        endpointDisplayName = "alice@example.com",
                    ),
                )
        }

    @Test
    fun testHighSensitivityFunctions_disabledByDefault() =
        runBlocking<Unit> {
            val highSensitivityIds =
                listOf(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    ChatAppFunctionService.FUNCTION_ID_SEARCH_MESSAGES,
                )
            val functions =
                appFunctionManager.searchAppFunctions(
                    AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                )
            val functionNames =
                functions.filter { it.id in highSensitivityIds }.map { it.name }
            assertThat(functionNames).hasSize(highSensitivityIds.size)
            val states = appFunctionManager.getAppFunctionStates(functionNames)
            assertThat(states).hasSize(highSensitivityIds.size)
            for (state in states) {
                assertThat(state.isEnabled).isFalse()
            }
        }

    @Test
    fun testAdvancedAgentFeatures_enableAndDisableLifecycle() =
        runBlocking<Unit> {
            val highSensitivityIds =
                listOf(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    ChatAppFunctionService.FUNCTION_ID_SEARCH_MESSAGES,
                )

            try {
                // 1. Enable batch
                for (id in highSensitivityIds) {
                    appFunctionManager.setAppFunctionEnabled(
                        id,
                        AppFunctionManager.APP_FUNCTION_STATE_ENABLED,
                    )
                }

                val functions =
                    appFunctionManager.searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                val functionNames =
                    functions.filter { it.id in highSensitivityIds }.map { it.name }
                assertThat(functionNames).hasSize(highSensitivityIds.size)
                val states = appFunctionManager.getAppFunctionStates(functionNames)
                assertThat(states).hasSize(highSensitivityIds.size)
                for (state in states) {
                    assertThat(state.isEnabled).isTrue()
                }

                // 2. Disable batch
                for (id in highSensitivityIds) {
                    appFunctionManager.setAppFunctionEnabled(
                        id,
                        AppFunctionManager.APP_FUNCTION_STATE_DISABLED,
                    )
                }

                val disabledStates = appFunctionManager.getAppFunctionStates(functionNames)
                assertThat(disabledStates).hasSize(highSensitivityIds.size)
                for (state in disabledStates) {
                    assertThat(state.isEnabled).isFalse()
                }
            } finally {
                for (id in highSensitivityIds) {
                    appFunctionManager.setAppFunctionEnabled(
                        id,
                        AppFunctionManager.APP_FUNCTION_STATE_DEFAULT,
                    )
                }
            }
        }

    @Test
    fun testDeleteMessage_success() =
        runBlocking<Unit> {
            try {
                appFunctionManager.setAppFunctionEnabled(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    AppFunctionManager.APP_FUNCTION_STATE_ENABLED,
                )
                val deleteMessageMetadata =
                    appFunctionManager
                        .searchAppFunctions(
                            AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                        )
                        .single { it.id == ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE }
                val testRecipient = recipientsRepository.getAllRecipients().first()
                val targetMessageText = "Delete me test"
                messageRepository.saveMessage(
                    testRecipient.id,
                    DisplayMessage(
                        content = targetMessageText,
                        sentAt = System.currentTimeMillis(),
                        isInbound = false,
                        senderName = "Me",
                    ),
                )

                val request =
                    ExecuteAppFunctionRequest(
                        targetPackageName = context.packageName,
                        ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                        AppFunctionData.Builder(
                            deleteMessageMetadata.parameters,
                            deleteMessageMetadata.components,
                        )
                            .setString("query", "Delete me")
                            .setString("endpointValue", testRecipient.id)
                            .build(),
                    )

                val response = appFunctionManager.executeAppFunction(request)
                val successResponse = assertIs<ExecuteAppFunctionResponse.Success>(response)
                val deleted =
                    successResponse.returnValue
                        .getBoolean(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE)
                assertThat(deleted).isTrue()

                val messages = messageRepository.getMessages(testRecipient.id).first()
                val hasTargetMessage = messages.any { it.content == targetMessageText }
                assertThat(hasTargetMessage).isFalse()
            } finally {
                appFunctionManager.setAppFunctionEnabled(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    AppFunctionManager.APP_FUNCTION_STATE_DEFAULT,
                )
            }
        }

    @Test
    fun testDeleteMessage_noMatch_returnsFalse() =
        runBlocking<Unit> {
            try {
                appFunctionManager.setAppFunctionEnabled(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    AppFunctionManager.APP_FUNCTION_STATE_ENABLED,
                )
                val deleteMessageMetadata =
                    appFunctionManager
                        .searchAppFunctions(
                            AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                        )
                        .single { it.id == ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE }

                val request =
                    ExecuteAppFunctionRequest(
                        targetPackageName = context.packageName,
                        ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                        AppFunctionData.Builder(
                            deleteMessageMetadata.parameters,
                            deleteMessageMetadata.components,
                        )
                            .setString("query", "nonexistent_query_string_xyz")
                            .build(),
                    )

                val response = appFunctionManager.executeAppFunction(request)
                val successResponse = assertIs<ExecuteAppFunctionResponse.Success>(response)
                val deleted =
                    successResponse.returnValue
                        .getBoolean(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE)
                assertThat(deleted).isFalse()
            } finally {
                appFunctionManager.setAppFunctionEnabled(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    AppFunctionManager.APP_FUNCTION_STATE_DEFAULT,
                )
            }
        }

    @Test
    fun testDeleteMessage_emptyContent_fails() =
        runBlocking<Unit> {
            try {
                appFunctionManager.setAppFunctionEnabled(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    AppFunctionManager.APP_FUNCTION_STATE_ENABLED,
                )
                val deleteMessageMetadata =
                    appFunctionManager
                        .searchAppFunctions(
                            AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                        )
                        .single { it.id == ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE }

                val request =
                    ExecuteAppFunctionRequest(
                        targetPackageName = context.packageName,
                        ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                        AppFunctionData.Builder(
                            deleteMessageMetadata.parameters,
                            deleteMessageMetadata.components,
                        )
                            .setString("query", "")
                            .build(),
                    )

                val response = appFunctionManager.executeAppFunction(request)
                val errorResponse = assertIs<ExecuteAppFunctionResponse.Error>(response)
                val error = assertIs<AppFunctionInvalidArgumentException>(errorResponse.error)
                assertThat(error).hasMessageThat().contains("Query cannot be empty")
            } finally {
                appFunctionManager.setAppFunctionEnabled(
                    ChatAppFunctionService.FUNCTION_ID_DELETE_MESSAGE,
                    AppFunctionManager.APP_FUNCTION_STATE_DEFAULT,
                )
            }
        }
}
