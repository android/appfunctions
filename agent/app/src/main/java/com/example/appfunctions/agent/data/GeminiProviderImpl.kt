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
import androidx.appfunctions.metadata.AppFunctionMetadata
import com.example.appfunctions.agent.domain.LlmInput
import com.example.appfunctions.agent.domain.LlmProvider
import com.example.appfunctions.agent.domain.LlmResponse
import com.example.appfunctions.agent.domain.LlmResponsePart
import com.example.appfunctions.agent.domain.ToolOutput
import com.example.appfunctions.agent.domain.ToolSearch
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
         * The names function calls used, by call ID, where they differ from the declared names: the
         * model may put a namespace in front of the name of a function it loaded with tool search
         * (e.g. `com.example.chatapp:`), and the API only takes a function result that repeats the
         * name of its call.
         */
        private val calledNames: MutableMap<String, String> = ConcurrentHashMap()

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
            toolSearch: ToolSearch?,
        ): LlmResponse {
            val loadableTools = toolSearch?.loadableTools.orEmpty()
            // The tools that calls and function results can name.
            val allTools = tools + listOfNotNull(toolSearch?.tool) + loadableTools
            val functionResultNames =
                (input as? LlmInput.ToolResponse)?.outputs.orEmpty().map { output ->
                    calledNames.remove(output.callId) ?: toolConverter.resolveToolName(output.functionId, allTools)
                }

            fun requestBody(declareToolSearch: Boolean): JsonObject =
                buildJsonObject {
                    // With tool search, the model loads the loadable tools by calling the tool search tool.
                    val functionDeclarations = functionDeclarations(if (declareToolSearch) tools else tools + loadableTools)

                    put(KEY_MODEL, JsonPrimitive(modelName))

                    serviceTier.apiValue?.let { tierValue ->
                        put(KEY_SERVICE_TIER, JsonPrimitive(tierValue))
                    }

                    if (functionDeclarations.isNotEmpty() && !declareToolSearch) {
                        // Validated mode constrains function call arguments to the declared schemas,
                        // while the model can still answer in text. Requests with tool search leave it
                        // out: it only lets the model call declared functions, not the loaded ones.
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
                                    input.outputs.forEachIndexed { index, output ->
                                        add(
                                            buildJsonObject {
                                                put("type", "function_result")
                                                put("name", functionResultNames[index])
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

                    val toolDeclarations =
                        if (declareToolSearch && toolSearch != null) {
                            listOf(toolSearchDeclaration(toolSearch.tool)) + functionDeclarations
                        } else {
                            functionDeclarations
                        }
                    if (toolDeclarations.isNotEmpty()) {
                        put(KEY_TOOLS, JsonArray(toolDeclarations))
                    }

                    if (previousInteractionId != null) {
                        put(KEY_PREVIOUS_INTERACTION_ID, JsonPrimitive(previousInteractionId))
                    }
                }

            val response =
                try {
                    val declareToolSearch = toolSearch != null && supportsToolSearch(modelName)
                    val response = post(requestBody(declareToolSearch), apiKey)
                    if (declareToolSearch && response.isBadRequest(TOOL_SEARCH_UNSUPPORTED_ERROR)) {
                        modelsWithoutToolSearch += modelName
                        Log.w(
                            TAG,
                            "$modelName doesn't support tool search, so the request is sent again with all tools " +
                                "declared in full: ${response.body}",
                        )
                        post(requestBody(declareToolSearch = false), apiKey)
                    } else {
                        response
                    }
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
            when (status) {
                VALUE_STATUS_INCOMPLETE -> return LlmResponse.Error(incompleteResponseMessage(steps))
                VALUE_STATUS_FAILED, VALUE_STATUS_CANCELLED ->
                    return LlmResponse.Error("Gemini interaction ended without a response (status: $status).")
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
                        // The model may put a namespace in front of the name of a function it loaded with
                        // tool search, e.g. "com.example.chatapp:".
                        val declaredName = name.substringAfterLast(NAMESPACE_SEPARATOR)
                        val matchingTool = toolConverter.findToolByName(declaredName, allTools)
                        if (matchingTool == null) {
                            // Let the caller answer with a recoverable error instead of failing the
                            // whole turn (e.g. the model called a function it saw earlier in the
                            // conversation that is not declared in this request).
                            parts.add(LlmResponsePart.UnknownToolCall(name = name, callId = callId))
                            continue
                        }
                        if (declaredName != name) {
                            calledNames[callId] = name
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
                    } else {
                        Log.d(TAG, "Unsupported step type: $stepType")
                    }
                }
            }

            return LlmResponse.Success(
                interactionId = newInteractionId,
                parts = parts,
            )
        }

        /**
         * Returns the function declarations of [tools], without the tools whose names are taken or
         * that can't be converted.
         */
        private fun functionDeclarations(tools: List<AppFunctionMetadata>): List<JsonObject> =
            toolConverter
                .selectDistinctTools(tools)
                .mapNotNull { tool ->
                    try {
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

        /**
         * Declares [tool] as Gemini's client-side tool search: the model calls it to load functions,
         * and can call the functions declared in its result for the rest of the conversation.
         */
        private fun toolSearchDeclaration(tool: AppFunctionMetadata): JsonObject =
            buildJsonObject {
                put(KEY_TYPE, VALUE_TOOL_SEARCH)
                put(KEY_EXECUTION, VALUE_EXECUTION_CLIENT)
                toolConverter.convert(tool).forEach { (key, value) -> put(key, value) }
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
         * Returns the error for a cut-off (`incomplete`) response: the partial text of its [steps], but
         * not its function calls, whose arguments may be cut off too.
         */
        private fun incompleteResponseMessage(steps: JsonArray?): String {
            val partialText =
                steps
                    .orEmpty()
                    .filter { it.jsonObject[KEY_TYPE]?.jsonPrimitive?.content == VALUE_MODEL_OUTPUT }
                    .flatMap { texts(it.jsonObject[KEY_CONTENT]) }
                    .joinToString("\n")
            val message = "Gemini's response was cut off (status: $VALUE_STATUS_INCOMPLETE)."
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
         * function returned and the declarations of the functions it loaded with tool search. An
         * image the model doesn't take in function results is replaced by a note, because it would
         * make the API reject the whole request: Gemini takes images in function results only from
         * Gemini 3 on, and only as PNG, JPEG or WebP.
         */
        private fun functionResult(
            output: ToolOutput,
            modelName: String,
        ): JsonElement {
            val loadedToolDeclarations = functionDeclarations(output.loadedTools)
            if (output.images.isEmpty() && loadedToolDeclarations.isEmpty()) {
                return JsonPrimitive(output.result)
            }
            if (PRE_GEMINI_3_MODEL_NAME.containsMatchIn(modelName)) {
                // Older models get the plain string result that every model takes, with a note per image.
                // They don't support tool search either.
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
                loadedToolDeclarations.forEach(::add)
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

        /** The HTTP status and body of an Interactions API response. */
        private class ApiResponse(
            val status: HttpStatusCode,
            val body: String,
        ) {
            /** Whether the API rejected the request with an error message containing [message]. */
            fun isBadRequest(message: String): Boolean = status == HttpStatusCode.BadRequest && body.contains(message, ignoreCase = true)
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
            private const val VALUE_STATUS_INCOMPLETE = "incomplete"
            private const val VALUE_STATUS_FAILED = "failed"
            private const val VALUE_STATUS_CANCELLED = "cancelled"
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
            private const val KEY_EXECUTION = "execution"
            private const val VALUE_EXECUTION_CLIENT = "client"

            /** Separates the namespace the model may put in front of a loaded function's name. */
            private const val NAMESPACE_SEPARATOR = ':'

            /**
             * Part of the API's error for a request with tool search to a model that doesn't support
             * it: "tool search is not supported for this model", or "... for api version v1beta" from
             * Gemini 2.5 models.
             */
            private const val TOOL_SEARCH_UNSUPPORTED_ERROR = "tool search is not supported"

            /** Image formats Gemini accepts in function results. */
            private val SUPPORTED_IMAGE_MIME_TYPES = setOf("image/png", "image/jpeg", "image/webp")

            /** Names of Gemini 1 and 2 models, which don't accept images in function results. */
            private val PRE_GEMINI_3_MODEL_NAME = Regex("^gemini-[12][.-]")
        }
    }
