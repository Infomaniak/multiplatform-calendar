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

import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.DatabaseProvider
import com.infomaniak.multiplatform_calendar.core.data.local.dao.AccountDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.CalendarDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.SettingsDao
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CalendarSyncRemoteSource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn

@ContributesTo(AppScope::class)
public interface DatabaseModule {

    @SingleIn(AppScope::class)
    @Provides
    private fun provideDatabase(
        databaseProvider: DatabaseProvider,
        caldavClient: CalendarSyncRemoteSource,
    ): CalendarDatabase = databaseProvider.getCalendarDatabase(parseScheduledAbsence = caldavClient::parseScheduledAbsence)

    @Provides
    private fun provideAccountDao(database: CalendarDatabase): AccountDao = database.accountDao()

    @Provides
    private fun provideCalendarDao(database: CalendarDatabase): CalendarDao = database.calendarDao()

    @Provides
    private fun provideEventDao(database: CalendarDatabase): EventDao = database.eventDao()

    @Provides
    private fun provideSettingsDao(database: CalendarDatabase): SettingsDao = database.settingsDao()
}
