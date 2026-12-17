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
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.example.appfunctions.agent.ui.theme.AppFunctionsAgentTheme

/** Screenshot tests for [A2uiSurfaces]. */
@PreviewTest
@Preview(showBackground = true)
@Composable
fun A2uiSurfacesErrorsScreenshotPreview() {
    AppFunctionsAgentTheme {
        // More errors than are shown: the first 3 are shown, and the other 2 are counted.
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
