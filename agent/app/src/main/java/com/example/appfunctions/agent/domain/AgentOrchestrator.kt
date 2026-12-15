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

import android.app.PendingIntent
import android.util.Log
import androidx.appfunctions.metadata.AppFunctionMetadata
import com.example.appfunctions.agent.data.AgentInternalTools
import com.example.appfunctions.agent.data.LlmProviderName
import com.example.appfunctions.agent.data.SettingsRepository
import com.example.appfunctions.agent.data.ToolDiscoveryTools
import com.example.appfunctions.agent.data.db.entities.MessageAttachment
import com.example.appfunctions.agent.data.db.entities.MessageAttachment.Companion.A2UI_MIME_TYPE
import com.example.appfunctions.agent.data.db.entities.MessageEntity
import com.example.appfunctions.agent.data.db.entities.MessageProcessingStatus
import com.example.appfunctions.agent.data.db.entities.MessageRole
import com.example.appfunctions.agent.data.db.entities.ThreadEntity
import com.example.appfunctions.agent.domain.appfunction.AppFunctionExceptionFormatter
import com.example.appfunctions.agent.domain.appfunction.ConvertInputToAppFunctionDataUseCase
import com.example.appfunctions.agent.domain.appfunction.ExecuteAppFunctionResult
import com.example.appfunctions.agent.domain.appfunction.ExecuteAppFunctionUseCase
import com.example.appfunctions.agent.domain.appfunction.GetAppFunctionsParams
import com.example.appfunctions.agent.domain.appfunction.GetAppFunctionsUseCase
import com.example.appfunctions.agent.domain.appfunction.LoadResultImagesUseCase
import com.example.appfunctions.agent.domain.appfunction.ResolveRemoteFileToLocalUriUseCase
import com.example.appfunctions.agent.domain.appfunction.SkippedResultImage
import com.example.appfunctions.agent.domain.chat.ManageThreadsUseCase
import com.example.appfunctions.agent.domain.chat.ObservePendingMessagesUseCase
import com.example.appfunctions.agent.domain.chat.SendMessageUseCase
import com.example.appfunctions.agent.domain.chat.UpdateMessageParams
import com.example.appfunctions.agent.domain.chat.UpdateMessageUseCase
import com.example.appfunctions.agent.domain.chat.UpdateThreadParams
import com.example.appfunctions.agent.domain.chat.UpdateThreadUseCase
import com.example.appfunctions.agent.domain.pendingintent.SavePendingIntentUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Orchestrates the interaction between the LLM, AppFunctions, and the chat repository. */
@Singleton
class AgentOrchestrator
    @Inject
    constructor(
        private val manageThreadsUseCase: ManageThreadsUseCase,
        private val observePendingMessagesUseCase: ObservePendingMessagesUseCase,
        private val sendMessageUseCase: SendMessageUseCase,
        private val updateMessageUseCase: UpdateMessageUseCase,
        private val updateThreadUseCase: UpdateThreadUseCase,
        private val llmProviderFactory: LlmProviderFactory,
        private val settingsRepository: SettingsRepository,
        private val getAppFunctionsUseCase: GetAppFunctionsUseCase,
        private val resolveRemoteFileToLocalUriUseCase: ResolveRemoteFileToLocalUriUseCase,
        private val convertInputToAppFunctionDataUseCase: ConvertInputToAppFunctionDataUseCase,
        private val executeAppFunctionUseCase: ExecuteAppFunctionUseCase,
        private val loadResultImagesUseCase: LoadResultImagesUseCase,
        private val savePendingIntentUseCase: SavePendingIntentUseCase,
    ) {
        private val _status = MutableStateFlow<AgentStatus>(AgentStatus.Idle)

        /** The current status of the agent. */
        val status: StateFlow<AgentStatus> = _status.asStateFlow()

        /**
         * Observes messages for a specific thread and processes any pending agent responses. This
         * method suspends and collects messages until cancelled.
         */
        suspend fun observeAndProcessMessages(threadId: String) =
            coroutineScope {
                val threadStateFlow =
                    manageThreadsUseCase.getThread(
                        threadId,
                    ).stateIn(this, SharingStarted.Eagerly, null)

                observePendingMessagesUseCase(threadId).collect { message ->
                    if (message != null) {
                        val thread = threadStateFlow.filterNotNull().first()
                        processMessage(message, thread)
                    }
                }
            }

        private suspend fun processMessage(
            message: MessageEntity,
            thread: ThreadEntity,
        ) {
            _status.value = AgentStatus.Thinking

            try {
                val provider = thread.llmModel.providerName
                val apiKey = getApiKey(provider)
                if (apiKey == null) {
                    completeMessageWithError(
                        message.messageId,
                        message.threadId,
                        "API key is missing for ${provider.name}",
                    )
                    _status.value = AgentStatus.Idle
                    return
                }

                val targetPackage = message.targetPackageName
                val targetPackageNames =
                    if (targetPackage != null) {
                        setOf(targetPackage)
                    } else {
                        null
                    }

                val llmProvider = llmProviderFactory.getProvider(provider)
                // Messages targeting a single app skip progressive disclosure to avoid extra
                // round trips; the target app's functions are sent in full.
                val toolDisclosure =
                    when {
                        targetPackage != null || !settingsRepository.progressiveToolDisclosure.first() ->
                            ToolDisclosure.NONE
                        llmProvider.supportsToolSearch(thread.llmModel.modelName) -> ToolDisclosure.TOOL_SEARCH
                        else -> ToolDisclosure.DISCOVERY_TOOLS
                    }

                val availableTools =
                    getAppFunctionsUseCase(
                        GetAppFunctionsParams(
                            targetPackageNames = targetPackageNames,
                            isEnabled = true,
                            isConnected = true,
                            includeInternalTools = true,
                            progressiveToolDisclosure = toolDisclosure == ToolDisclosure.DISCOVERY_TOOLS,
                            toolSearch = toolDisclosure == ToolDisclosure.TOOL_SEARCH,
                        ),
                    ).first().values.flatten()
                // With tool search, the agent's own tools stay declared in full, as with the discovery
                // tools: the system instruction names some of them. The model loads app functions with
                // the tool search tool.
                val toolSearchTool =
                    availableTools.find {
                        it.packageName == AgentInternalTools.INTERNAL_TOOL_PACKAGE && it.id == AgentInternalTools.EXPAND_APP
                    }
                val (tools, toolSearch) =
                    if (toolSearchTool != null) {
                        val (agentTools, appFunctions) =
                            (availableTools - toolSearchTool).partition {
                                it.packageName == AgentInternalTools.INTERNAL_TOOL_PACKAGE
                            }
                        agentTools to ToolSearch(tool = toolSearchTool, loadableTools = appFunctions)
                    } else {
                        availableTools to null
                    }

                runInteractionLoop(
                    message = message,
                    thread = thread,
                    llmProvider = llmProvider,
                    apiKey = apiKey,
                    tools = tools,
                    toolSearch = toolSearch,
                    toolDisclosure = toolDisclosure,
                    initialInput = message.textContent,
                )

                _status.value = AgentStatus.Idle
            } catch (e: CancellationException) {
                _status.value = AgentStatus.Idle
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error processing message", e)
                completeMessageWithError(
                    message.messageId,
                    message.threadId,
                    e.message ?: "Unknown error occurred",
                )
                _status.value = AgentStatus.Idle
            }
        }

        private suspend fun runInteractionLoop(
            message: MessageEntity,
            thread: ThreadEntity,
            llmProvider: LlmProvider,
            apiKey: String,
            tools: List<AppFunctionMetadata>,
            toolSearch: ToolSearch?,
            toolDisclosure: ToolDisclosure,
            initialInput: String,
        ) {
            val modelName = thread.llmModel.modelName
            val serviceTier = settingsRepository.serviceTier.first()

            var previousInteractionId = thread.latestInteractionId
            var currentToolOutputs = emptyList<ToolOutput>()
            var continueLoop = true
            val currentInput = initialInput
            val capturedAttachments = mutableListOf<MessageAttachment>()
            // Tools declared to the model. Functions loaded through tool discovery are appended for
            // the rest of this agent turn only; nothing is kept across messages.
            val activeTools = tools.toMutableList()

            if (toolSearch != null || activeTools.any { it.isToolDiscoveryTool() }) {
                _status.value = AgentStatus.CheckingCapabilities
            }

            while (continueLoop) {
                val llmInput = prepareLlmInput(currentToolOutputs, currentInput)

                currentToolOutputs = emptyList()
                val response =
                    llmProvider.generateResponse(
                        previousInteractionId = previousInteractionId,
                        input = llmInput,
                        tools = activeTools.toList(),
                        apiKey = apiKey,
                        modelName = modelName,
                        serviceTier = serviceTier,
                        toolSearch = toolSearch,
                    )

                when (
                    val handleResult =
                        handleLlmResponse(
                            response,
                            message,
                            activeTools,
                            toolSearch,
                            toolDisclosure,
                            capturedAttachments,
                        )
                ) {
                    is HandleResult.Continue -> {
                        currentToolOutputs = handleResult.toolOutputs
                        previousInteractionId = handleResult.interactionId
                    }

                    is HandleResult.Stop -> {
                        continueLoop = false
                    }
                }
            }
        }

        private suspend fun getApiKey(provider: LlmProviderName): String? {
            return when (provider) {
                LlmProviderName.GEMINI -> settingsRepository.geminiApiKey.first()
            }
        }

        private fun prepareLlmInput(
            currentToolOutputs: List<ToolOutput>,
            currentInput: String,
        ): LlmInput {
            return if (currentToolOutputs.isNotEmpty()) {
                LlmInput.ToolResponse(currentToolOutputs)
            } else {
                LlmInput.UserMessage(currentInput)
            }
        }

        private sealed class HandleResult {
            data class Continue(val toolOutputs: List<ToolOutput>, val interactionId: String) :
                HandleResult()

            object Stop : HandleResult()
        }

        private sealed class ExecuteToolCallsResult {
            data class Success(val toolOutputs: List<ToolOutput>) : ExecuteToolCallsResult()

            data class PendingIntentAction(
                val pendingIntentId: String,
                val pendingIntent: PendingIntent,
            ) : ExecuteToolCallsResult()

            object Error : ExecuteToolCallsResult()
        }

        private suspend fun handleLlmResponse(
            response: LlmResponse,
            message: MessageEntity,
            activeTools: MutableList<AppFunctionMetadata>,
            toolSearch: ToolSearch?,
            toolDisclosure: ToolDisclosure,
            capturedAttachments: MutableList<MessageAttachment>,
        ): HandleResult {
            return when (response) {
                is LlmResponse.Success -> {
                    updateThreadUseCase(
                        message.threadId,
                        UpdateThreadParams(interactionId = response.interactionId),
                    )
                    updateMessageUseCase(
                        message.messageId,
                        UpdateMessageParams(status = MessageProcessingStatus.PROCESSED),
                    )

                    val toolCalls =
                        response.parts.filter {
                            it is LlmResponsePart.ToolCall || it is LlmResponsePart.UnknownToolCall
                        }
                    val textParts = response.parts.filterIsInstance<LlmResponsePart.Text>()

                    val textContent = textParts.joinToString("\n") { it.text }

                    if (toolCalls.isNotEmpty()) {
                        when (
                            val toolResult =
                                executeToolCalls(
                                    toolCalls,
                                    activeTools,
                                    toolSearch,
                                    toolDisclosure,
                                    message,
                                    capturedAttachments,
                                )
                        ) {
                            is ExecuteToolCallsResult.Success -> {
                                if (textContent.isNotEmpty()) {
                                    sendMessageUseCase(
                                        threadId = message.threadId,
                                        role = MessageRole.ASSISTANT,
                                        textContent = textContent,
                                        processingStatus = MessageProcessingStatus.PROCESSED,
                                    )
                                }
                                HandleResult.Continue(
                                    toolResult.toolOutputs,
                                    response.interactionId,
                                )
                            }

                            is ExecuteToolCallsResult.PendingIntentAction -> {
                                savePendingIntentUseCase(
                                    toolResult.pendingIntentId,
                                    toolResult.pendingIntent,
                                )
                                sendMessageUseCase(
                                    threadId = message.threadId,
                                    role = MessageRole.ASSISTANT,
                                    textContent = textContent,
                                    processingStatus = MessageProcessingStatus.PROCESSED,
                                    pendingIntentId = toolResult.pendingIntentId,
                                )
                                HandleResult.Stop
                            }

                            is ExecuteToolCallsResult.Error -> {
                                HandleResult.Stop
                            }
                        }
                    } else {
                        if (textContent.isNotEmpty() || capturedAttachments.isNotEmpty()) {
                            sendMessageUseCase(
                                threadId = message.threadId,
                                role = MessageRole.ASSISTANT,
                                textContent = textContent,
                                processingStatus = MessageProcessingStatus.PROCESSED,
                                attachments = capturedAttachments,
                            )
                        }
                        HandleResult.Stop
                    }
                }

                is LlmResponse.Error -> {
                    Log.e(TAG, "LLM Error: ${response.errorMessage}")
                    completeMessageWithError(
                        message.messageId,
                        message.threadId,
                        response.errorMessage,
                    )
                    _status.value = AgentStatus.Idle
                    HandleResult.Stop
                }
            }
        }

        private suspend fun executeToolCalls(
            toolCalls: List<LlmResponsePart>,
            activeTools: MutableList<AppFunctionMetadata>,
            toolSearch: ToolSearch?,
            toolDisclosure: ToolDisclosure,
            message: MessageEntity,
            capturedAttachments: MutableList<MessageAttachment>,
        ): ExecuteToolCallsResult {
            val results = mutableListOf<ToolOutput>()
            val attachments = mutableListOf<MessageAttachment>()
            val exploredApps = mutableListOf<String>()
            val discoveredTools = mutableListOf<AppFunctionMetadata>()
            // The tool search tool and every function it can load, including those it loaded in
            // earlier messages of the thread.
            val toolSearchTools = toolSearch?.let { listOf(it.tool) + it.loadableTools }.orEmpty()
            var invokedAppFunction = false
            for (part in toolCalls) {
                val toolCall =
                    when (part) {
                        is LlmResponsePart.ToolCall -> part
                        is LlmResponsePart.UnknownToolCall -> {
                            results.add(
                                ToolOutput(
                                    functionId = part.name,
                                    callId = part.callId,
                                    result = unavailableFunctionResult(part.name, toolSearch, toolDisclosure),
                                ),
                            )
                            continue
                        }
                        else -> continue
                    }

                val matchingTool =
                    (activeTools.asSequence() + toolSearchTools.asSequence()).find {
                        it.packageName == toolCall.packageName && it.id == toolCall.functionId
                    }
                if (matchingTool == null) {
                    results.add(
                        ToolOutput(
                            functionId = toolCall.functionId,
                            callId = toolCall.callId,
                            result =
                                unavailableFunctionResult(
                                    toolCall.functionId,
                                    toolSearch,
                                    toolDisclosure,
                                ),
                        ),
                    )
                    continue
                }

                if (matchingTool.isToolDiscoveryTool()) {
                    if (matchingTool.id == AgentInternalTools.EXPAND_TOOL_DESCRIPTION ||
                        matchingTool.id == AgentInternalTools.EXPAND_APP
                    ) {
                        (toolCall.arguments[ToolDiscoveryTools.PARAM_PACKAGE_NAME] as? String)
                            ?.let(exploredApps::add)
                    }
                } else {
                    invokedAppFunction = true
                    _status.value = AgentStatus.InvokingTool(toolCall.functionId, toolCall.packageName)
                }

                val inputs = toolCall.arguments.filterNotNullValues()
                val convertedLocalFileInput =
                    resolveRemoteFileToLocalUriUseCase(
                        parameters = matchingTool.parameters,
                        components = matchingTool.components,
                        inputs = inputs,
                    )
                val appFunctionDataResult =
                    convertInputToAppFunctionDataUseCase(
                        parameters = matchingTool.parameters,
                        components = matchingTool.components,
                        inputs = convertedLocalFileInput,
                    )
                if (appFunctionDataResult.isFailure) {
                    val exception = appFunctionDataResult.exceptionOrNull()
                    if (exception is CancellationException) {
                        throw exception
                    }
                    val errorMessage =
                        "Failed to convert arguments for ${toolCall.functionId}\n $exception"
                    if (exception != null) {
                        Log.e(TAG, errorMessage, exception)
                    }
                    completeMessageWithError(
                        message.messageId,
                        message.threadId,
                        errorMessage,
                    )
                    return ExecuteToolCallsResult.Error
                }

                when (
                    val executionResult =
                        executeAppFunctionUseCase(
                            function = matchingTool,
                            parameters = appFunctionDataResult.getOrThrow(),
                            threadId = message.threadId,
                        )
                ) {
                    is ExecuteAppFunctionResult.Data -> {
                        val resultImages = loadResultImagesUseCase(matchingTool, executionResult)
                        results.add(
                            ToolOutput(
                                functionId = toolCall.functionId,
                                callId = toolCall.callId,
                                result = executionResult.formattedJson + resultImages.skipped.toNotes(),
                                images = resultImages.images,
                            ),
                        )
                        executionResult.toAttachment()?.let(attachments::add)
                        attachments += extractA2uiAttachments(executionResult.formattedJson)
                    }

                    is ExecuteAppFunctionResult.ToolsDiscovered -> {
                        if (toolSearch != null && matchingTool.name == toolSearch.tool.name) {
                            // The provider's tool search keeps the loaded functions callable for the
                            // rest of the conversation, so the declared tools don't change.
                            results.add(
                                ToolOutput(
                                    functionId = toolCall.functionId,
                                    callId = toolCall.callId,
                                    result = executionResult.formattedJson,
                                    loadedTools = executionResult.tools,
                                ),
                            )
                        } else {
                            results.add(
                                ToolOutput(
                                    functionId = toolCall.functionId,
                                    callId = toolCall.callId,
                                    result = executionResult.formattedJson,
                                ),
                            )
                            discoveredTools.addAll(executionResult.tools)
                            val newTools =
                                executionResult.tools.filter { tool ->
                                    activeTools.none { it.name == tool.name }
                                }
                            activeTools.addAll(newTools)
                        }
                    }

                    is ExecuteAppFunctionResult.PendingIntentAction -> {
                        return ExecuteToolCallsResult.PendingIntentAction(
                            pendingIntentId = UUID.randomUUID().toString(),
                            pendingIntent = executionResult.pendingIntent,
                        )
                    }

                    is ExecuteAppFunctionResult.Error -> {
                        val exception = executionResult.exception
                        if (exception is CancellationException) {
                            throw exception
                        }
                        val appFunctionException =
                            AppFunctionExceptionFormatter.getAppFunctionException(exception)
                        if (appFunctionException != null) {
                            results.add(
                                ToolOutput(
                                    functionId = toolCall.functionId,
                                    callId = toolCall.callId,
                                    result =
                                        AppFunctionExceptionFormatter.format(
                                            appFunctionException,
                                            toolCall.functionId,
                                        ),
                                ),
                            )
                        } else {
                            val errorMessage =
                                "Tool execution failed for ${toolCall.functionId}: ${exception.message}"
                            Log.e(TAG, errorMessage, exception)
                            completeMessageWithError(
                                message.messageId,
                                message.threadId,
                                errorMessage,
                            )
                            return ExecuteToolCallsResult.Error
                        }
                    }
                }
            }
            if (!invokedAppFunction) {
                toolDiscoveryStatus(exploredApps, discoveredTools)?.let { _status.value = it }
            }
            // The reply shows only the images of the latest turn that produced any, not the
            // intermediate ones of an iterative flow (e.g. generate → inspect → generate again).
            if (attachments.isNotEmpty()) {
                capturedAttachments.clear()
                capturedAttachments += attachments
            }
            return ExecuteToolCallsResult.Success(results)
        }

        /**
         * Summarizes the tool discovery calls of one model turn into a status. Loading functions
         * (L2) takes precedence over exploring apps (L1) when both happen in the same turn.
         */
        private fun toolDiscoveryStatus(
            exploredApps: List<String>,
            discoveredTools: List<AppFunctionMetadata>,
        ): AgentStatus? {
            if (discoveredTools.isNotEmpty()) {
                return AgentStatus.PlanningWithFunctions(
                    packageNames = discoveredTools.map { it.packageName }.distinct(),
                    functionNames = discoveredTools.map { it.id.toShortFunctionName() }.distinct(),
                )
            }
            return exploredApps.distinct().takeIf { it.isNotEmpty() }?.let {
                AgentStatus.ExploringApps(it)
            }
        }

        /** A recoverable result for a call to a function that is not declared in this turn. */
        private fun unavailableFunctionResult(
            name: String,
            toolSearch: ToolSearch?,
            toolDisclosure: ToolDisclosure,
        ): String {
            val hint =
                when {
                    toolSearch != null ->
                        " Call ${AgentInternalTools.EXPAND_APP}(package_name) to load the functions of its app " +
                            "before calling it."
                    toolDisclosure == ToolDisclosure.DISCOVERY_TOOLS ->
                        " Call ${AgentInternalTools.EXPAND_TOOL_DESCRIPTION} and then " +
                            "${AgentInternalTools.EXPAND_FUNCTION_DECLARATIONS}(package_name, " +
                            "function_ids) to load it before calling it."
                    else -> " Only call the functions declared in this request."
                }
            return buildJsonObject {
                put("error", "Function '$name' is not loaded.$hint")
            }.toString()
        }

        private fun AppFunctionMetadata.isToolDiscoveryTool(): Boolean = AgentInternalTools.isToolDiscoveryTool(this)

        /** How a message discloses the app functions to the model. */
        private enum class ToolDisclosure {
            /** Every function is declared in full. */
            NONE,

            /** The provider's tool search lets the model load an app's functions with expand_app. */
            TOOL_SEARCH,

            /** The discovery tools let the model load app functions for the rest of the message. */
            DISCOVERY_TOOLS,
        }

        private suspend fun completeMessageWithError(
            messageId: String,
            threadId: String,
            reason: String,
        ) {
            updateMessageUseCase(
                messageId,
                UpdateMessageParams(status = MessageProcessingStatus.PROCESSED),
            )
            sendMessageUseCase(
                threadId = threadId,
                role = MessageRole.ASSISTANT,
                textContent = reason,
                processingStatus = MessageProcessingStatus.FAILED,
            )
        }

        /** Tells the model which returned images it doesn't get, so it doesn't assume it sees them. */
        private fun List<SkippedResultImage>.toNotes(): String =
            joinToString(separator = "") { skipped ->
                "\nImage ${skipped.uri ?: "in the result"} was not attached because ${skipped.reason}."
            }

        /** Extracts the A2UI payloads of an `AppFunctionResourceContainer` result's `resources`. */
        private fun extractA2uiAttachments(jsonString: String): List<MessageAttachment> =
            runCatching {
                Json.parseToJsonElement(jsonString).jsonObject["resources"]?.jsonArray.orEmpty()
                    .map { it.jsonObject }
                    .filter { it["mimeType"]?.jsonPrimitive?.contentOrNull == A2UI_MIME_TYPE }
                    .mapNotNull { it["content"]?.jsonPrimitive?.contentOrNull }
                    .map { MessageAttachment(uri = "", mimeType = A2UI_MIME_TYPE, content = it) }
            }.getOrDefault(emptyList())

        private companion object {
            const val TAG = "AgentOrchestrator"
        }
    }
