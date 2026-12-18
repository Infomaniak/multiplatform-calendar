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
package com.infomaniak.multiplatform_calendar.core.di

import com.infomaniak.multiplatform_calendar.bookable_resources.data.remote.createBookableResourcesHttpClient
import com.infomaniak.multiplatform_core.appenvironment.AppEnvironment
import com.infomaniak.multiplatform_core.appenvironment.InfomaniakService
import com.infomaniak.multiplatform_core.contacts.data.remote.createContactsHttpClient
import com.infomaniak.multiplatform_core.network.NetworkSettings
import com.infomaniak.multiplatform_core.network.createHttpClient
import com.infomaniak.multiplatform_core.organisations.data.remote.createOrganisationsHttpClient
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.Qualifier
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.serialization.kotlinx.json.DefaultJson
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** The user preferences API is the only one exchanging camelCase JSON with us. */
@OptIn(ExperimentalSerializationApi::class)
internal val userPreferencesJson: Json = Json(DefaultJson) { ignoreUnknownKeys = true }

@OptIn(ExperimentalObjCRefinement::class)
@HiddenFromObjC
public enum class Api { Infomaniak, Contacts, BookableResources, Organisations, UserPreferences }

@Qualifier
@Retention(AnnotationRetention.BINARY)
public annotation class HttpClientFor(val api: Api)

@ContributesTo(AppScope::class)
public interface HttpClientsModule {

    @HttpClientFor(Api.Infomaniak)
    @SingleIn(AppScope::class)
    @Provides
    private fun provideInfomaniakHttpClient(appEnvironment: AppEnvironment, networkSettings: NetworkSettings): HttpClient =
        createHttpClient(host = appEnvironment.hostOf(InfomaniakService.Api), basePath = "2/", networkSettings = networkSettings)

    @HttpClientFor(Api.Contacts)
    @SingleIn(AppScope::class)
    @Provides
    private fun provideContactsHttpClient(appEnvironment: AppEnvironment, networkSettings: NetworkSettings): HttpClient =
        createContactsHttpClient(appEnvironment, networkSettings)

    @HttpClientFor(Api.BookableResources)
    @SingleIn(AppScope::class)
    @Provides
    private fun provideBookableResourcesHttpClient(appEnvironment: AppEnvironment, networkSettings: NetworkSettings): HttpClient =
        createBookableResourcesHttpClient(appEnvironment, networkSettings)

    @HttpClientFor(Api.Organisations)
    @SingleIn(AppScope::class)
    @Provides
    private fun provideOrganisationsHttpClient(appEnvironment: AppEnvironment, networkSettings: NetworkSettings): HttpClient =
        createOrganisationsHttpClient(appEnvironment, networkSettings)

    @HttpClientFor(Api.UserPreferences)
    @SingleIn(AppScope::class)
    @Provides
    private fun provideUserPreferencesHttpClient(appEnvironment: AppEnvironment, networkSettings: NetworkSettings): HttpClient =
        createHttpClient(
            host = appEnvironment.hostOf(InfomaniakService.Calendar),
            basePath = "api/",
            networkSettings = networkSettings,
            json = userPreferencesJson,
        )
}
