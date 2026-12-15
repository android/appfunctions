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

import android.content.Context
import androidx.a2ui.compose.ui.A2uiCatalog
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.compose.material3.a2ui.catalog.MaterialA2uiBasicCatalogV1Defaults
import androidx.compose.material3.a2ui.catalog.materialA2uiBasicCatalogV1
import coil.compose.AsyncImage

/**
 * Creates the A2UI catalog that the chat renders surfaces with: the Material 3 implementation of the
 * Basic Catalog, which loads images with Coil. Video and audio playback isn't supported.
 *
 * The catalog handles local actions such as `openUrl` with the application context of [context].
 */
fun chatA2uiCatalog(context: Context): A2uiCatalog =
    materialA2uiBasicCatalogV1(
        image =
            MaterialA2uiBasicCatalogV1Defaults.image { url, description, scale, modifier, onError ->
                AsyncImage(
                    model = url,
                    contentDescription = description,
                    modifier = modifier,
                    contentScale = scale,
                    onError = { onError(it.result.throwable) },
                )
            },
        video = MaterialA2uiBasicCatalogV1Defaults.video { _, _, _ -> },
        audioPlayer = MaterialA2uiBasicCatalogV1Defaults.audioPlayer { _, _, _, _ -> },
        functions = A2uiBasicCatalogV1.Functions(context),
    )
