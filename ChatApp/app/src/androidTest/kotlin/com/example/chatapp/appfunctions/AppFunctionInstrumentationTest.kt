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
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.chatapp.MainActivity
import com.example.chatapp.data.MessageRepository
import com.example.chatapp.data.RecipientsRepository
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
    fun testAppendDraftMessage_activityScoped_success() {
        assumeActivityScopeSupported()
        val recipient = recipientsRepository.getAllRecipients().first()

        launchChat(recipient).use {
            val response = executeAppendDraftMessage("AppendDraftMessage test")

            val successResponse = assertIs<ExecuteAppFunctionResponse.Success>(response)
            val returnValue =
                successResponse.returnValue
                    .getString(ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE)
            assertThat(returnValue).isEqualTo("AppendDraftMessage test")
            assertThat(messageInputText()).isEqualTo("AppendDraftMessage test")
        }
    }

    @Test
    fun testAppendDraftMessage_onExistingDraft_appendsWithSpace() {
        assumeActivityScopeSupported()
        val recipient = recipientsRepository.getAllRecipients().first()

        launchChat(recipient, draft = "Running late").use {
            val response = executeAppendDraftMessage("see you soon")

            assertIs<ExecuteAppFunctionResponse.Success>(response)
            assertThat(messageInputText()).isEqualTo("Running late see you soon")
        }
    }

    @Test
    fun testAppendDraftMessage_emptyContent_fails() {
        assumeActivityScopeSupported()
        val recipient = recipientsRepository.getAllRecipients().first()

        launchChat(recipient, draft = "Keep me").use {
            val response = executeAppendDraftMessage("")

            val errorResponse = assertIs<ExecuteAppFunctionResponse.Error>(response)
            val error = assertIs<AppFunctionInvalidArgumentException>(errorResponse.error)
            assertThat(error).hasMessageThat().contains("Draft text cannot be empty or blank")
            assertThat(messageInputText()).isEqualTo("Keep me")
        }
    }

    private fun assumeActivityScopeSupported() {
        assumeTrue("AppFunctions activity scope requires API level 37+", Build.VERSION.SDK_INT >= 37)
    }

    /** Opens the chat with [recipient] and waits until it is shown, optionally prefilled with [draft]. */
    private fun launchChat(
        recipient: Recipient,
        draft: String? = null,
    ): ActivityScenario<MainActivity> {
        val intent = Intent(Intent.ACTION_VIEW, chatLink(recipient.id, draft), context, MainActivity::class.java)
        return ActivityScenario.launch<MainActivity>(intent).also {
            composeRule.onNodeWithText(recipient.name).assertIsDisplayed()
        }
    }

    /**
     * Runs appendDraftMessage on the open chat screen, with [messageText] as its argument.
     *
     * The call is made off the test thread, because blocking it would starve the compose rule's
     * dispatcher that the screen needs to register the function.
     */
    private fun executeAppendDraftMessage(messageText: String): ExecuteAppFunctionResponse {
        val functionName = AppFunctionName(context.packageName, APPEND_DRAFT_MESSAGE_ID)
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            val appendDraftMetadata =
                scope.runAndWait {
                    checkNotNull(
                        appFunctionManager
                            .searchAppFunctions(AppFunctionSearchSpec(packageNames = setOf(context.packageName)))
                            .firstOrNull { it.id == APPEND_DRAFT_MESSAGE_ID },
                    ) { "AppendDraftMessage metadata not found" }
                }
            // The screen registers the function once it is started, so wait for its activity ID.
            composeRule.waitForIdle()
            val activityId =
                checkNotNull(
                    scope.runAndWait {
                        awaitActivityId(functionName)
                    },
                ) { "Activity ID must be registered when ChatScreen is active" }

            val request =
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    functionIdentifier = APPEND_DRAFT_MESSAGE_ID,
                    functionParameters =
                        AppFunctionData.Builder(
                            appendDraftMetadata.parameters,
                            appendDraftMetadata.packageMetadata.components,
                        )
                            .setString("messageText", messageText)
                            .build(),
                    activityId = activityId,
                )
            return scope.runAndWait { appFunctionManager.executeAppFunction(request) }
        } finally {
            scope.cancel()
        }
    }

    /**
     * Runs [block] in this scope and waits for its result with the compose rule, so that the test
     * thread keeps serving the compose rule's dispatcher while [block] runs. Rethrows its failure.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> CoroutineScope.runAndWait(block: suspend () -> T): T {
        val deferred = async { block() }
        composeRule.waitUntil(ACTIVITY_ID_TIMEOUT_MILLIS) { deferred.isCompleted }
        return deferred.getCompleted()
    }

    private suspend fun awaitActivityId(functionName: AppFunctionName): AppFunctionActivityId {
        val startTime = System.currentTimeMillis()
        while (System.currentTimeMillis() - startTime < ACTIVITY_ID_TIMEOUT_MILLIS) {
            val states = appFunctionManager.getAppFunctionStates(listOf(functionName))
            val activityId = states.singleOrNull()?.activityIds?.firstOrNull()
            if (activityId != null) return activityId
            delay(ACTIVITY_ID_POLL_DELAY_MS)
        }
        throw AssertionError("Activity ID must be registered when ChatScreen is active within $ACTIVITY_ID_TIMEOUT_MILLIS ms")
    }

    private fun messageInputText(): String =
        composeRule
            .onNode(hasSetTextAction())
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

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

    private companion object {
        /** The ID that KSP generates for `AppendDraftMessageSignature.appendDraftMessage`. */
        const val APPEND_DRAFT_MESSAGE_ID =
            "com.example.chatapp.appfunctions.AppendDraftMessageSignature#appendDraftMessage"
        const val ACTIVITY_ID_TIMEOUT_MILLIS = 5_000L
        const val ACTIVITY_ID_POLL_DELAY_MS = 100L
    }
}
