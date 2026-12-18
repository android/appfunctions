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
package com.example.chatapp

import android.net.Uri
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chatapp.appfunctions.Recipient
import com.example.chatapp.data.CallManager
import com.example.chatapp.data.DisplayMessage
import com.example.chatapp.data.MessageRepository
import com.example.chatapp.data.RecipientsRepository
import com.example.chatapp.data.WallpaperRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Represents the current state of the bot's response generation process.
 */
sealed interface BotMessageState {
    /**
     * Represents the idle state where the bot is ready to receive a new message
     * or has finished processing the previous one.
     */
    data object WaitingForMessage : BotMessageState

    /**
     * State indicating the bot is actively generating a response to the user's message.
     */
    data object Generating : BotMessageState

    /**
     * Represents an error state encountered while communicating with the bot.
     *
     * @property errorMessage A descriptive message detailing the nature of the failure.
     */
    data class Error(val errorMessage: String) : BotMessageState
}

/**
 * Represents the UI state for the chatbot screen.
 */
data class ChatbotUiState(
    /** The list of messages to be displayed in the chat history. */
    val messages: List<DisplayMessage> = listOf(),
    /** The current state of the bot's response generation. */
    val botMessageState: BotMessageState = BotMessageState.WaitingForMessage,
    /** Optional path to a custom wallpaper image for this chat. */
    val wallpaperPath: String? = null,
    /** The active draft message text in the input bar. */
    val draftText: String = "",
)

@HiltViewModel(assistedFactory = ChatViewModel.Factory::class)
class ChatViewModel
    @AssistedInject
    constructor(
        @Assisted private val recipientId: String,
        private val savedStateHandle: SavedStateHandle,
        private val messageRepository: MessageRepository,
        private val callManager: CallManager,
        private val recipientsRepository: RecipientsRepository,
        private val wallpaperRepository: WallpaperRepository,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(recipientId: String): ChatViewModel
        }

        val recipient: Recipient =
            recipientsRepository.getRecipientById(recipientId)
                ?: recipientsRepository.getGroupById(recipientId)?.let {
                    Recipient(it.id, it.name, "")
                }
                ?: if (recipientId == "bot") {
                    Recipient("bot", "Assistant", "bot@example.com")
                } else {
                    Recipient(recipientId, recipientId, "")
                }

        // The draft is edited synchronously in the UI state, because it drives the text field, and
        // mirrored into the SavedStateHandle so that it survives configuration changes and process death.
        private val _uiState = MutableStateFlow(ChatbotUiState(draftText = restoreOrSeedDraft()))
        val uiState: StateFlow<ChatbotUiState> = _uiState.asStateFlow()

        val activeCall: StateFlow<Recipient?> = callManager.activeCall

        init {
            viewModelScope.launch {
                messageRepository.getMessages(recipientId).collect { msgs ->
                    _uiState.update { it.copy(messages = msgs) }
                }
            }
            viewModelScope.launch {
                wallpaperRepository.getWallpaper(recipientId).collect { path ->
                    _uiState.update { it.copy(wallpaperPath = path) }
                }
            }
        }

        /**
         * Returns the saved draft, or seeds it from the deep link's `draft` navigation argument.
         *
         * Once the draft key exists, even when it holds an empty string, it is never seeded again, so a
         * draft that the user cleared or sent does not come back after the screen is recreated.
         */
        private fun restoreOrSeedDraft(): String =
            savedStateHandle.get<String>(KEY_DRAFT_TEXT)
                ?: savedStateHandle.get<String>(ARG_INITIAL_DRAFT).orEmpty().also {
                    savedStateHandle[KEY_DRAFT_TEXT] = it
                }

        /** Replaces the draft message with [text]. The draft survives configuration changes and process death. */
        fun updateDraft(text: String) {
            _uiState.update { it.copy(draftText = text) }
            savedStateHandle[KEY_DRAFT_TEXT] = text
        }

        /**
         * Appends [text] to the draft message, separated from the existing draft by a single space.
         * The message is not sent.
         *
         * @return The resulting draft message.
         * @throws AppFunctionInvalidArgumentException If [text] is empty or blank.
         */
        fun appendDraft(text: String): String {
            if (text.isBlank()) {
                throw AppFunctionInvalidArgumentException("Draft text cannot be empty or blank")
            }
            val currentDraft = _uiState.value.draftText.trimEnd()
            val trimmedText = text.trim()
            val newDraft = if (currentDraft.isEmpty()) trimmedText else "$currentDraft $trimmedText"
            updateDraft(newDraft)
            return newDraft
        }

        /** Sends the current draft message with the optional [images], then clears the draft. */
        fun sendDraft(images: List<Uri> = emptyList()) {
            val draft = _uiState.value.draftText
            updateDraft("")
            sendMessage(draft, images)
        }

        fun startCall() {
            callManager.startCall(recipientId)
        }

        fun endCall() {
            val activeRecipient = callManager.activeCall.value
            callManager.endCall()

            if (activeRecipient != null) {
                val callLogMessage =
                    DisplayMessage(
                        content = "📞 Call ended",
                        sentAt = System.currentTimeMillis(),
                        isInbound = false,
                        senderName = "Me",
                    )
                messageRepository.saveMessage(activeRecipient.id, callLogMessage)
            }
        }

        fun sendMessage(
            message: String,
            images: List<Uri> = emptyList(),
        ) {
            viewModelScope.launch {
                try {
                    _uiState.update { it.copy(botMessageState = BotMessageState.Generating) }

                    val userMessage =
                        DisplayMessage(
                            content = message,
                            sentAt = System.currentTimeMillis(),
                            senderName = "Me",
                            images = images,
                        )
                    messageRepository.saveMessage(recipientId, userMessage)

                    val response = messageRepository.sendToBot(message)
                    val senderName =
                        if (recipientId.startsWith("g")) {
                            recipientsRepository.getGroupById(recipientId)?.recipients?.randomOrNull()?.name ?: recipient.name
                        } else {
                            recipient.name
                        }
                    val botMessage =
                        DisplayMessage(
                            content = response.trim(),
                            sentAt = System.currentTimeMillis(),
                            isInbound = true,
                            senderName = senderName,
                        )
                    messageRepository.saveMessage(recipientId, botMessage)

                    _uiState.update { it.copy(botMessageState = BotMessageState.WaitingForMessage) }
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            botMessageState =
                                BotMessageState.Error(
                                    e.localizedMessage ?: "Something went wrong, try again",
                                ),
                        )
                    }
                }
            }
        }

        fun dismissError() {
            _uiState.update {
                it.copy(botMessageState = BotMessageState.WaitingForMessage)
            }
        }

        companion object {
            private const val KEY_DRAFT_TEXT = "key_draft_text"

            /**
             * The `draft` navigation argument of the `chat/{recipientId}?draft={draft}` route, which
             * Navigation adds to the [SavedStateHandle]. It prefills the message input.
             */
            const val ARG_INITIAL_DRAFT = "draft"
        }
    }
