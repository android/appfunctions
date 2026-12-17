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
package com.example.appfunctions.agent.ui.a2ui

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.appfunctions.agent.data.db.entities.MessageAttachment
import com.example.appfunctions.agent.data.db.entities.MessageEntity
import com.example.appfunctions.agent.data.db.entities.MessageProcessingStatus
import com.example.appfunctions.agent.data.db.entities.MessageRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class A2uiSurfacesTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val composeRule = createComposeRule()
    private val stateHolder = A2uiSurfacesStateHolder(chatA2uiCatalog(application))

    // Unit tests don't use the merged manifest, so register the activity that hosts the content.
    @get:Rule
    val rules: RuleChain =
        RuleChain
            .outerRule(
                object : ExternalResource() {
                    override fun before() {
                        shadowOf(application.packageManager)
                            .addActivityIfNotPresent(ComponentName(application, ComponentActivity::class.java))
                    }

                    override fun after() {
                        stateHolder.close()
                    }
                },
            ).around(composeRule)

    /** Shows the surfaces of [payloads] like the chat does for the A2UI attachments of a message. */
    private fun render(
        vararg payloads: String,
        content: @Composable (@Composable () -> Unit) -> Unit = { it() },
    ) {
        stateHolder.setMessages(listOf(message(*payloads)))
        composeRule.setContent {
            val surfaces by stateHolder.a2uiByMessageId.collectAsState()
            content { A2uiSurfaces(a2ui = surfaces[MESSAGE_ID] ?: MessageA2ui()) }
        }
    }

    private fun waitForText(text: String) = waitForNode(hasText(text))

    private fun waitForNode(matcher: SemanticsMatcher) =
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }

    @Test
    fun rendersOneCardPerContact() {
        render(CONTACT_LIST)

        waitForText("Alice Smith")
        composeRule.onNodeWithText("Contacts").assertIsDisplayed()
        composeRule.onNodeWithText("alice@example.com").assertIsDisplayed()
        composeRule.onNodeWithText("Bob Johnson").assertIsDisplayed()
        composeRule.onAllNodesWithText("Open chat").assertCountEquals(2)
    }

    @Test
    fun openChatButton_opensTheChatWithThatContact() {
        render(CONTACT_LIST)
        waitForText("Bob Johnson")

        composeRule.onNodeWithContentDescription("Open chat with Bob Johnson").performClick()

        var intent: Intent? = null
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            intent = shadowOf(application).nextStartedActivity
            intent != null
        }
        assertEquals(Intent.ACTION_VIEW, intent?.action)
        assertEquals("app://com.example.chatapp/chat/2", intent?.dataString)
    }

    @Test
    fun verticalList_insideLazyColumn_isShown() {
        // The chat shows A2UI surfaces inside a LazyColumn.
        render(VERTICAL_LIST) { surfaces -> LazyColumn { item { surfaces() } } }

        waitForText("Item A")
        composeRule.onNodeWithText("Item B").assertIsDisplayed()
    }

    @Test
    fun eventButton_sendsTheEventToTheStateHolder() {
        val events = mutableListOf<A2uiClientEventMessage>()
        val collection = CoroutineScope(Dispatchers.Unconfined).launch { stateHolder.events.collect(events::add) }
        try {
            render(EVENT_BUTTON)
            waitForText("Call Alice")

            composeRule.onNodeWithText("Call Alice").performClick()

            // The state holder emits the event on the main thread.
            composeRule.waitUntil(TIMEOUT_MILLIS) {
                shadowOf(Looper.getMainLooper()).idle()
                events.isNotEmpty()
            }
            assertEquals(listOf("call"), events.map { it.type })
        } finally {
            collection.cancel()
        }
    }

    @Test
    fun input_keepsItsValueWhenTheSurfaceIsShownAgain() {
        // Like a message that scrolls out of view and back.
        var isShown by mutableStateOf(true)
        render(CHECK_BOX) { surfaces -> if (isShown) surfaces() }
        waitForText("Subscribe")
        composeRule.onNode(isToggleable()).performClick()
        waitForNode(isToggleable() and isOn())

        isShown = false
        composeRule.onNode(isToggleable()).assertDoesNotExist()
        isShown = true

        waitForNode(isToggleable() and isOn())
    }

    @Test
    fun payloadsWithTheSameSurfaceId_areAllShown() {
        // Like two calls to a function that always uses the same surface ID.
        render(textSurface("preview", "First call"), textSurface("preview", "Second call"))

        waitForText("First call")
        waitForText("Second call")
    }

    @Test
    fun noSurfacesOrErrors_takeNoSpace() {
        var a2ui by mutableStateOf(MessageA2ui())
        composeRule.setContent { A2uiSurfaces(a2ui = a2ui, modifier = Modifier.testTag("surfaces")) }
        composeRule.onNodeWithTag("surfaces").assertDoesNotExist()

        // An attachment whose surfaces aren't created yet.
        a2ui = MessageA2ui(attachmentSurfaces = listOf(emptyList()))

        composeRule.onNodeWithTag("surfaces").assertDoesNotExist()
    }

    private fun message(vararg payloads: String) =
        MessageEntity(
            messageId = MESSAGE_ID,
            threadId = "thread",
            role = MessageRole.ASSISTANT,
            textContent = "",
            timestamp = 0,
            processingStatus = MessageProcessingStatus.PROCESSED,
            attachments =
                payloads.map { payload ->
                    MessageAttachment(uri = "", mimeType = MessageAttachment.A2UI_MIME_TYPE, content = payload)
                },
        )

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
        const val MESSAGE_ID = "message"
        const val BASIC_CATALOG = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"

        /** Two contacts, laid out like ChatApp's listContacts payload. */
        val CONTACT_LIST =
            """
            [
              {"version": "v0.9", "createSurface": {"surfaceId": "contacts", "catalogId": "$BASIC_CATALOG"}},
              {"version": "v0.9", "updateComponents": {"surfaceId": "contacts", "components": [
                {"id": "root", "component": "Column", "children": ["title", "contact_1", "contact_2"]},
                {"id": "title", "component": "Text", "variant": "h4", "text": "Contacts"},
                ${contactCard("1", "Alice Smith", "alice@example.com")},
                ${contactCard("2", "Bob Johnson", "bob@example.com")}
              ]}}
            ]
            """.trimIndent()

        fun contactCard(
            id: String,
            name: String,
            email: String,
        ) = """
            {"id": "contact_$id", "component": "Card", "child": "contact_${id}_row"},
            {"id": "contact_${id}_row", "component": "Row", "align": "center",
              "children": ["contact_${id}_icon", "contact_${id}_details", "contact_${id}_open"]},
            {"id": "contact_${id}_icon", "component": "Icon", "name": "accountCircle"},
            {"id": "contact_${id}_details", "component": "Column", "weight": 1,
              "children": ["contact_${id}_name", "contact_${id}_email"]},
            {"id": "contact_${id}_name", "component": "Text", "variant": "h5", "text": "$name"},
            {"id": "contact_${id}_email", "component": "Text", "variant": "caption", "text": "$email"},
            {"id": "contact_${id}_open", "component": "Button", "child": "contact_${id}_openLabel",
              "accessibility": {"label": "Open chat with $name"},
              "action": {"functionCall": {"call": "openUrl", "args": {"url": "app://com.example.chatapp/chat/$id"}}}},
            {"id": "contact_${id}_openLabel", "component": "Text", "text": "Open chat"}
            """

        val VERTICAL_LIST =
            """
            [
              {"version": "v0.9", "createSurface": {"surfaceId": "s", "catalogId": "$BASIC_CATALOG"}},
              {"version": "v0.9", "updateComponents": {"surfaceId": "s", "components": [
                {"id": "root", "component": "List", "direction": "vertical", "children": ["a", "b"]},
                {"id": "a", "component": "Text", "text": "Item A"},
                {"id": "b", "component": "Text", "text": "Item B"}
              ]}}
            ]
            """.trimIndent()

        /** A surface that shows [text]. */
        fun textSurface(
            surfaceId: String,
            text: String,
        ) = """
            [
              {"version": "v0.9", "createSurface": {"surfaceId": "$surfaceId", "catalogId": "$BASIC_CATALOG"}},
              {"version": "v0.9", "updateComponents": {"surfaceId": "$surfaceId", "components": [
                {"id": "root", "component": "Text", "text": "$text"}
              ]}}
            ]
            """.trimIndent()

        val EVENT_BUTTON =
            """
            [
              {"version": "v0.9", "createSurface": {"surfaceId": "s", "catalogId": "$BASIC_CATALOG"}},
              {"version": "v0.9", "updateComponents": {"surfaceId": "s", "components": [
                {"id": "root", "component": "Button", "child": "label", "action": {"event": {"name": "call"}}},
                {"id": "label", "component": "Text", "text": "Call Alice"}
              ]}}
            ]
            """.trimIndent()

        val CHECK_BOX =
            """
            [
              {"version": "v0.9", "createSurface": {"surfaceId": "s", "catalogId": "$BASIC_CATALOG"}},
              {"version": "v0.9", "updateDataModel": {"surfaceId": "s", "path": "/", "value": {"subscribed": false}}},
              {"version": "v0.9", "updateComponents": {"surfaceId": "s", "components": [
                {"id": "root", "component": "CheckBox", "label": "Subscribe", "value": {"path": "/subscribed"}}
              ]}}
            ]
            """.trimIndent()
    }
}
