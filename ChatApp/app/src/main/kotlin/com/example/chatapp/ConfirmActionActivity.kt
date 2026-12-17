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

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.example.chatapp.data.PendingConfirmationRepository
import com.example.chatapp.ui.theme.ChatAppTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * App-owned confirmation UI launched via `AppFunctionElicitationRequest.PendingAction`.
 *
 * Because this activity is owned by ChatApp (and not exported), an agent must launch it through
 * the provided `PendingIntent` and cannot inspect or forge the user's decision.
 */
@AndroidEntryPoint
class ConfirmActionActivity : ComponentActivity() {
    @Inject lateinit var pendingConfirmationRepository: PendingConfirmationRepository

    private var requestId: String? = null
    private var resolved: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The PendingAction contract requires the caller to start this activity for result.
        // Refuse to handle confirmation if the calling package or its app info cannot be resolved.
        val callingApp = resolveCallingAppInfo()
        val id = intent.getStringExtra(EXTRA_REQUEST_ID)
        val record = id?.let { pendingConfirmationRepository.get(it) }
        if (callingApp == null || id == null || record == null || record.status != PendingConfirmationRepository.Status.PENDING) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        requestId = id

        setContent {
            ChatAppTheme {
                val appIconBitmap = remember(callingApp.icon) { callingApp.icon.toBitmap().asImageBitmap() }
                AlertDialog(
                    onDismissRequest = { complete(approved = false) },
                    icon = {
                        Image(
                            bitmap = appIconBitmap,
                            contentDescription = callingApp.label,
                            modifier = Modifier.size(48.dp),
                        )
                    },
                    title = { Text(text = record.title) },
                    text = { Text(text = "${callingApp.label} is requesting this action:\n\n${record.message}") },
                    confirmButton = {
                        Button(onClick = { complete(approved = true) }) {
                            Text(text = "Confirm")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { complete(approved = false) }) {
                            Text(text = "Cancel")
                        }
                    },
                )
            }
        }
    }

    private fun resolveCallingAppInfo(): CallingAppInfo? {
        val callerPackage = callingPackage ?: return null
        return try {
            val appInfo = packageManager.getApplicationInfo(callerPackage, 0)
            val label = packageManager.getApplicationLabel(appInfo).toString().takeIf { it.isNotBlank() } ?: return null
            val icon = packageManager.getApplicationIcon(appInfo)
            CallingAppInfo(label = label, icon = icon)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private data class CallingAppInfo(
        val label: String,
        val icon: Drawable,
    )

    override fun onDestroy() {
        if (!resolved && isFinishing) {
            requestId?.let { pendingConfirmationRepository.resolve(it, approved = false) }
        }
        super.onDestroy()
    }

    private fun complete(approved: Boolean) {
        if (resolved) return
        resolved = true
        requestId?.let { pendingConfirmationRepository.resolve(it, approved = approved) }
        setResult(if (approved) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    companion object {
        const val EXTRA_REQUEST_ID = "request_id"
    }
}
