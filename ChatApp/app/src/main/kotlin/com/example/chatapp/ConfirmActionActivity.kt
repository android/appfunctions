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
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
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
        val id = intent.getStringExtra(PendingConfirmationRepository.EXTRA_REQUEST_ID)
        val record = id?.let { pendingConfirmationRepository.get(it) }
        if (callingApp == null) {
            Log.w(TAG, "Refusing confirmation: calling package or app label could not be resolved.")
            if (id != null && record?.status == PendingConfirmationRepository.Status.PENDING) {
                // Consume the burned FLAG_ONE_SHOT request so it does not remain pending.
                pendingConfirmationRepository.consume(id)
            }
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        if (id == null || record == null || record.status != PendingConfirmationRepository.Status.PENDING) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        requestId = id

        setContent {
            ChatAppTheme {
                val iconSizePx = with(LocalDensity.current) { APP_ICON_SIZE.roundToPx() }
                val appIconBitmap =
                    remember(callingApp.icon, iconSizePx) {
                        callingApp.icon.toBitmap(width = iconSizePx, height = iconSizePx).asImageBitmap()
                    }
                ConfirmActionDialog(
                    callerLabel = callingApp.label,
                    callerIcon = appIconBitmap,
                    title = record.title,
                    message = record.message,
                    onConfirm = { complete(approved = true) },
                    onDismiss = { complete(approved = false) },
                )
            }
        }
    }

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

    private fun resolveCallingAppInfo(): CallingAppInfo? {
        val callerPackage = callingPackage ?: return null
        return try {
            val appInfo = packageManager.getApplicationInfo(callerPackage, 0)
            val label = packageManager.getApplicationLabel(appInfo).toString().takeIf { it.isNotBlank() } ?: return null
            val icon = packageManager.getApplicationIcon(appInfo)
            CallingAppInfo(label = label, icon = icon)
        } catch (e: PackageManager.NameNotFoundException) {
            Log.w(TAG, "Failed to resolve calling app info for package: $callerPackage", e)
            null
        }
    }

    private data class CallingAppInfo(
        val label: String,
        val icon: Drawable,
    )

    companion object {
        private const val TAG = "ConfirmActionActivity"
        private val APP_ICON_SIZE = 48.dp
    }
}

@Composable
internal fun ConfirmActionDialog(
    callerLabel: String,
    callerIcon: ImageBitmap?,
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon =
            callerIcon?.let { icon ->
                {
                    Image(
                        bitmap = icon,
                        contentDescription = callerLabel,
                        modifier = Modifier.size(48.dp),
                    )
                }
            },
        title = { Text(text = title) },
        text = { Text(text = stringResource(R.string.confirm_action_request_body, callerLabel, message)) },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(text = stringResource(R.string.confirm_action_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.confirm_action_cancel))
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun ConfirmActionDialogPreview() {
    ChatAppTheme {
        ConfirmActionDialog(
            callerLabel = "Sample Agent",
            callerIcon = null,
            title = "Clear chat history?",
            message = "Permanently delete 3 messages with Alice Smith?",
            onConfirm = {},
            onDismiss = {},
        )
    }
}
