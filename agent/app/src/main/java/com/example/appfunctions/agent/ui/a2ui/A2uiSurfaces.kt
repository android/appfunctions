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
package com.example.appfunctions.agent.ui.a2ui

import androidx.a2ui.model.protocol.A2uiClientErrorMessage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.a2ui.A2uiSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.appfunctions.agent.R
import com.example.appfunctions.agent.ui.theme.AppFunctionsAgentTheme

/**
 * Renders [a2ui], what the A2UI attachments of a message show, which [A2uiSurfacesStateHolder]
 * owns: their surfaces with Material 3, and the errors of the payloads that couldn't be rendered.
 * Takes up no space when there is neither.
 */
@Composable
fun A2uiSurfaces(
    a2ui: MessageA2ui,
    modifier: Modifier = Modifier,
) {
    if (a2ui.isEmpty()) {
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        a2ui.attachmentSurfaces.forEachIndexed { attachment, surfaces ->
            surfaces.forEach { surface ->
                // Surface IDs are only unique within an attachment.
                key(attachment, surface.id) {
                    // The chat is a LazyColumn, and a List in a surface can't be measured with unbounded height.
                    A2uiSurface(surfaceModel = surface, modifier = Modifier.heightIn(max = MAX_SURFACE_HEIGHT))
                }
            }
        }
        if (a2ui.errors.isNotEmpty()) {
            A2uiErrors(errors = a2ui.errors)
        }
    }
}

/** Tells the user that the app returned A2UI that couldn't be rendered, with the [errors] it caused. */
@Composable
fun A2uiErrors(
    errors: List<A2uiClientErrorMessage>,
    modifier: Modifier = Modifier,
) {
    val color = MaterialTheme.colorScheme.onErrorContainer
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(modifier = Modifier.padding(12.dp)) {
            Icon(imageVector = Icons.Filled.Warning, contentDescription = null, tint = color)
            Spacer(modifier = Modifier.width(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.agent_demo_a2ui_errors),
                    color = color,
                    style = MaterialTheme.typography.bodyMedium,
                )
                errors.take(MAX_SHOWN_ERRORS).forEach { error ->
                    Text(text = error.message, color = color, style = MaterialTheme.typography.bodySmall)
                }
                val hiddenErrors = errors.size - MAX_SHOWN_ERRORS
                if (hiddenErrors > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.agent_demo_a2ui_more_errors, hiddenErrors, hiddenErrors),
                        color = color,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun A2uiSurfacesPreview() {
    AppFunctionsAgentTheme {
        // Surfaces are created by an A2uiMessageProcessor, which processes payloads asynchronously.
        A2uiSurfaces(
            a2ui =
                MessageA2ui(
                    errors =
                        (1..5).map { error ->
                            A2uiClientErrorMessage(
                                code = "RUNTIME_ERROR",
                                surfaceId = "contacts",
                                message = "Error $error of the contacts surface.",
                            )
                        },
                ),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun A2uiErrorsPreview() {
    AppFunctionsAgentTheme {
        A2uiErrors(
            errors =
                listOf(
                    A2uiClientErrorMessage(
                        code = "RUNTIME_ERROR",
                        surfaceId = "contacts",
                        message = "Catalog with ID 'https://example.com/catalog.json' not found.",
                    ),
                ),
        )
    }
}

/** A large value to cap the height of lazy lists in a surface, without cutting off other content. */
private val MAX_SURFACE_HEIGHT = 4_000.dp

/** The number of errors shown in full; the others are counted. */
private const val MAX_SHOWN_ERRORS = 3
