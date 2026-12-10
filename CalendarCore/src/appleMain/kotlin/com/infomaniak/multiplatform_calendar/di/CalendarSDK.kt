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
package com.infomaniak.multiplatform_calendar.di

import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.DatabaseConfig
import com.infomaniak.multiplatform_calendar.core.di.CalendarCoreGraph
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CaldavClientConfig
import com.infomaniak.multiplatform_calendar.data.remote.caldav.configureCaldavClient
import com.infomaniak.multiplatform_calendar.data.remote.caldav.di.CaldavClientModule
import com.infomaniak.multiplatform_core.appenvironment.AppEnvironment
import com.infomaniak.multiplatform_core.contacts.ContactsSettings
import com.infomaniak.multiplatform_core.crashreport.CrashReport
import com.infomaniak.multiplatform_core.network.NetworkSettings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.createGraphFactory

/**
 * Dependency graph for Apple (iOS / macOS) consumers.
 *
 * Provides the Apple-specific [CalendarDatabase] binding. All other bindings
 * (CalendarSyncRemoteSource, DAOs, repositories, managers) are contributed automatically via
 * `@ContributesTo(AppScope)` modules (`CaldavClientModule`, `DatabaseModule`, `CalendarCoreGraph`).
 */
@DependencyGraph(scope = AppScope::class)
internal abstract class CalendarSDK internal constructor() : CalendarCoreGraph, CaldavClientModule {

    @DependencyGraph.Factory
    internal fun interface Factory {
        fun create(
            @Provides databaseConfig: DatabaseConfig,
            @Provides crashReport: CrashReport,
            @Provides contactsSettings: ContactsSettings,
            @Provides appEnvironment: AppEnvironment,
            @Provides networkSettings: NetworkSettings,
        ): CalendarSDK
    }
}

/**
 * Settings for the calendar part of the SDK.
 *
 * @param databasePath Absolute path of the calendar database file.
 * @param caldavSettings Tunes every CalDAV connection; `null` keeps the defaults.
 */
public data class CalendarSettings(
    val databasePath: String,
    val appEnvironment: AppEnvironment,
    val networkSettings: NetworkClientSettings,
    val caldavSettings: CaldavClientSettings? = null,
)

/**
 * Entry point for Apple consumers.
 *
 * Usage from Swift:
 * ```swift
 * let sdk = CalendarSDKProvider.shared.sdk(
 *     calendar: CalendarSettings(
 *         databasePath: "/path/to/calendar.db",
 *         appEnvironment: AppEnvironment.Prod.shared,
 *         networkSettings: NetworkClientSettings(userAgent: "Infomaniak Calendar/1.0"),
 *         caldavSettings: CaldavClientSettings(requestTimeoutSeconds: 30),
 *     ),
 *     crashReport: crashReport,
 *     contacts: ContactsSettings(databasePath: "/path/to/contacts.db"),
 * )
 * sdk.accountManager.initAccount(...)
 * sdk.calendarManager.observeCalendars(...)
 * sdk.contactsManager.search(...)
 * sdk.calendarBookableResourcesManager.observeResources(...)
 * ```
 */
public object CalendarSDKProvider {

    /**
     * [CalendarSettings.networkSettings] and [CalendarSettings.caldavSettings] are applied to CalDAV process-wide before
     * the graph is built; calling this again drops the connections cached so far.
     */
    public fun sdk(
        calendar: CalendarSettings,
        crashReport: CrashReport,
        contacts: ContactsSettings,
    ): CalendarCoreGraph {
        val networkSettings = calendar.networkSettings.toNetworkSettings()
        configureCaldavClient(networkSettings, calendar.caldavSettings?.toBridgeConfig() ?: CaldavClientConfig())
        return createGraphFactory<CalendarSDK.Factory>().create(
            databaseConfig = DatabaseConfig(path = calendar.databasePath),
            crashReport = crashReport,
            contactsSettings = contacts,
            appEnvironment = calendar.appEnvironment,
            networkSettings = networkSettings,
        )
    }
}
