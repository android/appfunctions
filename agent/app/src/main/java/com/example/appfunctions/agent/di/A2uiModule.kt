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
package com.example.appfunctions.agent.di

import android.content.Context
import androidx.a2ui.compose.ui.A2uiCatalog
import com.example.appfunctions.agent.domain.appfunction.RenderableA2uiCatalogIds
import com.example.appfunctions.agent.ui.a2ui.chatA2uiCatalog
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Hilt module to provide the A2UI catalog that the chat renders surfaces with. */
@Module
@InstallIn(SingletonComponent::class)
object A2uiModule {
    /** Provides the A2UI catalog that the chat renders surfaces with. */
    @Provides
    @Singleton
    fun provideA2uiCatalog(
        @ApplicationContext context: Context,
    ): A2uiCatalog = chatA2uiCatalog(context)

    /** Provides the IDs of the catalogs that the chat renders surfaces with. */
    @Provides
    @RenderableA2uiCatalogIds
    fun provideRenderableA2uiCatalogIds(catalog: A2uiCatalog): Set<String> = setOf(catalog.id)
}
