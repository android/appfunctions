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
import android.os.UserManager
import androidx.appfunctions.AppFunctionCancelledException
import androidx.appfunctions.AppFunctionData
import androidx.appfunctions.AppFunctionDeniedException
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionElicitationRequest
import androidx.appfunctions.AppFunctionElicitationResponse
import androidx.appfunctions.AppFunctionInputRequiredException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionManager
import androidx.appfunctions.AppFunctionName
import androidx.appfunctions.AppFunctionSearchSpec
import androidx.appfunctions.ExecuteAppFunctionRequest
import androidx.appfunctions.ExecuteAppFunctionResponse
import androidx.appfunctions.ExperimentalAppFunctionsApi
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.chatapp.MainActivity
import com.example.chatapp.data.DisplayMessage
import com.example.chatapp.data.MessageRepository
import com.example.chatapp.data.RecipientsRepository
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.inject.Inject
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * Instrumented test for AppFunctions executing via AppFunctionManager.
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
        runBlocking { awaitAppFunctionsReady() }
    }

    @OptIn(ExperimentalAppFunctionsApi::class)
    private fun launchPendingActionAndTap(
        pendingAction: AppFunctionElicitationRequest.PendingAction,
        buttonText: String,
    ) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.startIntentSenderForResult(
                    pendingAction.pendingIntent.intentSender,
                    1,
                    null,
                    0,
                    0,
                    0,
                )
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    composeRule.onAllNodesWithText(buttonText).fetchSemanticsNodes().isNotEmpty()
                }.getOrDefault(false)
            }
            composeRule.onNodeWithText(buttonText).performClick()
            composeRule.waitForIdle()
        }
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
    fun testListContacts_returnsAllContactsAndGroups() =
        runBlocking<Unit> {
            val contacts =
                executeListContacts()
                    .getAppFunctionDataList("contacts")
                    ?.map { it.deserialize(ContactSearchResult::class.java) }
                    .orEmpty()

            assertThat(contacts.map { it.endpointValue })
                .containsExactlyElementsIn(
                    recipientsRepository.getAllRecipients().map { it.id } +
                        recipientsRepository.getAllGroups().map { it.id },
                ).inOrder()
            assertThat(contacts)
                .containsAtLeast(
                    ContactSearchResult(
                        contactDisplayName = "Alice Smith",
                        contactType = "INDIVIDUAL",
                        endpointValue = "1",
                        endpointDisplayName = "alice@example.com",
                    ),
                    ContactSearchResult(
                        contactDisplayName = "Work Friends",
                        contactType = "GROUP",
                        endpointValue = "g1",
                        endpointDisplayName = "Work Friends",
                    ),
                )
        }

    @Test
    fun testListContacts_returnsOneBasicCatalogCardPerContact() =
        runBlocking<Unit> {
            val messages = executeListContacts().a2uiMessages()

            val createSurface = messages.getJSONObject(0).getJSONObject("createSurface")
            assertThat(createSurface.getString("catalogId"))
                .isEqualTo("https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json")
            val updateComponents = messages.getJSONObject(1).getJSONObject("updateComponents")
            assertThat(updateComponents.getString("surfaceId")).isEqualTo(createSurface.getString("surfaceId"))
            val components = componentsById(updateComponents)
            assertThat(components.getValue("root").getJSONArray("children").toStringList())
                .containsExactly(
                    "title",
                    "contact_1",
                    "contact_2",
                    "contact_3",
                    "contact_4",
                    "contact_5",
                    "contact_6",
                    "contact_7",
                    "contact_g1",
                    "contact_g2",
                ).inOrder()
            assertThat(components.getValue("contact_1").getString("component")).isEqualTo("Card")
            assertThat(components.getValue("contact_1_name").getString("text")).isEqualTo("Alice Smith")
            assertThat(components.getValue("contact_1_subtitle").getString("text")).isEqualTo("alice@example.com")
            assertThat(components.getValue("contact_g1_subtitle").getString("text"))
                .isEqualTo("Group: Alice Smith, Bob Johnson, Charlie Brown")
        }

    @Test
    fun testListContacts_openChatButtonsOpenTheChatWithThatContact() =
        runBlocking<Unit> {
            val components =
                componentsById(executeListContacts().a2uiMessages().getJSONObject(1).getJSONObject("updateComponents"))

            for (id in listOf("1", "7", "g1")) {
                assertThat(components.getValue("contact_${id}_openLabel").getString("text")).isEqualTo("Open chat")
                val action = components.getValue("contact_${id}_open").getJSONObject("action").getJSONObject("functionCall")
                assertThat(action.getString("call")).isEqualTo("openUrl")
                assertThat(action.getJSONObject("args").getString("url")).isEqualTo("app://com.example.chatapp/chat/$id")
            }
        }

    @Test
    fun testListContacts_usesNewSurfaceIdForEachCall() =
        runBlocking<Unit> {
            fun JSONArray.surfaceId() = getJSONObject(0).getJSONObject("createSurface").getString("surfaceId")

            assertThat(executeListContacts().a2uiMessages().surfaceId())
                .isNotEqualTo(executeListContacts().a2uiMessages().surfaceId())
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
                            deleteMessageMetadata.packageMetadata.components,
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
                            deleteMessageMetadata.packageMetadata.components,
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
                            deleteMessageMetadata.packageMetadata.components,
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

    /** Executes listContacts and returns its return value. */
    private suspend fun executeListContacts(): AppFunctionData {
        val listContactsFunctionMetadata =
            appFunctionManager
                .searchAppFunctions(
                    AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                )
                .single { it.id == ChatAppFunctionService.FUNCTION_ID_LIST_CONTACTS }
        val request =
            ExecuteAppFunctionRequest(
                targetPackageName = context.packageName,
                ChatAppFunctionService.FUNCTION_ID_LIST_CONTACTS,
                AppFunctionData.Builder(
                    listContactsFunctionMetadata.parameters,
                    listContactsFunctionMetadata.packageMetadata.components,
                ).build(),
            )

        val response = appFunctionManager.executeAppFunction(request)
        val successResponse = assertIs<ExecuteAppFunctionResponse.Success>(response)
        return checkNotNull(
            successResponse.returnValue.getAppFunctionData(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE),
        )
    }

    /** Returns the A2UI messages of the only A2UI resource in this result. */
    private fun AppFunctionData.a2uiMessages(): JSONArray {
        val resource = getAppFunctionDataList("resources")?.single()
        assertThat(resource?.getString("mimeType")).isEqualTo("application/a2ui+json")
        return JSONArray(checkNotNull(resource?.getString("content")))
    }

    private fun componentsById(updateComponents: JSONObject): Map<String, JSONObject> {
        val components = updateComponents.getJSONArray("components")
        return (0 until components.length()).map { components.getJSONObject(it) }.associateBy { it.getString("id") }
    }

    private fun JSONArray.toStringList(): List<String> = (0 until length()).map { getString(it) }

    /**
     * Right after boot the platform rejects AppFunctions calls until the user is unlocked, and after
     * install it indexes the app's functions asynchronously. Wait until they succeed to prevent flaky
     * initialization failures on fresh emulator runs.
     */
    private suspend fun awaitAppFunctionsReady() {
        val userManager = checkNotNull(context.getSystemService(UserManager::class.java))
        val searchSpec = AppFunctionSearchSpec(packageNames = setOf(context.packageName))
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

    private val functionName: AppFunctionName
        get() = AppFunctionName(context.packageName, FUNCTION_ID)

    @OptIn(ExperimentalAppFunctionsApi::class)
    @Test
    fun testClearChatHistory_pendingAction_successAndReplayBlocked() =
        runBlocking<Unit> {
            val clearMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY }
            val testRecipient = recipientsRepository.getAllRecipients().first()
            messageRepository.send("Temp message", listOf(testRecipient.id))

            val parameters =
                AppFunctionData.Builder(
                    clearMetadata.parameters,
                    clearMetadata.packageMetadata.components,
                )
                    .setString("endpointValue", testRecipient.id)
                    .build()

            // Round 1: Expect PendingAction elicitation + sealed requestState
            val round1Error =
                assertIs<ExecuteAppFunctionResponse.Error>(
                    appFunctionManager.executeAppFunction(
                        ExecuteAppFunctionRequest(
                            targetPackageName = context.packageName,
                            functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                            functionParameters = parameters,
                        ),
                    ),
                )
            val round1Input = assertIs<AppFunctionInputRequiredException>(round1Error.error)
            val pendingAction =
                assertIs<AppFunctionElicitationRequest.PendingAction>(
                    round1Input.inputRequests[BaseChatAppFunctionService.ELICITATION_KEY_CONFIRM_CLEAR],
                )
            val actionSealedState = checkNotNull(round1Input.sealedRequestState)

            // Launch ConfirmActionActivity via PendingIntent and tap Confirm
            launchPendingActionAndTap(pendingAction, buttonText = "Confirm")

            // Round 2: ActionFinished + sealedRequestState
            val round2Request =
                ExecuteAppFunctionRequest.Builder(
                    targetPackageName = context.packageName,
                    functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                    functionParameters = parameters,
                )
                    .setInputResponses(
                        mapOf(
                            BaseChatAppFunctionService.ELICITATION_KEY_CONFIRM_CLEAR to
                                AppFunctionElicitationResponse.ActionFinished(),
                        ),
                    )
                    .setSealedRequestState(actionSealedState)
                    .build()

            val round2Response = appFunctionManager.executeAppFunction(round2Request)
            val success = assertIs<ExecuteAppFunctionResponse.Success>(round2Response)
            assertThat(
                success.returnValue.getString(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE),
            )
                .contains("Cleared")
            assertThat(messageRepository.getMessages(testRecipient.id).first()).isEmpty()

            // Replaying the exact same Round 2 request with the already-consumed sealedRequestState must fail
            val replayResponse = appFunctionManager.executeAppFunction(round2Request)
            val replayError = assertIs<ExecuteAppFunctionResponse.Error>(replayResponse)
            assertIs<AppFunctionDeniedException>(replayError.error)
        }

    @OptIn(ExperimentalAppFunctionsApi::class)
    @Test
    fun testClearChatHistory_mediaOnly_clearsOnlyMediaMessages() =
        runBlocking<Unit> {
            val clearMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY }
            val testRecipient = recipientsRepository.getAllRecipients()[2]
            messageRepository.clearMessages(testRecipient.id)
            messageRepository.send("Text only", listOf(testRecipient.id))
            messageRepository.send(
                "With photo",
                listOf(testRecipient.id),
                imageUris = listOf("content://example/photo.jpg"),
            )

            val parameters =
                AppFunctionData.Builder(
                    clearMetadata.parameters,
                    clearMetadata.packageMetadata.components,
                )
                    .setString("endpointValue", testRecipient.id)
                    .setString("scope", BaseChatAppFunctionService.SCOPE_MEDIA_ONLY)
                    .build()

            val round1Error =
                assertIs<ExecuteAppFunctionResponse.Error>(
                    appFunctionManager.executeAppFunction(
                        ExecuteAppFunctionRequest(
                            targetPackageName = context.packageName,
                            functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                            functionParameters = parameters,
                        ),
                    ),
                )
            val round1Input = assertIs<AppFunctionInputRequiredException>(round1Error.error)
            val pendingAction =
                assertIs<AppFunctionElicitationRequest.PendingAction>(
                    round1Input.inputRequests[BaseChatAppFunctionService.ELICITATION_KEY_CONFIRM_CLEAR],
                )
            launchPendingActionAndTap(pendingAction, buttonText = "Confirm")

            val round2Response =
                appFunctionManager.executeAppFunction(
                    ExecuteAppFunctionRequest.Builder(
                        targetPackageName = context.packageName,
                        functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                        functionParameters = parameters,
                    )
                        .setInputResponses(
                            mapOf(
                                BaseChatAppFunctionService.ELICITATION_KEY_CONFIRM_CLEAR to
                                    AppFunctionElicitationResponse.ActionFinished(),
                            ),
                        )
                        .setSealedRequestState(checkNotNull(round1Input.sealedRequestState))
                        .build(),
                )
            assertIs<ExecuteAppFunctionResponse.Success>(round2Response)
            val remaining = messageRepository.getMessages(testRecipient.id).first()
            assertThat(remaining.map { it.content }).containsExactly("Text only")
        }

    @OptIn(ExperimentalAppFunctionsApi::class)
    @Test
    fun testClearChatHistory_actionRejected_throwsCancelled() =
        runBlocking<Unit> {
            val clearMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY }
            val testRecipient = recipientsRepository.getAllRecipients()[1]
            messageRepository.send("Keep me", listOf(testRecipient.id))

            val parameters =
                AppFunctionData.Builder(
                    clearMetadata.parameters,
                    clearMetadata.packageMetadata.components,
                )
                    .setString("endpointValue", testRecipient.id)
                    .setString("scope", BaseChatAppFunctionService.SCOPE_ALL)
                    .build()

            val round1Error =
                assertIs<ExecuteAppFunctionResponse.Error>(
                    appFunctionManager.executeAppFunction(
                        ExecuteAppFunctionRequest(
                            targetPackageName = context.packageName,
                            functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                            functionParameters = parameters,
                        ),
                    ),
                )
            val round1Input = assertIs<AppFunctionInputRequiredException>(round1Error.error)
            val pendingAction =
                assertIs<AppFunctionElicitationRequest.PendingAction>(
                    round1Input.inputRequests[BaseChatAppFunctionService.ELICITATION_KEY_CONFIRM_CLEAR],
                )

            // Launch ConfirmActionActivity via PendingIntent and tap Cancel
            launchPendingActionAndTap(pendingAction, buttonText = "Cancel")

            val round2Response =
                appFunctionManager.executeAppFunction(
                    ExecuteAppFunctionRequest.Builder(
                        targetPackageName = context.packageName,
                        functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                        functionParameters = parameters,
                    )
                        .setInputResponses(
                            mapOf(
                                BaseChatAppFunctionService.ELICITATION_KEY_CONFIRM_CLEAR to
                                    AppFunctionElicitationResponse.ActionFinished(),
                            ),
                        )
                        .setSealedRequestState(checkNotNull(round1Input.sealedRequestState))
                        .build(),
                )
            val round2Error = assertIs<ExecuteAppFunctionResponse.Error>(round2Response)
            assertIs<AppFunctionCancelledException>(round2Error.error)
            assertThat(messageRepository.getMessages(testRecipient.id).first()).isNotEmpty()
        }

    @OptIn(ExperimentalAppFunctionsApi::class)
    @Test
    fun testClearChatHistory_forgedActionFinishedWhilePending_throwsDenied() =
        runBlocking<Unit> {
            val clearMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY }
            val testRecipient = recipientsRepository.getAllRecipients()[3]
            messageRepository.send("Do not delete", listOf(testRecipient.id))

            val parameters =
                AppFunctionData.Builder(
                    clearMetadata.parameters,
                    clearMetadata.packageMetadata.components,
                )
                    .setString("endpointValue", testRecipient.id)
                    .build()

            val round1Error =
                assertIs<ExecuteAppFunctionResponse.Error>(
                    appFunctionManager.executeAppFunction(
                        ExecuteAppFunctionRequest(
                            targetPackageName = context.packageName,
                            functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                            functionParameters = parameters,
                        ),
                    ),
                )
            val round1Input = assertIs<AppFunctionInputRequiredException>(round1Error.error)

            // Forge ActionFinished without launching ConfirmActionActivity
            val round2Response =
                appFunctionManager.executeAppFunction(
                    ExecuteAppFunctionRequest.Builder(
                        targetPackageName = context.packageName,
                        functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CLEAR_CHAT_HISTORY,
                        functionParameters = parameters,
                    )
                        .setInputResponses(
                            mapOf(
                                BaseChatAppFunctionService.ELICITATION_KEY_CONFIRM_CLEAR to
                                    AppFunctionElicitationResponse.ActionFinished(),
                            ),
                        )
                        .setSealedRequestState(checkNotNull(round1Input.sealedRequestState))
                        .build(),
                )
            val round2Error = assertIs<ExecuteAppFunctionResponse.Error>(round2Response)
            assertIs<AppFunctionDeniedException>(round2Error.error)
            assertThat(messageRepository.getMessages(testRecipient.id).first()).isNotEmpty()
        }

    @Test
    fun testCreateGroup_unambiguousMembers_succeedsWithoutElicitation() =
        runBlocking<Unit> {
            val createGroupMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP }

            val request =
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP,
                    functionParameters =
                        AppFunctionData.Builder(
                            createGroupMetadata.parameters,
                            createGroupMetadata.packageMetadata.components,
                        )
                            .setString("groupName", "Lunch")
                            .setStringList("memberNames", listOf("Alice", "Charlie"))
                            .build(),
                )

            val response = appFunctionManager.executeAppFunction(request)
            val success = assertIs<ExecuteAppFunctionResponse.Success>(response)
            val createdGroup =
                success.returnValue
                    .getAppFunctionData(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE)
                    ?.deserialize(ChatGroup::class.java)
            assertThat(createdGroup?.name).isEqualTo("Lunch")
            assertThat(createdGroup?.recipients?.map { it.email })
                .containsExactly("alice@example.com", "charlie@example.com")
        }

    @OptIn(ExperimentalAppFunctionsApi::class)
    @Test
    fun testCreateGroup_ambiguousMember_elicitsFormWithDynamicEnumValues() =
        runBlocking<Unit> {
            val createGroupMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP }

            val parameters =
                AppFunctionData.Builder(
                    createGroupMetadata.parameters,
                    createGroupMetadata.packageMetadata.components,
                )
                    .setString("groupName", "Project Alpha")
                    .setStringList("memberNames", listOf("Alice", "Bob"))
                    .build()

            // Round 1: "Bob" matches two contacts -> Form elicitation with dynamic enumValues
            val round1Error =
                assertIs<ExecuteAppFunctionResponse.Error>(
                    appFunctionManager.executeAppFunction(
                        ExecuteAppFunctionRequest(
                            targetPackageName = context.packageName,
                            functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP,
                            functionParameters = parameters,
                        ),
                    ),
                )
            val inputRequired = assertIs<AppFunctionInputRequiredException>(round1Error.error)
            val disambiguateKey = BaseChatAppFunctionService.disambiguateMemberKey(0)
            val contactForm =
                assertIs<AppFunctionElicitationRequest.Form>(
                    inputRequired.inputRequests[disambiguateKey],
                )
            val sealedState = checkNotNull(inputRequired.sealedRequestState)

            // Round 2: Select Bob (bob2@example.com) and echo sealedRequestState
            val round2Response =
                appFunctionManager.executeAppFunction(
                    ExecuteAppFunctionRequest.Builder(
                        targetPackageName = context.packageName,
                        functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP,
                        functionParameters = parameters,
                    )
                        .setInputResponses(
                            mapOf(
                                disambiguateKey to
                                    AppFunctionElicitationResponse.FormData(
                                        AppFunctionData.Builder(contactForm)
                                            .setString(
                                                AppFunctionElicitationResponse.FormData.PROPERTY_ELICITATION_VALUE,
                                                "Bob Johnson (bob2@example.com)",
                                            )
                                            .build(),
                                    ),
                            ),
                        )
                        .setSealedRequestState(sealedState)
                        .build(),
                )
            val success = assertIs<ExecuteAppFunctionResponse.Success>(round2Response)
            val createdGroup =
                success.returnValue
                    .getAppFunctionData(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE)
                    ?.deserialize(ChatGroup::class.java)
            assertThat(createdGroup?.name).isEqualTo("Project Alpha")
            assertThat(createdGroup?.recipients?.map { it.email })
                .containsExactly("alice@example.com", "bob2@example.com")
        }

    @Test
    fun testCreateGroup_blankName_throwsInvalidArgument() =
        runBlocking<Unit> {
            val createGroupMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP }

            val response =
                appFunctionManager.executeAppFunction(
                    ExecuteAppFunctionRequest(
                        targetPackageName = context.packageName,
                        functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP,
                        functionParameters =
                            AppFunctionData.Builder(
                                createGroupMetadata.parameters,
                                createGroupMetadata.packageMetadata.components,
                            )
                                .setString("groupName", "   ")
                                .setStringList("memberNames", listOf("Alice"))
                                .build(),
                    ),
                )
            val error = assertIs<ExecuteAppFunctionResponse.Error>(response)
            assertIs<AppFunctionInvalidArgumentException>(error.error)
        }

    @Test
    fun testCreateGroup_unknownMember_throwsElementNotFound() =
        runBlocking<Unit> {
            val createGroupMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP }

            val response =
                appFunctionManager.executeAppFunction(
                    ExecuteAppFunctionRequest(
                        targetPackageName = context.packageName,
                        functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP,
                        functionParameters =
                            AppFunctionData.Builder(
                                createGroupMetadata.parameters,
                                createGroupMetadata.packageMetadata.components,
                            )
                                .setString("groupName", "Ghost Team")
                                .setStringList("memberNames", listOf("Nonexistent Person"))
                                .build(),
                    ),
                )
            val error = assertIs<ExecuteAppFunctionResponse.Error>(response)
            assertIs<AppFunctionElementNotFoundException>(error.error)
        }

    @OptIn(ExperimentalAppFunctionsApi::class)
    @Test
    fun testCreateGroup_missingFormData_throwsInvalidArgument() =
        runBlocking<Unit> {
            val createGroupMetadata =
                appFunctionManager
                    .searchAppFunctions(
                        AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
                    )
                    .single { it.id == ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP }

            val parameters =
                AppFunctionData.Builder(
                    createGroupMetadata.parameters,
                    createGroupMetadata.packageMetadata.components,
                )
                    .setString("groupName", "Missing Form")
                    .setStringList("memberNames", listOf("Bob"))
                    .build()

            val round1Error =
                assertIs<ExecuteAppFunctionResponse.Error>(
                    appFunctionManager.executeAppFunction(
                        ExecuteAppFunctionRequest(
                            targetPackageName = context.packageName,
                            functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP,
                            functionParameters = parameters,
                        ),
                    ),
                )
            val inputRequired = assertIs<AppFunctionInputRequiredException>(round1Error.error)

            // Round 2: Echo sealedRequestState without providing FormData
            val round2Response =
                appFunctionManager.executeAppFunction(
                    ExecuteAppFunctionRequest.Builder(
                        targetPackageName = context.packageName,
                        functionIdentifier = ChatAppFunctionService.FUNCTION_ID_CREATE_GROUP,
                        functionParameters = parameters,
                    )
                        .setSealedRequestState(checkNotNull(inputRequired.sealedRequestState))
                        .build(),
                )
            val round2Error = assertIs<ExecuteAppFunctionResponse.Error>(round2Response)
            assertIs<AppFunctionInvalidArgumentException>(round2Error.error)
        }

    private companion object {
        const val FUNCTION_ID = ChatAppFunctionService.FUNCTION_ID_SEARCH_CONTACTS
        const val READY_TIMEOUT_MS = 60_000L
        const val OBSERVER_PROBE_MS = 500L
        const val POLL_INTERVAL_MS = 200L
    }
}
