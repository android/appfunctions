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

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PendingConfirmationRepositoryTest {
    @Test
    fun resolve_transitionsPendingOnceAndReturnsFalseOnSubsequentCalls() {
        val repository = PendingConfirmationRepository(clockMillis = { 1000L }, ttlMillis = 60_000L)
        val id = repository.create(title = "Confirm", message = "Delete messages?")

        assertThat(repository.resolve(id, approved = true)).isTrue()
        assertThat(repository.get(id)?.status).isEqualTo(PendingConfirmationRepository.Status.APPROVED)

        // Subsequent resolve calls must not transition or report success.
        assertThat(repository.resolve(id, approved = false)).isFalse()
        assertThat(repository.resolve(id, approved = true)).isFalse()
        assertThat(repository.get(id)?.status).isEqualTo(PendingConfirmationRepository.Status.APPROVED)
    }

    @Test
    fun resolve_unknownId_returnsFalse() {
        val repository = PendingConfirmationRepository(clockMillis = { 1000L }, ttlMillis = 60_000L)

        assertThat(repository.resolve("missing", approved = true)).isFalse()
    }

    @Test
    fun consume_removesRecordEnforcingSingleUse() {
        val repository = PendingConfirmationRepository(clockMillis = { 1000L }, ttlMillis = 60_000L)
        val id = repository.create(title = "Confirm", message = "Delete messages?")
        repository.resolve(id, approved = true)

        val first = repository.consume(id)
        assertThat(first?.status).isEqualTo(PendingConfirmationRepository.Status.APPROVED)
        assertThat(repository.consume(id)).isNull()
        assertThat(repository.get(id)).isNull()
    }

    @Test
    fun expiredRecords_areEvictedOnGetResolveAndConsume() {
        var now = 1_000L
        val repository = PendingConfirmationRepository(clockMillis = { now }, ttlMillis = 5_000L)
        val id = repository.create(title = "Confirm", message = "Delete messages?")

        now = 7_000L
        assertThat(repository.get(id)).isNull()
        assertThat(repository.resolve(id, approved = true)).isFalse()
        assertThat(repository.consume(id)).isNull()
    }
}
