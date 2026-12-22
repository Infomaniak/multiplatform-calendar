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
package com.infomaniak.multiplatform_calendar.core.managers

import com.infomaniak.multiplatform_calendar.core.RobolectricTestsBase
import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.DefaultReminderEntity
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.remote.AuthDataSource
import com.infomaniak.multiplatform_calendar.core.data.remote.SyncedSettingsRemoteDataSource
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.CalendarRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.LocalSettingsRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.SyncedSettingsRepository
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmTrigger
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.EventAlarm
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.TriggerRelation
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.CalendarNotificationSettings
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminder
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminderId
import com.infomaniak.multiplatform_calendar.core.managers.utils.SdkCaller
import com.infomaniak.multiplatform_calendar.core.repository.event.FakeCaldavClient
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.crashreport.NoOpCrashReport
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SettingsManagerTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase
    private lateinit var accountRepository: AccountRepository
    private lateinit var manager: SettingsManager

    @BeforeTest
    fun setUp() {
        database = DatabaseProviderFactory.createTestDatabaseConfig()
            .getCalendarDatabase(driver = DatabaseProviderFactory.driver(), inMemory = true)
        accountRepository = AccountRepository(
            accountDao = database.accountDao(),
            authDataSource = AuthDataSource(HttpClient(MockEngine { error("AuthDataSource must not be called in this test") })),
            dropCaldavConnections = {},
        )
        val calendarRepository = CalendarRepository(
            caldavClient = FakeCaldavClient(),
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = NoOpCrashReport,
            eventDao = database.eventDao(),
        )
        val syncedSettingsRepository = SyncedSettingsRepository(
            settingsDao = database.settingsDao(),
            remoteDataSource = SyncedSettingsRemoteDataSource(
                HttpClient(MockEngine { error("The network must not be called in this test") }),
            ),
        )
        manager = SettingsManager(
            accountRepository = accountRepository,
            calendarRepository = calendarRepository,
            syncedSettingsRepository = syncedSettingsRepository,
            localSettingsRepository = LocalSettingsRepository(database.settingsDao()),
            sdkCaller = SdkCaller(NoOpCrashReport),
        )
    }

    @AfterTest
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun observeDefaultAlarms_mapsVisibleRemindersToRelativeStartAlarms() = runTest {
        database.accountDao().insert(AccountEntity(ACCOUNT_ID))
        val calendarId = CalendarId("https://dav.example/cal/work/")
        database.calendarDao().insert(CalendarEntity(id = calendarId, accountId = ACCOUNT_ID, displayName = "Work", color = null))
        database.settingsDao().insertDefaultReminders(
            listOf(
                DefaultReminderEntity(ACCOUNT_ID, uuid = "u1", minutesBefore = 15, type = "DISPLAY", extra = null, position = 0),
                DefaultReminderEntity(ACCOUNT_ID, uuid = "hook", minutesBefore = 120, type = "WEBHOOK", extra = "hook-extra", position = 1),
                DefaultReminderEntity(ACCOUNT_ID, uuid = "u2", minutesBefore = -5, type = "EMAIL", extra = null, position = 2),
            ),
        )

        assertEquals(
            listOf(
                EventAlarm(
                    action = AlarmAction.Display,
                    trigger = AlarmTrigger.Relative(offset = -(15.minutes), relatedTo = TriggerRelation.Start),
                ),
            ),
            manager.observeDefaultAlarms(calendarId, isAllDay = false).first(),
        )
    }

    @Test
    fun observeDefaultAlarms_ofAllDayEvents_mapsTheAllDayRemindersOnly() = runTest {
        database.accountDao().insert(AccountEntity(ACCOUNT_ID))
        val calendarId = CalendarId("https://dav.example/cal/work/")
        database.calendarDao().insert(CalendarEntity(id = calendarId, accountId = ACCOUNT_ID, displayName = "Work", color = null))
        database.settingsDao().insertDefaultReminders(
            listOf(DefaultReminderEntity(ACCOUNT_ID, uuid = "u1", minutesBefore = 15, type = "DISPLAY", extra = null, position = 0)),
        )
        manager.setDefaultReminders(
            ACCOUNT_ID,
            listOf(DefaultReminder(id = null, action = AlarmAction.Email, offset = -(9.hours))),
            isAllDay = true,
        )

        assertEquals(
            listOf(EventAlarm(action = AlarmAction.Email, trigger = AlarmTrigger.Relative(offset = 9.hours, relatedTo = TriggerRelation.Start))),
            manager.observeDefaultAlarms(calendarId, isAllDay = true).first(),
        )
    }

    @Test
    fun setDefaultReminders_ofAllDayEvents_rejectsIdsBeforeStoringAnything() = runTest {
        database.accountDao().insert(AccountEntity(ACCOUNT_ID))

        assertFailsWith<IllegalArgumentException> {
            manager.setDefaultReminders(
                ACCOUNT_ID,
                listOf(DefaultReminder(id = DefaultReminderId("u1"), action = AlarmAction.Display, offset = 1.hours)),
                isAllDay = true,
            )
        }
        assertEquals(emptyList(), manager.observeDefaultReminders(ACCOUNT_ID, isAllDay = true).first())
    }

    /** An account without calendars, so that only the account change itself can make the flow emit. */
    @Test
    fun observeCalendarNotificationSettings_emitsOnceTheLastAccountIsRemoved() = runTest(timeout = 10.seconds) {
        val accountId = AccountId(1)
        accountRepository.storeCredentials(accountId, DavAccount(baseUrl = "https://dav.example", username = "u", password = "p"))
        val emissions = Channel<Map<CalendarId, CalendarNotificationSettings>>(Channel.UNLIMITED)
        backgroundScope.launch { manager.observeCalendarNotificationSettings().collect(emissions::send) }
        assertEquals(emptyMap(), emissions.receive())

        accountRepository.removeCredentials(accountId)

        assertEquals(emptyMap(), emissions.receive())
    }

    @Test
    fun observeCalendarNotificationSettings_leavesOutHiddenAccounts() = runTest(timeout = 10.seconds) {
        val accountId = AccountId(2)
        val calendarId = CalendarId("https://dav.example/cal/work/")
        accountRepository.storeCredentials(accountId, DavAccount(baseUrl = "https://dav.example", username = "u", password = "p"))
        database.calendarDao().insert(CalendarEntity(id = calendarId, accountId = accountId, displayName = "Work", color = null))
        val emissions = Channel<Map<CalendarId, CalendarNotificationSettings>>(Channel.UNLIMITED)
        backgroundScope.launch { manager.observeCalendarNotificationSettings().collect(emissions::send) }
        assertEquals(setOf(calendarId), emissions.receive().keys)

        accountRepository.updateVisibility(accountId, isVisible = false)

        assertEquals(emptyMap(), emissions.receive())
    }

    private companion object {
        val ACCOUNT_ID = AccountId(1)
    }
}
