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
import com.infomaniak.multiplatform_calendar.core.data.remote.model.ApiUserPreferences
import com.infomaniak.multiplatform_calendar.core.data.remote.routes.UserPreferencesRoutes
import com.infomaniak.multiplatform_calendar.core.di.Api
import com.infomaniak.multiplatform_calendar.core.di.HttpClientFor
import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.network.model.asSuccess
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

@SingleIn(AppScope::class)
@Inject
internal class SyncedSettingsRemoteDataSource(
    @HttpClientFor(Api.UserPreferences) private val ktorClient: HttpClient,
) {

    suspend fun getDefaultReminders(token: AccessToken): List<ApiDefaultReminder> {
        return ktorClient.get(UserPreferencesRoutes.USER) {
            bearerAuth(token.value)
            parameter("with", UserPreferencesRoutes.WITH_DEFAULT_REMINDERS)
        }.asSuccess<ApiUserPreferences>().defaultReminders
    }

    suspend fun putDefaultReminders(token: AccessToken, reminders: List<ApiDefaultReminder>) {
        val isUpdated = ktorClient.put(UserPreferencesRoutes.PREFERENCE) {
            bearerAuth(token.value)
            contentType(ContentType.Application.Json)
            setBody(ApiUserPreferences(defaultReminders = reminders))
        }.asSuccess<Boolean>()
        check(isUpdated) { "The server did not update the default reminders" }
    }
}
