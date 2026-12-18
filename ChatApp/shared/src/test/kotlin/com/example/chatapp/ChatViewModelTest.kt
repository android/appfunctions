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

import androidx.appfunctions.AppFunctionInvalidArgumentException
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
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val recipientsRepository = RecipientsRepository()
    private val messageRepository = FakeMessageRepository()
    private lateinit var viewModel: ChatViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        viewModel = createViewModel()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun updateDraft_updatesDraftTextImmediately() {
        viewModel.updateDraft("Hello")

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Hello")
    }

    @Test
    fun appendDraft_onEmptyDraft_setsTrimmedText() {
        viewModel.appendDraft("  Hello World  ")

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Hello World")
    }

    @Test
    fun appendDraft_onExistingDraft_appendsTextWithSpace() {
        viewModel.updateDraft("Hello")

        val result = viewModel.appendDraft("World")

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Hello World")
        assertThat(result).isEqualTo("Hello World")
    }

    @Test
    fun appendDraft_withTrailingSpaces_trimsTrailingSpacesBeforeAppending() {
        viewModel.updateDraft("Hello   ")

        viewModel.appendDraft("World")

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Hello World")
    }

    @Test
    fun appendDraft_withSurroundingSpaces_doesNotInsertDoubleSpace() {
        viewModel.updateDraft("Hello ")

        viewModel.appendDraft(" World ")

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Hello World")
    }

    @Test
    fun appendDraft_withBlankInput_throwsAndKeepsEmptyDraft() {
        assertThrows(AppFunctionInvalidArgumentException::class.java) { viewModel.appendDraft("   ") }

        assertThat(viewModel.uiState.value.draftText).isEmpty()
    }

    @Test
    fun appendDraft_withBlankInput_onExistingDraft_throwsAndKeepsDraft() {
        viewModel.updateDraft("Hello")

        assertThrows(AppFunctionInvalidArgumentException::class.java) { viewModel.appendDraft("   ") }

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Hello")
    }

    @Test
    fun draft_withoutInitialDraft_startsEmpty() {
        assertThat(viewModel.uiState.value.draftText).isEmpty()
    }

    @Test
    fun draft_withInitialDraftArgument_isSeededFromIt() {
        viewModel = createViewModel(SavedStateHandle(mapOf(ChatViewModel.ARG_INITIAL_DRAFT to "Running late")))

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Running late")
    }

    @Test
    fun draft_isRestoredWhenViewModelIsRecreated() {
        val savedStateHandle = SavedStateHandle()
        viewModel = createViewModel(savedStateHandle)
        viewModel.updateDraft("Typed by the user")

        viewModel = createViewModel(savedStateHandle)

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Typed by the user")
    }

    @Test
    fun draft_restoredDraftWinsOverInitialDraftArgument() {
        val savedStateHandle = SavedStateHandle(mapOf(ChatViewModel.ARG_INITIAL_DRAFT to "Running late"))
        viewModel = createViewModel(savedStateHandle)
        viewModel.updateDraft("Edited by the user")

        viewModel = createViewModel(savedStateHandle)

        assertThat(viewModel.uiState.value.draftText).isEqualTo("Edited by the user")
    }

    @Test
    fun draft_clearedDraftIsNotSeededAgainWhenViewModelIsRecreated() {
        val savedStateHandle = SavedStateHandle(mapOf(ChatViewModel.ARG_INITIAL_DRAFT to "Running late"))
        viewModel = createViewModel(savedStateHandle)
        viewModel.updateDraft("")

        // A recreated ViewModel is given the same saved state, including the navigation argument.
        viewModel = createViewModel(savedStateHandle)

        assertThat(viewModel.uiState.value.draftText).isEmpty()
    }

    @Test
    fun sendDraft_sendsTheDraftAndClearsIt() {
        viewModel.updateDraft("Hello")

        viewModel.sendDraft()

        assertThat(viewModel.uiState.value.draftText).isEmpty()
        assertThat(viewModel.uiState.value.messages.map { it.content }).contains("Hello")
    }

    @Test
    fun sendDraft_clearsTheSavedDraft() {
        val savedStateHandle = SavedStateHandle()
        viewModel = createViewModel(savedStateHandle)
        viewModel.updateDraft("Hello")

        viewModel.sendDraft()

        viewModel = createViewModel(savedStateHandle)
        assertThat(viewModel.uiState.value.draftText).isEmpty()
    }

    private fun createViewModel(savedStateHandle: SavedStateHandle = SavedStateHandle()) =
        ChatViewModel(
            recipientId = "1",
            savedStateHandle = savedStateHandle,
            messageRepository = messageRepository,
            callManager = CallManager(recipientsRepository),
            recipientsRepository = recipientsRepository,
            wallpaperRepository = FakeWallpaperRepository(),
        )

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
