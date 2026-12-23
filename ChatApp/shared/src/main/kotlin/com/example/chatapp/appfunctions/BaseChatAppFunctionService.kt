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
package com.example.chatapp.appfunctions

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionAppUnknownException
import androidx.appfunctions.AppFunctionCancelledException
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionDeniedException
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionElicitationRequest
import androidx.appfunctions.AppFunctionElicitationResponse
import androidx.appfunctions.AppFunctionInputRequiredException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionNotSupportedException
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import androidx.appfunctions.AppFunctionStringValueConstraint
import androidx.appfunctions.AppFunctionTextResource
import androidx.appfunctions.ExecuteAppFunctionRequest
import androidx.appfunctions.ExperimentalAppFunctionsApi
import androidx.appfunctions.metadata.AppFunctionStringTypeMetadata
import com.example.chatapp.data.CallManager
import com.example.chatapp.data.DisplayMessage
import com.example.chatapp.data.MessageRepository
import com.example.chatapp.data.PendingConfirmationRepository
import com.example.chatapp.data.RecipientsRepository
import com.example.chatapp.data.WallpaperRepository
import com.example.chatapp.shared.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

/**
 * Service entry point for chat-related AppFunctions such as searching contacts, sending messages, and making calls.
 */
@RequiresApi(36)
@AndroidEntryPoint
@AppFunctionServiceEntryPoint(
    serviceName = "ChatAppFunctionService",
    appFunctionXmlFileName = "chat_app_function_service",
)
abstract class BaseChatAppFunctionService : AppFunctionService() {
    @Inject lateinit var messageRepository: MessageRepository

    @Inject lateinit var recipientsRepository: RecipientsRepository

    @Inject lateinit var callManager: CallManager

    @Inject lateinit var wallpaperRepository: WallpaperRepository

    @Inject lateinit var pendingConfirmationRepository: PendingConfirmationRepository

    /**
     * Search for message recipients or chat groups by name or email.
     *
     * @param query Search string for contact name, email, or group name. Throws [AppFunctionInvalidArgumentException] if empty.
     * @param contactType Filter results by entity type. Accepts "INDIVIDUAL", "GROUP", or "ANY".
     * @return List of [ContactSearchResult] objects matching the query.
     * @throws AppFunctionInvalidArgumentException If query is empty or blank, an invalid contactType is provided, or if no matching contact or group is found. If thrown, suggest the user clarify the recipient or group name.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun searchContacts(
        query: String,
        @AppFunctionStringValueConstraint(enumValues = ["INDIVIDUAL", "GROUP", "ANY"])
        contactType: String,
    ): List<ContactSearchResult> {
        if (query.isBlank()) {
            throw AppFunctionInvalidArgumentException("Query cannot be empty")
        }
        val recipients =
            when (contactType) {
                "INDIVIDUAL" -> {
                    recipientsRepository.searchRecipients(query, 3)
                }
                "GROUP" -> {
                    recipientsRepository.searchGroups(query, 3).map {
                        ContactSearchResult(
                            contactDisplayName = it.name,
                            contactType = "GROUP",
                            endpointValue = it.id,
                            endpointDisplayName = it.name,
                        )
                    }
                }
                "ANY" -> {
                    recipientsRepository.searchAny(query, maxCount = 3)
                }
                else -> {
                    throw AppFunctionInvalidArgumentException(
                        "Invalid contactType: $contactType. Must be INDIVIDUAL, GROUP, or ANY.",
                    )
                }
            }

        if (recipients.isEmpty()) {
            throw AppFunctionInvalidArgumentException(
                "$contactType with name $query not found. Ask the user to clarify the name",
            )
        }
        return recipients
    }

    /**
     * List all contacts and chat groups.
     * Use this when the user wants to see, browse or list their contacts or groups.
     * Pass the endpointValue of a result to "sendMessage", or to "makeCall" for an individual contact.
     *
     * @return A [ContactList] with all contacts and groups, and a visual list of them.
     */
    @OptIn(ExperimentalAppFunctionsApi::class)
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun listContacts(): ContactList {
        val recipients = recipientsRepository.getAllRecipients()
        val groups = recipientsRepository.getAllGroups()
        val contacts =
            recipients.map {
                ContactSearchResult(
                    contactDisplayName = it.name,
                    contactType = "INDIVIDUAL",
                    endpointValue = it.id,
                    endpointDisplayName = it.email,
                )
            } +
                groups.map {
                    ContactSearchResult(
                        contactDisplayName = it.name,
                        contactType = "GROUP",
                        endpointValue = it.id,
                        endpointDisplayName = it.name,
                    )
                }

        // The same contacts as an A2UI Basic Catalog surface, so agents that render A2UI can show them
        // alongside the data above.
        return ContactList(
            contacts = contacts,
            resources =
                listOf(
                    AppFunctionTextResource(
                        mimeType = "application/a2ui+json",
                        content = buildContactListA2ui(resources, recipients, groups),
                    ),
                ),
        )
    }

    /**
     * Fetch details for sending a message before execution.
     *
     * @param endpointValue The unique identifier for the recipient or group obtained from searchContacts.
     * @param messageBody The text content of the message to send. Cannot be empty or blank.
     * @param imageUris Optional list of image URIs to attach to the message.
     * @return A [ConfirmationPreview] object containing confirmation details.
     * @throws AppFunctionInvalidArgumentException If messageBody is empty or blank. If thrown, ask the user to provide the message content to send.
     * @throws AppFunctionElementNotFoundException If no contact or group matches endpointValue. If thrown, call "searchContacts" to find the correct ID.
     */
    @OptIn(ExperimentalAppFunctionsApi::class)
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun fetchSendMessageDetails(
        endpointValue: String,
        messageBody: String,
        imageUris: List<Uri>? = null,
    ): ConfirmationPreview {
        if (messageBody.isBlank()) {
            throw AppFunctionInvalidArgumentException("Message body cannot be empty")
        }
        val displayName =
            recipientsRepository.getRecipientById(endpointValue)?.name
                ?: recipientsRepository.getGroupById(endpointValue)?.name
                ?: throw AppFunctionElementNotFoundException(
                    "No contact or group found for endpointValue: $endpointValue",
                )

        val surfaceId = "surface_$endpointValue"
        val catalogId =
            "https://developers.google.com/connected-apps/a2ui/v0_9/comms_catalog_preview.json"

        val createSurface =
            JSONObject().apply {
                put("version", "v0.9")
                put(
                    "createSurface",
                    JSONObject().apply {
                        put("surfaceId", surfaceId)
                        put("catalogId", catalogId)
                    },
                )
            }

        val confirmationComponent =
            JSONObject().apply {
                put("component", "MessageConfirmationComponent")
                put("id", "root")
                put("contactDisplayName", displayName)
                put("endpointDisplayName", "ChatApp")
                put("messageBody", messageBody)
                put("editMessageUri", buildEditMessageUri(endpointValue, messageBody))
            }

        val updateComponents =
            JSONObject().apply {
                put("version", "v0.9")
                put(
                    "updateComponents",
                    JSONObject().apply {
                        put("surfaceId", surfaceId)
                        put("components", JSONArray().put(confirmationComponent).toString())
                    },
                )
            }

        val a2uiJsonPayload =
            JSONArray().apply {
                put(createSurface)
                put(updateComponents)
            }.toString()

        val a2uiResource =
            AppFunctionTextResource(
                mimeType = "application/a2ui+json",
                content = a2uiJsonPayload,
            )

        return ConfirmationPreview(resources = listOf(a2uiResource))
    }

    /**
     * Send a text message with optional image attachments to an individual contact or group.
     *
     * @param endpointValue The unique identifier for the recipient or group obtained from searchContacts.
     * @param messageBody The text content of the message to send. Cannot be empty or blank.
     * @param imageUris Optional list of image URIs to attach to the message.
     * @return A human-readable message indicating the error or confirmation.
     * @throws AppFunctionInvalidArgumentException If messageBody is empty or blank. If thrown, ask the user to provide the message content to send.
     * @throws AppFunctionElementNotFoundException If no contact or group matches endpointValue. If thrown, call "searchContacts" to find the correct ID.
     * @throws AppFunctionAppUnknownException If sending fails due to a repository error. If thrown, suggest the user retry later.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun sendMessage(
        endpointValue: String,
        messageBody: String,
        imageUris: List<Uri>? = null,
    ): String {
        if (messageBody.isBlank()) {
            throw AppFunctionInvalidArgumentException("Message body cannot be empty")
        }
        val displayName =
            recipientsRepository.getRecipientById(endpointValue)?.name
                ?: recipientsRepository.getGroupById(endpointValue)?.name
                ?: throw AppFunctionElementNotFoundException(
                    "No contact or group found for endpointValue: $endpointValue",
                )

        try {
            messageRepository.send(
                text = messageBody,
                recipientIds = listOf(endpointValue),
                imageUris = imageUris?.map { it.toString() },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AppFunctionAppUnknownException("Failed to send message: ${e.message}")
        }

        return "Message sent to: $displayName."
    }

    /**
     * Create a new chat group with the specified name and members.
     * Pass contact names or email addresses directly in [memberNames] without calling "searchContacts" first.
     *
     * @param groupName The display name for the new chat group. Cannot be empty or blank.
     * @param memberNames List of contact names or email addresses to add to the group. Cannot be empty.
     * @return The newly created [ChatGroup].
     * @throws AppFunctionInvalidArgumentException If groupName is blank, memberNames is empty, or any member name is blank.
     * @throws AppFunctionElementNotFoundException If any name in memberNames does not match an existing contact.
     */
    @OptIn(ExperimentalAppFunctionsApi::class)
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun createGroup(
        request: ExecuteAppFunctionRequest,
        groupName: String,
        memberNames: List<String>,
    ): ChatGroup {
        if (groupName.isBlank()) {
            throw AppFunctionInvalidArgumentException("Group name cannot be empty")
        }
        if (memberNames.isEmpty() || memberNames.any { it.isBlank() }) {
            throw AppFunctionInvalidArgumentException("Member names cannot be empty")
        }

        val state = request.requestState
        if (state != null) {
            val resolvedIds =
                state.getStringArray(STATE_KEY_RESOLVED_IDS)?.toMutableList() ?: mutableListOf()
            val ambiguousQueries =
                state.getStringArray(STATE_KEY_AMBIGUOUS_QUERIES)?.toList() ?: emptyList()

            ambiguousQueries.forEachIndexed { index, query ->
                val formResponse =
                    request.inputResponses[disambiguateMemberKey(index)]
                        as? AppFunctionElicitationResponse.FormData
                        ?: throw AppFunctionInvalidArgumentException(
                            "Missing contact selection for \"$query\".",
                        )
                val selectedOption =
                    formResponse.data.getString(
                        AppFunctionElicitationResponse.FormData.PROPERTY_ELICITATION_VALUE,
                    )
                val candidates = recipientsRepository.findRecipientsByQuery(query)
                val matched =
                    candidates.singleOrNull { formatContactOption(it) == selectedOption }
                        ?: throw AppFunctionInvalidArgumentException(
                            "Invalid contact selection \"$selectedOption\" for \"$query\".",
                        )
                resolvedIds.add(matched.id)
            }

            return recipientsRepository.createGroup(
                name = groupName.trim(),
                recipientIds = resolvedIds.distinct(),
            )
        }

        val resolvedIds = mutableListOf<String>()
        val ambiguous = mutableListOf<Pair<String, List<Recipient>>>()
        for (query in memberNames) {
            val matches = recipientsRepository.findRecipientsByQuery(query)
            when {
                matches.isEmpty() -> {
                    throw AppFunctionElementNotFoundException("No contact found matching: $query")
                }
                matches.size == 1 -> {
                    resolvedIds.add(matches.single().id)
                }
                else -> {
                    ambiguous.add(query to matches)
                }
            }
        }

        if (ambiguous.isEmpty()) {
            return recipientsRepository.createGroup(
                name = groupName.trim(),
                recipientIds = resolvedIds.distinct(),
            )
        }

        val inputRequests =
            ambiguous.mapIndexed { index, (query, matches) ->
                disambiguateMemberKey(index) to
                    AppFunctionElicitationRequest.Form(
                        instruction = "Multiple contacts match \"$query\". Choose which contact to add to \"$groupName\".",
                        responseDataTypeMetadata =
                            AppFunctionStringTypeMetadata(
                                isNullable = false,
                                description = "Selected contact.",
                                enumValues = matches.map { formatContactOption(it) }.toSet(),
                            ),
                    )
            }.toMap()

        val elicitationState =
            PersistableBundle().apply {
                putStringArray(STATE_KEY_RESOLVED_IDS, resolvedIds.toTypedArray())
                putStringArray(
                    STATE_KEY_AMBIGUOUS_QUERIES,
                    ambiguous.map { it.first }.toTypedArray(),
                )
            }

        throw AppFunctionInputRequiredException(
            inputRequests = inputRequests,
            errorMessage = "Multiple contacts match one or more member names. Please select the intended contact(s).",
            requestState = elicitationState,
        )
    }

    /**
     * Permanently clear messages from a conversation with a contact or group.
     * Required workflow: Call "searchContacts" first to obtain a valid endpointValue.
     *
     * @param endpointValue The unique identifier for the recipient or group obtained from searchContacts.
     * @param scope Which messages to clear: "ALL" or "MEDIA_ONLY". Defaults to "ALL".
     * @return A summary of how many messages were cleared.
     * @throws AppFunctionElementNotFoundException If no contact or group matches endpointValue. If thrown, call "searchContacts" to find the correct ID.
     * @throws AppFunctionInvalidArgumentException If scope is not "ALL" or "MEDIA_ONLY".
     */
    @OptIn(ExperimentalAppFunctionsApi::class)
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun clearChatHistory(
        request: ExecuteAppFunctionRequest,
        endpointValue: String,
        @AppFunctionStringValueConstraint(enumValues = [SCOPE_ALL, SCOPE_MEDIA_ONLY])
        scope: String? = null,
    ): String {
        val displayName =
            recipientsRepository.getRecipientById(endpointValue)?.name
                ?: recipientsRepository.getGroupById(endpointValue)?.name
                ?: throw AppFunctionElementNotFoundException(
                    "No contact or group found for endpointValue: $endpointValue",
                )

        val resolvedScope = scope ?: SCOPE_ALL
        if (resolvedScope != SCOPE_ALL && resolvedScope != SCOPE_MEDIA_ONLY) {
            throw AppFunctionInvalidArgumentException(
                "Invalid scope: $resolvedScope. Must be $SCOPE_ALL or $SCOPE_MEDIA_ONLY.",
            )
        }

        val requestId = request.requestState?.getString(STATE_KEY_REQUEST_ID)
        if (requestId != null) {
            val actionResponse = request.inputResponses[ELICITATION_KEY_CONFIRM_CLEAR]
            if (actionResponse !is AppFunctionElicitationResponse.ActionFinished) {
                throw AppFunctionDeniedException("Confirmation action was not completed.")
            }

            // Atomically consume the single-use record to prevent replay while TTL is still valid.
            val record = pendingConfirmationRepository.consume(requestId)
            return when (record?.status) {
                PendingConfirmationRepository.Status.APPROVED -> {
                    val deletedCount =
                        messageRepository.clearMessages(
                            recipientId = endpointValue,
                            mediaOnly = resolvedScope == SCOPE_MEDIA_ONLY,
                        )
                    "Cleared $deletedCount message(s) from $displayName."
                }
                PendingConfirmationRepository.Status.REJECTED -> {
                    throw AppFunctionCancelledException("User cancelled clearing chat history.")
                }
                PendingConfirmationRepository.Status.PENDING,
                null,
                -> {
                    throw AppFunctionDeniedException(
                        "Deletion was not approved in ChatApp or confirmation was already used.",
                    )
                }
            }
        }

        val confirmIntent = Intent().setClassName(this, "com.example.chatapp.ConfirmActionActivity")
        if (packageManager.resolveActivity(confirmIntent, 0) == null) {
            throw AppFunctionNotSupportedException(
                "Clearing chat history confirmation UI is not supported on this form factor.",
            )
        }

        val existingMessages = messageRepository.getMessages(endpointValue).first()
        val matchingCount =
            if (resolvedScope == SCOPE_MEDIA_ONLY) {
                existingMessages.count { it.images.isNotEmpty() }
            } else {
                existingMessages.size
            }
        val confirmMessageRes =
            if (resolvedScope == SCOPE_MEDIA_ONLY) {
                R.plurals.clear_chat_history_message_media
            } else {
                R.plurals.clear_chat_history_message_all
            }
        val displayMessageRes =
            if (resolvedScope == SCOPE_MEDIA_ONLY) {
                R.plurals.clear_chat_history_display_message_media
            } else {
                R.plurals.clear_chat_history_display_message_all
            }
        val newRequestId =
            pendingConfirmationRepository.create(
                title = getString(R.string.clear_chat_history_title),
                message =
                    resources.getQuantityString(
                        confirmMessageRes,
                        matchingCount,
                        matchingCount,
                        displayName,
                    ),
            )

        confirmIntent.putExtra(PendingConfirmationRepository.EXTRA_REQUEST_ID, newRequestId)
        val pendingIntent =
            PendingIntent.getActivity(
                this,
                newRequestId.hashCode(),
                confirmIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
            )

        val actionState =
            PersistableBundle().apply {
                putString(STATE_KEY_REQUEST_ID, newRequestId)
            }

        throw AppFunctionInputRequiredException(
            inputRequests =
                mapOf(
                    ELICITATION_KEY_CONFIRM_CLEAR to
                        AppFunctionElicitationRequest.PendingAction(
                            displayMessage =
                                resources.getQuantityString(
                                    displayMessageRes,
                                    matchingCount,
                                    matchingCount,
                                    displayName,
                                ),
                            pendingIntent = pendingIntent,
                        ),
                ),
            errorMessage = "User confirmation in ChatApp is required before clearing chat history.",
            requestState = actionState,
        )
    }

    /**
     * Initiate a voice call with an individual contact or group.
     *
     * @param endpointValue The unique identifier for the recipient or group obtained from searchContacts.
     * @return A [PendingIntent] that launches the call activity in the application UI.
     * @throws AppFunctionElementNotFoundException If no recipient exists for endpointValue. If thrown, call "searchContacts" to find the correct ID.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun makeCall(endpointValue: String): PendingIntent {
        val recipient =
            recipientsRepository.getRecipientById(endpointValue)
                ?: throw AppFunctionElementNotFoundException(
                    "No recipient exists for endpointValue: $endpointValue",
                )

        callManager.startCall(recipient.id)

        return PendingIntent.getActivity(
            this@BaseChatAppFunctionService,
            0,
            Intent().setClassName(this@BaseChatAppFunctionService, "com.example.chatapp.MainActivity")
                .apply { putExtra("nav_route", "call/${recipient.id}") },
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Updates the wallpaper image for a specific chat conversation.
     *
     * @param chatId The unique identifier for the recipient or chat group.
     * @param wallpaperUri The URI of the image file to set as the chat wallpaper.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun updateChatWallpaper(
        chatId: String,
        wallpaperUri: Uri,
    ): Boolean {
        val resolvedId =
            recipientsRepository.getRecipientById(chatId)?.id
                ?: recipientsRepository.getGroupById(chatId)?.id
                ?: recipientsRepository.searchAny(chatId, maxCount = 1).firstOrNull()?.endpointValue
                ?: chatId
        val inputStream =
            try {
                contentResolver.openInputStream(wallpaperUri)
            } catch (e: Exception) {
                throw AppFunctionInvalidArgumentException("Cannot open wallpaper stream: ${e.message}")
            } ?: throw AppFunctionInvalidArgumentException("Cannot open wallpaper stream")
        return inputStream.use { stream ->
            wallpaperRepository.setWallpaper(resolvedId, stream)
        }
    }

    /**
     * Deletes chat messages matching a text query, optionally for a specific contact or group.
     *
     * @param query The text string to search for and delete. Cannot be empty.
     * @param endpointValue Optional unique identifier of the contact or group to restrict deletion to.
     * @return True if matching messages were deleted, false if no matching messages were found.
     * @throws AppFunctionInvalidArgumentException If the query is blank.
     */
    @AppFunctionDeclaration(isEnabled = false, isDescribedByKDoc = true)
    suspend fun deleteMessage(
        query: String,
        endpointValue: String? = null,
    ): Boolean {
        if (query.isBlank()) {
            throw AppFunctionInvalidArgumentException("Query cannot be empty")
        }
        return messageRepository.deleteMessage(query, endpointValue)
    }

    /**
     * Search for messages containing a query string, optionally filtered by a specific recipient.
     *
     * @param query The text to search for within message bodies. Cannot be empty.
     * @param endpointValue Optional unique identifier of the contact or group to restrict the search to.
     * @return List of [MessagesSearchResult] matching the query.
     * @throws AppFunctionInvalidArgumentException If the query is blank.
     */
    @AppFunctionDeclaration(isEnabled = false, isDescribedByKDoc = true)
    suspend fun searchMessages(
        query: String,
        endpointValue: String? = null,
    ): List<MessagesSearchResult> {
        if (query.isBlank()) {
            throw AppFunctionInvalidArgumentException("Query cannot be empty")
        }
        val targetIds =
            if (endpointValue != null) {
                listOf(endpointValue)
            } else {
                val individuals = recipientsRepository.getAllRecipients().map { it.id }
                val groups = recipientsRepository.getAllGroups().map { it.id }
                individuals + groups
            }

        val results = mutableListOf<MessagesSearchResult>()

        for (id in targetIds) {
            val messages = messageRepository.getMessages(id).first()
            val matchingMessages =
                messages.filter { it.content.contains(query, ignoreCase = true) }
            if (matchingMessages.isNotEmpty()) {
                results.add(
                    MessagesSearchResult(
                        endpointValue = id,
                        messages =
                            matchingMessages.map {
                                val senderDisplayName = getSenderDisplayName(it, id)
                                Message(
                                    messageBody = it.content,
                                    timestamp = it.sentAt,
                                    senderDisplayName = senderDisplayName,
                                )
                            },
                    ),
                )
            }
        }

        return results
    }

    private fun buildEditMessageUri(
        endpointValue: String,
        messageBody: String,
    ): String =
        Uri.Builder()
            .scheme("app")
            .authority("com.example.chatapp")
            .appendPath("chat")
            .appendPath(endpointValue)
            .appendQueryParameter("draft", messageBody)
            .build()
            .toString()

    private fun getSenderDisplayName(
        message: DisplayMessage,
        endpointId: String,
    ): String {
        return message.senderName
            ?: if (message.isInbound) {
                recipientsRepository.getRecipientById(endpointId)?.name
                    ?: recipientsRepository.getGroupById(endpointId)?.name
                    ?: "Other"
            } else {
                "Me"
            }
    }

    private fun formatContactOption(recipient: Recipient): String = "${recipient.name} (${recipient.email})"

    companion object {
        const val FUNCTION_ID_DELETE_MESSAGE =
            "com.example.chatapp.appfunctions.BaseChatAppFunctionService#deleteMessage"
        const val FUNCTION_ID_SEARCH_MESSAGES =
            "com.example.chatapp.appfunctions.BaseChatAppFunctionService#searchMessages"

        val ADVANCED_FUNCTION_IDS =
            setOf(
                FUNCTION_ID_DELETE_MESSAGE,
                FUNCTION_ID_SEARCH_MESSAGES,
            )

        const val ELICITATION_KEY_CONFIRM_CLEAR = "confirm_clear"
        const val ELICITATION_KEY_DISAMBIGUATE_PREFIX = "select_contact_"

        const val SCOPE_ALL = "ALL"
        const val SCOPE_MEDIA_ONLY = "MEDIA_ONLY"

        private const val STATE_KEY_REQUEST_ID = "request_id"
        private const val STATE_KEY_RESOLVED_IDS = "resolved_ids"
        private const val STATE_KEY_AMBIGUOUS_QUERIES = "ambiguous_queries"

        fun disambiguateMemberKey(index: Int): String = "$ELICITATION_KEY_DISAMBIGUATE_PREFIX$index"
    }
}
