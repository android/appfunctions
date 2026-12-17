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
package com.example.appfunctions.agent.domain.appfunction

import com.example.appfunctions.agent.data.db.entities.MessageAttachment
import com.example.appfunctions.agent.data.db.entities.MessageAttachment.Companion.A2UI_MIME_TYPE
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject
import javax.inject.Qualifier

/** Qualifies the IDs of the A2UI catalogs that the chat renders surfaces with. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class RenderableA2uiCatalogIds

/**
 * Use case to take the A2UI payloads that the chat can render out of a function result, so that the
 * user sees them as UI, and the model doesn't spend tokens on them or repeat what they show.
 *
 * A2UI payloads are the `resources` of an `AppFunctionResourceContainer` result with the
 * [A2UI_MIME_TYPE] MIME type. Their `content` is a JSON array of A2UI messages, or a single message.
 * A payload is taken only if it creates at least one surface, and all its surfaces use a catalog in
 * [renderableCatalogIds]. The model still gets the other payloads, which the chat can't show.
 */
class ExtractA2uiResourcesUseCase
    @Inject
    constructor(
        @RenderableA2uiCatalogIds private val renderableCatalogIds: Set<String>,
    ) {
        /**
         * Takes the A2UI payloads that the chat can render out of [result].
         *
         * @param result The result of a function.
         * @return The payloads, and the result to send to the model, in which their `content` is
         *   replaced by [SHOWN_TO_USER].
         */
        operator fun invoke(result: ExecuteAppFunctionResult.Data): A2uiResources {
            val json = parseJson(result.formattedJson) as? JsonObject ?: return A2uiResources(result.formattedJson)
            val resources = json[KEY_RESOURCES] as? JsonArray ?: return A2uiResources(result.formattedJson)
            val attachments = mutableListOf<MessageAttachment>()
            val resourcesForModel =
                resources.map { resource ->
                    val payload = (resource as? JsonObject)?.renderableA2uiPayload()
                    if (payload == null) {
                        resource
                    } else {
                        attachments += MessageAttachment(uri = "", mimeType = A2UI_MIME_TYPE, content = payload)
                        JsonObject(resource + (KEY_CONTENT to JsonPrimitive(SHOWN_TO_USER)))
                    }
                }
            if (attachments.isEmpty()) {
                return A2uiResources(result.formattedJson)
            }
            return A2uiResources(
                resultForModel = JsonObject(json + (KEY_RESOURCES to JsonArray(resourcesForModel))).toString(),
                attachments = attachments,
            )
        }

        /** Returns the `content` of this resource if it's an A2UI payload that the chat can render. */
        private fun JsonObject.renderableA2uiPayload(): String? {
            if ((get(KEY_MIME_TYPE) as? JsonPrimitive)?.contentOrNull != A2UI_MIME_TYPE) {
                return null
            }
            val content = (get(KEY_CONTENT) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val messages =
                when (val payload = parseJson(content)) {
                    is JsonArray -> payload
                    is JsonObject -> listOf(payload)
                    else -> return null
                }
            val catalogIds =
                messages.mapNotNull { message ->
                    val createSurface = (message as? JsonObject)?.get(KEY_CREATE_SURFACE) as? JsonObject
                    createSurface?.let { (it[KEY_CATALOG_ID] as? JsonPrimitive)?.contentOrNull.orEmpty() }
                }
            return content.takeIf { catalogIds.isNotEmpty() && catalogIds.all { it in renderableCatalogIds } }
        }

        /** Returns the JSON in [text], or null if it isn't JSON, e.g. a plain string result. */
        private fun parseJson(text: String): JsonElement? =
            try {
                Json.parseToJsonElement(text)
            } catch (_: SerializationException) {
                null
            }

        companion object {
            /**
             * Replaces the `content` of the A2UI payloads in the result that the model gets. The model
             * doesn't see what the UI shows, so it's told that the UI shows the data of the result:
             * otherwise it repeats that data in its reply, e.g. it lists the contacts that the user sees.
             */
            const val SHOWN_TO_USER =
                "[Rendered to the user as UI that shows the data of this result. The user already sees it, so don't " +
                    "repeat or list that data in your reply; briefly refer to the UI instead.]"

            private const val KEY_RESOURCES = "resources"
            private const val KEY_MIME_TYPE = "mimeType"
            private const val KEY_CONTENT = "content"
            private const val KEY_CREATE_SURFACE = "createSurface"
            private const val KEY_CATALOG_ID = "catalogId"
        }
    }

/**
 * The A2UI payloads of a function result that the chat renders.
 *
 * @property resultForModel The result to send to the model: the function's result, with the
 *   `content` of [attachments] replaced by [ExtractA2uiResourcesUseCase.SHOWN_TO_USER].
 * @property attachments The payloads, to show the user.
 */
data class A2uiResources(
    val resultForModel: String,
    val attachments: List<MessageAttachment> = emptyList(),
)
