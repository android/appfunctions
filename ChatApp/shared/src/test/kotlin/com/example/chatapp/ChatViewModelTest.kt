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

import androidx.lifecycle.SavedStateHandle
import com.example.chatapp.data.CallManager
import com.example.chatapp.data.DisplayMessage
import com.example.chatapp.data.MessageRepository
import com.example.chatapp.data.RecipientsRepository
import com.example.chatapp.data.WallpaperRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.InputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var savedStateHandle: SavedStateHandle
    private lateinit var viewModel: ChatViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        savedStateHandle = SavedStateHandle()
        val recipientsRepository = RecipientsRepository()
        val callManager = CallManager(recipientsRepository)
        val messageRepository = FakeMessageRepository()
        val wallpaperRepository = FakeWallpaperRepository()

        viewModel =
            ChatViewModel(
                recipientId = "1",
                savedStateHandle = savedStateHandle,
                messageRepository = messageRepository,
                callManager = callManager,
                recipientsRepository = recipientsRepository,
                wallpaperRepository = wallpaperRepository,
            )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun updateDraft_updatesDraftText() {
        viewModel.updateDraft("Hello")

        assertThat(savedStateHandle.get<String>("key_draft_text")).isEqualTo("Hello")
    }

    @Test
    fun appendDraft_onEmptyDraft_setsTrimmedText() {
        viewModel.appendDraft("  Hello World  ")

        assertThat(savedStateHandle.get<String>("key_draft_text")).isEqualTo("Hello World")
    }

    @Test
    fun appendDraft_onExistingDraft_appendsTextWithSpace() {
        savedStateHandle["key_draft_text"] = "Hello"

        viewModel.appendDraft("World")

        assertThat(savedStateHandle.get<String>("key_draft_text")).isEqualTo("Hello World")
    }

    @Test
    fun appendDraft_withTrailingSpaces_trimsTrailingSpacesBeforeAppending() {
        savedStateHandle["key_draft_text"] = "Hello   "

        viewModel.appendDraft("World")

        assertThat(savedStateHandle.get<String>("key_draft_text")).isEqualTo("Hello World")
    }

    @Test
    fun appendDraft_withBlankInput_onEmptyDraft_remainsEmpty() {
        viewModel.appendDraft("   ")

        assertThat(savedStateHandle.get<String>("key_draft_text")).isEqualTo("")
    }

    private class FakeMessageRepository : MessageRepository {
        private val messages = MutableStateFlow<Map<String, List<DisplayMessage>>>(emptyMap())

        override fun getMessages(recipientId: String): Flow<List<DisplayMessage>> = messages.map { it[recipientId] ?: emptyList() }

        override fun saveMessage(
            recipientId: String,
            message: DisplayMessage,
        ) {
            messages.update { current ->
                val list = current[recipientId].orEmpty() + message
                current + (recipientId to list)
            }
        }

        override suspend fun sendToBot(text: String): String = "Bot response"

        override suspend fun send(
            text: String,
            recipientIds: List<String>,
            imageUris: List<String>?,
        ): String = "Sent"
    }

    private class FakeWallpaperRepository : WallpaperRepository {
        private val wallpapers = MutableStateFlow<Map<String, String?>>(emptyMap())

        override fun getWallpaper(chatId: String): Flow<String?> = wallpapers.map { it[chatId] }

        override suspend fun setWallpaper(
            chatId: String,
            inputStream: InputStream,
        ): Boolean = true
    }
}
