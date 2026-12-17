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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.a2ui.catalog.MaterialA2uiBasicCatalogV1Defaults
import androidx.compose.material3.a2ui.catalog.materialA2uiBasicCatalogV1
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.appfunctions.agent.R
import com.example.appfunctions.agent.ui.theme.AppFunctionsAgentTheme

/**
 * Creates the A2UI catalog that the chat renders surfaces with: the Material 3 implementation of the
 * Basic Catalog, which loads images with Coil. Video and audio playback isn't supported, so videos
 * and audio players are shown as a placeholder that tells the user so.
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
        video =
            MaterialA2uiBasicCatalogV1Defaults.video { _, modifier, _ ->
                UnsupportedMedia(
                    icon = Icons.Filled.VideocamOff,
                    text = stringResource(R.string.agent_demo_a2ui_video_not_supported),
                    modifier = modifier,
                )
            },
        audioPlayer =
            MaterialA2uiBasicCatalogV1Defaults.audioPlayer { _, _, modifier, _ ->
                UnsupportedMedia(
                    icon = Icons.Filled.MusicOff,
                    text = stringResource(R.string.agent_demo_a2ui_audio_not_supported),
                    modifier = modifier,
                )
            },
        functions = A2uiBasicCatalogV1.Functions(context),
    )

/** Shown in place of media in a surface, e.g. a video, that the chat can't play. */
@Composable
private fun UnsupportedMedia(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun UnsupportedMediaPreview() {
    AppFunctionsAgentTheme {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            UnsupportedMedia(
                icon = Icons.Filled.VideocamOff,
                text = stringResource(R.string.agent_demo_a2ui_video_not_supported),
            )
            UnsupportedMedia(
                icon = Icons.Filled.MusicOff,
                text = stringResource(R.string.agent_demo_a2ui_audio_not_supported),
            )
        }
    }
}
