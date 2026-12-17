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

import androidx.a2ui.model.processor.A2uiMessageParser
import androidx.a2ui.model.processor.A2uiMessageProcessor
import androidx.a2ui.model.processor.A2uiSurfaceModel
import androidx.a2ui.model.protocol.A2uiClientErrorMessage
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.a2ui.model.protocol.A2uiClientToServerMessage
import androidx.a2ui.model.protocol.A2uiCreateSurfaceMessage
import androidx.a2ui.model.protocol.A2uiServerToClientMessage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * An [A2uiMessageProcessor] that shows a [FakeA2uiSurfaceModel] for each surface it's asked to
 * create, for tests that run without the Android framework, which the real processor needs.
 */
class FakeA2uiMessageProcessor : A2uiMessageProcessor {
    private val surfaces = MutableStateFlow<List<A2uiSurfaceModel>>(emptyList())
    private val outbound = MutableSharedFlow<A2uiClientToServerMessage>(extraBufferCapacity = 16)

    override val activeSurfaces: StateFlow<List<A2uiSurfaceModel>> = surfaces.asStateFlow()

    override val outboundEvents: Flow<A2uiClientToServerMessage> = outbound.asSharedFlow()

    override fun processMessage(message: A2uiServerToClientMessage) {
        if (message is A2uiCreateSurfaceMessage) {
            surfaces.update { it + FakeA2uiSurfaceModel(message.surfaceId) }
        }
    }

    override fun processError(error: A2uiClientErrorMessage) {
        outbound.tryEmit(error)
    }

    override suspend fun collectMessages(): Unit = awaitCancellation()

    /** Sends [event] as if the user triggered it in a surface. */
    fun sendEvent(event: A2uiClientEventMessage) {
        outbound.tryEmit(event)
    }

    companion object {
        /** Parses each A2UI message as the ID of a surface to create, e.g. `"contacts"`. */
        val PARSER = A2uiMessageParser<String> { surfaceId -> A2uiCreateSurfaceMessage(surfaceId, catalogId = "catalog") }
    }
}

/** A surface of [FakeA2uiMessageProcessor]. */
data class FakeA2uiSurfaceModel(
    override val id: String,
) : A2uiSurfaceModel
