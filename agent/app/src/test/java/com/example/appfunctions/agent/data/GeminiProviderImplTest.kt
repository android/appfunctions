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
import androidx.appfunctions.metadata.AppFunctionComponentsMetadata
import androidx.appfunctions.metadata.AppFunctionDataTypeMetadata
import androidx.appfunctions.metadata.AppFunctionMetadata
import androidx.appfunctions.metadata.AppFunctionParameterMetadata
import androidx.appfunctions.metadata.AppFunctionReferenceTypeMetadata
import androidx.appfunctions.metadata.AppFunctionResponseMetadata
import androidx.appfunctions.metadata.AppFunctionStringTypeMetadata
import com.example.appfunctions.agent.domain.LlmInput
import com.example.appfunctions.agent.domain.LlmResponse
import com.example.appfunctions.agent.domain.LlmResponsePart
import com.example.appfunctions.agent.domain.ToolOutput
import com.example.appfunctions.agent.domain.ToolOutputImage
import com.example.appfunctions.agent.domain.resolveDefaultModel
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.mockk.every
import io.mockk.mockkStatic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Base64

class GeminiProviderImplTest {
    private val toolConverter = GeminiToolConverter()

    /** The Gemini models the API listed on 2026-11-23, in API order. All of them list generateContent. */
    private val apiModelIdsOn20261123 =
        listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-2.5-pro-preview-tts",
            "gemini-4-cobalt-eap",
            "gemini-flash-latest",
            "gemini-flash-lite-latest",
            "gemini-pro-latest",
            "gemini-2.5-flash-lite",
            "gemini-2.5-flash-image",
            "gemini-3-flash-preview",
            "gemini-3.1-pro-preview",
            "gemini-3.1-pro-preview-customtools",
            "gemini-3.1-flash-lite-preview",
            "gemini-3.1-flash-lite",
            "gemini-3-pro-image-preview",
            "gemini-3-pro-image",
            "gemini-3.1-flash-image-preview",
            "gemini-3.1-flash-image",
            "gemini-3.1-flash-lite-image",
            "gemini-nano-banana-2.1",
            "gemini-3.5-flash",
            "gemini-3.5-flash-lite",
            "gemini-omni-flash-preview",
            "gemini-omni-1.1-flash",
            "gemini-omni-1.2-flash",
            "gemini-3.5-transcribe",
            "gemini-3.6-flash",
            "gemini-3.7-flash",
            "gemini-3.8-flash",
            "gemini-4-argon",
            "gemini-4-carbon",
            "gemini-4-hydrogen",
            "gemini-4-neon",
            "gemini-3.1-flash-tts-preview",
            "gemini-3.8-flash-tts",
            "gemini-3.8-flash-lite-tts",
            "gemini-robotics-er-2-preview",
            "gemini-2.5-computer-use-preview-10-2025",
        )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    private fun createCapturingHttpClient(
        status: HttpStatusCode,
        responseBody: String,
        capturedRequestBodies: MutableList<String>,
    ): HttpClient {
        val mockEngine =
            MockEngine { request ->
                capturedRequestBodies.add((request.body as TextContent).text)
                respond(
                    content = responseBody,
                    status = status,
                    headers = headersOf("Content-Type", ContentType.Application.Json.toString()),
                )
            }
        return HttpClient(mockEngine) {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    },
                )
            }
        }
    }

    private fun createMockHttpClient(
        status: HttpStatusCode,
        responseBody: String,
    ): HttpClient {
        val mockEngine =
            MockEngine { _ ->
                respond(
                    content = responseBody,
                    status = status,
                    headers = headersOf("Content-Type", ContentType.Application.Json.toString()),
                )
            }
        return HttpClient(mockEngine) {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    },
                )
            }
        }
    }

    /** Sends [input] with [tools] to [modelName] and returns the body of the request. */
    private suspend fun sendInput(
        input: LlmInput,
        modelName: String = "test_model",
        tools: List<AppFunctionMetadata> = emptyList(),
    ): String {
        val responseJson = buildJsonObject { put("id", "interaction_123") }.toString()
        val capturedRequestBodies = mutableListOf<String>()
        val httpClient =
            createCapturingHttpClient(HttpStatusCode.OK, responseJson, capturedRequestBodies)
        val provider = GeminiProviderImpl(httpClient, toolConverter)

        provider.generateResponse(
            previousInteractionId = "interaction_1",
            input = input,
            tools = tools,
            apiKey = "test_key",
            modelName = modelName,
        )

        return capturedRequestBodies.single()
    }

    /** Sends [output] to [modelName] and returns the `function_result` input of the request. */
    private suspend fun sendToolOutput(
        output: ToolOutput,
        modelName: String = "test_model",
    ): JsonObject {
        val requestBody = Json.parseToJsonElement(sendInput(LlmInput.ToolResponse(listOf(output)), modelName)).jsonObject
        return requestBody["input"]!!.jsonArray.single().jsonObject
    }

    /**
     * Returns a tool whose Gemini function name is `get_weather`, as in the recorded responses, with a
     * `city` parameter of [cityType].
     */
    private fun weatherTool(
        cityType: AppFunctionDataTypeMetadata = AppFunctionStringTypeMetadata(isNullable = false),
    ): AppFunctionMetadata =
        AppFunctionMetadata(
            id = "get_weather",
            packageName = "com.example.weather",
            isEnabled = true,
            schema = null,
            parameters =
                listOf(
                    AppFunctionParameterMetadata(
                        name = "city",
                        isRequired = true,
                        dataType = cityType,
                        description = "The city to get the weather for",
                    ),
                ),
            response =
                AppFunctionResponseMetadata(
                    valueType = AppFunctionStringTypeMetadata(isNullable = false),
                    description = "",
                ),
            components = AppFunctionComponentsMetadata(emptyMap()),
            description = "Gets the current weather in a city",
            deprecation = null,
        )

    /** Returns the response to a user message sent with [tools], when the API answers with [responseBody]. */
    private suspend fun receiveResponse(
        responseBody: String,
        tools: List<AppFunctionMetadata> = emptyList(),
    ): LlmResponse {
        val provider = GeminiProviderImpl(createMockHttpClient(HttpStatusCode.OK, responseBody), toolConverter)
        return provider.generateResponse(
            previousInteractionId = null,
            input = LlmInput.UserMessage("What's the weather in Paris?"),
            tools = tools,
            apiKey = "test_key",
            modelName = "test_model",
        )
    }

    /** Captures the messages logged with [Log.d] from now on. */
    private fun captureDebugLogs(): List<String> {
        val messages = mutableListOf<String>()
        every { Log.d(any(), capture(messages)) } returns 0
        return messages
    }

    /** Returns the request body logged among the debug log [messages]. */
    private fun loggedRequestBody(messages: List<String>): JsonElement {
        val prefix = "Gemini Request Body: "
        return Json.parseToJsonElement(messages.single { it.startsWith(prefix) }.removePrefix(prefix))
    }

    private fun textContent(text: String): JsonObject =
        buildJsonObject {
            put("type", "text")
            put("text", text)
        }

    private fun assertImageContent(
        mimeType: String,
        data: ByteArray,
        content: JsonObject,
    ) {
        assertEquals(setOf("type", "mime_type", "data"), content.keys)
        assertEquals("image", content["type"]!!.jsonPrimitive.content)
        assertEquals(mimeType, content["mime_type"]!!.jsonPrimitive.content)
        assertArrayEquals(data, Base64.getDecoder().decode(content["data"]!!.jsonPrimitive.content))
    }

    /** Returns a models.list response body that lists [modelIds], each of which supports `generateContent`. */
    private fun modelsListResponse(modelIds: List<String>): String =
        buildJsonObject {
            put(
                "models",
                buildJsonArray {
                    for (modelId in modelIds) {
                        add(
                            buildJsonObject {
                                put("name", "models/$modelId")
                                put(
                                    "supportedGenerationMethods",
                                    buildJsonArray { add(JsonPrimitive("generateContent")) },
                                )
                            },
                        )
                    }
                },
            )
        }
            .toString()

    /** Returns a [GeminiProviderImpl] whose models request lists [apiModelIds]. */
    private fun providerListing(apiModelIds: List<String>): GeminiProviderImpl =
        GeminiProviderImpl(createMockHttpClient(HttpStatusCode.OK, modelsListResponse(apiModelIds)), toolConverter)

    /** Returns the names of the models [GeminiProviderImpl.getAvailableModels] returns when the API lists [apiModelIds]. */
    private suspend fun availableModelNames(apiModelIds: List<String>): List<String> =
        providerListing(apiModelIds).getAvailableModels("test_key").map { it.modelName }

    /** Returns a client with the JSON content negotiation of the other clients, which sends requests to [engine]. */
    private fun createJsonHttpClient(engine: MockEngine): HttpClient =
        HttpClient(engine) {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    },
                )
            }
        }

    /**
     * Returns a client that answers the requests in turn with [responses], each an HTTP status and a body, and adds
     * the body of each request to [capturedRequestBodies].
     */
    private fun createSequentialHttpClient(
        capturedRequestBodies: MutableList<String>,
        vararg responses: Pair<HttpStatusCode, String>,
    ): HttpClient {
        val remainingResponses = ArrayDeque(responses.toList())
        return createJsonHttpClient(
            MockEngine { request ->
                capturedRequestBodies.add((request.body as TextContent).text)
                val (status, responseBody) = remainingResponses.removeFirst()
                respond(
                    content = responseBody,
                    status = status,
                    headers = headersOf("Content-Type", ContentType.Application.Json.toString()),
                )
            },
        )
    }

    /** Returns a function of [packageName] with [id] and [description], without parameters. */
    private fun appFunction(
        packageName: String,
        id: String,
        description: String,
    ): AppFunctionMetadata =
        AppFunctionMetadata(
            id = id,
            packageName = packageName,
            isEnabled = true,
            schema = null,
            parameters = emptyList(),
            response =
                AppFunctionResponseMetadata(
                    valueType = AppFunctionStringTypeMetadata(isNullable = false),
                    description = "",
                ),
            components = AppFunctionComponentsMetadata(emptyMap()),
            description = description,
            deprecation = null,
        )

    /** The agent's generateImage tool, which stays declared in full while the app functions are deferred. */
    private val generateImageTool = appFunction(AgentInternalTools.INTERNAL_TOOL_PACKAGE, "generateImage", "Generates an image")

    /** A function whose Gemini function name is `com_example_chatapp_ChatAppFunctionService_searchContacts`, as in the recordings. */
    private val searchContactsTool =
        appFunction(
            CHAT_APP_PACKAGE,
            "com.example.chatapp.ChatAppFunctionService#searchContacts",
            "Search for message recipients or chat groups by name or email.",
        )

    private val sendMessageTool =
        appFunction(CHAT_APP_PACKAGE, "com.example.chatapp.ChatAppFunctionService#sendMessage", "Sends a message to a contact.")

    /** The app functions that requests defer. */
    private val chatAppFunctions = listOf(searchContactsTool, sendMessageTool)

    /** The `tools` entry that declares Gemini tool search. */
    private val toolSearchDeclaration = buildJsonObject { put("type", "tool_search") }

    /** Returns the body of the error with [message] that the API answers a request it rejects with. */
    private fun errorBody(message: String): String =
        buildJsonObject {
            put(
                "error",
                buildJsonObject {
                    put("message", message)
                    put("code", "invalid_request")
                },
            )
        }
            .toString()

    /** Returns the body of the completed interaction [interactionId], which answers with [text]. */
    private fun textResponse(
        interactionId: String,
        text: String,
    ): String =
        buildJsonObject {
            put("id", interactionId)
            put("status", "completed")
            put(
                "steps",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", "model_output")
                            put("content", buildJsonArray { add(textContent(text)) })
                        },
                    )
                },
            )
        }
            .toString()

    /**
     * Sends a user message to [modelName] with [tools] and [deferredTools], continuing [previousInteractionId], and
     * returns the response of [provider].
     */
    private suspend fun sendUserMessage(
        provider: GeminiProviderImpl,
        modelName: String = TOOL_SEARCH_MODEL,
        previousInteractionId: String? = null,
        tools: List<AppFunctionMetadata> = listOf(generateImageTool),
        deferredTools: List<AppFunctionMetadata> = chatAppFunctions,
    ): LlmResponse =
        provider.generateResponse(
            previousInteractionId = previousInteractionId,
            input = LlmInput.UserMessage("Tell Alice that I'm running late"),
            tools = tools,
            apiKey = "test_key",
            modelName = modelName,
            deferredTools = deferredTools,
        )

    /** Returns the requests whose bodies are [requestBodies]. */
    private fun parseRequests(requestBodies: List<String>): List<JsonObject> = requestBodies.map { Json.parseToJsonElement(it).jsonObject }

    /** Returns the `tools` of [request]. */
    private fun declaredTools(request: JsonObject): List<JsonObject> = request["tools"]!!.jsonArray.map { it.jsonObject }

    /** Returns [request] with its tools declared in full: without the tool search declaration and `defer_loading`. */
    private fun withToolsInFull(request: JsonObject): JsonObject {
        val tools = declaredTools(request).filter { it != toolSearchDeclaration }.map { JsonObject(it - "defer_loading") }
        return JsonObject(request + ("tools" to JsonArray(tools)))
    }

    /** Asserts that [request] declares tool search first, and every function in full. */
    private fun assertDeclaresToolSearchWithoutDeferring(request: JsonObject) {
        val tools = declaredTools(request)
        assertEquals(toolSearchDeclaration, tools.first())
        assertTrue(tools.none { "defer_loading" in it })
    }

    /** Asserts that [response] is the error for a thread that used tool search, which [modelName] doesn't support. */
    private fun assertToolSearchRequiredError(
        response: LlmResponse,
        modelName: String,
    ) {
        // A clear error, without the HTTP status and body of the API's error.
        assertEquals(
            LlmResponse.Error(
                "This thread used Gemini tool search, which $modelName doesn't support. Switch the thread back to a model " +
                    "that supports it, or start a new thread.",
            ),
            response,
        )
    }

    /** Captures the messages logged with [Log.w] from now on. */
    private fun captureWarningLogs(): List<String> {
        val messages = mutableListOf<String>()
        every { Log.w(any<String>(), capture(messages)) } returns 0
        return messages
    }

    @Test
    fun generateResponse_apiError_returnsError() =
        runBlocking {
            val httpClient = createMockHttpClient(HttpStatusCode.BadRequest, "Bad Request")
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = emptyList(),
                    apiKey = "test_key",
                    modelName = "test_model",
                )

            assertTrue(response is LlmResponse.Error)
            val error = response as LlmResponse.Error
            assertTrue(error.errorMessage.contains("Gemini API error"))
        }

    @Test
    fun generateResponse_networkError_returnsError() =
        runBlocking {
            val mockEngine = MockEngine { _ -> throw Exception("Network connection failed") }
            val httpClient = HttpClient(mockEngine)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = emptyList(),
                    apiKey = "test_key",
                    modelName = "test_model",
                )

            assertTrue(response is LlmResponse.Error)
            val error = response as LlmResponse.Error
            assertTrue(error.errorMessage.contains("Network error"))
        }

    @Test
    fun generateResponse_missingFunctionName_returnsError() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    put("id", "interaction_123")
                    put(
                        "steps",
                        kotlinx.serialization.json.buildJsonArray {
                            add(buildJsonObject { put("type", "function_call") })
                        },
                    )
                }
                    .toString()

            val httpClient = createMockHttpClient(HttpStatusCode.OK, responseJson)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = emptyList(),
                    apiKey = "test_key",
                    modelName = "test_model",
                )

            assertTrue(response is LlmResponse.Error)
            val error = response as LlmResponse.Error
            assertTrue(error.errorMessage.contains("Called function without a name"))
        }

    @Test
    fun generateResponse_unknownFunction_returnsUnknownToolCall() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    put("id", "interaction_123")
                    put(
                        "steps",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "function_call")
                                    put("name", "unknown_function")
                                    put("id", "call_456")
                                },
                            )
                        },
                    )
                }
                    .toString()

            val httpClient = createMockHttpClient(HttpStatusCode.OK, responseJson)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = emptyList(),
                    apiKey = "test_key",
                    modelName = "test_model",
                )

            assertTrue(response is LlmResponse.Success)
            assertEquals(
                listOf(LlmResponsePart.UnknownToolCall(name = "unknown_function", callId = "call_456")),
                (response as LlmResponse.Success).parts,
            )
        }

    @Test
    fun generateResponse_serviceFunctionIds_roundTripsDeclaredToolNames() =
        runBlocking {
            val notesService = "com.example.app.feature.notes.ExampleNotesAppFunctionService"
            val tools =
                listOf("addNote", "updateNoteSettings", "getNoteFieldDescriptions").map { function ->
                    AppFunctionMetadata(
                        id = "$notesService#$function",
                        packageName = "com.example.app",
                        isEnabled = true,
                        schema = null,
                        parameters = emptyList(),
                        response =
                            AppFunctionResponseMetadata(
                                valueType = AppFunctionStringTypeMetadata(isNullable = false),
                                description = "",
                            ),
                        components = AppFunctionComponentsMetadata(emptyMap()),
                        description = "",
                        deprecation = null,
                    )
                }
            val responseJson =
                buildJsonObject {
                    put("id", "interaction_123")
                    put(
                        "steps",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "function_call")
                                    put("name", "com_example_app_feature_notes_ExampleNotesAppFunctionService_getNoteFieldDescriptions")
                                    put("id", "call_456")
                                },
                            )
                        },
                    )
                }
                    .toString()
            val capturedRequestBodies = mutableListOf<String>()
            val httpClient =
                createCapturingHttpClient(HttpStatusCode.OK, responseJson, capturedRequestBodies)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Which fields does a note have?"),
                    tools = tools,
                    apiKey = "test_key",
                    modelName = "test_model",
                )
            provider.generateResponse(
                previousInteractionId = "interaction_123",
                input =
                    LlmInput.ToolResponse(
                        listOf(
                            ToolOutput(
                                functionId = "$notesService#getNoteFieldDescriptions",
                                callId = "call_456",
                                result = """{"fields":["title","body"]}""",
                            ),
                        ),
                    ),
                tools = tools,
                apiKey = "test_key",
                modelName = "test_model",
            )

            val declaredNames =
                Json
                    .parseToJsonElement(capturedRequestBodies[0])
                    .jsonObject["tools"]!!
                    .jsonArray
                    .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertEquals(
                listOf(
                    "com_example_app_feature_notes_ExampleNotesAppFunctionService_addNote",
                    "com_example_app_feature_notes_ExampleNotesAppFunctionService_updateNoteSettings",
                    "com_example_app_feature_notes_ExampleNotesAppFunctionService_getNoteFieldDescriptions",
                ),
                declaredNames,
            )
            assertEquals(
                LlmResponse.Success(
                    interactionId = "interaction_123",
                    parts =
                        listOf(
                            LlmResponsePart.ToolCall(
                                packageName = "com.example.app",
                                functionId = "$notesService#getNoteFieldDescriptions",
                                arguments = emptyMap(),
                                callId = "call_456",
                            ),
                        ),
                ),
                response,
            )
            val functionResult =
                Json
                    .parseToJsonElement(capturedRequestBodies[1])
                    .jsonObject["input"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals("function_result", functionResult["type"]!!.jsonPrimitive.content)
            assertEquals(
                "com_example_app_feature_notes_ExampleNotesAppFunctionService_getNoteFieldDescriptions",
                functionResult["name"]!!.jsonPrimitive.content,
            )
            assertEquals("call_456", functionResult["call_id"]!!.jsonPrimitive.content)
        }

    @Test
    fun generateResponse_systemInstruction_hasNoToolDiscoveryGuidance() =
        runBlocking {
            val responseJson = buildJsonObject { put("id", "interaction_123") }.toString()
            val capturedRequestBodies = mutableListOf<String>()
            val httpClient =
                createCapturingHttpClient(HttpStatusCode.OK, responseJson, capturedRequestBodies)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            provider.generateResponse(
                previousInteractionId = null,
                input = LlmInput.UserMessage("Hi"),
                tools = emptyList(),
                apiKey = "test_key",
                modelName = "test_model",
            )

            // Tool discovery guidance lives in the discovery tools' descriptions, not in the
            // provider, so every LlmProvider stays agnostic of progressive disclosure.
            val requestBody = Json.parseToJsonElement(capturedRequestBodies.first()).jsonObject
            val systemInstruction = requestBody["system_instruction"]!!.jsonPrimitive.content
            assertFalse(systemInstruction.contains("expand_tool_description"))
        }

    @Test
    fun generateResponse_missingInteractionId_returnsError() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    // Missing "id"
                    put(
                        "steps",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "model_output")
                                    put(
                                        "content",
                                        kotlinx.serialization.json.buildJsonArray {
                                            add(
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", "Hello from Gemini")
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
                    .toString()

            val httpClient = createMockHttpClient(HttpStatusCode.OK, responseJson)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = emptyList(),
                    apiKey = "test_key",
                    modelName = "test_model",
                )

            assertTrue(response is LlmResponse.Error)
            val error = response as LlmResponse.Error
            assertTrue(error.errorMessage.contains("Missing interaction ID in response"))
        }

    @Test
    fun generateResponse_withComplexObjectArgument_returnsSuccessWithParsedMap() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    put("id", "interaction_123")
                    put(
                        "steps",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "function_call")
                                    put("name", "my_function")
                                    put("id", "call_456")
                                    put(
                                        "arguments",
                                        buildJsonObject {
                                            put(
                                                "request",
                                                buildJsonObject {
                                                    put(
                                                        "label",
                                                        buildJsonObject { put("value", "Pasta") },
                                                    )
                                                    put(
                                                        "id",
                                                        "53cd7fe9-570f-4595-8156-262ce908a915",
                                                    )
                                                    put(
                                                        "durationMillis",
                                                        buildJsonObject { put("value", 900000) },
                                                    )
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
                    .toString()

            val httpClient = createMockHttpClient(HttpStatusCode.OK, responseJson)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val tool =
                AppFunctionMetadata(
                    id = "my_function",
                    packageName = "com.example",
                    isEnabled = true,
                    schema = null,
                    parameters = emptyList(),
                    response =
                        AppFunctionResponseMetadata(
                            valueType = AppFunctionStringTypeMetadata(isNullable = false),
                            description = "",
                        ),
                    components = AppFunctionComponentsMetadata(emptyMap()),
                    description = "",
                    deprecation = null,
                )

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = listOf(tool),
                    apiKey = "test_key",
                    modelName = "test_model",
                )

            assertTrue(response is LlmResponse.Success)
            val success = response as LlmResponse.Success
            val toolCall = success.parts.filterIsInstance<LlmResponsePart.ToolCall>().first()

            val args = toolCall.arguments["request"]
            assertTrue("Argument 'request' should be a Map", args is Map<*, *>)
            val requestMap = args as Map<String, Any?>

            val label = requestMap["label"] as Map<String, Any?>
            assertEquals("Pasta", label["value"])

            assertEquals("53cd7fe9-570f-4595-8156-262ce908a915", requestMap["id"])

            val duration = requestMap["durationMillis"] as Map<String, Any?>
            assertEquals(900000L, (duration["value"] as Number).toLong())
        }

    @Test
    fun generateResponse_simpleTextResponse_returnsSuccess() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    put("id", "interaction_123")
                    put(
                        "steps",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "model_output")
                                    put(
                                        "content",
                                        kotlinx.serialization.json.buildJsonArray {
                                            add(
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", "Hello from the new steps schema!")
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
                    .toString()

            val httpClient = createMockHttpClient(HttpStatusCode.OK, responseJson)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = emptyList(),
                    apiKey = "test_key",
                    modelName = "test_model",
                )

            assertTrue(response is LlmResponse.Success)
            val success = response as LlmResponse.Success
            assertEquals("interaction_123", success.interactionId)
            assertEquals(1, success.parts.size)
            val textPart = success.parts.first() as LlmResponsePart.Text
            assertEquals("Hello from the new steps schema!", textPart.text)
        }

    @Test
    fun generateResponse_priorityTier_includesServiceTierInRequestBody() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    put("id", "interaction_123")
                    put("service_tier", "priority")
                }
                    .toString()
            val capturedRequestBodies = mutableListOf<String>()
            val httpClient =
                createCapturingHttpClient(HttpStatusCode.OK, responseJson, capturedRequestBodies)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            provider.generateResponse(
                previousInteractionId = null,
                input = LlmInput.UserMessage("Hi"),
                tools = emptyList(),
                apiKey = "test_key",
                modelName = "test_model",
                serviceTier = ServiceTier.PRIORITY,
            )

            val requestBody = Json.parseToJsonElement(capturedRequestBodies.first()).jsonObject
            assertEquals("priority", requestBody["service_tier"]?.jsonPrimitive?.content)
        }

    @Test
    fun generateResponse_standardTier_omitsServiceTierFromRequestBody() =
        runBlocking {
            val responseJson = buildJsonObject { put("id", "interaction_123") }.toString()
            val capturedRequestBodies = mutableListOf<String>()
            val httpClient =
                createCapturingHttpClient(HttpStatusCode.OK, responseJson, capturedRequestBodies)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            provider.generateResponse(
                previousInteractionId = null,
                input = LlmInput.UserMessage("Hi"),
                tools = emptyList(),
                apiKey = "test_key",
                modelName = "test_model",
                serviceTier = ServiceTier.STANDARD,
            )

            val requestBody = Json.parseToJsonElement(capturedRequestBodies.first()).jsonObject
            assertNull(requestBody["service_tier"])
        }

    @Test
    fun generateResponse_priorityDowngradedToStandard_returnsSuccess() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    put("id", "interaction_123")
                    put("service_tier", "standard")
                    put(
                        "steps",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "model_output")
                                    put(
                                        "content",
                                        kotlinx.serialization.json.buildJsonArray {
                                            add(
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", "Served on standard")
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
                    .toString()

            val httpClient = createMockHttpClient(HttpStatusCode.OK, responseJson)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val response =
                provider.generateResponse(
                    previousInteractionId = null,
                    input = LlmInput.UserMessage("Hi"),
                    tools = emptyList(),
                    apiKey = "test_key",
                    modelName = "test_model",
                    serviceTier = ServiceTier.PRIORITY,
                )

            assertTrue(response is LlmResponse.Success)
            val success = response as LlmResponse.Success
            val textPart = success.parts.first() as LlmResponsePart.Text
            assertEquals("Served on standard", textPart.text)
        }

    @Test
    fun generateResponse_toolOutputWithImages_sendsResultTextFollowedByImages() =
        runBlocking {
            val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())

            val functionResult =
                sendToolOutput(
                    ToolOutput(
                        functionId = "getPhotos",
                        callId = "call_1",
                        result = """{"count":2}""",
                        images =
                            listOf(
                                ToolOutputImage(mimeType = "image/png", data = png),
                                ToolOutputImage(mimeType = "image/jpeg", data = jpeg),
                            ),
                    ),
                )

            assertEquals("function_result", functionResult["type"]!!.jsonPrimitive.content)
            assertEquals("call_1", functionResult["call_id"]!!.jsonPrimitive.content)
            val content = functionResult["result"]!!.jsonArray.map { it.jsonObject }
            assertEquals(3, content.size)
            assertEquals(textContent("""{"count":2}"""), content[0])
            assertImageContent("image/png", png, content[1])
            assertImageContent("image/jpeg", jpeg, content[2])
        }

    @Test
    fun generateResponse_toolOutputWithUnsupportedImage_sendsNoteInsteadOfImage() =
        runBlocking {
            val gif = "GIF89a".toByteArray()
            val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

            val functionResult =
                sendToolOutput(
                    ToolOutput(
                        functionId = "getPhotos",
                        callId = "call_1",
                        result = "Found 2 photos",
                        images =
                            listOf(
                                ToolOutputImage(mimeType = "image/gif", data = gif),
                                ToolOutputImage(mimeType = "image/png", data = png),
                            ),
                    ),
                )

            val content = functionResult["result"]!!.jsonArray.map { it.jsonObject }
            assertEquals(3, content.size)
            assertEquals(textContent("Found 2 photos"), content[0])
            assertEquals(
                textContent("An image of type image/gif was not attached because the model doesn't support it."),
                content[1],
            )
            assertImageContent("image/png", png, content[2])
        }

    @Test
    fun generateResponse_toolOutputWithoutImages_sendsResultAsString() =
        runBlocking {
            val functionResult =
                sendToolOutput(ToolOutput(functionId = "createNote", callId = "call_1", result = """{"ok":true}"""))

            assertEquals(JsonPrimitive("""{"ok":true}"""), functionResult["result"])
        }

    @Test
    fun generateResponse_toolOutputWithHeicImages_sendsNotesInsteadOfImages() =
        runBlocking {
            val functionResult =
                sendToolOutput(
                    ToolOutput(
                        functionId = "getPhotos",
                        callId = "call_1",
                        result = "Found 2 photos",
                        images =
                            listOf(
                                ToolOutputImage(mimeType = "image/heic", data = byteArrayOf(1)),
                                ToolOutputImage(mimeType = "image/heif", data = byteArrayOf(2)),
                            ),
                    ),
                )

            val content = functionResult["result"]!!.jsonArray.map { it.jsonObject }
            assertEquals(
                listOf(
                    textContent("Found 2 photos"),
                    textContent("An image of type image/heic was not attached because the model doesn't support it."),
                    textContent("An image of type image/heif was not attached because the model doesn't support it."),
                ),
                content,
            )
        }

    @Test
    fun generateResponse_toolOutputWithImagesForGemini1Or2Model_sendsResultStringWithNotesInsteadOfImages() =
        runBlocking {
            val output =
                ToolOutput(
                    functionId = "getPhotos",
                    callId = "call_1",
                    result = "Found 2 photos",
                    images =
                        listOf(
                            ToolOutputImage(mimeType = "image/png", data = byteArrayOf(1)),
                            ToolOutputImage(mimeType = "image/jpeg", data = byteArrayOf(2)),
                        ),
                )

            for (modelName in listOf("gemini-2.5-flash", "gemini-2.0-flash-001", "gemini-1.5-pro")) {
                val functionResult = sendToolOutput(output, modelName)

                assertEquals(
                    modelName,
                    JsonPrimitive(
                        "Found 2 photos" +
                            "\nAn image of type image/png was not attached because the model doesn't support images in function results." +
                            "\nAn image of type image/jpeg was not attached because the model doesn't support images in function results.",
                    ),
                    functionResult["result"],
                )
            }
        }

    @Test
    fun generateResponse_toolOutputWithImagesForGemini3OrLaterModel_sendsImages() =
        runBlocking {
            val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
            val output =
                ToolOutput(
                    functionId = "getPhoto",
                    callId = "call_1",
                    result = "Found a photo",
                    images = listOf(ToolOutputImage(mimeType = "image/png", data = png)),
                )

            for (modelName in listOf("gemini-3-pro-preview", "gemini-3.1-flash-lite-preview", "gemini-flash-latest")) {
                val content = sendToolOutput(output, modelName)["result"]!!.jsonArray.map { it.jsonObject }

                assertEquals(modelName, 2, content.size)
                assertEquals(modelName, textContent("Found a photo"), content[0])
                assertImageContent("image/png", png, content[1])
            }
        }

    @Test
    fun generateResponse_toolOutputWithImages_logsRequestBodyWithImageDataLengthInsteadOfData() =
        runBlocking {
            val loggedMessages = captureDebugLogs()
            val image = ByteArray(3000) { it.toByte() }
            val imageData = Base64.getEncoder().encodeToString(image)

            val requestBody =
                sendInput(
                    LlmInput.ToolResponse(
                        listOf(
                            ToolOutput(
                                functionId = "getPhoto",
                                callId = "call_1",
                                result = "Found a photo",
                                images = listOf(ToolOutputImage(mimeType = "image/png", data = image)),
                            ),
                        ),
                    ),
                )

            assertTrue(requestBody.contains(imageData))
            assertEquals(
                Json.parseToJsonElement(requestBody.replace(imageData, "<${imageData.length} base64 characters>")),
                loggedRequestBody(loggedMessages),
            )
        }

    @Test
    fun generateResponse_requestWithoutImages_logsRequestBodyAsSent() =
        runBlocking {
            val loggedMessages = captureDebugLogs()
            val tool =
                AppFunctionMetadata(
                    id = "createNote",
                    packageName = "com.example.notes",
                    isEnabled = true,
                    schema = null,
                    parameters =
                        listOf(
                            AppFunctionParameterMetadata(
                                name = "title",
                                isRequired = true,
                                dataType = AppFunctionStringTypeMetadata(isNullable = false),
                                description = "The title of the note",
                            ),
                        ),
                    response =
                        AppFunctionResponseMetadata(
                            valueType = AppFunctionStringTypeMetadata(isNullable = false),
                            description = "",
                        ),
                    components = AppFunctionComponentsMetadata(emptyMap()),
                    description = "Creates a note",
                    deprecation = null,
                )

            val requestBody = sendInput(LlmInput.UserMessage("Create a note"), tools = listOf(tool))

            assertEquals(Json.parseToJsonElement(requestBody), loggedRequestBody(loggedMessages))
        }

    @Test
    fun generateResponse_userMessageWithTools_sendsValidatedToolChoice() =
        runBlocking {
            val requestBody = sendInput(LlmInput.UserMessage("What's the weather in Paris?"), tools = listOf(weatherTool()))

            assertEquals(
                buildJsonObject { put("tool_choice", "validated") },
                Json.parseToJsonElement(requestBody).jsonObject["generation_config"],
            )
        }

    @Test
    fun generateResponse_toolResponseWithTools_sendsValidatedToolChoice() =
        runBlocking {
            val requestBody =
                sendInput(
                    LlmInput.ToolResponse(listOf(ToolOutput(functionId = "get_weather", callId = "call_1", result = "Sunny"))),
                    tools = listOf(weatherTool()),
                )

            assertEquals(
                buildJsonObject { put("tool_choice", "validated") },
                Json.parseToJsonElement(requestBody).jsonObject["generation_config"],
            )
        }

    @Test
    fun generateResponse_userMessageWithoutTools_omitsGenerationConfig() =
        runBlocking {
            val requestBody = sendInput(LlmInput.UserMessage("Hi"))

            assertNull(Json.parseToJsonElement(requestBody).jsonObject["generation_config"])
        }

    @Test
    fun generateResponse_toolResponseWithoutTools_omitsGenerationConfig() =
        runBlocking {
            val toolResponse =
                LlmInput.ToolResponse(listOf(ToolOutput(functionId = "get_weather", callId = "call_1", result = "Sunny")))

            val requestBody = sendInput(toolResponse)

            assertNull(Json.parseToJsonElement(requestBody).jsonObject["generation_config"])
        }

    @Test
    fun generateResponse_onlyToolFailsToConvert_omitsGenerationConfig() =
        runBlocking {
            every { Log.e(any(), any(), any()) } returns 0
            // The type of the city parameter isn't among the tool's components, so the tool can't be converted.
            val tool = weatherTool(cityType = AppFunctionReferenceTypeMetadata(referenceDataType = "City", isNullable = false))

            val requestBody = Json.parseToJsonElement(sendInput(LlmInput.UserMessage("Hi"), tools = listOf(tool))).jsonObject

            assertNull(requestBody["tools"])
            assertNull(requestBody["generation_config"])
        }

    @Test
    fun generateResponse_modelOutputWithSeveralItems_returnsTextPerTextItem() =
        runBlocking {
            val response =
                receiveResponse(
                    """
                    {
                      "id": "interaction_123",
                      "status": "completed",
                      "steps": [
                        {
                          "content": [
                            {"text": "Here is the forecast:", "type": "text"},
                            {"mime_type": "image/png", "data": "iVBORw0KGgo=", "type": "image"},
                            {"text": "Sunny all week.", "type": "text"}
                          ],
                          "type": "model_output"
                        }
                      ]
                    }
                    """.trimIndent(),
                )

            assertEquals(
                LlmResponse.Success(
                    interactionId = "interaction_123",
                    parts = listOf(LlmResponsePart.Text("Here is the forecast:"), LlmResponsePart.Text("Sunny all week.")),
                ),
                response,
            )
        }

    @Test
    fun generateResponse_signatureOnlyThought_returnsOnlyTextWithoutUnsupportedStepLog() =
        runBlocking {
            val loggedMessages = captureDebugLogs()

            val response =
                receiveResponse(
                    """
                    {
                      "id": "interaction_123",
                      "status": "completed",
                      "steps": [
                        {"signature": "ErcBCrQBAVjVB3tCr2NBkESy", "type": "thought"},
                        {"content": [{"text": "It's sunny in Paris.", "type": "text"}], "type": "model_output"}
                      ]
                    }
                    """.trimIndent(),
                )

            assertEquals(
                LlmResponse.Success(
                    interactionId = "interaction_123",
                    parts = listOf(LlmResponsePart.Text("It's sunny in Paris.")),
                ),
                response,
            )
            assertEquals(emptyList<String>(), loggedMessages.filter { it.startsWith("Unsupported step type") })
        }

    @Test
    fun generateResponse_thoughtWithSummary_returnsThoughtBeforeToolCall() =
        runBlocking {
            val loggedMessages = captureDebugLogs()

            // Recorded from gemini-3.1-flash-lite on 2026-12-02, without usage and with a trimmed signature.
            val response =
                receiveResponse(
                    """
                    {
                      "id": "v1_ChdPQ1VRYTZtUE1wMjBpTE1QcW9MWXVBTRIXT0NVUWE2bVBNcDIwaUxNUHFvTFl1QU0",
                      "status": "requires_action",
                      "created": "2026-12-02T14:03:38Z",
                      "updated": "2026-12-02T14:03:38Z",
                      "service_tier": "standard",
                      "steps": [
                        {
                          "signature": "EtUCCtICAVjVB3swuhtleBoo",
                          "summary": [{"text": "Analyzing the user request for the weather in Paris.", "type": "text"}],
                          "type": "thought"
                        },
                        {
                          "id": "call_2273656918929252145",
                          "type": "function_call",
                          "name": "get_weather",
                          "arguments": {"city": "Paris"}
                        }
                      ],
                      "object": "interaction",
                      "model": "gemini-3.1-flash-lite"
                    }
                    """.trimIndent(),
                    tools = listOf(weatherTool()),
                )

            assertEquals(
                LlmResponse.Success(
                    interactionId = "v1_ChdPQ1VRYTZtUE1wMjBpTE1QcW9MWXVBTRIXT0NVUWE2bVBNcDIwaUxNUHFvTFl1QU0",
                    parts =
                        listOf(
                            LlmResponsePart.Thought("Analyzing the user request for the weather in Paris."),
                            LlmResponsePart.ToolCall(
                                packageName = "com.example.weather",
                                functionId = "get_weather",
                                arguments = mapOf("city" to "Paris"),
                                callId = "call_2273656918929252145",
                            ),
                        ),
                ),
                response,
            )
            assertEquals(emptyList<String>(), loggedMessages.filter { it.startsWith("Unsupported step type") })
        }

    @Test
    fun generateResponse_thoughtSummaryWithSeveralTexts_returnsThoughtPerTextBeforeText() =
        runBlocking {
            val response =
                receiveResponse(
                    """
                    {
                      "id": "interaction_123",
                      "status": "completed",
                      "steps": [
                        {
                          "signature": "EtUCCtICAVjVB3swuhtleBoo",
                          "summary": [
                            {"text": "Recalling the forecast for Paris.", "type": "text"},
                            {"text": "Writing a short answer.", "type": "text"}
                          ],
                          "type": "thought"
                        },
                        {"content": [{"text": "It's sunny in Paris.", "type": "text"}], "type": "model_output"}
                      ]
                    }
                    """.trimIndent(),
                )

            assertEquals(
                LlmResponse.Success(
                    interactionId = "interaction_123",
                    parts =
                        listOf(
                            LlmResponsePart.Thought("Recalling the forecast for Paris."),
                            LlmResponsePart.Thought("Writing a short answer."),
                            LlmResponsePart.Text("It's sunny in Paris."),
                        ),
                ),
                response,
            )
        }

    @Test
    fun generateResponse_completedStatus_returnsText() =
        runBlocking {
            val response =
                receiveResponse(
                    """
                    {
                      "id": "interaction_123",
                      "status": "completed",
                      "steps": [{"content": [{"text": "It's sunny in Paris.", "type": "text"}], "type": "model_output"}]
                    }
                    """.trimIndent(),
                )

            assertEquals(
                LlmResponse.Success(
                    interactionId = "interaction_123",
                    parts = listOf(LlmResponsePart.Text("It's sunny in Paris.")),
                ),
                response,
            )
        }

    @Test
    fun generateResponse_requiresActionStatus_returnsToolCall() =
        runBlocking {
            // Recorded from gemini-3.1-flash-lite on 2026-12-02, without usage and with a trimmed signature.
            val response =
                receiveResponse(
                    """
                    {
                      "id": "v1_ChdFU1VRYV9mTks4dm13YlVQbWFqSW1BYxIXRVNVUWFfZk5LOHZtd2JVUG1hakltQWM",
                      "status": "requires_action",
                      "created": "2026-12-02T14:02:58Z",
                      "updated": "2026-12-02T14:02:58Z",
                      "service_tier": "standard",
                      "steps": [
                        {"signature": "ErcBCrQBAVjVB3tCr2NBkESy", "type": "thought"},
                        {
                          "id": "call_16128271040820145054",
                          "type": "function_call",
                          "name": "get_weather",
                          "arguments": {"city": "Paris"}
                        }
                      ],
                      "object": "interaction",
                      "model": "gemini-3.1-flash-lite"
                    }
                    """.trimIndent(),
                    tools = listOf(weatherTool()),
                )

            assertEquals(
                LlmResponse.Success(
                    interactionId = "v1_ChdFU1VRYV9mTks4dm13YlVQbWFqSW1BYxIXRVNVUWFfZk5LOHZtd2JVUG1hakltQWM",
                    parts =
                        listOf(
                            LlmResponsePart.ToolCall(
                                packageName = "com.example.weather",
                                functionId = "get_weather",
                                arguments = mapOf("city" to "Paris"),
                                callId = "call_16128271040820145054",
                            ),
                        ),
                ),
                response,
            )
        }

    @Test
    fun generateResponse_incompleteStatus_returnsErrorWithPartialText() =
        runBlocking {
            // Recorded from gemini-3.1-flash-lite on 2026-12-02, without usage and with a trimmed signature.
            val response =
                receiveResponse(
                    """
                    {
                      "id": "v1_ChdNeVVRYTh6c0xKemh5dE1QbzU2MDJROBIXTXlVUWE4enNMSnpoeXRNUG81NjAyUTg",
                      "status": "incomplete",
                      "created": "2026-12-02T14:03:32Z",
                      "updated": "2026-12-02T14:03:32Z",
                      "service_tier": "standard",
                      "steps": [
                        {"signature": "ErcBCrQBAVjVB3uMMhxOvMSy", "type": "thought"},
                        {
                          "content": [{"text": "Barnaby was not merely a cat; he was a silent, velvet-paw", "type": "text"}],
                          "type": "model_output"
                        }
                      ],
                      "object": "interaction",
                      "model": "gemini-3.1-flash-lite"
                    }
                    """.trimIndent(),
                )

            assertTrue(response is LlmResponse.Error)
            val error = response as LlmResponse.Error
            assertTrue(error.errorMessage.contains("incomplete"))
            assertTrue(error.errorMessage.contains("Barnaby was not merely a cat; he was a silent, velvet-paw"))
        }

    @Test
    fun generateResponse_incompleteStatusWithFunctionCall_returnsErrorInsteadOfToolCall() =
        runBlocking {
            val response =
                receiveResponse(
                    """
                    {
                      "id": "interaction_123",
                      "status": "incomplete",
                      "steps": [
                        {
                          "content": [
                            {"text": "I'll check the weather in both cities.", "type": "text"},
                            {"text": "First, Paris:", "type": "text"}
                          ],
                          "type": "model_output"
                        },
                        {"id": "call_1", "type": "function_call", "name": "get_weather", "arguments": {"city": "Par"}}
                      ]
                    }
                    """.trimIndent(),
                    tools = listOf(weatherTool()),
                )

            assertTrue(response is LlmResponse.Error)
            val error = response as LlmResponse.Error
            assertTrue(error.errorMessage.contains("incomplete"))
            assertTrue(error.errorMessage.contains("I'll check the weather in both cities.\nFirst, Paris:"))
        }

    @Test
    fun generateResponse_incompleteStatusWithoutText_returnsErrorWithoutPartialResponse() =
        runBlocking {
            val response =
                receiveResponse(
                    """
                    {
                      "id": "interaction_123",
                      "status": "incomplete",
                      "steps": [{"signature": "ErcBCrQBAVjVB3uMMhxOvMSy", "type": "thought"}]
                    }
                    """.trimIndent(),
                )

            assertTrue(response is LlmResponse.Error)
            val error = response as LlmResponse.Error
            assertTrue(error.errorMessage.contains("incomplete"))
            assertFalse(error.errorMessage.contains("Partial response"))
        }

    @Test
    fun generateResponse_failedOrCancelledStatus_returnsErrorNamingStatus() =
        runBlocking {
            for (status in listOf("failed", "cancelled")) {
                val response = receiveResponse("""{"id": "interaction_123", "status": "$status"}""")

                assertTrue(status, response is LlmResponse.Error)
                assertTrue(status, (response as LlmResponse.Error).errorMessage.contains(status))
            }
        }

    @Test
    fun generateResponse_unknownStatus_returnsErrorNamingStatus() =
        runBlocking {
            val response =
                receiveResponse(
                    """
                    {
                      "id": "interaction_123",
                      "status": "in_progress",
                      "steps": [{"content": [{"text": "It's sunny", "type": "text"}], "type": "model_output"}]
                    }
                    """.trimIndent(),
                )

            assertTrue(response is LlmResponse.Error)
            assertTrue((response as LlmResponse.Error).errorMessage.contains("in_progress"))
        }

    @Test
    fun generateResponse_deferredTools_declaresToolSearchFirstAndDefersOnlyDeferredTools() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(requestBodies, HttpStatusCode.OK to textResponse("interaction_1", "Done")),
                    toolConverter,
                )

            sendUserMessage(provider)

            val request = parseRequests(requestBodies).single()
            val tools = declaredTools(request)
            assertEquals(toolSearchDeclaration, tools.first())
            val functions = tools.drop(1)
            assertTrue(functions.all { it["type"] == JsonPrimitive("function") })
            assertEquals(
                mapOf(
                    "com_example_chatapp_ChatAppFunctionService_searchContacts" to JsonPrimitive(true),
                    "com_example_chatapp_ChatAppFunctionService_sendMessage" to JsonPrimitive(true),
                    "generateImage" to null,
                ),
                functions.associate { it["name"]!!.jsonPrimitive.content to it["defer_loading"] },
            )
            assertEquals(buildJsonObject { put("tool_choice", "validated") }, request["generation_config"])
        }

    @Test
    fun generateResponse_noDeferredTools_declaresToolsWithoutToolSearch() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(requestBodies, HttpStatusCode.OK to textResponse("interaction_1", "Done")),
                    toolConverter,
                )

            sendUserMessage(provider, tools = listOf(generateImageTool) + chatAppFunctions, deferredTools = emptyList())

            val requestBody = requestBodies.single()
            assertEquals(
                setOf(
                    "com_example_chatapp_ChatAppFunctionService_searchContacts",
                    "com_example_chatapp_ChatAppFunctionService_sendMessage",
                    "generateImage",
                ),
                declaredTools(Json.parseToJsonElement(requestBody).jsonObject).map { it["name"]?.jsonPrimitive?.content }.toSet(),
            )
            assertFalse(requestBody.contains("tool_search"))
            assertFalse(requestBody.contains("defer_loading"))
        }

    @Test
    fun generateResponse_toolSearchSteps_returnsToolCallOfDeferredToolWithoutUnsupportedStepLog() =
        runBlocking {
            val loggedMessages = captureDebugLogs()
            // Recorded from gemini-3.6-flash on 2026-12-04, with trimmed signatures.
            val responseBody =
                """
                {
                  "id": "v1_ChdtdFFTYTRIWEhiZml5dE1QNVpfODhBbxIXbXRRU2E0SFhIYmZpeXRNUDVaXzg4QW8",
                  "status": "requires_action",
                  "steps": [
                    {
                      "id": "call_3916218203597449892",
                      "signature": "EpIOCo8OCAIS",
                      "type": "tool_search_call",
                      "arguments": {
                        "function_names": [
                          "com_example_chatapp_ChatAppFunctionService_searchContacts",
                          "com_example_chatapp_ChatAppFunctionService_sendMessage"
                        ]
                      }
                    },
                    {
                      "call_id": "call_3916218203597449892",
                      "signature": "CAIS6QoBWNUH",
                      "type": "tool_search_result",
                      "result": [
                        {
                          "name": "default_api:com_example_chatapp_ChatAppFunctionService_searchContacts",
                          "description": "Search for message recipients or chat groups by name or email. Returns matching contacts with their endpointValue, which other functions take.",
                          "parameters": {
                            "properties": {
                              "contactType": {"description": "Kind of contact.", "enum": ["INDIVIDUAL", "GROUP", "ANY"], "type": "string"},
                              "query": {"description": "Name or email to search for.", "type": "string"}
                            },
                            "required": ["query", "contactType"],
                            "type": "object"
                          },
                          "type": "function"
                        }
                      ]
                    },
                    {"signature": "EpwCCpkCAVjV", "type": "thought"},
                    {
                      "id": "call_3405705337044852260",
                      "type": "function_call",
                      "name": "com_example_chatapp_ChatAppFunctionService_searchContacts",
                      "arguments": {"contactType": "INDIVIDUAL", "query": "Alice"}
                    }
                  ],
                  "object": "interaction",
                  "model": "gemini-3.6-flash"
                }
                """.trimIndent()
            val provider = GeminiProviderImpl(createMockHttpClient(HttpStatusCode.OK, responseBody), toolConverter)

            val response = sendUserMessage(provider)

            assertEquals(
                LlmResponse.Success(
                    interactionId = "v1_ChdtdFFTYTRIWEhiZml5dE1QNVpfODhBbxIXbXRRU2E0SFhIYmZpeXRNUDVaXzg4QW8",
                    parts =
                        listOf(
                            LlmResponsePart.ToolCall(
                                packageName = CHAT_APP_PACKAGE,
                                functionId = "com.example.chatapp.ChatAppFunctionService#searchContacts",
                                arguments = mapOf("contactType" to "INDIVIDUAL", "query" to "Alice"),
                                callId = "call_3405705337044852260",
                            ),
                        ),
                ),
                response,
            )
            assertEquals(emptyList<String>(), loggedMessages.filter { it.startsWith("Unsupported step type") })
            assertTrue(
                loggedMessages.any {
                    it.startsWith("Tool search loaded:") &&
                        it.contains("default_api:com_example_chatapp_ChatAppFunctionService_searchContacts")
                },
            )
        }

    @Test
    fun generateResponse_toolResponseForDeferredTool_sendsDeferredToolName() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(requestBodies, HttpStatusCode.OK to textResponse("interaction_2", "Found Alice")),
                    toolConverter,
                )

            provider.generateResponse(
                previousInteractionId = "interaction_1",
                input =
                    LlmInput.ToolResponse(
                        listOf(ToolOutput(functionId = searchContactsTool.id, callId = "call_1", result = """{"contacts":["Alice"]}""")),
                    ),
                tools = listOf(generateImageTool),
                apiKey = "test_key",
                modelName = TOOL_SEARCH_MODEL,
                deferredTools = chatAppFunctions,
            )

            val functionResult = parseRequests(requestBodies).single()["input"]!!.jsonArray.single().jsonObject
            assertEquals("function_result", functionResult["type"]!!.jsonPrimitive.content)
            assertEquals("com_example_chatapp_ChatAppFunctionService_searchContacts", functionResult["name"]!!.jsonPrimitive.content)
        }

    @Test
    fun generateResponse_toolSearchNotSupported_resendsRequestWithToolsInFullAndRemembersModel() =
        runBlocking {
            val warnings = captureWarningLogs()
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.BadRequest to errorBody(TOOL_SEARCH_NOT_SUPPORTED),
                        HttpStatusCode.OK to textResponse("interaction_1", "Done"),
                        HttpStatusCode.OK to textResponse("interaction_2", "Done again"),
                    ),
                    toolConverter,
                )

            val response = sendUserMessage(provider, modelName = "gemini-3.1-flash-lite")

            assertEquals(LlmResponse.Success("interaction_1", listOf(LlmResponsePart.Text("Done"))), response)
            assertEquals(2, requestBodies.size)
            val (deferringRequest, fullRequest) = parseRequests(requestBodies)
            assertEquals(toolSearchDeclaration, declaredTools(deferringRequest).first())
            // The same request, with the same function declarations, without tool search.
            assertEquals(withToolsInFull(deferringRequest), fullRequest)
            assertFalse(provider.supportsToolSearch("gemini-3.1-flash-lite"))
            assertTrue(provider.supportsToolSearch(TOOL_SEARCH_MODEL))
            assertTrue(warnings.any { it.contains("gemini-3.1-flash-lite") })

            // The next request to the model declares the tools in full right away.
            sendUserMessage(provider, modelName = "gemini-3.1-flash-lite")

            assertEquals(3, requestBodies.size)
            assertEquals(declaredTools(fullRequest), declaredTools(parseRequests(requestBodies)[2]))
        }

    @Test
    fun generateResponse_toolCallContextCirculationNotEnabled_resendsRequestWithToolsInFullAndRemembersModel() =
        runBlocking {
            val warnings = captureWarningLogs()
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.BadRequest to errorBody(TOOL_CALL_CONTEXT_CIRCULATION_NOT_ENABLED),
                        HttpStatusCode.OK to textResponse("interaction_1", "Done"),
                    ),
                    toolConverter,
                )

            val response = sendUserMessage(provider, modelName = "gemini-2.5-flash-lite")

            assertEquals(LlmResponse.Success("interaction_1", listOf(LlmResponsePart.Text("Done"))), response)
            assertEquals(2, requestBodies.size)
            val (deferringRequest, fullRequest) = parseRequests(requestBodies)
            assertEquals(toolSearchDeclaration, declaredTools(deferringRequest).first())
            assertEquals(withToolsInFull(deferringRequest), fullRequest)
            assertFalse(provider.supportsToolSearch("gemini-2.5-flash-lite"))
            assertTrue(warnings.any { it.contains("gemini-2.5-flash-lite") })
        }

    @Test
    fun generateResponse_otherBadRequestWhileDeferringTools_returnsApiErrorWithoutResending() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(requestBodies, HttpStatusCode.BadRequest to errorBody("Invalid argument")),
                    toolConverter,
                )

            val response = sendUserMessage(provider)

            assertEquals(1, requestBodies.size)
            assertTrue(response is LlmResponse.Error)
            val errorMessage = (response as LlmResponse.Error).errorMessage
            assertTrue(errorMessage.contains("Gemini API error"))
            assertTrue(errorMessage.contains("Invalid argument"))
            assertTrue(provider.supportsToolSearch(TOOL_SEARCH_MODEL))
        }

    @Test
    fun generateResponse_continuationsOfToolSearchChain_declareToolSearchWithoutDeferring() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.OK to textResponse("interaction_1", "Which Alice?"),
                        HttpStatusCode.OK to textResponse("interaction_2", "Done"),
                        HttpStatusCode.OK to textResponse("interaction_3", "Done again"),
                    ),
                    toolConverter,
                )
            sendUserMessage(provider)

            // For example, the next messages target the chat app, so nothing is deferred.
            val allTools = listOf(generateImageTool) + chatAppFunctions
            val response =
                sendUserMessage(provider, previousInteractionId = "interaction_1", tools = allTools, deferredTools = emptyList())
            sendUserMessage(provider, previousInteractionId = "interaction_2", tools = allTools, deferredTools = emptyList())

            assertEquals(LlmResponse.Success("interaction_2", listOf(LlmResponsePart.Text("Done"))), response)
            assertEquals(3, requestBodies.size)
            val (_, continuation, nextContinuation) = parseRequests(requestBodies)
            assertDeclaresToolSearchWithoutDeferring(continuation)
            assertEquals(4, declaredTools(continuation).size)
            assertDeclaresToolSearchWithoutDeferring(nextContinuation)
        }

    @Test
    fun generateResponse_unknownChainRequiringToolSearch_resendsRequestWithToolSearch() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.BadRequest to errorBody(TOOL_SEARCH_REQUIRED),
                        HttpStatusCode.OK to textResponse("interaction_2", "Done"),
                        HttpStatusCode.OK to textResponse("interaction_3", "Done again"),
                    ),
                    toolConverter,
                )
            val allTools = listOf(generateImageTool) + chatAppFunctions

            // The chain declared tool search before the app restarted, so this provider doesn't know about it.
            val response =
                sendUserMessage(provider, previousInteractionId = "interaction_1", tools = allTools, deferredTools = emptyList())

            assertEquals(LlmResponse.Success("interaction_2", listOf(LlmResponsePart.Text("Done"))), response)
            assertEquals(2, requestBodies.size)
            val (request, retry) = parseRequests(requestBodies)
            assertFalse(request.toString().contains("tool_search"))
            assertDeclaresToolSearchWithoutDeferring(retry)
            assertEquals(request, withToolsInFull(retry))

            // The provider now knows about the chain, so its next request declares tool search right away.
            sendUserMessage(provider, previousInteractionId = "interaction_2", tools = allTools, deferredTools = emptyList())

            assertEquals(3, requestBodies.size)
            assertDeclaresToolSearchWithoutDeferring(parseRequests(requestBodies)[2])
        }

    @Test
    fun generateResponse_toolSearchChainOnModelKnownWithoutToolSearch_returnsErrorWithoutRequest() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.OK to textResponse("interaction_1", "Which Alice?"),
                        // Another thread finds out that gemini-2.5-flash-lite doesn't support tool search.
                        HttpStatusCode.BadRequest to errorBody(TOOL_CALL_CONTEXT_CIRCULATION_NOT_ENABLED),
                        HttpStatusCode.OK to textResponse("other_interaction_1", "Done"),
                    ),
                    toolConverter,
                )
            sendUserMessage(provider)
            sendUserMessage(provider, modelName = "gemini-2.5-flash-lite")

            // The thread that used tool search switches to gemini-2.5-flash-lite.
            val response = sendUserMessage(provider, modelName = "gemini-2.5-flash-lite", previousInteractionId = "interaction_1")

            assertToolSearchRequiredError(response, "gemini-2.5-flash-lite")
            assertEquals(3, requestBodies.size)
        }

    @Test
    fun generateResponse_toolSearchChainOnModelFoundWithoutToolSearch_returnsErrorWithoutResending() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.OK to textResponse("interaction_1", "Which Alice?"),
                        HttpStatusCode.BadRequest to errorBody(TOOL_CALL_CONTEXT_CIRCULATION_NOT_ENABLED),
                    ),
                    toolConverter,
                )
            sendUserMessage(provider)

            // The thread that used tool search switches to a model that turns out not to support it.
            val response = sendUserMessage(provider, modelName = "gemini-2.5-flash-lite", previousInteractionId = "interaction_1")

            assertToolSearchRequiredError(response, "gemini-2.5-flash-lite")
            assertEquals(2, requestBodies.size)
            assertFalse(provider.supportsToolSearch("gemini-2.5-flash-lite"))
        }

    @Test
    fun generateResponse_toolSearchRetryForUnknownChainNotSupported_returnsErrorAndRemembersModel() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.BadRequest to errorBody(TOOL_SEARCH_REQUIRED),
                        HttpStatusCode.BadRequest to errorBody(TOOL_SEARCH_NOT_SUPPORTED),
                    ),
                    toolConverter,
                )

            val response =
                sendUserMessage(
                    provider,
                    modelName = "gemini-3.1-flash-lite",
                    previousInteractionId = "interaction_1",
                    tools = listOf(generateImageTool) + chatAppFunctions,
                    deferredTools = emptyList(),
                )

            assertToolSearchRequiredError(response, "gemini-3.1-flash-lite")
            assertEquals(2, requestBodies.size)
            assertDeclaresToolSearchWithoutDeferring(parseRequests(requestBodies)[1])
            assertFalse(provider.supportsToolSearch("gemini-3.1-flash-lite"))
        }

    @Test
    fun generateResponse_unknownChainRequiringToolSearchOnModelWithoutIt_returnsErrorWithoutRetry() =
        runBlocking {
            val requestBodies = mutableListOf<String>()
            val provider =
                GeminiProviderImpl(
                    createSequentialHttpClient(
                        requestBodies,
                        HttpStatusCode.BadRequest to errorBody(TOOL_CALL_CONTEXT_CIRCULATION_NOT_ENABLED),
                        HttpStatusCode.OK to textResponse("other_interaction_1", "Done"),
                        HttpStatusCode.BadRequest to errorBody(TOOL_SEARCH_REQUIRED),
                    ),
                    toolConverter,
                )
            sendUserMessage(provider, modelName = "gemini-2.5-flash-lite")

            // A thread that used tool search before the app restarted continues on gemini-2.5-flash-lite.
            val response = sendUserMessage(provider, modelName = "gemini-2.5-flash-lite", previousInteractionId = "interaction_1")

            assertToolSearchRequiredError(response, "gemini-2.5-flash-lite")
            assertEquals(3, requestBodies.size)
        }

    @Test
    fun supportsToolSearch_modelThatHasNotFailed_returnsTrue() {
        val provider = GeminiProviderImpl(createMockHttpClient(HttpStatusCode.OK, "{}"), toolConverter)

        assertTrue(provider.supportsToolSearch(TOOL_SEARCH_MODEL))
    }

    @Test
    fun generateResponse_ioException_returnsNetworkError() =
        runBlocking {
            val provider =
                GeminiProviderImpl(createJsonHttpClient(MockEngine { _ -> throw IOException("Connection reset") }), toolConverter)

            val response = sendUserMessage(provider)

            assertTrue(response is LlmResponse.Error)
            val errorMessage = (response as LlmResponse.Error).errorMessage
            assertTrue(errorMessage.startsWith("Network error:"))
            assertTrue(errorMessage.contains("Connection reset"))
        }

    @Test
    fun generateResponse_requestCancelled_rethrowsCancellationException() =
        runBlocking {
            val provider =
                GeminiProviderImpl(createJsonHttpClient(MockEngine { _ -> throw CancellationException("Cancelled") }), toolConverter)

            try {
                sendUserMessage(provider)
                fail("Expected the CancellationException to be rethrown")
            } catch (e: CancellationException) {
                assertEquals("Cancelled", e.message)
            }
        }

    @Test
    fun getAvailableModels_returnsFilteredGeminiModels() =
        runBlocking {
            val responseJson =
                buildJsonObject {
                    put(
                        "models",
                        kotlinx.serialization.json.buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("name", "models/gemini-2.5-pro")
                                    put(
                                        "supportedGenerationMethods",
                                        kotlinx.serialization.json.buildJsonArray {
                                            add(
                                                kotlinx.serialization.json.JsonPrimitive(
                                                    "generateContent",
                                                ),
                                            )
                                        },
                                    )
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("name", "models/gemini-embedding-001")
                                    put(
                                        "supportedGenerationMethods",
                                        kotlinx.serialization.json.buildJsonArray {
                                            add(
                                                kotlinx.serialization.json.JsonPrimitive(
                                                    "embedContent",
                                                ),
                                            )
                                        },
                                    )
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("name", "models/imagen-3.0-generate-002")
                                    put(
                                        "supportedGenerationMethods",
                                        kotlinx.serialization.json.buildJsonArray {
                                            add(
                                                kotlinx.serialization.json.JsonPrimitive(
                                                    "predict",
                                                ),
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
                    .toString()

            val httpClient = createMockHttpClient(HttpStatusCode.OK, responseJson)
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val models = provider.getAvailableModels("test_key")

            assertEquals(listOf(LlmModel(LlmProviderName.GEMINI, "gemini-2.5-pro")), models)
        }

    @Test
    fun getAvailableModels_blankApiKey_returnsEmptyList() =
        runBlocking {
            val httpClient = createMockHttpClient(HttpStatusCode.OK, "{}")
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val models = provider.getAvailableModels("")

            assertEquals(emptyList<LlmModel>(), models)
        }

    @Test
    fun getAvailableModels_apiError_returnsEmptyList() =
        runBlocking {
            val httpClient = createMockHttpClient(HttpStatusCode.InternalServerError, "Error")
            val provider = GeminiProviderImpl(httpClient, toolConverter)

            val models = provider.getAvailableModels("test_key")

            assertEquals(emptyList<LlmModel>(), models)
        }

    @Test
    fun getAvailableModels_realModelsList_returnsChatModelsInApiOrder() =
        runBlocking {
            val modelNames = availableModelNames(apiModelIdsOn20261123)

            assertEquals(
                listOf(
                    "gemini-4-cobalt-eap",
                    "gemini-flash-latest",
                    "gemini-flash-lite-latest",
                    "gemini-pro-latest",
                    "gemini-2.5-flash-lite",
                    "gemini-3-flash-preview",
                    "gemini-3.1-pro-preview",
                    "gemini-3.1-pro-preview-customtools",
                    "gemini-3.1-flash-lite-preview",
                    "gemini-3.1-flash-lite",
                    "gemini-3.5-flash",
                    "gemini-3.5-flash-lite",
                    "gemini-3.6-flash",
                    "gemini-3.7-flash",
                    "gemini-3.8-flash",
                    "gemini-4-argon",
                    "gemini-4-carbon",
                    "gemini-4-hydrogen",
                    "gemini-4-neon",
                ),
                modelNames,
            )
        }

    @Test
    fun resolveDefaultModel_realModelsList_returnsGeminiFlashLatest() =
        runBlocking {
            val provider = providerListing(apiModelIdsOn20261123)

            val defaultModel = provider.resolveDefaultModel(provider.getAvailableModels("test_key"))

            assertEquals(LlmModel(LlmProviderName.GEMINI, "gemini-flash-latest"), defaultModel)
        }

    @Test
    fun resolveDefaultModel_withoutGeminiFlashLatest_returnsFirstAvailableModel() =
        runBlocking {
            // The TTS model comes first in API order, but it isn't available, so it can't be the default.
            val provider =
                providerListing(
                    listOf("gemini-2.5-flash-preview-tts", "gemini-pro-latest", "gemini-flash-lite-latest", "gemini-3.1-flash-lite"),
                )

            val defaultModel = provider.resolveDefaultModel(provider.getAvailableModels("test_key"))

            assertEquals(LlmModel(LlmProviderName.GEMINI, "gemini-pro-latest"), defaultModel)
        }

    @Test
    fun getAvailableModels_newModels_keepsGeneralModelsAndDropsSpecializedModels() =
        runBlocking {
            val modelNames =
                availableModelNames(
                    listOf(
                        "gemini-3.9-flash",
                        "gemini-4-neon-tts",
                        "gemini-nano-banana-3",
                        "gemini-5-xenon",
                        "gemini-3.5-transcribe-live",
                        "gemini-2.5-flash-native-audio-preview-09-2025",
                        "gemini-live-2.5-flash-preview",
                    ),
                )

            assertEquals(listOf("gemini-3.9-flash", "gemini-5-xenon"), modelNames)
        }

    @Test
    fun getAvailableModels_specializedPartInsideLongerNamePart_keepsModels() =
        runBlocking {
            // "live" in "olive" and "image" in "imagery" aren't whole parts of the names.
            val apiModelIds = listOf("gemini-3.1-pro-preview-customtools", "gemini-5-olive", "gemini-5-imagery")

            val modelNames = availableModelNames(apiModelIds)

            assertEquals(apiModelIds, modelNames)
        }

    private companion object {
        /** A model that supports tool search: the model of the recorded tool search responses. */
        const val TOOL_SEARCH_MODEL = "gemini-3.6-flash"

        const val CHAT_APP_PACKAGE = "com.example.chatapp"

        /** The API's error for a request with tool search to a model that doesn't support it, recorded on 2026-12-04. */
        const val TOOL_SEARCH_NOT_SUPPORTED = "tool search is not supported for this model"

        /** The error of Gemini 2.5 models for a request with tool search, recorded on 2026-12-04. */
        const val TOOL_CALL_CONTEXT_CIRCULATION_NOT_ENABLED =
            "Tool call context circulation is not enabled for models/gemini-2.5-flash-lite"

        /** The API's error for a request without tool search that continues a chain that declared it, recorded on 2026-12-04. */
        const val TOOL_SEARCH_REQUIRED =
            "tools must include tool_search when continuing an interaction that registered server-side tool_search; " +
                "tools are not inherited from previous_interaction_id."
    }
}
