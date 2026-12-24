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
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AlarmEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventContentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventTimingEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.remote.AuthDataSource
import com.infomaniak.multiplatform_calendar.core.domain.model.event.AlarmListEdit
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventEditData
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceTarget
import com.infomaniak.multiplatform_calendar.core.domain.model.event.zonedTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.exceptions.CalendarSdkException
import com.infomaniak.multiplatform_calendar.core.domain.model.sync.SyncOutcome
import com.infomaniak.multiplatform_calendar.core.domain.model.sync.SyncPolicy
import com.infomaniak.multiplatform_calendar.core.localization.meetRoomDescriptionBlock
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.CalendarRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.EventRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.SyncedSettingsRepository
import com.infomaniak.multiplatform_calendar.core.data.remote.SyncedSettingsRemoteDataSource
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportOutcome
import com.infomaniak.multiplatform_calendar.core.managers.utils.SdkCaller
import com.infomaniak.multiplatform_calendar.core.repository.event.FakeBookableResourceLookup
import com.infomaniak.multiplatform_calendar.core.repository.event.FakeCaldavClient
import com.infomaniak.multiplatform_calendar.core.repository.event.FakeContactsLookup
import com.infomaniak.multiplatform_calendar.core.repository.event.remoteDavEvent
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_calendar.core.utils.SyncCoordinator
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CalendarSyncRemoteSource
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavCalendar
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavDiscovery
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventSyncDelta
import com.infomaniak.multiplatform_calendar.meet.MeetManager
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.appenvironment.AppEnvironment
import com.infomaniak.multiplatform_core.crashreport.NoOpCrashReport
import com.infomaniak.multiplatform_core.organisations.data.local.entity.OrganisationEntity
import com.infomaniak.multiplatform_core.organisations.domain.model.OrganisationId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlin.test.assertIs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class CalendarManagerTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase

    @BeforeTest
    fun setUp() {
        database = DatabaseProviderFactory.createTestDatabaseConfig()
            .getCalendarDatabase(driver = DatabaseProviderFactory.driver(), inMemory = true) { null }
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
    fun syncEvents_skipIfRunningWhenIdle_returnsCompletedAndRunsSinglePass() = runTest {
        val accountId = AccountId(48)
        val remote = CountingCalendarSyncRemoteSource(
            calendarUrl = "https://dav.example/calendars/opportunistic/",
        )
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        val manager = createManager(remote, accountRepository)

        val outcome = manager.syncEvents(policy = SyncPolicy.SkipIfRunning)

        assertEquals(SyncOutcome.Completed, outcome)
        assertEquals(1, remote.syncCollectionCalls)
    }

    @Test
    fun syncEvents_skipIfRunningWhileBusy_skipsWithoutSchedulingAnotherPass() = runTest {
        val accountId = AccountId(49)
        val remote = BlockingCalendarSyncRemoteSource(
            calendarUrl = "https://dav.example/calendars/opportunistic-busy/",
        )
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        val manager = createManager(remote, accountRepository)
        val regular = async { manager.syncEvents() }

        remote.firstSyncStarted.await()

        val outcome = manager.syncEvents(policy = SyncPolicy.SkipIfRunning)

        assertEquals(SyncOutcome.SkippedAlreadyRunning, outcome)
        assertTrue(regular.isActive)

        remote.releaseFirstSync.complete(Unit)
        regular.await()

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
        val hasCalendars = Channel<Boolean>(Channel.UNLIMITED)
        backgroundScope.launch { manager.observeCalendars().collect { hasCalendars.send(it.isNotEmpty()) } }
        assertTrue(hasCalendars.receive())

        accountRepository.updateVisibility(accountId, isVisible = false)
        assertFalse(hasCalendars.receive())

        accountRepository.updateVisibility(accountId, isVisible = true)
        assertTrue(hasCalendars.receive())
    }

    @Test
    fun observeCalendars_lastAccountRemoved_emitsNoCalendar() = runTest {
        val accountId = AccountId(47)
        val remote = CountingCalendarSyncRemoteSource(calendarUrl = "https://dav.example/calendars/user/last/")
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        val manager = createManager(remote, accountRepository)
        manager.syncEvents()
        val hasCalendars = Channel<Boolean>(Channel.UNLIMITED)
        backgroundScope.launch { manager.observeCalendars().collect { hasCalendars.send(it.isNotEmpty()) } }
        assertTrue(hasCalendars.receive())

        accountRepository.removeCredentials(accountId)

        assertFalse(hasCalendars.receive())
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
            uid = "alarmed",
            content = EventContentEntity(
                summary = "Alarmed",
                timing = timing,
                alarms = listOf(AlarmEntity(action = "DISPLAY", triggerRelative = (-15).minutes)),
            ),
            etag = "1",
        )
        database.eventDao().upsert(listOf(EventWithRawIcs(event, "")))
        val manager = createManager(FakeCaldavClient(), accountRepository)
        val alarmCounts = Channel<Int>(Channel.UNLIMITED)
        backgroundScope.launch {
            manager.observeUpcomingAlarms(
                limit = 10,
                horizon = 1.days,
                from = LocalDateTime(2026, 6, 15, 0, 0).toInstant(TimeZone.UTC),
                timeZone = TimeZone.UTC,
            ).collect { alarmCounts.send(it.size) }
        }
        assertEquals(1, alarmCounts.receive())

        accountRepository.updateVisibility(accountId, isVisible = false)
        assertEquals(0, alarmCounts.receive())

        accountRepository.updateVisibility(accountId, isVisible = true)
        assertEquals(1, alarmCounts.receive())
    }

    @Test
    fun meetRoomOf_carriesTheDescriptionBlockOfItsUrl() = runTest {
        val url = "https://kmeet.infomaniak.com/my-room"

        val meetRoom = createManager(FakeCaldavClient()).meetRoomOf(url)

        assertEquals(url, meetRoom.url)
        assertEquals(meetRoomDescriptionBlock(url), meetRoom.descriptionBlock)
    }

    @Test
    fun generateMeetRoom_onTheCustomBrandOfTheCalendarOrganisation() = runTest {
        val manager = managerWithCalendar(
            organisationId = ORGANISATION_ID,
            organisation = OrganisationEntity(accountId = ACCOUNT_ID, id = ORGANISATION_ID, name = "Group", customBrand = "infomaniakgroup.com"),
        )

        val meetRoom = manager.generateMeetRoom(CALENDAR_ID)

        assertTrue(meetRoom.url.startsWith("https://kmeet.infomaniakgroup.com/"), meetRoom.url)
    }

    @Test
    fun generateMeetRoom_onTheMainHostWithoutOrganisation() = runTest {
        val manager = managerWithCalendar(organisationId = null, organisation = null)

        assertTrue(manager.generateMeetRoom(CALENDAR_ID).url.startsWith(MAIN_MEET_URL))
    }

    @Test
    fun generateMeetRoom_onTheMainHostWhenTheOrganisationIsNotStored() = runTest {
        val manager = managerWithCalendar(organisationId = ORGANISATION_ID, organisation = null)

        assertTrue(manager.generateMeetRoom(CALENDAR_ID).url.startsWith(MAIN_MEET_URL))
    }

    @Test
    fun generateMeetRoom_onTheMainHostWhenTheOrganisationHasNoCustomBrand() = runTest {
        val manager = managerWithCalendar(
            organisationId = ORGANISATION_ID,
            organisation = OrganisationEntity(accountId = ACCOUNT_ID, id = ORGANISATION_ID, name = "Group", customBrand = null),
        )

        assertTrue(manager.generateMeetRoom(CALENDAR_ID).url.startsWith(MAIN_MEET_URL))
    }

    private suspend fun managerWithCalendar(organisationId: OrganisationId?, organisation: OrganisationEntity?): CalendarManager {
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = ACCOUNT_ID,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        database.calendarDao().insert(
            CalendarEntity(id = CALENDAR_ID, accountId = ACCOUNT_ID, displayName = "Brand", color = null, organisationId = organisationId),
        )
        organisation?.let { database.organisationDao().upsertOrganisations(listOf(it)) }
        return createManager(FakeCaldavClient(), accountRepository)
    }

    @Test
    fun isValidMeetRoomUrl_acceptsTheCustomBrandsOfTheCalendarAccount() = runTest {
        val accountId = AccountId(44)
        val calendarId = CalendarId("https://dav.example/calendars/personal/")
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        database.calendarDao().insert(CalendarEntity(id = calendarId, accountId = accountId, displayName = "Personal", color = null))
        database.organisationDao().upsertOrganisations(
            listOf(
                OrganisationEntity(accountId = accountId, id = OrganisationId(28), name = "Group", customBrand = "infomaniakgroup.com"),
                OrganisationEntity(accountId = AccountId(45), id = OrganisationId(29), name = "Other", customBrand = "other.ch"),
            ),
        )
        val manager = createManager(FakeCaldavClient(), accountRepository)

        assertTrue(manager.isValidMeetRoomUrl(calendarId, "https://kmeet.infomaniak.com/room"))
        assertTrue(manager.isValidMeetRoomUrl(calendarId, "https://kmeet.infomaniakgroup.com/a21lZXQuaW5mb21hbmlha2dyb3VwLmNvbQ%3D%3D-room"))
        assertFalse(manager.isValidMeetRoomUrl(calendarId, "https://kmeet.other.ch/a21lZXQub3RoZXIuY2g%3D-room"))
    }

    @Test
    fun isValidMeetRoomUrl_rejectsCustomBrandsWithoutLocalOrganisations() = runTest {
        val accountId = AccountId(44)
        val calendarId = CalendarId("https://dav.example/calendars/personal/")
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        database.calendarDao().insert(CalendarEntity(id = calendarId, accountId = accountId, displayName = "Personal", color = null))
        val manager = createManager(FakeCaldavClient(), accountRepository)

        assertTrue(manager.isValidMeetRoomUrl(calendarId, "https://kmeet.infomaniak.com/room"))
        assertFalse(manager.isValidMeetRoomUrl(calendarId, "https://kmeet.infomaniakgroup.com/a21lZXQuaW5mb21hbmlha2dyb3VwLmNvbQ%3D%3D-room"))
    }

    @Test
    fun importEvents_importsEachEventRegardlessOfTheOthers() = runTest {
        val accountId = AccountId(44)
        val calendarId = CalendarId("https://dav.example/calendars/import/")
        val accountRepository = createAccountRepository()
        accountRepository.storeCredentials(
            accountId = accountId,
            credentials = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret"),
        )
        database.calendarDao().upsert(
            listOf(CalendarEntity(id = calendarId, accountId = accountId, displayName = "Import", color = null)),
        )
        val remote = FakeCaldavClient().apply {
            splitEvents = listOf("failing", "imported").map { uid -> remoteDavEvent(icsData = uid).copy(uid = uid) }
            createdRef = RemoteDavEventRef(url = "${calendarId.url}imported.ics", etag = "etag")
            createFailures += IllegalStateException("Server error")
        }
        val manager = createManager(remote, accountRepository)
        val events = manager.parseIcs("ics").events

        val firstResults = manager.importEvents(events, calendarId)
        val secondResults = manager.importEvents(events.filter { it.uid == "imported" }, calendarId)

        assertEquals(listOf("failing", "imported"), firstResults.map { it.event.uid })
        assertIs<ImportOutcome.Failed>(firstResults[0].outcome)
        assertEquals(ImportOutcome.Imported, firstResults[1].outcome)
        assertEquals(ImportOutcome.AlreadyImported, secondResults.single().outcome)
    }

    @Test
    fun updateEvent_whenTheEventIsNoLongerStored_throws() = runTest {
        val calendarId = CalendarId("https://dav.example/calendars/main/")
        val manager = createManager(FakeCaldavClient())

        assertFailsWith<CalendarSdkException> {
            manager.updateEvent(
                target = OccurrenceTarget.Single(OccurrenceId.Master(EventId("${calendarId.url}deleted.ics"))),
                data = EventEditData(
                    title = "Renamed",
                    timing = zonedTiming(
                        start = LocalDateTime(2026, 6, 15, 10, 0),
                        end = LocalDateTime(2026, 6, 15, 11, 0),
                        zone = TimeZone.UTC,
                    ),
                    location = null,
                    description = null,
                    timeBlocking = null,
                    calendarId = calendarId,
                    eventColor = null,
                    alarms = AlarmListEdit.Preserve,
                    attendees = emptyList(),
                    organizer = null,
                    meetRoom = null,
                ),
                notifyAttendees = true,
            )
        }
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
            meetManager = MeetManager(AppEnvironment.Prod),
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
            syncedSettingsRepository = SyncedSettingsRepository(
                settingsDao = database.settingsDao(),
                remoteDataSource = SyncedSettingsRemoteDataSource(
                    HttpClient(MockEngine { error("The network must not be called in this test") }),
                ),
            ),
            sdkCaller = sdkCaller,
            syncCoordinator = SyncCoordinator(),
        )
    }

    private fun createAccountRepository(): AccountRepository = AccountRepository(
        accountDao = database.accountDao(),
        authDataSource = AuthDataSource(HttpClient(MockEngine { error("AuthDataSource must not be called in this test") })),
        dropCaldavConnections = {},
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

    private companion object {
        val ACCOUNT_ID = AccountId(44)
        val CALENDAR_ID = CalendarId("https://dav.example/calendars/brand/")
        val ORGANISATION_ID = OrganisationId(28)
        const val MAIN_MEET_URL = "https://kmeet.infomaniak.com/"
    }
}
