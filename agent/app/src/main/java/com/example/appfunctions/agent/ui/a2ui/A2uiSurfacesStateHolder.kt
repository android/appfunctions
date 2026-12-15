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

import android.util.Log
import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.compose.ui.A2uiCatalog
import androidx.a2ui.compose.ui.A2uiMessageProcessor
import androidx.a2ui.model.processor.A2uiMessageParser
import androidx.a2ui.model.processor.A2uiMessageProcessor
import androidx.a2ui.model.processor.A2uiSurfaceModel
import androidx.a2ui.model.processor.processInput
import androidx.a2ui.model.protocol.A2uiClientErrorMessage
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.annotation.VisibleForTesting
import com.example.appfunctions.agent.data.db.entities.MessageAttachment.Companion.A2UI_MIME_TYPE
import com.example.appfunctions.agent.data.db.entities.MessageEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import javax.inject.Inject

/**
 * State holder for the A2UI surfaces of the chat's messages.
 *
 * Owns an [A2uiMessageProcessor] per message with A2UI attachments, so that the payloads of a
 * message are processed once, and its surfaces keep their state, e.g. the values of inputs, while
 * the message scrolls out of view and across configuration changes. The surfaces of a message are
 * disposed of when [setMessages] no longer includes it, e.g. when another thread is selected.
 */
class A2uiSurfacesStateHolder
    @VisibleForTesting
    internal constructor(
        private val newProcessor: () -> A2uiMessageProcessor,
        private val parser: A2uiMessageParser<String>,
        mainDispatcher: CoroutineDispatcher,
        private val processingDispatcher: CoroutineDispatcher,
    ) : AutoCloseable {
        @Inject
        constructor(catalog: A2uiCatalog) : this(
            newProcessor = { A2uiMessageProcessor(catalogs = listOf(catalog)) },
            parser = A2uiMessageParser(),
            mainDispatcher = Dispatchers.Main.immediate,
            processingDispatcher = Dispatchers.Default,
        )

        private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        private val processingJobs = mutableMapOf<String, Job>()
        private val _surfaces = MutableStateFlow<Map<String, List<A2uiSurfaceModel>>>(emptyMap())
        private val _events = MutableSharedFlow<A2uiClientEventMessage>(extraBufferCapacity = EVENT_BUFFER_CAPACITY)

        /** The surfaces of the messages with A2UI attachments, by message ID. */
        val surfaces: StateFlow<Map<String, List<A2uiSurfaceModel>>> = _surfaces.asStateFlow()

        /** The events that the user triggers in the surfaces, e.g. with a button whose action is an event. */
        val events: SharedFlow<A2uiClientEventMessage> = _events.asSharedFlow()

        /**
         * Sets the messages to show the A2UI attachments of: processes the attachments of the
         * messages that are new, and disposes of the surfaces of the messages that are gone.
         */
        fun setMessages(messages: List<MessageEntity>) {
            val payloadsByMessageId =
                messages
                    .associate { message ->
                        message.messageId to
                            message.attachments.filter { it.mimeType == A2UI_MIME_TYPE }.mapNotNull { it.content }
                    }.filterValues { it.isNotEmpty() }
            val goneMessageIds = processingJobs.keys - payloadsByMessageId.keys
            if (goneMessageIds.isNotEmpty()) {
                goneMessageIds.forEach { processingJobs.remove(it)?.cancel() }
                _surfaces.update { it - goneMessageIds }
            }
            for ((messageId, payloads) in payloadsByMessageId) {
                if (messageId !in processingJobs) {
                    processingJobs[messageId] = process(messageId, payloads)
                }
            }
        }

        override fun close() {
            scope.cancel()
        }

        private fun process(
            messageId: String,
            payloads: List<String>,
        ): Job =
            scope.launch {
                val processor = newProcessor()
                launch(processingDispatcher) { processor.collectMessages() }
                // Subscribes before the payloads are processed, so that no parsing error is missed.
                launch(start = CoroutineStart.UNDISPATCHED) {
                    processor.outboundEvents.collect { message ->
                        when (message) {
                            is A2uiClientEventMessage -> _events.emit(message)
                            // The app returned a payload that can't be rendered, e.g. an invalid one.
                            is A2uiClientErrorMessage -> Log.w(TAG, "A2UI error in message $messageId: $message")
                        }
                    }
                }
                payloads.flatMap(::splitMessages).forEach { processor.processInput(parser, it) }
                processor.activeSurfaces.collect { surfaces ->
                    _surfaces.update { it + (messageId to surfaces) }
                }
            }

        /** Splits an A2UI payload, a JSON array of messages or a single message, into its messages. */
        private fun splitMessages(payload: String): List<String> {
            val messages =
                try {
                    Json.parseToJsonElement(payload) as? JsonArray
                } catch (_: SerializationException) {
                    null
                }
            // A single message, or an invalid payload, whose error the parser reports.
            return messages?.map { it.toString() } ?: listOf(payload)
        }

        private companion object {
            const val TAG = "A2uiSurfacesStateHolder"
            const val EVENT_BUFFER_CAPACITY = 16
        }
    }
