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

import androidx.a2ui.model.processor.A2uiSurfaceModel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.a2ui.A2uiSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Renders A2UI [surfaces], which [A2uiSurfacesStateHolder] owns, with Material 3. Takes up no space
 * when there are no surfaces.
 */
@Composable
fun A2uiSurfaces(
    surfaces: List<A2uiSurfaceModel>,
    modifier: Modifier = Modifier,
) {
    if (surfaces.isEmpty()) {
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        surfaces.forEach { surface ->
            key(surface.id) {
                // The chat is a LazyColumn, and a List in a surface can't be measured with unbounded height.
                A2uiSurface(surfaceModel = surface, modifier = Modifier.heightIn(max = MAX_SURFACE_HEIGHT))
            }
        }
    }
}

/** A large value to cap the height of lazy lists in a surface, without cutting off other content. */
private val MAX_SURFACE_HEIGHT = 4_000.dp
