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
import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.compose.ui.A2uiMessageProcessor
import androidx.a2ui.model.protocol.A2uiClientErrorMessage
import androidx.test.core.app.ApplicationProvider
import com.example.appfunctions.agent.data.db.entities.MessageAttachment
import com.example.appfunctions.agent.data.db.entities.MessageEntity
import com.example.appfunctions.agent.data.db.entities.MessageProcessingStatus
import com.example.appfunctions.agent.data.db.entities.MessageRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class A2uiSurfacesStateHolderTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val catalog = chatA2uiCatalog(application)
    private val stateHolders = mutableListOf<A2uiSurfacesStateHolder>()

    @After
    fun tearDown() {
        stateHolders.forEach(A2uiSurfacesStateHolder::close)
    }

    /** A state holder whose processors run on the test scheduler. */
    private fun TestScope.createStateHolder(): A2uiSurfacesStateHolder {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return A2uiSurfacesStateHolder(
            newProcessor = { A2uiMessageProcessor(catalogs = listOf(catalog)) },
            parser = A2uiMessageParser(),
            mainDispatcher = dispatcher,
            processingDispatcher = dispatcher,
        ).also(stateHolders::add)
    }

    @Test
    fun `setMessages shows the surfaces of the A2UI attachments of each message`() =
        runTest {
            val stateHolder = createStateHolder()

            stateHolder.setMessages(
                listOf(
                    message("m1", surfacePayload("contacts"), surfacePayload("favorites")),
                    message("m2", surfacePayload("groups")),
                ),
            )
            advanceUntilIdle()

            assertEquals(
                mapOf("m1" to listOf(listOf("contacts"), listOf("favorites")), "m2" to listOf(listOf("groups"))),
                stateHolder.a2uiByMessageId.value.mapValues { (_, a2ui) -> a2ui.surfaceIds() },
            )
        }

    @Test
    fun `setMessages processes each payload of a message on its own, so their surface IDs don't conflict`() =
        runTest {
            val stateHolder = createStateHolder()

            // Like two calls to a function that always uses the same surface ID.
            stateHolder.setMessages(listOf(message("m1", surfacePayload("preview"), surfacePayload("preview"))))
            advanceUntilIdle()

            val a2ui = stateHolder.a2uiByMessageId.value.getValue("m1")
            assertEquals(listOf(listOf("preview"), listOf("preview")), a2ui.surfaceIds())
            assertEquals(emptyList<A2uiClientErrorMessage>(), a2ui.errors)
        }

    @Test
    fun `setMessages keeps the surfaces of messages it already shows`() =
        runTest {
            val stateHolder = createStateHolder()
            val message = message("m1", surfacePayload("contacts"))
            stateHolder.setMessages(listOf(message))
            advanceUntilIdle()
            val surface = stateHolder.a2uiByMessageId.value.getValue("m1").attachmentSurfaces.single().single()

            // A new message arrives in the thread.
            stateHolder.setMessages(listOf(message, message("m2", surfacePayload("groups"))))
            advanceUntilIdle()

            assertSame(surface, stateHolder.a2uiByMessageId.value.getValue("m1").attachmentSurfaces.single().single())
        }

    @Test
    fun `setMessages disposes of the surfaces of messages that are gone`() =
        runTest {
            val stateHolder = createStateHolder()
            stateHolder.setMessages(listOf(message("m1", surfacePayload("contacts"))))
            advanceUntilIdle()

            // Another thread is selected.
            stateHolder.setMessages(listOf(message("m2", surfacePayload("groups"))))
            advanceUntilIdle()

            assertEquals(setOf("m2"), stateHolder.a2uiByMessageId.value.keys)
        }

    @Test
    fun `setMessages ignores messages without A2UI attachments`() =
        runTest {
            val stateHolder = createStateHolder()

            stateHolder.setMessages(
                listOf(
                    message("text", attachments = emptyList()),
                    message("image", attachments = listOf(MessageAttachment(uri = "content://image", mimeType = "image/png"))),
                ),
            )
            advanceUntilIdle()

            assertTrue(stateHolder.a2uiByMessageId.value.isEmpty())
        }

    @Test
    fun `an invalid payload shows no surface and reports the error`() =
        runTest {
            val stateHolder = createStateHolder()

            stateHolder.setMessages(listOf(message("m1", surfacePayload("contacts"), "{not json")))
            advanceUntilIdle()

            // The valid payload of the message is still shown.
            val a2ui = stateHolder.a2uiByMessageId.value.getValue("m1")
            assertEquals(listOf(listOf("contacts"), emptyList()), a2ui.surfaceIds())
            assertEquals(listOf("VALIDATION_FAILED"), a2ui.errors.map { it.code })
        }

    @Test
    fun `a payload with a catalog that the chat can't render shows no surface and reports the error`() =
        runTest {
            val stateHolder = createStateHolder()

            stateHolder.setMessages(listOf(message("m1", surfacePayload("s", catalogId = "https://example.com/unknown.json"))))
            advanceUntilIdle()

            val a2ui = stateHolder.a2uiByMessageId.value.getValue("m1")
            assertEquals(listOf(emptyList<String>()), a2ui.surfaceIds())
            assertTrue(a2ui.errors.any { "Catalog with ID 'https://example.com/unknown.json' not found" in it.message })
        }

    @Test
    fun `close stops processing payloads`() =
        runTest {
            val stateHolder = createStateHolder()

            stateHolder.close()
            stateHolder.setMessages(listOf(message("m1", surfacePayload("contacts"))))
            advanceUntilIdle()

            assertFalse("m1" in stateHolder.a2uiByMessageId.value)
        }

    /** The IDs of the surfaces of each attachment. */
    private fun MessageA2ui.surfaceIds() = attachmentSurfaces.map { surfaces -> surfaces.map { it.id } }

    private fun message(
        messageId: String,
        vararg payloads: String,
        attachments: List<MessageAttachment> =
            payloads.map { MessageAttachment(uri = "", mimeType = MessageAttachment.A2UI_MIME_TYPE, content = it) },
    ) = MessageEntity(
        messageId = messageId,
        threadId = "thread",
        role = MessageRole.ASSISTANT,
        textContent = "",
        timestamp = 0,
        processingStatus = MessageProcessingStatus.PROCESSED,
        attachments = attachments,
    )

    private companion object {
        const val BASIC_CATALOG = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"

        fun surfacePayload(
            surfaceId: String,
            catalogId: String = BASIC_CATALOG,
        ) = """
            [
              {"version": "v0.9", "createSurface": {"surfaceId": "$surfaceId", "catalogId": "$catalogId"}},
              {"version": "v0.9", "updateComponents": {"surfaceId": "$surfaceId", "components": [
                {"id": "root", "component": "Text", "text": "Hello"}
              ]}}
            ]
            """.trimIndent()
    }
}
