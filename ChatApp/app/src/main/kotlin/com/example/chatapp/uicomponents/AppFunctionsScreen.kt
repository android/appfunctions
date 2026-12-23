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
package com.example.chatapp.uicomponents

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.chatapp.AppFunctionInfo
import com.example.chatapp.AppFunctionsViewModel
import com.example.chatapp.R
import com.example.chatapp.ui.theme.ChatAppTheme

/**
 * A screen that displays the list of available app functions and allows toggling their enabled state.
 *
 * @param viewModel The ViewModel that provides the UI state and handles user interactions.
 * @param onBackClick A callback that is invoked when the back button is clicked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppFunctionsScreen(
    viewModel: AppFunctionsViewModel = hiltViewModel(),
    onBackClick: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showAdvancedDialog by rememberSaveable { mutableStateOf(false) }

    if (showAdvancedDialog) {
        AdvancedFeaturesDialog(
            advancedFunctions = uiState.advancedFunctions,
            onToggle = viewModel::toggleFunction,
            onDismiss = { showAdvancedDialog = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_functions_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            )
        },
    ) { innerPadding ->
        if (uiState.functions.isEmpty()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.no_app_functions_found),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = innerPadding,
            ) {
                item {
                    AdvancedFeaturesCard(
                        onClick = { showAdvancedDialog = true },
                    )
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }

                item {
                    Text(
                        text = stringResource(R.string.standard_functions_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(16.dp),
                    )
                }

                items(uiState.baselineFunctions) { function ->
                    AppFunctionItem(
                        id = function.id,
                        isEnabled = function.isEnabled,
                        description = function.description,
                        onToggle = { enabled -> viewModel.toggleFunction(function.id, enabled) },
                    )
                }
            }
        }
    }
}

/**
 * A single item in the app functions list.
 *
 * @param id The unique identifier of the app function.
 * @param isEnabled Whether the app function is currently enabled.
 * @param description A human-readable description of the app function.
 * @param onToggle A callback that is invoked when the enabled state is toggled.
 */
@Composable
fun AppFunctionItem(
    id: String,
    isEnabled: Boolean,
    description: String?,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            val shortName = id.substringAfterLast("#").substringAfterLast(".")
            Text(
                text = shortName,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = description ?: id,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = isEnabled,
            onCheckedChange = onToggle,
        )
    }
}

@Composable
internal fun AdvancedFeaturesCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = onClick,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(16.dp),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.advanced_features_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = stringResource(R.string.advanced_features_subtext),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.open_advanced_features),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
internal fun AdvancedFeaturesDialog(
    advancedFunctions: List<AppFunctionInfo>,
    onToggle: (id: String, enabled: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.advanced_features_title)) },
        text = {
            if (advancedFunctions.isEmpty()) {
                Text(stringResource(R.string.no_advanced_functions))
            } else {
                LazyColumn {
                    items(advancedFunctions, key = { it.id }) { function ->
                        AppFunctionItem(
                            id = function.id,
                            isEnabled = function.isEnabled,
                            description = function.description,
                            onToggle = { enabled -> onToggle(function.id, enabled) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun AdvancedFeaturesCardPreview() {
    ChatAppTheme {
        AdvancedFeaturesCard(onClick = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun AdvancedFeaturesDialogPreview() {
    ChatAppTheme {
        AdvancedFeaturesDialog(
            advancedFunctions =
                listOf(
                    AppFunctionInfo(
                        id = "com.example.chatapp.appfunctions.BaseChatAppFunctionService#deleteMessage",
                        isEnabled = false,
                        description = "Deletes chat messages matching a text query.",
                    ),
                    AppFunctionInfo(
                        id = "com.example.chatapp.appfunctions.BaseChatAppFunctionService#searchMessages",
                        isEnabled = true,
                        description = "Search for messages containing a query string.",
                    ),
                ),
            onToggle = { _, _ -> },
            onDismiss = {},
        )
    }
}
