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
package com.example.chatapp.data

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks one-time user confirmations for app-facilitated (`PendingAction`) elicitations.
 *
 * Because Jetpack's sealed `requestState` protects confidentiality, integrity, and TTL but does
 * not prevent a caller from replaying the same state while valid, single-use confirmation records
 * are stored here and atomically consumed when the follow-up AppFunction call runs.
 */
@Singleton
class PendingConfirmationRepository internal constructor(
    private val clockMillis: () -> Long,
    private val ttlMillis: Long,
) {
    @Inject
    constructor() : this(
        clockMillis = { System.currentTimeMillis() },
        ttlMillis = DEFAULT_TTL_MILLIS,
    )

    enum class Status {
        PENDING,
        APPROVED,
        REJECTED,
    }

    data class ConfirmationRecord(
        val requestId: String,
        val title: String,
        val message: String,
        val status: Status = Status.PENDING,
        val createdAtMillis: Long = 0L,
    )

    private val records = ConcurrentHashMap<String, ConfirmationRecord>()

    /** Creates a new [Status.PENDING] confirmation record and returns its unique [requestId]. */
    fun create(
        title: String,
        message: String,
    ): String {
        val now = clockMillis()
        pruneExpired(now)
        val requestId = UUID.randomUUID().toString()
        records[requestId] =
            ConfirmationRecord(
                requestId = requestId,
                title = title,
                message = message,
                status = Status.PENDING,
                createdAtMillis = now,
            )
        return requestId
    }

    /** Returns the current [ConfirmationRecord] for [requestId], or null if unknown/expired/consumed. */
    fun get(requestId: String): ConfirmationRecord? {
        val now = clockMillis()
        pruneExpired(now)
        return records[requestId]
    }

    /**
     * Transitions a [Status.PENDING] confirmation to [Status.APPROVED] or [Status.REJECTED].
     *
     * @return true only if the record existed, was not expired, and transitioned from [Status.PENDING].
     */
    fun resolve(
        requestId: String,
        approved: Boolean,
    ): Boolean {
        val now = clockMillis()
        pruneExpired(now)
        var transitioned = false
        records.computeIfPresent(requestId) { _, record ->
            if (record.status == Status.PENDING) {
                transitioned = true
                record.copy(status = if (approved) Status.APPROVED else Status.REJECTED)
            } else {
                record
            }
        }
        return transitioned
    }

    /**
     * Atomically removes and returns the [ConfirmationRecord] for [requestId].
     *
     * Removing on read enforces single-use semantics so replaying the same sealed
     * `requestState` in another AppFunction call will not succeed.
     */
    fun consume(requestId: String): ConfirmationRecord? {
        val now = clockMillis()
        val record = records.remove(requestId) ?: return null
        return if (now - record.createdAtMillis > ttlMillis) null else record
    }

    private fun pruneExpired(nowMillis: Long) {
        records.entries.removeIf { (_, record) -> nowMillis - record.createdAtMillis > ttlMillis }
    }

    companion object {
        const val EXTRA_REQUEST_ID = "request_id"
        private const val DEFAULT_TTL_MILLIS = 10 * 60 * 1000L
    }
}
