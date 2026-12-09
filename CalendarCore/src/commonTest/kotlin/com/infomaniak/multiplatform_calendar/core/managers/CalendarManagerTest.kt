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
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.remote.AuthDataSource
import com.infomaniak.multiplatform_calendar.core.localization.meetRoomDescriptionBlock
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.CalendarRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.EventRepository
import com.infomaniak.multiplatform_calendar.core.managers.utils.SdkCaller
import com.infomaniak.multiplatform_calendar.core.repository.event.FakeBookableResourceLookup
import com.infomaniak.multiplatform_calendar.core.repository.event.FakeCaldavClient
import com.infomaniak.multiplatform_calendar.core.repository.event.FakeContactsLookup
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_calendar.core.utils.SyncCoordinator
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CalendarSyncRemoteSource
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavCalendar
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavDiscovery
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventSyncDelta
import com.infomaniak.multiplatform_calendar.meet.MeetManager
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.appenvironment.AppEnvironment
import com.infomaniak.multiplatform_core.crashreport.NoOpCrashReport
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AlarmEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventContentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventTimingEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class CalendarManagerTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase

    @BeforeTest
    fun setUp() {
        database = DatabaseProviderFactory.createTestDatabaseConfig()
            .getCalendarDatabase(driver = DatabaseProviderFactory.driver(), inMemory = true)
    }

    @AfterTest
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun syncEvents_singleCall_runsSinglePass() = runTest {
        val accountId = AccountId(41)
        val calendarUrl = "https://dav.example/calendars/single/"
        val remote = CountingCalendarSyncRemoteSource(calendarUrl = calendarUrl)
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        val manager = createManager(remote, accountRepository)

        manager.syncEvents()

        assertEquals(1, remote.syncCollectionCalls)
    }

    @Test
    fun syncEvents_whenCalledConcurrently_conflatesIntoSingleRerun() = runTest {
        val accountId = AccountId(42)
        val calendarUrl = "https://dav.example/calendars/team/"
        val remote = BlockingCalendarSyncRemoteSource(calendarUrl = calendarUrl)
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        val readyManager = createManager(remote, accountRepository)

        val firstSync = async { readyManager.syncEvents() }
        remote.firstSyncStarted.await()

        val secondSync = async { readyManager.syncEvents() }
        remote.releaseFirstSync.complete(Unit)
        runCurrent()
        secondSync.await()
        firstSync.await()

        assertEquals(2, remote.syncCollectionCalls)
    }

    @Test
    fun syncEvents_whenCalledManyTimesDuringRun_stillSchedulesOnlyOneAdditionalPass() = runTest {
        val accountId = AccountId(43)
        val calendarUrl = "https://dav.example/calendars/conflated/"
        val remote = BlockingCalendarSyncRemoteSource(calendarUrl = calendarUrl)
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        val manager = createManager(remote, accountRepository)

        val firstSync = async { manager.syncEvents() }
        remote.firstSyncStarted.await()

        val extra1 = async { manager.syncEvents() }
        val extra2 = async { manager.syncEvents() }
        val extra3 = async { manager.syncEvents() }
        remote.releaseFirstSync.complete(Unit)
        runCurrent()
        awaitAll(extra1, extra2, extra3)
        firstSync.await()

        assertEquals(2, remote.syncCollectionCalls)
    }

    @Test
    fun syncEvents_skipsHiddenAccounts() = runTest {
        val accountId = AccountId(44)
        val remote = CountingCalendarSyncRemoteSource(calendarUrl = "https://dav.example/calendars/user/hidden/")
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        accountRepository.updateVisibility(accountId, isVisible = false)

        createManager(remote, accountRepository).syncEvents()

        assertEquals(0, remote.syncCollectionCalls)
    }

    @Test
    fun observeCalendars_leavesOutHiddenAccounts() = runTest {
        val accountId = AccountId(45)
        val remote = CountingCalendarSyncRemoteSource(calendarUrl = "https://dav.example/calendars/user/team/")
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        val manager = createManager(remote, accountRepository)
        manager.syncEvents()
        assertTrue(manager.observeCalendars().first().isNotEmpty())

        accountRepository.updateVisibility(accountId, isVisible = false)
        assertTrue(manager.observeCalendars().first().isEmpty())

        accountRepository.updateVisibility(accountId, isVisible = true)
        assertTrue(manager.observeCalendars().first().isNotEmpty())
    }

    @Test
    fun observeUpcomingAlarms_leavesOutHiddenAccounts() = runTest {
        val accountId = AccountId(46)
        val calendarId = CalendarId("https://dav.example/calendars/user/alarms/")
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        database.calendarDao().insert(CalendarEntity(id = calendarId, accountId = accountId, displayName = "Alarms", color = null, isVisible = true))
        val dtStart = LocalDateTime(2026, 6, 15, 10, 0)
        val timing = EventTimingEntity(
            dtStart = dtStart,
            dtEndEffective = LocalDateTime(2026, 6, 15, 11, 0),
            startTimeZone = TimeZone.UTC.id,
            endTimeZone = TimeZone.UTC.id,
            dtStartInstantMs = dtStart.toInstant(TimeZone.UTC).toEpochMilliseconds(),
            dtEndInstantMs = LocalDateTime(2026, 6, 15, 11, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(),
            isAllDay = false,
        )
        val event = EventEntity(
            id = EventId("event://alarmed"),
            calendarId = calendarId,
            content = EventContentEntity(
                summary = "Alarmed",
                timing = timing,
                alarms = listOf(AlarmEntity(action = "DISPLAY", triggerRelative = (-15).minutes)),
            ),
            etag = "1",
        )
        database.eventDao().upsert(listOf(EventWithRawIcs(event, "")))
        val manager = createManager(FakeCaldavClient(), accountRepository)
        val alarms = manager.observeUpcomingAlarms(
            limit = 10,
            horizon = 1.days,
            from = LocalDateTime(2026, 6, 15, 0, 0).toInstant(TimeZone.UTC),
            timeZone = TimeZone.UTC,
        )
        assertEquals(1, alarms.first().size)

        accountRepository.updateVisibility(accountId, isVisible = false)
        assertTrue(alarms.first().isEmpty())
    }

    @Test
    fun meetRoomOf_carriesTheDescriptionBlockOfItsUrl() = runTest {
        val url = "https://kmeet.infomaniak.com/my-room"

        val meetRoom = createManager(FakeCaldavClient()).meetRoomOf(url)

        assertEquals(url, meetRoom.url)
        assertEquals(meetRoomDescriptionBlock(url), meetRoom.descriptionBlock)
    }

    private fun createManager(
        remote: CalendarSyncRemoteSource,
        accountRepository: AccountRepository = createAccountRepository(),
    ): CalendarManager {
        val calendarRepository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = NoOpCrashReport,
            eventDao = database.eventDao(),
        )
        val eventRepository = EventRepository(
            accountDao = database.accountDao(),
            caldavClient = remote,
            calendarDao = database.calendarDao(),
            eventDao = database.eventDao(),
            crashReport = NoOpCrashReport,
            contactsLookup = FakeContactsLookup(),
            bookableResourceLookup = FakeBookableResourceLookup(),
        )
        val sdkCaller = SdkCaller(NoOpCrashReport)
        return CalendarManager(
            accountRepository = accountRepository,
            calendarRepository = calendarRepository,
            eventRepository = eventRepository,
            meetManager = MeetManager(appEnvironment = AppEnvironment.Prod, crashReport = NoOpCrashReport),
            calendarBookableResourcesManager = CalendarBookableResourcesManager(
                calendarRepository = calendarRepository,
                database = database,
                sdkCaller = sdkCaller,
                httpClient = HttpClient(MockEngine { error("The network must not be called in this test") }),
                crashReport = NoOpCrashReport,
            ),
            calendarOrganisationsManager = CalendarOrganisationsManager(
                calendarRepository = calendarRepository,
                database = database,
                sdkCaller = sdkCaller,
                httpClient = HttpClient(MockEngine { error("The network must not be called in this test") }),
                crashReport = NoOpCrashReport,
            ),
            sdkCaller = sdkCaller,
            syncCoordinator = SyncCoordinator(),
        )
    }

    private fun createAccountRepository(): AccountRepository = AccountRepository(
        accountDao = database.accountDao(),
        authDataSource = AuthDataSource(HttpClient(MockEngine { error("AuthDataSource must not be called in this test") })),
    )

    private class BlockingCalendarSyncRemoteSource(
        private val calendarUrl: String,
        private val delegate: CalendarSyncRemoteSource = FakeCaldavClient(),
    ) : CalendarSyncRemoteSource by delegate {
        val firstSyncStarted = CompletableDeferred<Unit>()
        val releaseFirstSync = CompletableDeferred<Unit>()
        var syncCollectionCalls = 0
            private set

        override suspend fun discover(credentials: DavAccount): RemoteDavDiscovery {
            return RemoteDavDiscovery(
                userEmails = null,
                calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Team")),
            )
        }

        override suspend fun syncCollection(
            credentials: DavAccount,
            calendarUrl: String,
            syncToken: String?,
        ): RemoteEventSyncDelta {
            syncCollectionCalls += 1
            if (syncCollectionCalls == 1) {
                firstSyncStarted.complete(Unit)
                releaseFirstSync.await()
            }
            return RemoteEventSyncDelta(syncToken = syncToken, items = emptyList())
        }
    }

    private class CountingCalendarSyncRemoteSource(
        private val calendarUrl: String,
        private val delegate: CalendarSyncRemoteSource = FakeCaldavClient(),
    ) : CalendarSyncRemoteSource by delegate {
        var syncCollectionCalls = 0
            private set

        override suspend fun discover(credentials: DavAccount): RemoteDavDiscovery {
            return RemoteDavDiscovery(
                userEmails = null,
                calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Team")),
            )
        }

        override suspend fun syncCollection(
            credentials: DavAccount,
            calendarUrl: String,
            syncToken: String?,
        ): RemoteEventSyncDelta {
            syncCollectionCalls += 1
            return RemoteEventSyncDelta(syncToken = syncToken, items = emptyList())
        }
    }
}
