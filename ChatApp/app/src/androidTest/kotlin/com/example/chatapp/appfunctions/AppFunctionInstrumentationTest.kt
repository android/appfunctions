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

import android.app.appfunctions.AppFunctionActivityId
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.appfunctions.AppFunctionData
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionManager
import androidx.appfunctions.AppFunctionName
import androidx.appfunctions.AppFunctionSearchSpec
import androidx.appfunctions.ExecuteAppFunctionRequest
import androidx.appfunctions.ExecuteAppFunctionResponse
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.chatapp.MainActivity
import com.example.chatapp.data.MessageRepository
import com.example.chatapp.data.RecipientsRepository
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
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
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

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
                        sendMessageFunctionMetadata.packageMetadata.components,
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
            // Verify that the message was actually saved in the repository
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
                        sendMessageFunctionMetadata.packageMetadata.components,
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
                        getRecipientsFunctionMetadata.packageMetadata.components,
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
    fun testAppendDraftMessage_activityScoped_success() {
        assumeTrue("AppFunctions activity scope requires API level 37+", Build.VERSION.SDK_INT >= 37)

        val appendDraftMetadata =
            runBlocking {
                checkNotNull(
                    appFunctionManager
                        .searchAppFunctions(
                            AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                        )
                        .firstOrNull { it.id.contains("appendDraft", ignoreCase = true) },
                ) { "AppendDraftMessage metadata not found" }
            }

        val testRecipient = recipientsRepository.getAllRecipients().first()
        val intent = Intent(Intent.ACTION_VIEW, chatLink(testRecipient.id, null), context, MainActivity::class.java)

        ActivityScenario.launch<MainActivity>(intent).use {
            composeRule.onNodeWithText(testRecipient.name).assertIsDisplayed()

            val functionName = AppFunctionName(context.packageName, appendDraftMetadata.id)
            val states = runBlocking { appFunctionManager.getAppFunctionStates(listOf(functionName)) }
            val activityId = checkNotNull(states.singleOrNull()?.activityIds?.firstOrNull()) {
                "Activity ID must be registered when ChatScreen is active"
            }

            val request =
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    functionIdentifier = appendDraftMetadata.id,
                    functionParameters =
                        AppFunctionData.Builder(
                            appendDraftMetadata.parameters,
                            appendDraftMetadata.components,
                        )
                            .setString("messageText", "AppendDraftMessage test")
                            .build(),
                    activityId = activityId,
                )

            val response = runBlocking { appFunctionManager.executeAppFunction(request) }
            val successResponse = assertIs<ExecuteAppFunctionResponse.Success>(response)
            val returnValue =
                successResponse.returnValue
                    .getBoolean(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE)
            assertThat(returnValue).isTrue()

            val inputText =
                composeRule
                    .onNode(hasSetTextAction())
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.EditableText]
                    .text
            assertThat(inputText).isEqualTo("AppendDraftMessage test")
        }
    }

    @Test
    fun testAppendDraftMessage_emptyContent_fails() {
        assumeTrue("AppFunctions activity scope requires API level 37+", Build.VERSION.SDK_INT >= 37)

        val appendDraftMetadata =
            runBlocking {
                checkNotNull(
                    appFunctionManager
                        .searchAppFunctions(
                            AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                        )
                        .firstOrNull { it.id.contains("appendDraft", ignoreCase = true) },
                ) { "AppendDraftMessage metadata not found" }
            }

        val testRecipient = recipientsRepository.getAllRecipients().first()
        val intent = Intent(Intent.ACTION_VIEW, chatLink(testRecipient.id, null), context, MainActivity::class.java)

        ActivityScenario.launch<MainActivity>(intent).use {
            composeRule.onNodeWithText(testRecipient.name).assertIsDisplayed()

            val functionName = AppFunctionName(context.packageName, appendDraftMetadata.id)
            val states = runBlocking { appFunctionManager.getAppFunctionStates(listOf(functionName)) }
            val activityId = checkNotNull(states.singleOrNull()?.activityIds?.firstOrNull()) {
                "Activity ID must be registered when ChatScreen is active"
            }

            val request =
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    functionIdentifier = appendDraftMetadata.id,
                    functionParameters =
                        AppFunctionData.Builder(
                            appendDraftMetadata.parameters,
                            appendDraftMetadata.components,
                        )
                            .setString("messageText", "")
                            .build(),
                    activityId = activityId,
                )

            val response = runBlocking { appFunctionManager.executeAppFunction(request) }
            val errorResponse = assertIs<ExecuteAppFunctionResponse.Error>(response)
            val error = assertIs<AppFunctionInvalidArgumentException>(errorResponse.error)
            assertThat(error).hasMessageThat().contains("Draft text cannot be empty or blank")
        }
    }

    /** Builds the deep link URI to launch MainActivity directly into the chat screen. */
    private fun chatLink(
        recipientId: String,
        draft: String? = null,
    ): Uri =
        Uri.Builder()
            .scheme("app")
            .authority("com.example.chatapp")
            .appendPath("chat")
            .appendPath(recipientId)
            .apply { if (draft != null) appendQueryParameter("draft", draft) }
            .build()
}
