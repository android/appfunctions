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
package com.example.appfunctions.agent.data

import android.util.Log
import androidx.appfunctions.AppFunctionName
import androidx.appfunctions.metadata.AppFunctionMetadata
import com.example.appfunctions.agent.domain.LlmInput
import com.example.appfunctions.agent.domain.LlmProvider
import com.example.appfunctions.agent.domain.LlmResponse
import com.example.appfunctions.agent.domain.LlmResponsePart
import com.example.appfunctions.agent.domain.ToolOutput
import com.example.appfunctions.agent.domain.appfunction.findToolByName
import com.example.appfunctions.agent.domain.appfunction.resolveToolName
import com.example.appfunctions.agent.domain.appfunction.selectDistinctTools
import com.example.appfunctions.agent.domain.toArgumentsMap
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GeminiProviderImpl
    @Inject
    constructor(
        private val httpClient: HttpClient,
        private val toolConverter: GeminiToolConverter,
    ) : LlmProvider {
        override val defaultModelName: String = DEFAULT_MODEL_NAME

        /** Models whose API answered that they don't support tool search. */
        private val modelsWithoutToolSearch: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /**
         * The latest interaction IDs of the chains that declared tool search, one per chain: the API
         * rejects later requests of such a chain that don't declare it.
         */
        private val toolSearchInteractionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

        override suspend fun getAvailableModels(apiKey: String?): List<LlmModel> {
            if (apiKey.isNullOrBlank()) {
                return emptyList()
            }

            val response: HttpResponse =
                try {
                    httpClient.get(GEMINI_MODELS_URL) {
                        header(HEADER_API_KEY, apiKey)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to fetch Gemini models: ${e.message}")
                    return emptyList()
                }

            val responseBodyText = response.bodyAsText()
            if (response.status.value !in 200..299) {
                Log.w(
                    TAG,
                    "Gemini models API error: ${response.status} - $responseBodyText",
                )
                return emptyList()
            }

            return try {
                val jsonResponse = Json.parseToJsonElement(responseBodyText).jsonObject
                val modelsArray = jsonResponse[KEY_MODELS]?.jsonArray ?: return emptyList()

                modelsArray
                    .mapNotNull { element ->
                        val modelObj = element.jsonObject
                        val rawName =
                            modelObj[KEY_NAME]?.jsonPrimitive?.contentOrNull
                                ?: return@mapNotNull null
                        val modelId = rawName.removePrefix(MODEL_NAME_PREFIX)
                        val supportedMethods =
                            modelObj[KEY_SUPPORTED_GENERATION_METHODS]
                                ?.jsonArray
                                ?.mapNotNull { it.jsonPrimitive.contentOrNull }

                        // Require "generateContent" to filter out non-generative models (e.g. embeddings).
                        val supportsGenerateContent =
                            supportedMethods == null ||
                                VALUE_GENERATE_CONTENT in supportedMethods

                        if (modelId.startsWith(GEMINI_MODEL_PREFIX) &&
                            supportsGenerateContent &&
                            !isSpecializedModel(modelId)
                        ) {
                            LlmModel(LlmProviderName.GEMINI, modelId)
                        } else {
                            null
                        }
                    }
                    .distinct()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse Gemini models response", e)
                emptyList()
            }
        }

        /**
         * Whether [modelId] belongs to one of [SPECIALIZED_MODEL_NAME_PARTS]: models that support
         * `generateContent` but aren't meant for chat with function calling.
         */
        private fun isSpecializedModel(modelId: String): Boolean =
            SPECIALIZED_MODEL_NAME_PARTS.any { part -> "-$modelId-".contains("-$part-") }

        override fun supportsToolSearch(modelName: String): Boolean = modelName !in modelsWithoutToolSearch

        override suspend fun generateResponse(
            previousInteractionId: String?,
            input: LlmInput,
            tools: List<AppFunctionMetadata>,
            apiKey: String,
            modelName: String,
            serviceTier: ServiceTier,
            deferredTools: List<AppFunctionMetadata>,
        ): LlmResponse {
            val allTools = tools + deferredTools
            val deferredToolNames = deferredTools.mapTo(HashSet()) { it.name }
            val convertedTools =
                toolConverter
                    .selectDistinctTools(allTools)
                    .mapNotNull { tool ->
                        try {
                            tool to
                                buildJsonObject {
                                    put(KEY_TYPE, JsonPrimitive(VALUE_FUNCTION))
                                    val functionSchema = toolConverter.convert(tool)
                                    functionSchema.forEach { (key, value) -> put(key, value) }
                                }
                        } catch (e: IllegalArgumentException) {
                            Log.e(TAG, "Failed to convert tool ${tool.id}: ${e.message}", e)
                            null
                        }
                    }

            fun requestBody(toolSearch: ToolSearch): JsonObject =
                buildJsonObject {
                    put(KEY_MODEL, JsonPrimitive(modelName))

                    serviceTier.apiValue?.let { tierValue ->
                        put(KEY_SERVICE_TIER, JsonPrimitive(tierValue))
                    }

                    if (convertedTools.isNotEmpty()) {
                        // Validated mode constrains function call arguments to the declared schemas,
                        // while the model can still answer in text.
                        put(
                            KEY_GENERATION_CONFIG,
                            buildJsonObject { put(KEY_TOOL_CHOICE, VALUE_TOOL_CHOICE_VALIDATED) },
                        )
                    }

                    put(KEY_SYSTEM_INSTRUCTION, JsonPrimitive(getSystemInstruction()))

                    when (input) {
                        is LlmInput.ToolResponse -> {
                            val inputElement =
                                buildJsonArray {
                                    input.outputs.forEach { output ->
                                        val mappedName =
                                            toolConverter.resolveToolName(output.functionId, allTools)

                                        add(
                                            buildJsonObject {
                                                put("type", "function_result")
                                                put("name", mappedName)
                                                if (output.callId.isNotEmpty()) {
                                                    put("call_id", output.callId)
                                                }
                                                put("result", functionResult(output, modelName))
                                            },
                                        )
                                    }
                                }
                            put(KEY_INPUT, inputElement)
                        }
                        is LlmInput.UserMessage -> {
                            put(KEY_INPUT, JsonPrimitive(input.text))
                        }
                    }

                    val toolDeclarations = toolDeclarations(convertedTools, deferredToolNames, toolSearch)
                    if (toolDeclarations.isNotEmpty()) {
                        put(KEY_TOOLS, JsonArray(toolDeclarations))
                    }

                    if (previousInteractionId != null) {
                        put(KEY_PREVIOUS_INTERACTION_ID, JsonPrimitive(previousInteractionId))
                    }
                }

            val chainDeclaredToolSearch =
                previousInteractionId != null && previousInteractionId in toolSearchInteractionIds
            if (chainDeclaredToolSearch && !supportsToolSearch(modelName)) {
                return LlmResponse.Error(toolSearchRequiredMessage(modelName))
            }
            var toolSearch =
                when {
                    convertedTools.any { (tool, _) -> tool.name in deferredToolNames } &&
                        supportsToolSearch(modelName) -> ToolSearch.DEFERRING
                    chainDeclaredToolSearch -> ToolSearch.DECLARED
                    else -> ToolSearch.NONE
                }

            val response =
                try {
                    var response = post(requestBody(toolSearch), apiKey)
                    if (toolSearch != ToolSearch.NONE && response.isBadRequest(TOOL_SEARCH_UNSUPPORTED_ERRORS)) {
                        modelsWithoutToolSearch += modelName
                        if (chainDeclaredToolSearch) {
                            return LlmResponse.Error(toolSearchRequiredMessage(modelName))
                        }
                        Log.w(
                            TAG,
                            "$modelName doesn't support tool search, so the request is sent again with all tools " +
                                "declared in full: ${response.body}",
                        )
                        toolSearch = ToolSearch.NONE
                        response = post(requestBody(toolSearch), apiKey)
                    }
                    if (toolSearch == ToolSearch.NONE && response.isBadRequest(TOOL_SEARCH_REQUIRED_ERRORS)) {
                        // An earlier request of this chain declared tool_search, for example before the app
                        // restarted, the setting was turned off or the message targeted one app.
                        if (!supportsToolSearch(modelName)) {
                            return LlmResponse.Error(toolSearchRequiredMessage(modelName))
                        }
                        toolSearch = ToolSearch.DECLARED
                        response = post(requestBody(toolSearch), apiKey)
                        if (response.isBadRequest(TOOL_SEARCH_UNSUPPORTED_ERRORS)) {
                            modelsWithoutToolSearch += modelName
                            return LlmResponse.Error(toolSearchRequiredMessage(modelName))
                        }
                    }
                    response
                } catch (e: NetworkException) {
                    return LlmResponse.Error("Network error: ${e.message}")
                }

            if (response.status.value !in 200..299) {
                return LlmResponse.Error("Gemini API error: ${response.status} - ${response.body}")
            }

            val jsonResponse = Json.parseToJsonElement(response.body).jsonObject

            // The Interactions API reports the served tier in the response body
            // (KEY_SERVICE_TIER), not in a response header.
            val servedServiceTier = (jsonResponse[KEY_SERVICE_TIER] as? JsonPrimitive)?.contentOrNull
            Log.d(
                TAG,
                "Requested service_tier=${serviceTier.apiValue ?: "standard"}, " +
                    "served ($KEY_SERVICE_TIER)=${servedServiceTier ?: "unknown"}",
            )
            if (serviceTier == ServiceTier.PRIORITY &&
                servedServiceTier != null &&
                servedServiceTier != ServiceTier.PRIORITY.apiValue
            ) {
                Log.w(
                    TAG,
                    "Priority request was downgraded to '$servedServiceTier' " +
                        "(priority quota likely exhausted).",
                )
            }

            val newInteractionId =
                jsonResponse[KEY_ID]?.jsonPrimitive?.content
                    ?: return LlmResponse.Error("Missing interaction ID in response")
            val steps = jsonResponse[KEY_STEPS]?.jsonArray

            val status = (jsonResponse[KEY_STATUS] as? JsonPrimitive)?.contentOrNull
            if (status != null && status !in FINISHED_STATUSES) {
                return LlmResponse.Error(unfinishedInteractionMessage(status, steps))
            }

            val parts = mutableListOf<LlmResponsePart>()

            if (steps != null) {
                for (step in steps) {
                    val stepObj = step.jsonObject
                    val stepType = stepObj[KEY_TYPE]?.jsonPrimitive?.content

                    if (stepType == VALUE_MODEL_OUTPUT) {
                        texts(stepObj[KEY_CONTENT]).mapTo(parts) { LlmResponsePart.Text(it) }
                    } else if (stepType == VALUE_THOUGHT) {
                        // The thought's signature stays with the interaction on the server, which
                        // previous_interaction_id continues; only its optional summary is read.
                        for (summary in texts(stepObj[KEY_SUMMARY])) {
                            Log.d(TAG, "Thought summary: $summary")
                            parts.add(LlmResponsePart.Thought(summary))
                        }
                    } else if (stepType == VALUE_FUNCTION_CALL) {
                        val name =
                            stepObj[KEY_NAME]?.jsonPrimitive?.content
                                ?: return LlmResponse.Error("Called function without a name")
                        val callId =
                            stepObj["id"]?.jsonPrimitive?.content
                                ?: return LlmResponse.Error(
                                    "Function call missing call_id in response",
                                )
                        val matchingTool = toolConverter.findToolByName(name, allTools)
                        if (matchingTool == null) {
                            // Let the caller answer with a recoverable error instead of failing the
                            // whole turn (e.g. the model called a function it saw earlier in the
                            // conversation that is not declared in this request).
                            parts.add(LlmResponsePart.UnknownToolCall(name = name, callId = callId))
                            continue
                        }

                        val packageName = matchingTool.packageName
                        val functionId = matchingTool.id

                        val argumentsMap = stepObj[KEY_ARGUMENTS]?.jsonObject.toArgumentsMap()
                        parts.add(
                            LlmResponsePart.ToolCall(
                                packageName = packageName,
                                functionId = functionId,
                                arguments = argumentsMap,
                                callId = callId,
                            ),
                        )
                    } else if (stepType == VALUE_TOOL_SEARCH_CALL) {
                        // The API runs the search itself and loads the declarations it finds into the
                        // interaction, where the model can call them in this and later turns.
                        Log.d(TAG, "Tool search: ${stepObj[KEY_ARGUMENTS]}")
                    } else if (stepType == VALUE_TOOL_SEARCH_RESULT) {
                        val loadedNames =
                            (stepObj[KEY_RESULT] as? JsonArray).orEmpty().mapNotNull { declaration ->
                                ((declaration as? JsonObject)?.get(KEY_NAME) as? JsonPrimitive)?.contentOrNull
                            }
                        Log.d(TAG, "Tool search loaded: $loadedNames")
                    } else {
                        Log.d(TAG, "Unsupported step type: $stepType")
                    }
                }
            }

            if (toolSearch != ToolSearch.NONE) {
                // The thread continues from the new interaction, whose next requests must declare
                // tool_search too.
                toolSearchInteractionIds += newInteractionId
                previousInteractionId?.let(toolSearchInteractionIds::remove)
            }

            return LlmResponse.Success(
                interactionId = newInteractionId,
                parts = parts,
            )
        }

        /**
         * Returns the `tools` of a request: the [convertedTools] declarations, preceded by the
         * `tool_search` tool unless [toolSearch] is [ToolSearch.NONE]. With [ToolSearch.DEFERRING],
         * the tools named in [deferredToolNames] are deferred: the model sees their names and
         * descriptions, and searches for the full declarations of the ones it needs.
         */
        private fun toolDeclarations(
            convertedTools: List<Pair<AppFunctionMetadata, JsonObject>>,
            deferredToolNames: Set<AppFunctionName>,
            toolSearch: ToolSearch,
        ): List<JsonObject> {
            val functions =
                convertedTools.map { (tool, declaration) ->
                    if (toolSearch == ToolSearch.DEFERRING && tool.name in deferredToolNames) {
                        JsonObject(declaration + (KEY_DEFER_LOADING to JsonPrimitive(true)))
                    } else {
                        declaration
                    }
                }
            return if (toolSearch == ToolSearch.NONE) {
                functions
            } else {
                listOf(buildJsonObject { put(KEY_TYPE, VALUE_TOOL_SEARCH) }) + functions
            }
        }

        /** Sends [requestBody] to the Interactions API. Throws [NetworkException] if no response arrives. */
        private suspend fun post(
            requestBody: JsonObject,
            apiKey: String,
        ): ApiResponse {
            Log.d(TAG, "Gemini Request Body: ${requestBody.redactImageData()}")
            val response =
                try {
                    val httpResponse =
                        httpClient.post(GEMINI_INTERACTIONS_URL) {
                            contentType(ContentType.Application.Json)
                            header(HEADER_API_KEY, apiKey)
                            header(HEADER_API_REVISION, VALUE_API_REVISION)
                            setBody(requestBody)
                        }
                    ApiResponse(httpResponse.status, httpResponse.bodyAsText())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw NetworkException(e)
                }
            Log.d(TAG, "Gemini Response Body: ${response.body}")
            return response
        }

        /**
         * The error for a message in a thread whose interactions declared tool search, sent to
         * [modelName], which doesn't support it: the API rejects every request of such a thread
         * that doesn't declare tool search.
         */
        private fun toolSearchRequiredMessage(modelName: String): String =
            "This thread used Gemini tool search, which $modelName doesn't support. Switch the thread back " +
                "to a model that supports it, or start a new thread."

        /**
         * Returns the error for an interaction that ended with [status] instead of completing or
         * waiting for function results. A cut-off (`incomplete`) response keeps its partial text but
         * not its function calls, whose arguments may be cut off too.
         */
        private fun unfinishedInteractionMessage(
            status: String,
            steps: JsonArray?,
        ): String {
            if (status != VALUE_STATUS_INCOMPLETE) {
                return "Gemini interaction ended without a response (status: $status)."
            }
            val partialText =
                steps
                    .orEmpty()
                    .filter { it.jsonObject[KEY_TYPE]?.jsonPrimitive?.content == VALUE_MODEL_OUTPUT }
                    .flatMap { texts(it.jsonObject[KEY_CONTENT]) }
                    .joinToString("\n")
            val message = "Gemini's response was cut off (status: $status)."
            return if (partialText.isEmpty()) message else "$message Partial response:\n\n$partialText"
        }

        /** Returns the texts of the `text` items of [content], a step's `content` or `summary` array. */
        private fun texts(content: JsonElement?): List<String> =
            content?.jsonArray.orEmpty().mapNotNull { item ->
                val itemObj = item.jsonObject
                if (itemObj[KEY_TYPE]?.jsonPrimitive?.content == VALUE_TEXT) {
                    itemObj[KEY_TEXT]?.jsonPrimitive?.content
                } else {
                    null
                }
            }

        /**
         * Builds the result of a `function_result`: the result text, followed by the images the
         * function returned. An image the model doesn't take in function results is replaced by a
         * note, because it would make the API reject the whole request: Gemini takes images in
         * function results only from Gemini 3 on, and only as PNG, JPEG or WebP.
         */
        private fun functionResult(
            output: ToolOutput,
            modelName: String,
        ): JsonElement {
            if (output.images.isEmpty()) {
                return JsonPrimitive(output.result)
            }
            if (PRE_GEMINI_3_MODEL_NAME.containsMatchIn(modelName)) {
                // Older models get the plain string result that every model takes, with a note per image.
                val notes =
                    output.images.joinToString(separator = "") { image ->
                        "\nAn image of type ${image.mimeType} was not attached because the model doesn't support images " +
                            "in function results."
                    }
                return JsonPrimitive(output.result + notes)
            }
            return buildJsonArray {
                add(textContent(output.result))
                for (image in output.images) {
                    if (image.mimeType in SUPPORTED_IMAGE_MIME_TYPES) {
                        add(
                            buildJsonObject {
                                put(KEY_TYPE, VALUE_IMAGE)
                                put(KEY_MIME_TYPE, image.mimeType)
                                put(KEY_DATA, Base64.getEncoder().encodeToString(image.data))
                            },
                        )
                    } else {
                        add(textContent("An image of type ${image.mimeType} was not attached because the model doesn't support it."))
                    }
                }
            }
        }

        private fun textContent(text: String): JsonObject =
            buildJsonObject {
                put(KEY_TYPE, VALUE_TEXT)
                put(KEY_TEXT, text)
            }

        /**
         * Returns a copy of this JSON to log, with the base64 data of each image replaced by its
         * length, so that logging a request doesn't copy megabytes of image data.
         */
        private fun JsonElement.redactImageData(): JsonElement =
            when (this) {
                is JsonArray -> JsonArray(map { it.redactImageData() })
                is JsonObject -> {
                    val data = this[KEY_DATA]
                    if (this[KEY_TYPE] == JsonPrimitive(VALUE_IMAGE) && data is JsonPrimitive) {
                        JsonObject(this + (KEY_DATA to JsonPrimitive("<${data.content.length} base64 characters>")))
                    } else {
                        JsonObject(mapValues { (_, value) -> value.redactImageData() })
                    }
                }
                else -> this
            }

        private fun getSystemInstruction(): String {
            val currentDate = LocalDate.now().toString()
            return """
                You are an AI assistant running on Android. Today's date is $currentDate.
                Always reply to the user using concise, friendly, natural human language. Never respond to the user with raw JSON or structured code blocks unless explicitly asked to write code.
                When a user asks you to generate an image, call the generateImage tool. After generateImage completes, confirm to the user in a natural sentence (for example: "I have generated that image for you.").
                When a user asks you to generate an image and use it in an app (for example, setting a chat wallpaper or attaching an image to a note), first call generateImage, then call the target app function passing the returned imageUri.
                """.trimIndent()
        }

        /** How a request declares Gemini tool search. */
        private enum class ToolSearch {
            /** No `tool_search`: every tool is declared in full. */
            NONE,

            /**
             * `tool_search` is declared but nothing is deferred, so that the request can continue a
             * chain that declared it.
             */
            DECLARED,

            /** `tool_search` is declared and the deferred tools are sent with `defer_loading`. */
            DEFERRING,
        }

        /** The HTTP status and body of an Interactions API response. */
        private class ApiResponse(
            val status: HttpStatusCode,
            val body: String,
        ) {
            /** Whether the API rejected the request with an error message containing one of [messages]. */
            fun isBadRequest(messages: List<String>): Boolean =
                status == HttpStatusCode.BadRequest && messages.any { body.contains(it, ignoreCase = true) }
        }

        /** A request that got no response, for example because the network is down or it timed out. */
        private class NetworkException(
            cause: Exception,
        ) : Exception(cause.message, cause)

        companion object {
            private const val GEMINI_INTERACTIONS_URL =
                "https://generativelanguage.googleapis.com/v1beta/interactions"
            private const val GEMINI_MODELS_URL =
                "https://generativelanguage.googleapis.com/v1beta/models?pageSize=100"
            private const val TAG = "GeminiProvider"

            private const val KEY_MODELS = "models"
            private const val KEY_SUPPORTED_GENERATION_METHODS = "supportedGenerationMethods"
            private const val VALUE_GENERATE_CONTENT = "generateContent"
            private const val MODEL_NAME_PREFIX = "models/"
            private const val GEMINI_MODEL_PREFIX = "gemini-"

            /**
             * Name parts of Gemini model families that support `generateContent` but aren't meant for
             * chat with function calling: speech generation, image generation, transcription, Omni
             * media generation, robotics, computer use, and Live and native audio. A model is hidden
             * when one of them appears as whole `-`-separated parts of its name, so that new general
             * models keep appearing without code changes.
             */
            private val SPECIALIZED_MODEL_NAME_PARTS =
                listOf("tts", "image", "nano-banana", "transcribe", "omni", "robotics", "computer-use", "live", "audio")

            /**
             * The model for new threads while the API lists it. The `-latest` alias follows the current
             * Flash model, where a pinned version can be retired or run out of capacity.
             */
            private const val DEFAULT_MODEL_NAME = "gemini-flash-latest"

            private const val KEY_MODEL = "model"
            private const val KEY_SERVICE_TIER = "service_tier"
            private const val KEY_GENERATION_CONFIG = "generation_config"
            private const val KEY_TOOL_CHOICE = "tool_choice"
            private const val VALUE_TOOL_CHOICE_VALIDATED = "validated"
            private const val KEY_INPUT = "input"
            private const val KEY_TOOLS = "tools"
            private const val KEY_TYPE = "type"
            private const val VALUE_FUNCTION = "function"
            private const val KEY_PREVIOUS_INTERACTION_ID = "previous_interaction_id"
            private const val KEY_SYSTEM_INSTRUCTION = "system_instruction"
            private const val HEADER_API_KEY = "x-goog-api-key"
            private const val KEY_ID = "id"
            private const val KEY_STATUS = "status"
            private const val VALUE_STATUS_COMPLETED = "completed"
            private const val VALUE_STATUS_REQUIRES_ACTION = "requires_action"
            private const val VALUE_STATUS_INCOMPLETE = "incomplete"
            private const val KEY_STEPS = "steps"
            private const val KEY_CONTENT = "content"
            private const val VALUE_MODEL_OUTPUT = "model_output"
            private const val VALUE_THOUGHT = "thought"
            private const val KEY_SUMMARY = "summary"
            private const val VALUE_TEXT = "text"
            private const val KEY_TEXT = "text"
            private const val VALUE_FUNCTION_CALL = "function_call"
            private const val KEY_NAME = "name"
            private const val KEY_ARGUMENTS = "arguments"
            private const val HEADER_API_REVISION = "Api-Revision"
            private const val VALUE_API_REVISION = "2026-05-20"
            private const val VALUE_IMAGE = "image"
            private const val KEY_MIME_TYPE = "mime_type"
            private const val KEY_DATA = "data"
            private const val VALUE_TOOL_SEARCH = "tool_search"
            private const val KEY_DEFER_LOADING = "defer_loading"
            private const val VALUE_TOOL_SEARCH_CALL = "tool_search_call"
            private const val VALUE_TOOL_SEARCH_RESULT = "tool_search_result"
            private const val KEY_RESULT = "result"

            /**
             * Parts of the API's errors for a request with `tool_search` to a model that doesn't support
             * tool search. Gemini 2.5 models answer with the second one.
             */
            private val TOOL_SEARCH_UNSUPPORTED_ERRORS =
                listOf("tool search is not supported", "tool call context circulation is not enabled")

            /**
             * Part of the API's error for a request without `tool_search` that continues a chain that
             * declared it.
             */
            private val TOOL_SEARCH_REQUIRED_ERRORS = listOf("must include tool_search")

            /** Image formats Gemini accepts in function results. */
            private val SUPPORTED_IMAGE_MIME_TYPES = setOf("image/png", "image/jpeg", "image/webp")

            /**
             * Statuses of an interaction whose steps are complete: a final response, or function calls
             * waiting for their results.
             */
            private val FINISHED_STATUSES = setOf(VALUE_STATUS_COMPLETED, VALUE_STATUS_REQUIRES_ACTION)

            /** Names of Gemini 1 and 2 models, which don't accept images in function results. */
            private val PRE_GEMINI_3_MODEL_NAME = Regex("^gemini-[12][.-]")
        }
    }
