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
package com.infomaniak.multiplatform_core.network

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CreateHttpClientTest {

    @Test
    fun sendsTheUserAgentOnce() = runTest {
        var userAgents: List<String>? = null
        val engine = MockEngine { request ->
            userAgents = request.headers.getAll(HttpHeaders.UserAgent)
            respondOk()
        }

        createHttpClient(host = "api.infomaniak.com", basePath = "2/", NetworkSettings(USER_AGENT), engine).get("profile")

        assertEquals(listOf(USER_AGENT), userAgents)
    }

    private companion object {
        const val USER_AGENT = "Infomaniak Calendar/1.0"
    }
}
