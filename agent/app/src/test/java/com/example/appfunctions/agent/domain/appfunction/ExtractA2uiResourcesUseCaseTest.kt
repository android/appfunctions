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
package com.example.appfunctions.agent.domain.appfunction

import androidx.appfunctions.AppFunctionData
import com.example.appfunctions.agent.data.db.entities.MessageAttachment
import com.example.appfunctions.agent.data.db.entities.MessageAttachment.Companion.A2UI_MIME_TYPE
import com.example.appfunctions.agent.domain.appfunction.ExtractA2uiResourcesUseCase.Companion.SHOWN_TO_USER
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtractA2uiResourcesUseCaseTest {
    private val extractA2uiResourcesUseCase = ExtractA2uiResourcesUseCase(renderableCatalogIds = setOf(BASIC_CATALOG))

    @Test
    fun `invoke takes a payload with a renderable catalog and replaces its content for the model`() {
        val payload = surfacePayload(BASIC_CATALOG)
        val result =
            result(
                JSONObject()
                    .put("contacts", JSONArray().put(JSONObject().put("name", "Alice")))
                    .put("resources", JSONArray().put(a2uiResource(payload))),
            )

        val a2uiResources = extractA2uiResourcesUseCase(result)

        assertEquals(listOf(MessageAttachment(uri = "", mimeType = A2UI_MIME_TYPE, content = payload)), a2uiResources.attachments)
        assertJsonEquals(
            JSONObject()
                .put("contacts", JSONArray().put(JSONObject().put("name", "Alice")))
                .put("resources", JSONArray().put(a2uiResource(SHOWN_TO_USER))),
            a2uiResources.resultForModel,
        )
    }

    @Test
    fun `invoke takes every renderable payload and leaves the other resources unchanged`() {
        val firstPayload = surfacePayload(BASIC_CATALOG, surfaceId = "first")
        val secondPayload = surfacePayload(BASIC_CATALOG, surfaceId = "second")
        val textResource = JSONObject().put("mimeType", "text/plain").put("content", "A note")
        val result =
            result(
                JSONObject().put(
                    "resources",
                    JSONArray().put(a2uiResource(firstPayload)).put(textResource).put(a2uiResource(secondPayload)),
                ),
            )

        val a2uiResources = extractA2uiResourcesUseCase(result)

        assertEquals(listOf(firstPayload, secondPayload), a2uiResources.attachments.map { it.content })
        assertJsonEquals(
            JSONObject().put(
                "resources",
                JSONArray().put(a2uiResource(SHOWN_TO_USER)).put(textResource).put(a2uiResource(SHOWN_TO_USER)),
            ),
            a2uiResources.resultForModel,
        )
    }

    @Test
    fun `invoke takes a payload of a single message`() {
        val payload = createSurface("s", BASIC_CATALOG).toString()

        val a2uiResources = extractA2uiResourcesUseCase(resultWithResources(a2uiResource(payload)))

        assertEquals(listOf(payload), a2uiResources.attachments.map { it.content })
    }

    @Test
    fun `invoke leaves a payload with a catalog that the chat can't render for the model`() {
        // Like ChatApp's fetchSendMessageDetails, which uses a catalog that the agent doesn't support.
        val payload =
            JSONArray()
                .put(createSurface("surface_1", COMMS_CATALOG))
                .put(
                    JSONObject()
                        .put("version", "v0.9")
                        .put(
                            "updateComponents",
                            JSONObject().put("surfaceId", "surface_1").put("components", "[{\"id\":\"root\"}]"),
                        ),
                ).toString()
        val result = resultWithResources(a2uiResource(payload))

        val a2uiResources = extractA2uiResourcesUseCase(result)

        assertEquals(A2uiResources(resultForModel = result.formattedJson), a2uiResources)
    }

    @Test
    fun `invoke leaves a payload that also creates a surface with a catalog that the chat can't render`() {
        val payload =
            JSONArray()
                .put(createSurface("renderable", BASIC_CATALOG))
                .put(createSurface("not_renderable", COMMS_CATALOG))
                .toString()
        val result = resultWithResources(a2uiResource(payload))

        assertEquals(A2uiResources(resultForModel = result.formattedJson), extractA2uiResourcesUseCase(result))
    }

    @Test
    fun `invoke leaves a payload that creates no surface`() {
        val payload =
            JSONArray()
                .put(JSONObject().put("version", "v0.9").put("deleteSurface", JSONObject().put("surfaceId", "s")))
                .toString()
        val result = resultWithResources(a2uiResource(payload))

        assertEquals(A2uiResources(resultForModel = result.formattedJson), extractA2uiResourcesUseCase(result))
    }

    @Test
    fun `invoke leaves an invalid payload for the model`() {
        val result = resultWithResources(a2uiResource("{not json"))

        assertEquals(A2uiResources(resultForModel = result.formattedJson), extractA2uiResourcesUseCase(result))
    }

    @Test
    fun `invoke leaves a renderable payload with another MIME type`() {
        val resource = JSONObject().put("mimeType", "application/json").put("content", surfacePayload(BASIC_CATALOG))
        val result = resultWithResources(resource)

        assertEquals(A2uiResources(resultForModel = result.formattedJson), extractA2uiResourcesUseCase(result))
    }

    @Test
    fun `invoke returns results without resources unchanged`() {
        for (formattedJson in listOf("""{"ok":true}""", """{"resources":"none"}""", "[1,2]", "true", "null", "Done")) {
            val result = ExecuteAppFunctionResult.Data(AppFunctionData.EMPTY, formattedJson)

            assertEquals(A2uiResources(resultForModel = formattedJson), extractA2uiResourcesUseCase(result))
        }
    }

    private fun result(json: JSONObject) = ExecuteAppFunctionResult.Data(AppFunctionData.EMPTY, json.toString(2))

    private fun resultWithResources(vararg resources: JSONObject) =
        result(JSONObject().put("resources", JSONArray().apply { resources.forEach(::put) }))

    private fun a2uiResource(content: String) = JSONObject().put("mimeType", A2UI_MIME_TYPE).put("content", content)

    private fun surfacePayload(
        catalogId: String,
        surfaceId: String = "contacts",
    ): String =
        JSONArray()
            .put(createSurface(surfaceId, catalogId))
            .put(
                JSONObject()
                    .put("version", "v0.9")
                    .put(
                        "updateComponents",
                        JSONObject()
                            .put("surfaceId", surfaceId)
                            .put(
                                "components",
                                JSONArray().put(JSONObject().put("id", "root").put("component", "Text").put("text", "Hi")),
                            ),
                    ),
            ).toString()

    private fun createSurface(
        surfaceId: String,
        catalogId: String,
    ) = JSONObject()
        .put("version", "v0.9")
        .put("createSurface", JSONObject().put("surfaceId", surfaceId).put("catalogId", catalogId))

    private fun assertJsonEquals(
        expected: JSONObject,
        actual: String,
    ) = assertEquals(Json.parseToJsonElement(expected.toString()), Json.parseToJsonElement(actual))

    private companion object {
        const val BASIC_CATALOG = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"
        const val COMMS_CATALOG = "https://developers.google.com/connected-apps/a2ui/v0_9/comms_catalog_preview.json"
    }
}
