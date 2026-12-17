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
package com.example.appfunctions.agent.domain

import android.content.Intent
import androidx.appfunctions.AppFunctionData
import androidx.appfunctions.AppFunctionName
import androidx.appfunctions.AppFunctionUriGrant
import androidx.appfunctions.ExecuteAppFunctionResponse.Success.Companion.PROPERTY_RETURN_VALUE
import androidx.appfunctions.metadata.AppFunctionComponentsMetadata
import androidx.appfunctions.metadata.AppFunctionIntTypeMetadata
import androidx.appfunctions.metadata.AppFunctionMetadata
import androidx.appfunctions.metadata.AppFunctionObjectTypeMetadata
import androidx.appfunctions.metadata.AppFunctionPackageMetadata
import androidx.appfunctions.metadata.AppFunctionResponseMetadata
import androidx.appfunctions.metadata.AppFunctionStringTypeMetadata
import androidx.core.net.toUri
import com.example.appfunctions.agent.data.AgentInternalTools
import com.example.appfunctions.agent.data.AgentInternalTools.Companion.EXPAND_APP
import com.example.appfunctions.agent.data.AgentInternalTools.Companion.EXPAND_FUNCTION_DECLARATIONS
import com.example.appfunctions.agent.data.AgentInternalTools.Companion.EXPAND_TOOL_DESCRIPTION
import com.example.appfunctions.agent.data.FakeResultImageReader
import com.example.appfunctions.agent.data.LlmModel
import com.example.appfunctions.agent.data.LlmProviderName
import com.example.appfunctions.agent.data.ServiceTier
import com.example.appfunctions.agent.data.SettingsRepository
import com.example.appfunctions.agent.data.ToolDiscoveryTools
import com.example.appfunctions.agent.data.db.entities.MessageAttachment
import com.example.appfunctions.agent.data.db.entities.MessageEntity
import com.example.appfunctions.agent.data.db.entities.MessageProcessingStatus
import com.example.appfunctions.agent.data.db.entities.MessageRole
import com.example.appfunctions.agent.data.db.entities.ThreadEntity
import com.example.appfunctions.agent.domain.appfunction.ConvertInputToAppFunctionDataUseCase
import com.example.appfunctions.agent.domain.appfunction.ExecuteAppFunctionResult
import com.example.appfunctions.agent.domain.appfunction.ExecuteAppFunctionUseCase
import com.example.appfunctions.agent.domain.appfunction.ExtractA2uiResourcesUseCase
import com.example.appfunctions.agent.domain.appfunction.ExtractA2uiResourcesUseCase.Companion.SHOWN_TO_USER
import com.example.appfunctions.agent.domain.appfunction.GetAppFunctionsParams
import com.example.appfunctions.agent.domain.appfunction.GetAppFunctionsUseCase
import com.example.appfunctions.agent.domain.appfunction.LoadResultImagesUseCase
import com.example.appfunctions.agent.domain.appfunction.ResolveRemoteFileToLocalUriUseCase
import com.example.appfunctions.agent.domain.chat.ManageThreadsUseCase
import com.example.appfunctions.agent.domain.chat.ObservePendingMessagesUseCase
import com.example.appfunctions.agent.domain.chat.SendMessageUseCase
import com.example.appfunctions.agent.domain.chat.UpdateMessageParams
import com.example.appfunctions.agent.domain.chat.UpdateMessageUseCase
import com.example.appfunctions.agent.domain.chat.UpdateThreadParams
import com.example.appfunctions.agent.domain.chat.UpdateThreadUseCase
import com.example.appfunctions.agent.domain.pendingintent.SavePendingIntentUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentOrchestratorTest {
    private val observePendingMessagesUseCase: ObservePendingMessagesUseCase = mockk()
    private val updateMessageUseCase: UpdateMessageUseCase = mockk(relaxed = true)
    private val updateThreadUseCase: UpdateThreadUseCase = mockk(relaxed = true)
    private val manageThreadsUseCase: ManageThreadsUseCase = mockk(relaxed = true)
    private val settingsRepository: SettingsRepository = mockk()
    private val llmProviderFactory: LlmProviderFactory = mockk()
    private val getAppFunctionsUseCase: GetAppFunctionsUseCase = mockk()
    private val resolveRemoteFileToLocalUriUseCase: ResolveRemoteFileToLocalUriUseCase = mockk()
    private val convertInputToAppFunctionDataUseCase: ConvertInputToAppFunctionDataUseCase = mockk()
    private val executeAppFunctionUseCase: ExecuteAppFunctionUseCase = mockk()
    private val resultImageReader = FakeResultImageReader()
    private val sendMessageUseCase: SendMessageUseCase = mockk(relaxed = true)
    private val savePendingIntentUseCase: SavePendingIntentUseCase = mockk(relaxed = true)

    private lateinit var agentOrchestrator: AgentOrchestrator

    @Before
    fun setUp() {
        every { getAppFunctionsUseCase(any()) } returns flowOf(emptyMap())
        coEvery { resolveRemoteFileToLocalUriUseCase(any(), any(), any()) } answers { thirdArg() }

        agentOrchestrator =
            AgentOrchestrator(
                manageThreadsUseCase = manageThreadsUseCase,
                observePendingMessagesUseCase = observePendingMessagesUseCase,
                sendMessageUseCase = sendMessageUseCase,
                updateMessageUseCase = updateMessageUseCase,
                updateThreadUseCase = updateThreadUseCase,
                llmProviderFactory = llmProviderFactory,
                settingsRepository = settingsRepository,
                getAppFunctionsUseCase = getAppFunctionsUseCase,
                resolveRemoteFileToLocalUriUseCase = resolveRemoteFileToLocalUriUseCase,
                convertInputToAppFunctionDataUseCase = convertInputToAppFunctionDataUseCase,
                executeAppFunctionUseCase = executeAppFunctionUseCase,
                loadResultImagesUseCase = LoadResultImagesUseCase(resultImageReader),
                extractA2uiResourcesUseCase = ExtractA2uiResourcesUseCase(setOf(BASIC_CATALOG)),
                savePendingIntentUseCase = savePendingIntentUseCase,
            )
    }

    @Test
    fun `observeAndProcessMessages fails when API key is missing`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Hello", messageId = "msg_1")
            val thread = createThread(threadId)

            setupDefaultMocks(threadId, message, thread, apiKey = null)

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(AgentStatus.Idle, agentOrchestrator.status.value)

            coVerify {
                updateMessageUseCase(
                    message.messageId,
                    UpdateMessageParams(status = MessageProcessingStatus.PROCESSED),
                )
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "API key is missing for GEMINI",
                    processingStatus = MessageProcessingStatus.FAILED,
                )
            }
        }

    @Test
    fun `observeAndProcessMessages fails when LLM returns error`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Hello", messageId = "msg_1")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()

            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)

            val errorMsg = "LLM failed"
            coEvery {
                llmProvider.generateResponse(any(), any(), any(), any(), any(), any())
            } returns LlmResponse.Error(errorMsg)

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(AgentStatus.Idle, agentOrchestrator.status.value)

            coVerify {
                updateMessageUseCase(
                    message.messageId,
                    UpdateMessageParams(status = MessageProcessingStatus.PROCESSED),
                )
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = errorMsg,
                    processingStatus = MessageProcessingStatus.FAILED,
                )
            }
        }

    @Test
    fun `observeAndProcessMessages succeeds when LLM returns text`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Hello", messageId = "msg_1")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()

            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)

            val responseText = "Hi there"
            coEvery {
                llmProvider.generateResponse(any(), any(), any(), any(), any(), any())
            } returns
                LlmResponse.Success("interaction_123", listOf(LlmResponsePart.Text(responseText)))

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(AgentStatus.Idle, agentOrchestrator.status.value)

            coVerify {
                updateThreadUseCase(threadId, UpdateThreadParams(interactionId = "interaction_123"))
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = responseText,
                    processingStatus = MessageProcessingStatus.PROCESSED,
                )
                updateMessageUseCase(
                    message.messageId,
                    UpdateMessageParams(status = MessageProcessingStatus.PROCESSED),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages scopes tools when targetPackageName is set`() =
        runTest {
            val threadId = "thread_1"
            val targetPkg = "com.google.android.appfunctiontestingagent"
            val message =
                createUserMessage(
                    threadId = threadId,
                    textContent = "run geo code address for n1c4ag",
                    targetPackageName = targetPkg,
                )
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()

            val tool1 = createMockTool(targetPkg, "run_geo_code")
            mockAppFunctions(listOf(tool1))

            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)

            coEvery {
                llmProvider.generateResponse(any(), any(), any(), any(), any(), any())
            } returns LlmResponse.Success("interaction_id", listOf(LlmResponsePart.Text("Success")))

            agentOrchestrator.observeAndProcessMessages(threadId)

            verify {
                getAppFunctionsUseCase(
                    GetAppFunctionsParams(
                        targetPackageNames = setOf(targetPkg),
                        isEnabled = true,
                        isConnected = true,
                        includeInternalTools = true,
                    ),
                )
            }
            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = null,
                    input = eq(LlmInput.UserMessage("run geo code address for n1c4ag")),
                    tools = listOf(tool1),
                    apiKey = "dummy_key",
                    modelName = any(),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages does not scope tools when targetPackageName is null`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "run geo code address for n1c4ag")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()

            val tool1 = createMockTool("com.google.android.appfunctiontestingagent", "run_geo_code")
            val tool2 =
                createMockTool("com.google.android.digitalwellbeing", "digital_well_being_tool")
            mockAppFunctions(listOf(tool1, tool2))

            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)

            coEvery {
                llmProvider.generateResponse(any(), any(), any(), any(), any(), any())
            } returns LlmResponse.Success("interaction_id", listOf(LlmResponsePart.Text("Success")))

            agentOrchestrator.observeAndProcessMessages(threadId)

            verify {
                getAppFunctionsUseCase(
                    GetAppFunctionsParams(
                        targetPackageNames = null,
                        isEnabled = true,
                        isConnected = true,
                        includeInternalTools = true,
                    ),
                )
            }
            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = null,
                    input = eq(LlmInput.UserMessage("run geo code address for n1c4ag")),
                    tools = listOf(tool1, tool2),
                    apiKey = "dummy_key",
                    modelName = any(),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages feeds AppFunctionException back to LLM as ToolOutput`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "create event")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()

            val tool1 = createMockTool("com.example.calendar", "create_event")
            every { tool1.parameters } returns emptyList()
            every { tool1.packageMetadata } returns
                AppFunctionPackageMetadata("com.example.calendar", mockk(relaxed = true))
            mockAppFunctions(listOf(tool1))

            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)

            every {
                convertInputToAppFunctionDataUseCase(any(), any(), any())
            } returns Result.success(mockk())

            val appException =
                androidx.appfunctions.AppFunctionPermissionRequiredException(
                    "Calendar permission required",
                )
            coEvery {
                executeAppFunctionUseCase(any(), any(), any())
            } returns ExecuteAppFunctionResult.Error(appException)

            coEvery {
                llmProvider.generateResponse(null, any(), any(), any(), any())
            } returns
                LlmResponse.Success(
                    "interaction_1",
                    listOf(
                        LlmResponsePart.ToolCall(
                            packageName = "com.example.calendar",
                            functionId = "create_event",
                            arguments = emptyMap(),
                            callId = "call_1",
                        ),
                    ),
                )

            val expectedErrorOutput =
                "Tool execution failed for create_event: Error: " +
                    "AppFunctionPermissionRequiredException - Calendar permission required"
            coEvery {
                llmProvider.generateResponse(eq("interaction_1"), any(), any(), any(), any())
            } returns
                LlmResponse.Success(
                    "interaction_2",
                    listOf(LlmResponsePart.Text("Permission needed.")),
                )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = eq("interaction_1"),
                    input =
                        eq(
                            LlmInput.ToolResponse(
                                listOf(
                                    ToolOutput(
                                        functionId = "create_event",
                                        callId = "call_1",
                                        result = expectedErrorOutput,
                                    ),
                                ),
                            ),
                        ),
                    tools = listOf(tool1),
                    apiKey = "dummy_key",
                    modelName = any(),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages chains resolveRemoteFileToLocalUriUseCase before converting input`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "set wallpaper")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()

            val targetTool = createMockTool("com.example.targetapp", "setWallpaper")
            mockAppFunctions(listOf(targetTool))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)

            val rawArgs = mapOf("wallpaperUri" to "https://example.com/wallpaper.png")
            val resolvedArgs = mapOf("wallpaperUri" to "content://com.example/resolved.png")
            coEvery {
                resolveRemoteFileToLocalUriUseCase(any(), any(), rawArgs)
            } returns resolvedArgs

            val toolCall =
                LlmResponsePart.ToolCall(
                    packageName = "com.example.targetapp",
                    functionId = "setWallpaper",
                    arguments = rawArgs,
                    callId = "call_1",
                )
            setupTwoStepToolCallAndExecution(
                llmProvider = llmProvider,
                toolCall = toolCall,
                secondResponseText = "Wallpaper set",
                toolResultJson = """{"ok":true}""",
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify(exactly = 1) {
                resolveRemoteFileToLocalUriUseCase(any(), any(), rawArgs)
            }
            verify(exactly = 1) {
                convertInputToAppFunctionDataUseCase(any(), any(), resolvedArgs)
            }
        }

    @Test
    fun `observeAndProcessMessages sends the image of an imageUri to the model and attaches the imageUri`() {
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "generate image of a dog")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()

            val generateTool = createMockTool("com.example.appfunctions.agent", "generateImage")
            mockAppFunctions(listOf(generateTool))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            val testUri =
                "content://com.example.appfunctions.agent.fileprovider/cache/test.jpg"
            val generatedImage = ToolOutputImage(mimeType = "image/jpeg", data = byteArrayOf(1, 2, 3))
            resultImageReader.addImage(testUri, generatedImage)

            val toolCall =
                LlmResponsePart.ToolCall(
                    packageName = "com.example.appfunctions.agent",
                    functionId = "generateImage",
                    arguments = mapOf("prompt" to "dog"),
                    callId = "call_1",
                )
            val toolResultJson =
                """{"imageUri":"content://com.example.appfunctions.agent.fileprovider/cache/test.jpg",""" +
                    """"mimeType":"image/jpeg","prompt":"dog"}"""
            setupTwoStepToolCallAndExecution(
                llmProvider = llmProvider,
                toolCall = toolCall,
                secondResponseText = "Here is your image!",
                toolResultJson = toolResultJson,
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = "interaction_1",
                    input =
                        LlmInput.ToolResponse(
                            listOf(
                                ToolOutput(
                                    functionId = "generateImage",
                                    callId = "call_1",
                                    result = toolResultJson,
                                    images = listOf(generatedImage),
                                ),
                            ),
                        ),
                    tools = any(),
                    apiKey = any(),
                    modelName = any(),
                )
            }
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Here is your image!",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments = listOf(MessageAttachment(uri = testUri, mimeType = "image/jpeg")),
                )
            }
        }
    }

    @Test
    fun `observeAndProcessMessages sends the images of URI grants to the model without attaching them`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "show my last photo")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            val getLastPhotoTool = createUriGrantTool(PHOTOS_PKG, GET_LAST_PHOTO)
            mockAppFunctions(listOf(getLastPhotoTool))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            val photo = ToolOutputImage(mimeType = "image/png", data = byteArrayOf(1, 2, 3))
            resultImageReader.addImage(PHOTO_URI, photo)
            val toolResultJson = """{"uri":{"uri":"$PHOTO_URI"},"modeFlags":1}"""
            setupTwoStepToolCallAndExecution(
                llmProvider = llmProvider,
                toolCall = LlmResponsePart.ToolCall(PHOTOS_PKG, GET_LAST_PHOTO, emptyMap(), "call_1"),
                secondResponseText = "Here is your last photo.",
                toolResultJson = toolResultJson,
                toolResultData = uriGrantData(getLastPhotoTool, PHOTO_URI),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = "interaction_1",
                    input =
                        LlmInput.ToolResponse(
                            listOf(
                                ToolOutput(
                                    functionId = GET_LAST_PHOTO,
                                    callId = "call_1",
                                    result = toolResultJson,
                                    images = listOf(photo),
                                ),
                            ),
                        ),
                    tools = any(),
                    apiKey = any(),
                    modelName = any(),
                )
            }
            // The chat shows only the imageUri of a result, the convention of the agent's generateImage tool.
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Here is your last photo.",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments = emptyList(),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages attaches only the images of the latest turn that returned any`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "generate a dog, then give it a hat")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            mockAppFunctions(listOf(generateImageTool))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            resultImageReader.addImage(generatedImageUri(1), ToolOutputImage(mimeType = "image/png", data = byteArrayOf(1)))
            resultImageReader.addImage(generatedImageUri(2), ToolOutputImage(mimeType = "image/png", data = byteArrayOf(2)))
            every {
                convertInputToAppFunctionDataUseCase(any(), any(), any())
            } returns Result.success(AppFunctionData.EMPTY)
            coEvery {
                executeAppFunctionUseCase(any(), any(), any())
            } returnsMany listOf(generatedImageResult(generatedImageUri(1)), generatedImageResult(generatedImageUri(2)))
            mockLlmResponses(
                llmProvider,
                mutableListOf(),
                mutableListOf(),
                mutableListOf(),
                success("i1", generateImageCall("c1")),
                success("i2", generateImageCall("c2")),
                LlmResponse.Success("i3", listOf(LlmResponsePart.Text("Here is your dog with a hat."))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Here is your dog with a hat.",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments = listOf(MessageAttachment(uri = generatedImageUri(2), mimeType = "image/png")),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages keeps the images of an earlier turn when a later turn returns none`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "generate a dog and make it my wallpaper")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            val setWallpaperTool = createMockTool(WALLPAPER_PKG, SET_WALLPAPER)
            mockAppFunctions(listOf(generateImageTool, setWallpaperTool))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            resultImageReader.addImage(generatedImageUri(1), ToolOutputImage(mimeType = "image/png", data = byteArrayOf(1)))
            every {
                convertInputToAppFunctionDataUseCase(any(), any(), any())
            } returns Result.success(AppFunctionData.EMPTY)
            coEvery {
                executeAppFunctionUseCase(function = generateImageTool, parameters = any(), threadId = any())
            } returns generatedImageResult(generatedImageUri(1))
            coEvery {
                executeAppFunctionUseCase(function = setWallpaperTool, parameters = any(), threadId = any())
            } returns ExecuteAppFunctionResult.Data(AppFunctionData.EMPTY, """{"ok":true}""")
            mockLlmResponses(
                llmProvider,
                mutableListOf(),
                mutableListOf(),
                mutableListOf(),
                success("i1", generateImageCall("c1")),
                success("i2", LlmResponsePart.ToolCall(WALLPAPER_PKG, SET_WALLPAPER, emptyMap(), "c2")),
                LlmResponse.Success("i3", listOf(LlmResponsePart.Text("Your dog is now your wallpaper."))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Your dog is now your wallpaper.",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments = listOf(MessageAttachment(uri = generatedImageUri(1), mimeType = "image/png")),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages tells the model about the images of a tool result it does not get`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "show my last photo")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            mockAppFunctions(listOf(createMockTool(PHOTOS_PKG, GET_LAST_PHOTO)))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            resultImageReader.addFailure(PHOTO_URI, "it is not an image (text/plain)")
            val toolResultJson = """{"imageUri":"$PHOTO_URI"}"""
            setupTwoStepToolCallAndExecution(
                llmProvider = llmProvider,
                toolCall = LlmResponsePart.ToolCall(PHOTOS_PKG, GET_LAST_PHOTO, emptyMap(), "call_1"),
                secondResponseText = "I could not open your last photo.",
                toolResultJson = toolResultJson,
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = "interaction_1",
                    input =
                        LlmInput.ToolResponse(
                            listOf(
                                ToolOutput(
                                    functionId = GET_LAST_PHOTO,
                                    callId = "call_1",
                                    result =
                                        toolResultJson +
                                            "\nImage $PHOTO_URI was not attached because it is not an image (text/plain).",
                                ),
                            ),
                        ),
                    tools = any(),
                    apiKey = any(),
                    modelName = any(),
                )
            }
            // The attachment comes from the imageUri of the result, whether or not the model gets the image.
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "I could not open your last photo.",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments = listOf(MessageAttachment(uri = PHOTO_URI, mimeType = "image/png")),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages attaches the A2UI payloads of a result that the chat can render instead of sending them to the model`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "show my contacts")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            mockAppFunctions(listOf(createMockTool(CHAT_PKG, LIST_CONTACTS)))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            val payload = contactsA2uiPayload("contacts_1")
            val contacts = JSONArray().put(JSONObject().put("contactDisplayName", "Alice Smith"))
            setupTwoStepToolCallAndExecution(
                llmProvider = llmProvider,
                toolCall = LlmResponsePart.ToolCall(CHAT_PKG, LIST_CONTACTS, emptyMap(), "call_1"),
                secondResponseText = "Here are your contacts.",
                toolResultJson =
                    JSONObject()
                        .put("contacts", contacts)
                        .put("resources", JSONArray().put(a2uiResource(payload)))
                        .toString(),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            // The model gets the contacts, but not the A2UI payload that shows them to the user.
            val expectedResultForModel =
                JSONObject()
                    .put("contacts", contacts)
                    .put("resources", JSONArray().put(a2uiResource(SHOWN_TO_USER)))
            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = "interaction_1",
                    input =
                        match<LlmInput.ToolResponse> { input ->
                            input.outputs.single().result.isJsonEqualTo(expectedResultForModel)
                        },
                    tools = any(),
                    apiKey = any(),
                    modelName = any(),
                )
            }
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Here are your contacts.",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments = listOf(a2uiAttachment(payload)),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages sends the A2UI payloads that the chat can't render to the model without attaching them`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "text Alice that I'm late")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            mockAppFunctions(listOf(createMockTool(CHAT_PKG, FETCH_SEND_MESSAGE_DETAILS)))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            // Like ChatApp's fetchSendMessageDetails, whose catalog the agent doesn't support.
            val payload =
                JSONArray()
                    .put(
                        JSONObject()
                            .put("version", "v0.9")
                            .put("createSurface", JSONObject().put("surfaceId", "surface_1").put("catalogId", COMMS_CATALOG)),
                    ).toString()
            val toolResultJson = JSONObject().put("resources", JSONArray().put(a2uiResource(payload))).toString()
            setupTwoStepToolCallAndExecution(
                llmProvider = llmProvider,
                toolCall =
                    LlmResponsePart.ToolCall(
                        packageName = CHAT_PKG,
                        functionId = FETCH_SEND_MESSAGE_DETAILS,
                        arguments = mapOf("endpointValue" to "1", "messageBody" to "I'm late"),
                        callId = "call_1",
                    ),
                secondResponseText = "Should I send it?",
                toolResultJson = toolResultJson,
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = "interaction_1",
                    input =
                        LlmInput.ToolResponse(
                            listOf(
                                ToolOutput(
                                    functionId = FETCH_SEND_MESSAGE_DETAILS,
                                    callId = "call_1",
                                    result = toolResultJson,
                                ),
                            ),
                        ),
                    tools = any(),
                    apiKey = any(),
                    modelName = any(),
                )
            }
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Should I send it?",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments = emptyList(),
                )
            }
        }

    @Test
    fun `observeAndProcessMessages attaches the A2UI payloads of every turn and the images of the latest one`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "show my contacts and draw a dog")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            val listContactsTool = createMockTool(CHAT_PKG, LIST_CONTACTS)
            mockAppFunctions(listOf(listContactsTool, generateImageTool))
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider)
            resultImageReader.addImage(generatedImageUri(1), ToolOutputImage(mimeType = "image/png", data = byteArrayOf(1)))
            resultImageReader.addImage(generatedImageUri(2), ToolOutputImage(mimeType = "image/png", data = byteArrayOf(2)))
            every {
                convertInputToAppFunctionDataUseCase(any(), any(), any())
            } returns Result.success(AppFunctionData.EMPTY)
            val firstPayload = contactsA2uiPayload("contacts_1")
            val secondPayload = contactsA2uiPayload("contacts_2")
            coEvery {
                executeAppFunctionUseCase(function = listContactsTool, parameters = any(), threadId = any())
            } returnsMany
                listOf(firstPayload, secondPayload).map { payload ->
                    ExecuteAppFunctionResult.Data(
                        AppFunctionData.EMPTY,
                        JSONObject().put("resources", JSONArray().put(a2uiResource(payload))).toString(),
                    )
                }
            coEvery {
                executeAppFunctionUseCase(function = generateImageTool, parameters = any(), threadId = any())
            } returnsMany listOf(generatedImageResult(generatedImageUri(1)), generatedImageResult(generatedImageUri(2)))
            mockLlmResponses(
                llmProvider,
                mutableListOf(),
                mutableListOf(),
                mutableListOf(),
                success("i1", LlmResponsePart.ToolCall(CHAT_PKG, LIST_CONTACTS, emptyMap(), "c1")),
                success("i2", generateImageCall("c2")),
                success("i3", LlmResponsePart.ToolCall(CHAT_PKG, LIST_CONTACTS, emptyMap(), "c3")),
                success("i4", generateImageCall("c4")),
                LlmResponse.Success("i5", listOf(LlmResponsePart.Text("Here are your contacts and a dog."))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Here are your contacts and a dog.",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    pendingIntentId = null,
                    targetPackageName = null,
                    attachments =
                        listOf(
                            a2uiAttachment(firstPayload),
                            a2uiAttachment(secondPayload),
                            MessageAttachment(uri = generatedImageUri(2), mimeType = "image/png"),
                        ),
                )
            }
        }

    @Test
    fun `progressive disclosure loads functions within the turn and shows each level`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Create a note")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            mockProgressiveTools()
            mockToolExecution()

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            val capturedInputs = mutableListOf<LlmInput>()
            val statusesAtCall = mutableListOf<AgentStatus>()
            mockLlmResponses(
                llmProvider,
                capturedTools,
                capturedInputs,
                statusesAtCall,
                success("i1", expandToolDescriptionCall()),
                success("i2", expandFunctionDeclarationsCall()),
                success("i3", LlmResponsePart.ToolCall(NOTES_PKG, CREATE_NOTE, emptyMap(), "c3")),
                LlmResponse.Success("i4", listOf(LlmResponsePart.Text("Done"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            val discoveryIds = listOf(EXPAND_TOOL_DESCRIPTION, EXPAND_FUNCTION_DECLARATIONS)
            // No app function declarations until the model loads them.
            assertEquals(discoveryIds, capturedTools[0].map { it.id })
            assertEquals(discoveryIds, capturedTools[1].map { it.id })
            assertEquals(discoveryIds + CREATE_NOTE, capturedTools[2].map { it.id })
            assertEquals(discoveryIds + CREATE_NOTE, capturedTools[3].map { it.id })
            assertEquals(
                listOf(
                    AgentStatus.CheckingCapabilities,
                    AgentStatus.ExploringApps(listOf(NOTES_PKG)),
                    AgentStatus.PlanningWithFunctions(listOf(NOTES_PKG), listOf(CREATE_NOTE)),
                    AgentStatus.InvokingTool(CREATE_NOTE, NOTES_PKG),
                ),
                statusesAtCall,
            )
            assertEquals(AgentStatus.Idle, agentOrchestrator.status.value)
            // Discovery tools run through the regular internal tool execution path.
            coVerify(exactly = 3) { executeAppFunctionUseCase(any(), any(), any()) }
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Done",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    attachments = any(),
                )
            }
        }

    @Test
    fun `loaded functions do not carry over to the next message`() =
        runTest {
            val threadId = "thread_1"
            val first = createUserMessage(threadId, "Create a note", messageId = "msg_1")
            val second = createUserMessage(threadId, "Create another", messageId = "msg_2")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, first, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            coEvery { observePendingMessagesUseCase(threadId) } returns
                flow {
                    delay(10)
                    emit(first)
                    delay(10)
                    emit(second)
                }
            mockProgressiveTools()
            mockToolExecution()

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            mockLlmResponses(
                llmProvider,
                capturedTools,
                mutableListOf(),
                mutableListOf(),
                success("i1", expandFunctionDeclarationsCall()),
                LlmResponse.Success("i2", listOf(LlmResponsePart.Text("Done"))),
                LlmResponse.Success("i3", listOf(LlmResponsePart.Text("Done again"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(3, capturedTools.size)
            assertTrue(capturedTools[1].any { it.id == CREATE_NOTE })
            // The second message starts again from the discovery tools only.
            assertEquals(
                listOf(EXPAND_TOOL_DESCRIPTION, EXPAND_FUNCTION_DECLARATIONS),
                capturedTools[2].map { it.id },
            )
        }

    @Test
    fun `calling a function that is not loaded returns a recoverable result`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Create a note")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            mockProgressiveTools()

            val capturedInputs = mutableListOf<LlmInput>()
            mockLlmResponses(
                llmProvider,
                mutableListOf(),
                capturedInputs,
                mutableListOf(),
                success("i1", LlmResponsePart.UnknownToolCall("notes_createNote", "c1")),
                LlmResponse.Success("i2", listOf(LlmResponsePart.Text("Done"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            val output = (capturedInputs[1] as LlmInput.ToolResponse).outputs.single()
            assertEquals("notes_createNote", output.functionId)
            assertEquals("c1", output.callId)
            assertTrue(output.result.contains("is not loaded"))
            assertTrue(output.result.contains(EXPAND_FUNCTION_DECLARATIONS))
            coVerify(exactly = 0) { executeAppFunctionUseCase(any(), any(), any()) }
            // The message completes normally instead of failing.
            coVerify(exactly = 0) {
                sendMessageUseCase(
                    threadId = any(),
                    role = any(),
                    textContent = any(),
                    processingStatus = MessageProcessingStatus.FAILED,
                )
            }
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Done",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    attachments = any(),
                )
            }
        }

    @Test
    fun `targeted message followed by an untargeted one in the same thread recovers`() =
        runTest {
            val threadId = "thread_1"
            val targeted =
                createUserMessage(threadId, "Create a note", messageId = "msg_1", targetPackageName = NOTES_PKG)
            val untargeted = createUserMessage(threadId, "And another one", messageId = "msg_2")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, targeted, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            coEvery { observePendingMessagesUseCase(threadId) } returns
                flow {
                    delay(10)
                    emit(targeted)
                    delay(10)
                    emit(untargeted)
                }
            mockProgressiveTools()
            mockToolExecution()

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            val capturedInputs = mutableListOf<LlmInput>()
            mockLlmResponses(
                llmProvider,
                capturedTools,
                capturedInputs,
                mutableListOf(),
                // Message 1: the target app's functions are declared in full.
                success("i1", LlmResponsePart.ToolCall(NOTES_PKG, CREATE_NOTE, emptyMap(), "c1")),
                LlmResponse.Success("i2", listOf(LlmResponsePart.Text("Done"))),
                // Message 2: the model reuses the function from history, but it is not declared.
                success("i3", LlmResponsePart.UnknownToolCall("notes_createNote", "c2")),
                LlmResponse.Success("i4", listOf(LlmResponsePart.Text("Done again"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(listOf(createNoteTool), capturedTools[0])
            assertEquals(
                listOf(EXPAND_TOOL_DESCRIPTION, EXPAND_FUNCTION_DECLARATIONS),
                capturedTools[2].map { it.id },
            )
            assertTrue(
                (capturedInputs[3] as LlmInput.ToolResponse).outputs.single().result.contains("is not loaded"),
            )
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Done again",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    attachments = any(),
                )
            }
        }

    @Test
    fun `toggling the setting mid-thread switches the declared tools`() =
        runTest {
            val threadId = "thread_1"
            val first = createUserMessage(threadId, "Create a note", messageId = "msg_1")
            val second = createUserMessage(threadId, "Create another", messageId = "msg_2")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, first, thread, llmProvider = llmProvider)
            coEvery { observePendingMessagesUseCase(threadId) } returns
                flow {
                    delay(10)
                    emit(first)
                    delay(10)
                    emit(second)
                }
            every { settingsRepository.progressiveToolDisclosure } returnsMany
                listOf(flowOf(true), flowOf(false))
            mockProgressiveTools()

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            mockLlmResponses(
                llmProvider,
                capturedTools,
                mutableListOf(),
                mutableListOf(),
                LlmResponse.Success("i1", listOf(LlmResponsePart.Text("One"))),
                LlmResponse.Success("i2", listOf(LlmResponsePart.Text("Two"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(
                listOf(EXPAND_TOOL_DESCRIPTION, EXPAND_FUNCTION_DECLARATIONS),
                capturedTools[0].map { it.id },
            )
            assertEquals(listOf(createNoteTool), capturedTools[1])
        }

    @Test
    fun `progressive disclosure disabled requests all tools without discovery`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Create a note")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = false)
            mockProgressiveTools()
            coEvery {
                llmProvider.generateResponse(any(), any(), any(), any(), any(), any())
            } returns LlmResponse.Success("interaction_id", listOf(LlmResponsePart.Text("Ok")))

            agentOrchestrator.observeAndProcessMessages(threadId)

            verify(exactly = 0) {
                getAppFunctionsUseCase(match { it.progressiveToolDisclosure })
            }
            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = null,
                    input = any(),
                    tools = listOf(createNoteTool),
                    apiKey = any(),
                    modelName = any(),
                )
            }
        }

    @Test
    fun `progressive disclosure is skipped when targetPackageName is set`() =
        runTest {
            val threadId = "thread_1"
            val message =
                createUserMessage(threadId, "Create a note", targetPackageName = NOTES_PKG)
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            mockProgressiveTools()
            coEvery {
                llmProvider.generateResponse(any(), any(), any(), any(), any(), any())
            } returns LlmResponse.Success("interaction_id", listOf(LlmResponsePart.Text("Ok")))

            agentOrchestrator.observeAndProcessMessages(threadId)

            verify(exactly = 0) {
                getAppFunctionsUseCase(match { it.progressiveToolDisclosure })
            }
            coVerify {
                llmProvider.generateResponse(
                    previousInteractionId = null,
                    input = any(),
                    tools = listOf(createNoteTool),
                    apiKey = any(),
                    modelName = any(),
                )
            }
        }

    @Test
    fun `tool search loads the functions of an app with expand_app and keeps the declared tools unchanged`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Create a note")
            val thread = createThread(threadId, llmModel = LlmModel(LlmProviderName.GEMINI, TOOL_SEARCH_MODEL))
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            every { llmProvider.supportsToolSearch(TOOL_SEARCH_MODEL) } returns true
            mockToolSearchTools()
            mockToolExecution()
            mockExpandAppExecution()

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            val capturedToolSearches = mutableListOf<ToolSearch?>()
            val capturedInputs = mutableListOf<LlmInput>()
            val statusesAtCall = mutableListOf<AgentStatus>()
            mockLlmResponsesWithToolSearch(
                llmProvider,
                capturedTools,
                capturedToolSearches,
                capturedInputs,
                statusesAtCall,
                success("i1", expandAppCall()),
                success("i2", LlmResponsePart.ToolCall(NOTES_PKG, CREATE_NOTE, emptyMap(), "c2")),
                LlmResponse.Success("i3", listOf(LlmResponsePart.Text("Done"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            verify {
                getAppFunctionsUseCase(
                    GetAppFunctionsParams(
                        targetPackageNames = null,
                        isEnabled = true,
                        isConnected = true,
                        includeInternalTools = true,
                        progressiveToolDisclosure = false,
                        toolSearch = true,
                    ),
                )
            }
            // Only the agent's own tools are declared, also after expand_app loaded the notes app's functions.
            assertEquals(listOf(listOf(generateImageTool), listOf(generateImageTool), listOf(generateImageTool)), capturedTools)
            val toolSearch = ToolSearch(tool = expandAppTool, loadableTools = listOf(createNoteTool))
            assertEquals(listOf(toolSearch, toolSearch, toolSearch), capturedToolSearches)
            assertEquals(
                listOf(
                    LlmInput.UserMessage("Create a note"),
                    LlmInput.ToolResponse(
                        listOf(
                            ToolOutput(
                                functionId = EXPAND_APP,
                                callId = "c1",
                                result = EXPAND_APP_RESULT,
                                loadedTools = listOf(createNoteTool),
                            ),
                        ),
                    ),
                    LlmInput.ToolResponse(listOf(ToolOutput(functionId = CREATE_NOTE, callId = "c2", result = "{\"ok\":true}"))),
                ),
                capturedInputs,
            )
            assertEquals(
                listOf(
                    AgentStatus.CheckingCapabilities,
                    AgentStatus.ExploringApps(listOf(NOTES_PKG)),
                    AgentStatus.InvokingTool(CREATE_NOTE, NOTES_PKG),
                ),
                statusesAtCall,
            )
            assertEquals(AgentStatus.Idle, agentOrchestrator.status.value)
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Done",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    attachments = any(),
                )
            }
        }

    @Test
    fun `the message after the provider finds out that the model lacks tool search uses the discovery tools`() =
        runTest {
            val threadId = "thread_1"
            val first = createUserMessage(threadId, "Create a note", messageId = "msg_1")
            val second = createUserMessage(threadId, "Create another", messageId = "msg_2")
            val thread = createThread(threadId)
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, first, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            coEvery { observePendingMessagesUseCase(threadId) } returns
                flow {
                    delay(10)
                    emit(first)
                    delay(10)
                    emit(second)
                }
            // The provider finds out during the first message that the model doesn't support tool search.
            every { llmProvider.supportsToolSearch(any()) } returnsMany listOf(true, false)
            mockProgressiveTools()
            mockToolSearchTools()

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            val capturedToolSearches = mutableListOf<ToolSearch?>()
            mockLlmResponsesWithToolSearch(
                llmProvider,
                capturedTools,
                capturedToolSearches,
                mutableListOf(),
                mutableListOf(),
                LlmResponse.Success("i1", listOf(LlmResponsePart.Text("One"))),
                LlmResponse.Success("i2", listOf(LlmResponsePart.Text("Two"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(
                listOf(ToolSearch(tool = expandAppTool, loadableTools = listOf(createNoteTool)), null),
                capturedToolSearches,
            )
            assertEquals(
                listOf(listOf(generateImageTool), listOf(expandToolDescriptionTool, expandFunctionDeclarationsTool)),
                capturedTools,
            )
        }

    @Test
    fun `tool search is not checked when progressive disclosure is disabled`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Create a note")
            val thread = createThread(threadId, llmModel = LlmModel(LlmProviderName.GEMINI, TOOL_SEARCH_MODEL))
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = false)
            every { llmProvider.supportsToolSearch(any()) } returns true
            mockAppFunctions(listOf(generateImageTool, createNoteTool))

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            val capturedToolSearches = mutableListOf<ToolSearch?>()
            mockLlmResponsesWithToolSearch(
                llmProvider,
                capturedTools,
                capturedToolSearches,
                mutableListOf(),
                mutableListOf(),
                LlmResponse.Success("i1", listOf(LlmResponsePart.Text("Ok"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            verify(exactly = 0) { llmProvider.supportsToolSearch(any()) }
            assertEquals(listOf(listOf(generateImageTool, createNoteTool)), capturedTools)
            assertEquals(listOf<ToolSearch?>(null), capturedToolSearches)
        }

    @Test
    fun `tool search is not checked for a message targeting an app`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Create a note", targetPackageName = NOTES_PKG)
            val thread = createThread(threadId, llmModel = LlmModel(LlmProviderName.GEMINI, TOOL_SEARCH_MODEL))
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            every { llmProvider.supportsToolSearch(any()) } returns true
            mockAppFunctions(listOf(generateImageTool, createNoteTool))

            val capturedTools = mutableListOf<List<AppFunctionMetadata>>()
            val capturedToolSearches = mutableListOf<ToolSearch?>()
            mockLlmResponsesWithToolSearch(
                llmProvider,
                capturedTools,
                capturedToolSearches,
                mutableListOf(),
                mutableListOf(),
                LlmResponse.Success("i1", listOf(LlmResponsePart.Text("Ok"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            verify(exactly = 0) { llmProvider.supportsToolSearch(any()) }
            assertEquals(listOf(listOf(generateImageTool, createNoteTool)), capturedTools)
            assertEquals(listOf<ToolSearch?>(null), capturedToolSearches)
        }

    @Test
    fun `calling a function that tool search did not load returns a recoverable result that points to expand_app`() =
        runTest {
            val threadId = "thread_1"
            val message = createUserMessage(threadId, "Delete my note")
            val thread = createThread(threadId, llmModel = LlmModel(LlmProviderName.GEMINI, TOOL_SEARCH_MODEL))
            val llmProvider = mockk<LlmProvider>()
            setupDefaultMocks(threadId, message, thread, llmProvider = llmProvider, progressiveToolDisclosure = true)
            every { llmProvider.supportsToolSearch(any()) } returns true
            mockToolSearchTools()

            val capturedInputs = mutableListOf<LlmInput>()
            mockLlmResponsesWithToolSearch(
                llmProvider,
                mutableListOf(),
                mutableListOf(),
                capturedInputs,
                mutableListOf(),
                success("i1", LlmResponsePart.UnknownToolCall("notes_deleteNote", "c1")),
                LlmResponse.Success("i2", listOf(LlmResponsePart.Text("Done"))),
            )

            agentOrchestrator.observeAndProcessMessages(threadId)

            assertEquals(
                LlmInput.ToolResponse(
                    listOf(
                        ToolOutput(
                            functionId = "notes_deleteNote",
                            callId = "c1",
                            result =
                                "{\"error\":\"Function 'notes_deleteNote' is not loaded. Call expand_app(package_name) to load the " +
                                    "functions of its app before calling it.\"}",
                        ),
                    ),
                ),
                capturedInputs[1],
            )
            coVerify {
                sendMessageUseCase(
                    threadId = threadId,
                    role = MessageRole.ASSISTANT,
                    textContent = "Done",
                    processingStatus = MessageProcessingStatus.PROCESSED,
                    attachments = any(),
                )
            }
        }

    private val createNoteTool by lazy { createMockTool(NOTES_PKG, CREATE_NOTE) }
    private val expandToolDescriptionTool by lazy {
        createMockTool(AgentInternalTools.INTERNAL_TOOL_PACKAGE, EXPAND_TOOL_DESCRIPTION)
    }
    private val expandFunctionDeclarationsTool by lazy {
        createMockTool(AgentInternalTools.INTERNAL_TOOL_PACKAGE, EXPAND_FUNCTION_DECLARATIONS)
    }
    private val generateImageTool by lazy { createMockTool(AgentInternalTools.INTERNAL_TOOL_PACKAGE, GENERATE_IMAGE) }
    private val expandAppTool by lazy { createMockTool(AgentInternalTools.INTERNAL_TOOL_PACKAGE, EXPAND_APP) }

    /** The type of an [AppFunctionUriGrant] in the metadata of a function. */
    private val uriGrantType =
        AppFunctionObjectTypeMetadata(
            properties =
                mapOf(
                    "uri" to
                        AppFunctionObjectTypeMetadata(
                            properties = mapOf("uri" to AppFunctionStringTypeMetadata(isNullable = false)),
                            required = listOf("uri"),
                            qualifiedName = "android.net.Uri",
                            isNullable = false,
                        ),
                    "modeFlags" to AppFunctionIntTypeMetadata(isNullable = false),
                ),
            required = listOf("uri", "modeFlags"),
            qualifiedName = AppFunctionUriGrant::class.java.name,
            isNullable = false,
        )

    /** Progressive requests get the discovery tools; others get the app functions. */
    private fun mockProgressiveTools() {
        every { getAppFunctionsUseCase(match { it.progressiveToolDisclosure }) } returns
            flowOf(
                listOf(expandToolDescriptionTool, expandFunctionDeclarationsTool)
                    .groupBy(AppFunctionMetadata::packageMetadata),
            )
        every { getAppFunctionsUseCase(match { !it.progressiveToolDisclosure }) } returns
            flowOf(listOf(createNoteTool).groupBy(AppFunctionMetadata::packageMetadata))
    }

    /** Tool search requests get the agent's tools and the app functions together with the tool search tool. */
    private fun mockToolSearchTools() {
        every { getAppFunctionsUseCase(match { it.toolSearch }) } returns
            flowOf(listOf(generateImageTool, createNoteTool, expandAppTool).groupBy(AppFunctionMetadata::packageMetadata))
    }

    /** expand_app returns the instructions of the notes app and loads its functions. */
    private fun mockExpandAppExecution() {
        coEvery {
            executeAppFunctionUseCase(function = expandAppTool, parameters = any(), threadId = any())
        } returns ExecuteAppFunctionResult.ToolsDiscovered(EXPAND_APP_RESULT, listOf(createNoteTool))
    }

    private fun mockToolExecution() {
        every {
            convertInputToAppFunctionDataUseCase(any(), any(), any())
        } returns Result.success(AppFunctionData.EMPTY)
        coEvery {
            executeAppFunctionUseCase(function = expandToolDescriptionTool, parameters = any(), threadId = any())
        } returns ExecuteAppFunctionResult.Data(AppFunctionData.EMPTY, "{\"instructions\":\"Notes app\"}")
        coEvery {
            executeAppFunctionUseCase(function = expandFunctionDeclarationsTool, parameters = any(), threadId = any())
        } returns
            ExecuteAppFunctionResult.ToolsDiscovered("{\"loaded\":[\"$CREATE_NOTE\"]}", listOf(createNoteTool))
        coEvery {
            executeAppFunctionUseCase(function = createNoteTool, parameters = any(), threadId = any())
        } returns ExecuteAppFunctionResult.Data(AppFunctionData.EMPTY, "{\"ok\":true}")
    }

    private fun mockLlmResponses(
        llmProvider: LlmProvider,
        capturedTools: MutableList<List<AppFunctionMetadata>>,
        capturedInputs: MutableList<LlmInput>,
        statusesAtCall: MutableList<AgentStatus>,
        vararg responses: LlmResponse,
    ) {
        val queue = ArrayDeque(responses.toList())
        coEvery {
            llmProvider.generateResponse(
                any(),
                capture(capturedInputs),
                capture(capturedTools),
                any(),
                any(),
                any(),
            )
        } answers {
            statusesAtCall.add(agentOrchestrator.status.value)
            queue.removeFirst()
        }
    }

    private fun success(
        interactionId: String,
        part: LlmResponsePart,
    ) = LlmResponse.Success(interactionId, listOf(part))

    /** Like [mockLlmResponses], and also captures the tool search of each call. */
    private fun mockLlmResponsesWithToolSearch(
        llmProvider: LlmProvider,
        capturedTools: MutableList<List<AppFunctionMetadata>>,
        capturedToolSearches: MutableList<ToolSearch?>,
        capturedInputs: MutableList<LlmInput>,
        statusesAtCall: MutableList<AgentStatus>,
        vararg responses: LlmResponse,
    ) {
        val queue = ArrayDeque(responses.toList())
        coEvery {
            llmProvider.generateResponse(
                any(),
                capture(capturedInputs),
                capture(capturedTools),
                any(),
                any(),
                any(),
                captureNullable(capturedToolSearches),
            )
        } answers {
            statusesAtCall.add(agentOrchestrator.status.value)
            queue.removeFirst()
        }
    }

    private fun expandAppCall() =
        LlmResponsePart.ToolCall(
            packageName = AgentInternalTools.INTERNAL_TOOL_PACKAGE,
            functionId = EXPAND_APP,
            arguments = mapOf(ToolDiscoveryTools.PARAM_PACKAGE_NAME to NOTES_PKG),
            callId = "c1",
        )

    private fun expandToolDescriptionCall() =
        LlmResponsePart.ToolCall(
            packageName = AgentInternalTools.INTERNAL_TOOL_PACKAGE,
            functionId = EXPAND_TOOL_DESCRIPTION,
            arguments = mapOf(ToolDiscoveryTools.PARAM_PACKAGE_NAME to NOTES_PKG),
            callId = "c1",
        )

    private fun expandFunctionDeclarationsCall() =
        LlmResponsePart.ToolCall(
            packageName = AgentInternalTools.INTERNAL_TOOL_PACKAGE,
            functionId = EXPAND_FUNCTION_DECLARATIONS,
            arguments =
                mapOf(
                    ToolDiscoveryTools.PARAM_PACKAGE_NAME to NOTES_PKG,
                    ToolDiscoveryTools.PARAM_FUNCTION_IDS to listOf(CREATE_NOTE),
                ),
            callId = "c2",
        )

    private fun generateImageCall(callId: String) =
        LlmResponsePart.ToolCall(
            packageName = AgentInternalTools.INTERNAL_TOOL_PACKAGE,
            functionId = GENERATE_IMAGE,
            arguments = mapOf("prompt" to "a dog"),
            callId = callId,
        )

    /** The result of the agent's generateImage tool for the image at [imageUri]. */
    private fun generatedImageResult(imageUri: String) =
        ExecuteAppFunctionResult.Data(
            data = AppFunctionData.EMPTY,
            formattedJson = """{"imageUri":"$imageUri","mimeType":"image/png","prompt":"a dog"}""",
        )

    private fun generatedImageUri(number: Int) = "content://com.example.appfunctions.agent.fileprovider/cache/generated_$number.png"

    /** An A2UI payload of the Basic Catalog that lists contacts on the surface [surfaceId]. */
    private fun contactsA2uiPayload(surfaceId: String): String =
        JSONArray()
            .put(
                JSONObject()
                    .put("version", "v0.9")
                    .put("createSurface", JSONObject().put("surfaceId", surfaceId).put("catalogId", BASIC_CATALOG)),
            ).put(
                JSONObject()
                    .put("version", "v0.9")
                    .put(
                        "updateComponents",
                        JSONObject()
                            .put("surfaceId", surfaceId)
                            .put(
                                "components",
                                JSONArray().put(
                                    JSONObject().put("id", "root").put("component", "Text").put("text", "Alice Smith"),
                                ),
                            ),
                    ),
            ).toString()

    private fun a2uiResource(content: String) = JSONObject().put("mimeType", MessageAttachment.A2UI_MIME_TYPE).put("content", content)

    private fun a2uiAttachment(payload: String) =
        MessageAttachment(uri = "", mimeType = MessageAttachment.A2UI_MIME_TYPE, content = payload)

    private fun String.isJsonEqualTo(expected: JSONObject): Boolean =
        Json.parseToJsonElement(this) == Json.parseToJsonElement(expected.toString())

    private fun createUserMessage(
        threadId: String,
        textContent: String,
        messageId: String = "message_1",
        targetPackageName: String? = null,
    ) = MessageEntity(
        messageId = messageId,
        threadId = threadId,
        role = MessageRole.USER,
        textContent = textContent,
        timestamp = System.currentTimeMillis(),
        processingStatus = MessageProcessingStatus.PENDING_AGENT_RESPONSE,
        targetPackageName = targetPackageName,
    )

    private fun createThread(
        threadId: String,
        llmModel: LlmModel = LlmModel(LlmProviderName.GEMINI, "gemini-2.5-flash"),
        latestInteractionId: String? = null,
    ) = ThreadEntity(
        threadId = threadId,
        createdAt = System.currentTimeMillis(),
        llmModel = llmModel,
        latestInteractionId = latestInteractionId,
    )

    private fun createMockTool(
        packageName: String,
        id: String,
    ): AppFunctionMetadata {
        val components = AppFunctionComponentsMetadata()
        val pkgMetadata =
            AppFunctionPackageMetadata(
                packageName = packageName,
                components = components,
            )
        val tool = mockk<AppFunctionMetadata>(relaxed = true)
        every { tool.packageName } returns packageName
        every { tool.id } returns id
        every { tool.name } returns AppFunctionName(packageName, id)
        every { tool.parameters } returns emptyList()
        every { tool.packageMetadata } returns pkgMetadata
        return tool
    }

    /** A function of [packageName] that returns an [AppFunctionUriGrant]. */
    private fun createUriGrantTool(
        packageName: String,
        id: String,
    ): AppFunctionMetadata {
        val tool = createMockTool(packageName, id)
        every { tool.response } returns AppFunctionResponseMetadata(valueType = uriGrantType, description = "")
        return tool
    }

    /** The data [tool] returns for a grant to read [uri]. */
    private fun uriGrantData(
        tool: AppFunctionMetadata,
        uri: String,
    ): AppFunctionData {
        val uriGrant =
            AppFunctionData.serialize(
                uriGrantType,
                tool.packageMetadata.components,
                AppFunctionUriGrant(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION),
                AppFunctionUriGrant::class.java,
            )
        return AppFunctionData.Builder(tool.response, tool.packageMetadata.components)
            .setAppFunctionData(PROPERTY_RETURN_VALUE, uriGrant)
            .build()
    }

    private fun mockAppFunctions(tools: List<AppFunctionMetadata>) {
        every { getAppFunctionsUseCase(any()) } returns
            flowOf(tools.groupBy(AppFunctionMetadata::packageMetadata))
    }

    private fun setupDefaultMocks(
        threadId: String,
        message: MessageEntity,
        thread: ThreadEntity,
        apiKey: String? = "dummy_key",
        llmProvider: LlmProvider = mockk(),
        progressiveToolDisclosure: Boolean = false,
    ) {
        coEvery { observePendingMessagesUseCase(threadId) } returns
            flow {
                delay(10)
                emit(message)
            }
        coEvery { manageThreadsUseCase.getThread(threadId) } returns flowOf(thread)
        coEvery { settingsRepository.geminiApiKey } returns flowOf(apiKey)
        coEvery { settingsRepository.serviceTier } returns flowOf(ServiceTier.STANDARD)
        coEvery { settingsRepository.progressiveToolDisclosure } returns
            flowOf(progressiveToolDisclosure)
        coEvery { llmProviderFactory.getProvider(LlmProviderName.GEMINI) } returns llmProvider
        // Without tool search, progressive disclosure uses the discovery tools.
        every { llmProvider.supportsToolSearch(any()) } returns false
    }

    private fun setupTwoStepToolCallAndExecution(
        llmProvider: LlmProvider,
        toolCall: LlmResponsePart.ToolCall,
        secondResponseText: String,
        toolResultJson: String,
        toolResultData: AppFunctionData = AppFunctionData.EMPTY,
    ) {
        val firstResponse =
            LlmResponse.Success(
                interactionId = "interaction_1",
                parts = listOf(toolCall),
            )
        val secondResponse =
            LlmResponse.Success(
                interactionId = "interaction_2",
                parts = listOf(LlmResponsePart.Text(secondResponseText)),
            )

        coEvery {
            llmProvider.generateResponse(
                previousInteractionId = null,
                input = any(),
                tools = any(),
                apiKey = any(),
                modelName = any(),
            )
        } returns firstResponse

        coEvery {
            llmProvider.generateResponse(
                previousInteractionId = "interaction_1",
                input = any(),
                tools = any(),
                apiKey = any(),
                modelName = any(),
            )
        } returns secondResponse

        every {
            convertInputToAppFunctionDataUseCase(any(), any(), any())
        } returns Result.success(AppFunctionData.EMPTY)

        coEvery {
            executeAppFunctionUseCase(any(), any(), any())
        } returns
            ExecuteAppFunctionResult.Data(
                data = toolResultData,
                formattedJson = toolResultJson,
            )
    }

    private companion object {
        const val NOTES_PKG = "com.example.notes"
        const val CREATE_NOTE = "createNote"
        const val PHOTOS_PKG = "com.example.photos"
        const val GET_LAST_PHOTO = "getLastPhoto"
        const val PHOTO_URI = "content://com.example.photos.provider/photos/1"
        const val GENERATE_IMAGE = "generateImage"
        const val WALLPAPER_PKG = "com.example.wallpaper"
        const val SET_WALLPAPER = "setWallpaper"
        const val TOOL_SEARCH_MODEL = "gemini-3.6-flash"
        const val EXPAND_APP_RESULT = "{\"instructions\":\"Notes app\"}"
        const val CHAT_PKG = "com.example.chatapp"
        const val LIST_CONTACTS = "listContacts"
        const val FETCH_SEND_MESSAGE_DETAILS = "fetchSendMessageDetails"
        const val BASIC_CATALOG = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"
        const val COMMS_CATALOG = "https://developers.google.com/connected-apps/a2ui/v0_9/comms_catalog_preview.json"
    }
}
