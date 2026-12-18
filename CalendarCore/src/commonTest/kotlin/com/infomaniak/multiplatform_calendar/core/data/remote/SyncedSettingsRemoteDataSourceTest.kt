/*
 * Infomaniak Calendar - Multiplatform
 * Copyright (C) 2026 Infomaniak Network SA
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.infomaniak.multiplatform_calendar.core.data.remote

import com.infomaniak.multiplatform_calendar.core.data.remote.model.ApiDefaultReminder
import com.infomaniak.multiplatform_calendar.core.di.userPreferencesJson
import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.network.model.ApiErrorException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.JsonConvertException
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SyncedSettingsRemoteDataSourceTest {

    private val token = AccessToken("token")
    private val requests = mutableListOf<HttpRequestData>()

    @Test
    fun getDefaultReminders_decodesAndQueriesTheWithParameter() = runTest {
        val dataSource = dataSource {
            respondJson(
                """
                {
                  "result": "success",
                  "data": {
                    "default_reminders": [
                      { "uuid": "u1", "minutesBefore": 15, "type": "DISPLAY", "extra": null },
                      { "uuid": "u2", "minutesBefore": 60, "type": "EMAIL", "extra": "hook" }
                    ]
                  }
                }
                """.trimIndent(),
            )
        }

        assertEquals(
            listOf(
                ApiDefaultReminder(uuid = "u1", minutesBefore = 15, type = "DISPLAY", extra = null),
                ApiDefaultReminder(uuid = "u2", minutesBefore = 60, type = "EMAIL", extra = "hook"),
            ),
            dataSource.getDefaultReminders(token),
        )
        assertEquals("/user", requests.single().url.encodedPath)
        assertEquals("default_reminders", requests.single().url.parameters["with"])
        assertEquals("Bearer ${token.value}", requests.single().headers[HttpHeaders.Authorization])
    }

    @Test
    fun putDefaultReminders_sendsCamelCaseMinutesBefore() = runTest {
        val dataSource = dataSource { respondJson("""{ "result": "success", "data": true }""") }

        dataSource.putDefaultReminders(
            token,
            listOf(ApiDefaultReminder(uuid = null, minutesBefore = 30, type = "DISPLAY", extra = null)),
        )

        val body = (requests.single().body as TextContent).text
        assertTrue(body.contains(""""minutesBefore":30"""), body)
        assertTrue(body.contains(""""default_reminders":["""), body)
        assertEquals("/user/preference", requests.single().url.encodedPath)
    }

    @Test
    fun putDefaultReminders_failsWhenTheServerDoesNotUpdate() = runTest {
        val dataSource = dataSource { respondJson("""{ "result": "success", "data": false }""") }

        assertFailsWith<IllegalStateException> { dataSource.putDefaultReminders(token, emptyList()) }
    }

    @Test
    fun getDefaultReminders_failsWhenTheFieldIsMissing() = runTest {
        val dataSource = dataSource { respondJson("""{ "result": "success", "data": {} }""") }

        assertFailsWith<JsonConvertException> { dataSource.getDefaultReminders(token) }
    }

    @Test
    fun errorResult_throwsApiErrorException() = runTest {
        val dataSource = dataSource { respondJson("""{ "result": "error", "data": null }""", HttpStatusCode.Unauthorized) }

        assertFailsWith<ApiErrorException> { dataSource.getDefaultReminders(token) }
    }

    private fun dataSource(
        response: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): SyncedSettingsRemoteDataSource {
        val client = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(userPreferencesJson) }
            engine {
                addHandler { request ->
                    requests.add(request)
                    response(request)
                }
            }
        }
        return SyncedSettingsRemoteDataSource(client)
    }

    private suspend fun MockRequestHandleScope.respondJson(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ): HttpResponseData = respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
}
