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
package com.infomaniak.multiplatform_calendar.core.repository

import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import com.infomaniak.multiplatform_calendar.core.RobolectricTestsBase
import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.CalendarTypeConverters
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.remote.AuthDataSource
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.CalendarRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.LocalSettingsRepository
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarType
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.CalendarNotificationSettings
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.NotificationTopic
import com.infomaniak.multiplatform_calendar.core.extensions.toICalUtcDateTime
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CalendarSyncRemoteSource
import com.infomaniak.multiplatform_calendar.data.remote.caldav.RustNetworkException
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteCalendarEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavCalendar
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavDiscovery
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventContent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventChangeRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventSyncDelta
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportCleanup
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceId
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteReplyScope
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteVeventSeed
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleFailureReason
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.crashreport.NoOpCrashReport
import com.infomaniak.multiplatform_core.crashreport.RecordingCrashReport
import com.infomaniak.multiplatform_core.organisations.domain.model.OrganisationId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CalendarRepositoryTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase

    @BeforeTest
    fun setUp() {
        val databaseConfig = DatabaseProviderFactory.createTestDatabaseConfig()
        database = databaseConfig.getCalendarDatabase(driver = DatabaseProviderFactory.driver(), inMemory = true) { null }
    }

    @AfterTest
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun syncEvents_storesTheEmailsOfTheUser() = runTest {
        val accountId = AccountId(1)
        database.accountDao().insert(AccountEntity(accountId))
        val remote = FakeCalendarSyncRemoteSource(
            calendars = emptyList(),
            userEmails = listOf("alice@example.com", "alias@example.com"),
        )

        repositoryWith(remote).syncEvents(accountId, fakeCredentials())

        assertEquals(listOf("alice@example.com", "alias@example.com"), storedEmails(accountId))
    }

    @Test
    fun syncEvents_keepsTheStoredEmails_whenTheyCannotBeRead() = runTest {
        val accountId = AccountId(1)
        database.accountDao().insert(AccountEntity(accountId, emails = listOf("alice@example.com")))
        val remote = FakeCalendarSyncRemoteSource(calendars = emptyList(), userEmails = null)

        repositoryWith(remote).syncEvents(accountId, fakeCredentials())

        assertEquals(listOf("alice@example.com"), storedEmails(accountId))
    }

    @Test
    fun syncEvents_persistsInfomaniakMetadata_andMapsKnownCalendarType() = runTest {
        val accountId = AccountId(9)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/metadata/"
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(
                RemoteDavCalendar(
                    url = calendarUrl,
                    displayName = "Cal",
                    organisationId = 42,
                    calendarType = "basic",
                    isDefaultCalendar = true,
                ),
            ),
        )
        val repository = repositoryWith(remote)

        repository.syncEvents(accountId, fakeCredentials())

        val calendarId = CalendarId(calendarUrl)
        val entity = database.calendarDao().findById(calendarId)!!
        assertEquals(OrganisationId(42), entity.organisationId)
        assertEquals("basic", entity.calendarType)
        assertTrue(entity.isDefaultCalendar)

        val calendar = repository.getCalendar(calendarId)
        assertEquals(OrganisationId(42), calendar.organisationId)
        assertEquals(CalendarType.Basic, calendar.calendarType)
        assertTrue(calendar.isDefaultCalendar)
    }

    @Test
    fun syncEvents_mapsUnknownCalendarTypeToUnknown_andKeepsRawValue() = runTest {
        val accountId = AccountId(10)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/metadata-unknown/"
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(
                RemoteDavCalendar(
                    url = calendarUrl,
                    displayName = "Cal",
                    calendarType = "team_shared",
                ),
            ),
        )
        val repository = repositoryWith(remote)

        repository.syncEvents(accountId, fakeCredentials())

        val calendarId = CalendarId(calendarUrl)
        assertEquals("team_shared", database.calendarDao().findById(calendarId)!!.calendarType)
        assertEquals(CalendarType.Unknown, repository.getCalendar(calendarId).calendarType)
    }

    @Test
    fun syncEvents_keepsTheSettingsOfTheAccountAndItsCalendars() = runTest {
        val accountId = AccountId(11)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarId = CalendarId("https://dav.example/cal/settings/")
        val repository = repositoryWith(
            FakeCalendarSyncRemoteSource(calendars = listOf(RemoteDavCalendar(url = calendarId.url, displayName = "Cal"))),
        )
        repository.syncEvents(accountId, fakeCredentials())
        val settings = LocalSettingsRepository(database.settingsDao())
        settings.setAccountNotificationsEnabled(accountId, enabled = false)
        settings.setCalendarNotificationsEnabled(calendarId, enabled = false)
        settings.setCalendarNotificationTopicEnabled(calendarId, NotificationTopic.Reminders, enabled = false)

        repository.syncEvents(accountId, fakeCredentials())
        database.accountDao().insert(AccountEntity(accountId))

        assertEquals(false, settings.observeAccountNotificationsEnabled(accountId).first())
        assertEquals(
            CalendarNotificationSettings(isEnabled = false, disabledTopics = setOf(NotificationTopic.Reminders)),
            settings.observeCalendarNotificationSettings(setOf(accountId)).first()[calendarId],
        )
    }

    @Test
    fun syncEvents_accountDeletedDuringSuspendedDiscovery_doesNotPersistCalendars() = runTest {
        val accountId = AccountId(12)
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "u", password = "p")
        val calendarUrl = "https://dav.example/cal/deleted-during-discovery/"
        val accountRepository = AccountRepository(
            accountDao = database.accountDao(),
            authDataSource = AuthDataSource(HttpClient(MockEngine { error("AuthDataSource must not be called in this test") })),
            dropCaldavConnections = {},
        )
        accountRepository.storeCredentials(accountId, credentials)
        val discoverStarted = CompletableDeferred<Unit>()
        val releaseDiscover = CompletableDeferred<Unit>()
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal")),
        ).apply {
            onDiscover = {
                discoverStarted.complete(Unit)
                releaseDiscover.await()
            }
        }
        val repository = repositoryWith(remote)

        val syncJob = launch {
            repository.syncEvents(accountId, credentials)
        }
        discoverStarted.await()
        accountRepository.removeCredentials(accountId)
        releaseDiscover.complete(Unit)
        syncJob.join()

        assertNull(database.calendarDao().findById(CalendarId(calendarUrl)))
    }

    @Test
    fun syncEvents_metadataFailureSkipsAccountAndReportsIt() = runTest {
        val accountId = AccountId(13)
        database.accountDao().insert(AccountEntity(accountId))
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = "https://dav.example/cal/should-not-sync/", displayName = "Cal")),
        ).apply {
            onDiscover = { throw IOException("metadata unavailable") }
        }
        val crashReport = RecordingCrashReport()
        val repository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = crashReport,
            eventDao = database.eventDao(),
        )

        repository.syncEvents(accountId, fakeCredentials())

        assertEquals(0, remote.syncCollectionCallsByCalendar.size)
        assertEquals(1, crashReport.exceptionCaptures.size)
        assertEquals("Skip account", crashReport.exceptionCaptures.single().message)
    }

    @Test
    fun syncEvents_networkMetadataFailurePropagates() = runTest {
        val accountId = AccountId(14)
        database.accountDao().insert(AccountEntity(accountId))
        val remote = FakeCalendarSyncRemoteSource(calendars = emptyList()).apply {
            onDiscover = { throw RustNetworkException("network unavailable", IOException("offline")) }
        }
        val crashReport = RecordingCrashReport()
        val repository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = crashReport,
            eventDao = database.eventDao(),
        )

        assertFailsWith<RustNetworkException> {
            repository.syncEvents(accountId, fakeCredentials())
        }
        assertEquals(0, crashReport.exceptionCaptures.size)
    }

    @Test
    fun syncEvents_cancellationAndFatalMetadataFailurePropagate() = runTest {
        val accountId = AccountId(15)
        database.accountDao().insert(AccountEntity(accountId))
        val cancelledRepository = CalendarRepository(
            caldavClient = FakeCalendarSyncRemoteSource(calendars = emptyList()).apply {
                onDiscover = { throw CancellationException("cancelled") }
            },
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = NoOpCrashReport,
            eventDao = database.eventDao(),
        )
        assertFailsWith<CancellationException> {
            cancelledRepository.syncEvents(accountId, fakeCredentials())
        }

        val fatalRepository = CalendarRepository(
            caldavClient = FakeCalendarSyncRemoteSource(calendars = emptyList()).apply {
                onDiscover = { throw AssertionError("fatal") }
            },
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = NoOpCrashReport,
            eventDao = database.eventDao(),
        )
        assertFailsWith<AssertionError> {
            fatalRepository.syncEvents(accountId, fakeCredentials())
        }
    }

    @Test
    fun downloadEventsByRange_metadataFailureSkipsAccount() = runTest {
        val accountId = AccountId(16)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/should-not-download/"
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal")),
        ).apply {
            onDiscover = { throw IOException("metadata unavailable") }
        }
        val repository = repositoryWith(remote)

        repository.downloadEventsByRange(
            accountId,
            fakeCredentials(),
            Instant.parse("2026-06-15T00:00:00Z"),
            Instant.parse("2026-06-16T00:00:00Z"),
        )

        assertEquals(0, remote.fullRangeRequestCount)
        assertEquals(emptyList(), remote.rangedCalendarUrls)
    }

    private fun repositoryWith(remote: CalendarSyncRemoteSource) = CalendarRepository(
        caldavClient = remote,
        accountDao = database.accountDao(),
        calendarDao = database.calendarDao(),
        crashReport = NoOpCrashReport,
        eventDao = database.eventDao(),
    )

    private suspend fun storedEmails(accountId: AccountId): List<String>? {
        val json = database.useReaderConnection { connection ->
            connection.usePrepared("SELECT emails FROM accounts WHERE id = ?") { statement ->
                statement.bindLong(1, accountId.value)
                if (statement.step()) statement.getText(0) else null
            }
        }
        return CalendarTypeConverters().toStringList(json)
    }

    fun showOnlyCalendar_hidesEveryOtherCalendarAcrossAccounts() = runTest {
        val accounts = listOf(AccountId(10), AccountId(11))
        accounts.forEach { database.accountDao().insert(AccountEntity(it)) }
        val ids = listOf("a", "b", "c").map { CalendarId("https://dav.example/cal/$it/") }
        ids.forEachIndexed { index, id ->
            database.calendarDao().insert(
                CalendarEntity(id = id, accountId = accounts[index % 2], displayName = id.url, color = null),
            )
        }
        val repository = CalendarRepository(
            FakeCalendarSyncRemoteSource(calendars = emptyList()),
            accountDao = database.accountDao(),
            database.calendarDao(),
            NoOpCrashReport,
            database.eventDao(),
        )

        repository.showOnlyCalendar(ids[1])

        val visibility = ids.associateWith { database.calendarDao().findById(it)?.isVisible }
        assertEquals(mapOf(ids[0] to false, ids[1] to true, ids[2] to false), visibility)
    }

    @Test
    fun showOnlyCalendar_withUnknownCalendarId_keepsVisibilityUnchanged() = runTest {
        val accountId = AccountId(10)
        database.accountDao().insert(AccountEntity(accountId))
        val ids = listOf("a", "b").map { CalendarId("https://dav.example/cal/$it/") }
        ids.forEach { id ->
            database.calendarDao().insert(
                CalendarEntity(
                    id = id,
                    accountId = accountId,
                    displayName = id.url,
                    color = null,
                    isVisible = true,
                ),
            )
        }
        val repository = CalendarRepository(
            FakeCalendarSyncRemoteSource(calendars = emptyList()),
            accountDao = database.accountDao(),
            database.calendarDao(),
            NoOpCrashReport,
            database.eventDao(),
        )

        repository.showOnlyCalendar(CalendarId("https://dav.example/cal/missing/"))

        val visibility = ids.associateWith { database.calendarDao().findById(it)?.isVisible }
        assertEquals(mapOf(ids[0] to true, ids[1] to true), visibility)
    }

    @Test
    fun observeCalendar_emitsTheCalendarAndItsChanges_thenNullOnceDeleted() = runTest {
        val accountId = AccountId(10)
        database.accountDao().insert(AccountEntity(accountId))
        val id = CalendarId("https://dav.example/cal/a/")
        val entity = CalendarEntity(id = id, accountId = accountId, displayName = "Work", color = null)
        database.calendarDao().insert(entity)
        val displayNames = Channel<String?>(Channel.UNLIMITED)
        val collector = launch {
            repositoryWith(FakeCalendarSyncRemoteSource(calendars = emptyList())).observeCalendar(id)
                .map { it?.displayName }
                .distinctUntilChanged()
                .collect(displayNames::send)
        }

        assertEquals("Work", displayNames.receive())

        database.calendarDao().update(entity.copy(displayName = "Home"))
        assertEquals("Home", displayNames.receive())

        database.calendarDao().deleteCalendarsNotExisting(accountId, ids = emptyList())
        assertNull(displayNames.receive())
        collector.cancel()
    }

    @Test
    fun observeCalendar_withUnknownCalendarId_emitsNull() = runTest {
        val repository = repositoryWith(FakeCalendarSyncRemoteSource(calendars = emptyList()))

        assertNull(repository.observeCalendar(CalendarId("https://dav.example/cal/missing/")).first())
    }

    @Test
    fun syncEvents_upsertsChanged_deletesRemoved_andUpdatesSyncToken() = runTest {
        val accountId = AccountId(3)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/sync/"
        val calendarId = CalendarId(calendarUrl)
        val toDelete = remoteEvent(url = "${calendarUrl}to-delete.ics", uid = "uid-delete")
        val changed = remoteEvent(url = "${calendarUrl}changed.ics", uid = "uid-changed")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = listOf(toDelete)
            syncResults[calendarUrl] = RemoteEventSyncDelta(
                syncToken = "sync-token-2",
                items = listOf(
                    RemoteEventChangeRef(eventUrl = toDelete.url, isDeleted = true),
                    RemoteEventChangeRef(eventUrl = changed.url, isDeleted = false),
                ),
            )
            eventsByUrls[chainedKey(calendarUrl, listOf(changed.url))] = listOf(changed)
        }
        val repository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = NoOpCrashReport,
            eventDao = database.eventDao(),
        )

        // Seed one event that should be removed by incremental sync.
        val seedStart = Instant.parse("2026-06-15T00:00:00Z")
        val seedEnd = Instant.parse("2026-06-16T00:00:00Z")
        repository.downloadEventsByRange(accountId, fakeCredentials(), seedStart, seedEnd)

        repository.syncEvents(accountId, fakeCredentials())

        val storedIds = database.eventDao().observeEvents(calendarId).first().map { it.id.url }
        assertEquals(listOf(changed.url), storedIds)
        assertEquals("sync-token-2", database.calendarDao().findById(calendarId)?.syncToken)
    }

    @Test
    fun syncEvents_retriesWhileSyncCollectionHasPendingDelta() = runTest {
        val accountId = AccountId(31)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/pending-delta/"
        val calendarId = CalendarId(calendarUrl)
        val firstChanged = remoteEvent(url = "${calendarUrl}first.ics", uid = "uid-first")
        val secondChanged = remoteEvent(url = "${calendarUrl}second.ics", uid = "uid-second")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal")),
        ).apply {
            val sequence = ArrayDeque(
                listOf(
                    RemoteEventSyncDelta(
                        syncToken = "token-2",
                        items = listOf(RemoteEventChangeRef(eventUrl = firstChanged.url, isDeleted = false)),
                    ),
                    RemoteEventSyncDelta(
                        syncToken = "token-3",
                        items = listOf(RemoteEventChangeRef(eventUrl = secondChanged.url, isDeleted = false)),
                    ),
                    RemoteEventSyncDelta(syncToken = "token-3", items = emptyList()),
                ),
            )
            syncCollectionHandler = { _, _ -> sequence.removeFirst() }
            eventsByUrl[firstChanged.url] = firstChanged
            eventsByUrl[secondChanged.url] = secondChanged
        }
        val repository = repositoryWith(remote)

        repository.syncEvents(accountId, fakeCredentials())

        val storedIds = database.eventDao().observeEvents(calendarId).first().map { it.id.url }.sorted()
        assertEquals(listOf(firstChanged.url, secondChanged.url).sorted(), storedIds)
        assertEquals("token-3", database.calendarDao().findById(calendarId)?.syncToken)
        assertEquals(3, remote.syncCollectionCallsByCalendar[calendarUrl])
    }

    @Test
    fun syncEvents_refetchesEventsWithoutUidOnceTheMigrationResetTheSyncToken() = runTest {
        val accountId = AccountId(32)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/missing-uid/"
        val calendarId = CalendarId(calendarUrl)
        val event = remoteEvent(url = "${calendarUrl}event.ics", uid = "uid-event")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal")),
        ).apply {
            syncCollectionHandler = { _, syncToken ->
                val changes = listOf(RemoteEventChangeRef(eventUrl = event.url, isDeleted = false))
                RemoteEventSyncDelta(syncToken = "token", items = if (syncToken == null) changes else emptyList())
            }
            eventsByUrl[event.url] = event
        }
        val repository = repositoryWith(remote)
        repository.syncEvents(accountId, fakeCredentials())
        database.useWriterConnection { connection ->
            connection.usePrepared("UPDATE events SET uid = '', etag = ''") { it.step() }
            connection.usePrepared("UPDATE calendars SET syncToken = NULL") { it.step() }
        }

        repository.syncEvents(accountId, fakeCredentials())

        assertEquals("uid-event", database.eventDao().getEvent(EventId(event.url))?.uid)
        assertEquals("token", database.calendarDao().findById(calendarId)?.syncToken)
    }

    @Test
    fun syncEvents_batchesChangedEventsAndUpdatesSyncToken() = runTest {
        val accountId = AccountId(9)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/batching/"
        val calendarId = CalendarId(calendarUrl)
        val changedEvents = (1..130).map { index ->
            remoteEvent(url = "${calendarUrl}event-$index.ics", uid = "uid-$index")
        }
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal")),
        ).apply {
            syncResults[calendarUrl] = RemoteEventSyncDelta(
                syncToken = "new-sync-token",
                items = changedEvents.map { event ->
                    RemoteEventChangeRef(eventUrl = event.url, isDeleted = false)
                },
            )
            eventsByUrl.putAll(changedEvents.associateBy(RemoteDavEvent::url))
        }

        repositoryWith(remote).syncEvents(accountId, fakeCredentials())

        assertEquals(listOf(64, 64, 2), remote.multigetRequests.map { it.size })
        assertEquals(130, database.eventDao().observeEvents(calendarId).first().size)
        assertEquals("new-sync-token", database.calendarDao().findById(calendarId)?.syncToken)
    }

    @Test
    fun downloadEventsByRange_persistsCompleteRawIcs_includingCustomAndAlarmContent() = runTest {
        val accountId = AccountId(6)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/raw-ics/"
        val eventUrl = "${calendarUrl}rich.ics"
        val icsData = "BEGIN:VEVENT\r\n" +
                "UID:uid-raw\r\n" +
                "SUMMARY:S\r\n" +
                "DTSTART:20260615T140000Z\r\n" +
                "X-CUSTOM-PROP:keep-me\r\n" +
                "BEGIN:VALARM\r\nACTION:DISPLAY\r\nTRIGGER:-PT15M\r\nX-VENDOR:v\r\nEND:VALARM\r\n" +
                "END:VEVENT\r\n"
        val event = remoteEvent(url = eventUrl, uid = "uid-raw", icsData = icsData)
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = listOf(event)
        }
        val repository = CalendarRepository(
            remote,
            database.accountDao(),
            database.calendarDao(),
            NoOpCrashReport,
            database.eventDao(),
        )

        val start = Instant.parse("2026-06-15T00:00:00Z")
        val end = Instant.parse("2026-06-16T00:00:00Z")
        repository.downloadEventsByRange(accountId, fakeCredentials(), start, end)

        assertEquals(icsData, database.eventDao().getRawIcs(EventId(eventUrl)))
    }

    @Test
    fun downloadEventsByRange_usesUtcBounds_andUpsertsFetchedEvents() = runTest {
        val accountId = AccountId(4)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/range/"
        val calendarId = CalendarId(calendarUrl)
        val inRange = remoteEvent(url = "${calendarUrl}in-range.ics", uid = "uid-range")
        val start = Instant.parse("2026-06-15T10:00:00Z")
        val end = Instant.parse("2026-06-15T12:00:00Z")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = listOf(inRange)
        }
        val repository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = NoOpCrashReport,
            eventDao = database.eventDao(),
        )

        repository.downloadEventsByRange(accountId, fakeCredentials(), start, end)

        val storedIds = database.eventDao().observeEvents(calendarId).first().map { it.id.url }
        assertEquals(listOf(inRange.url), storedIds)
        assertEquals(start.toICalUtcDateTime(), remote.lastRangeStart)
        assertEquals(end.toICalUtcDateTime(), remote.lastRangeEnd)
        assertEquals(1, remote.fullRangeRequestCount)
        assertEquals(0, remote.refRangeRequestCount)
    }

    @Test
    fun downloadEventsByRange_skipsHiddenCalendars() = runTest {
        val accountId = AccountId(11)
        database.accountDao().insert(AccountEntity(accountId))
        val visibleCalendarUrl = "https://dav.example/cal/visible/"
        val hiddenCalendarUrl = "https://dav.example/cal/hidden/"
        val visibleCalendarId = CalendarId(visibleCalendarUrl)
        val hiddenCalendarId = CalendarId(hiddenCalendarUrl)
        database.calendarDao().upsert(
            listOf(
                CalendarEntity(
                    id = visibleCalendarId,
                    accountId = accountId,
                    displayName = "Visible",
                    color = null,
                    isVisible = true,
                ),
                CalendarEntity(
                    id = hiddenCalendarId,
                    accountId = accountId,
                    displayName = "Hidden",
                    color = null,
                    isVisible = false,
                ),
            ),
        )
        val visibleEvent = remoteEvent(url = "${visibleCalendarUrl}visible.ics", uid = "uid-visible")
        val hiddenEvent = remoteEvent(url = "${hiddenCalendarUrl}hidden.ics", uid = "uid-hidden")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(
                RemoteDavCalendar(url = visibleCalendarUrl, displayName = "Visible"),
                RemoteDavCalendar(url = hiddenCalendarUrl, displayName = "Hidden"),
            ),
        ).apply {
            rangeEvents[visibleCalendarUrl] = listOf(visibleEvent)
            rangeEvents[hiddenCalendarUrl] = listOf(hiddenEvent)
        }
        val repository = repositoryWith(remote)

        repository.downloadEventsByRange(
            accountId = accountId,
            credentials = fakeCredentials(),
            start = Instant.parse("2026-06-15T00:00:00Z"),
            end = Instant.parse("2026-06-16T00:00:00Z"),
        )

        assertEquals(listOf(visibleCalendarUrl), remote.rangedCalendarUrls)
        assertEquals(listOf(visibleEvent.url), database.eventDao().observeEvents(visibleCalendarId).first().map { it.id.url })
        assertEquals(emptyList(), database.eventDao().observeEvents(hiddenCalendarId).first())
    }

    @Test
    fun downloadEventsByRange_existingRange_reconcilesRefsAndFetchesOnlyChangedEvents() = runTest {
        val accountId = AccountId(5)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/range-sync/"
        val calendarId = CalendarId(calendarUrl)
        val unchanged = remoteEvent("${calendarUrl}unchanged.ics", "uid-unchanged", etag = "etag-1")
        val changedBefore = remoteEvent("${calendarUrl}changed.ics", "uid-changed", etag = "etag-1")
        val changedAfter = remoteEvent("${calendarUrl}changed.ics", "uid-changed", etag = "etag-2")
        val deleted = remoteEvent("${calendarUrl}deleted.ics", "uid-deleted", etag = "etag-1")
        val added = remoteEvent("${calendarUrl}added.ics", "uid-added", etag = "etag-1")
        val start = Instant.parse("2026-06-15T10:00:00Z")
        val end = Instant.parse("2026-06-15T16:00:00Z")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = listOf(unchanged, changedBefore, deleted)
        }
        val repository = CalendarRepository(
            remote,
            database.accountDao(),
            database.calendarDao(),
            NoOpCrashReport,
            database.eventDao(),
        )

        repository.downloadEventsByRange(accountId, fakeCredentials(), start, end)
        remote.rangeRefs[calendarUrl] = listOf(
            RemoteDavEventRef(unchanged.url, unchanged.etag),
            RemoteDavEventRef(changedAfter.url, changedAfter.etag),
            RemoteDavEventRef(added.url, added.etag),
        )
        remote.eventsByUrls[chainedKey(calendarUrl, listOf(changedAfter.url, added.url))] = listOf(changedAfter, added)

        repository.downloadEventsByRange(accountId, fakeCredentials(), start, end)

        val stored = database.eventDao().observeEvents(calendarId).first()
        assertEquals(listOf(added.url, changedAfter.url, unchanged.url), stored.map { it.id.url }.sorted())
        assertEquals("etag-2", stored.single { it.id.url == changedAfter.url }.etag)
        assertEquals(1, remote.fullRangeRequestCount)
        assertEquals(1, remote.refRangeRequestCount)
        assertEquals(listOf(added.url, changedAfter.url), remote.lastMultigetUrls.sorted())
    }

    @Test
    fun downloadEventsByRange_skipsEventsThatFailToParse_andUpsertsTheRest() = runTest {
        val accountId = AccountId(1)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/1/"
        val calendarId = CalendarId(calendarUrl)
        val validBefore = remoteEvent(url = "${calendarUrl}valid-before.ics", uid = "uid-1")
        val invalid = remoteEvent(url = "${calendarUrl}invalid.ics", uid = "uid-2", dtstart = null)
        val validAfter = remoteEvent(url = "${calendarUrl}valid-after.ics", uid = "uid-3")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = listOf(validBefore, invalid, validAfter)
        }
        val crashReport = RecordingCrashReport()
        val repository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = crashReport,
            eventDao = database.eventDao(),
        )

        val start = Instant.parse("2026-06-15T00:00:00Z")
        val end = Instant.parse("2026-06-16T00:00:00Z")
        repository.downloadEventsByRange(accountId, fakeCredentials(), start, end)

        val storedIds = database.eventDao().observeEvents(calendarId).first().map { it.id.url }
        assertEquals(listOf(validBefore.url, validAfter.url).sorted(), storedIds.sorted())
        assertEquals(1, crashReport.exceptionCaptures.size)
        assertEquals("Skip event", crashReport.exceptionCaptures[0].message)
        assertEquals(invalid.url, crashReport.exceptionCaptures[0].data?.get("eventUrl"))
    }

    @Test
    fun downloadEventsByRange_allEventsInvalid_upsertsEmptyList_doesNotThrow() = runTest {
        val accountId = AccountId(2)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/only-bad/"
        val calendarId = CalendarId(calendarUrl)
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = listOf(remoteEvent(url = "${calendarUrl}bad.ics", uid = "u", dtstart = null))
        }
        val repository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = NoOpCrashReport,
            eventDao = database.eventDao(),
        )

        val start = Instant.parse("2026-06-15T00:00:00Z")
        val end = Instant.parse("2026-06-16T00:00:00Z")
        repository.downloadEventsByRange(accountId, fakeCredentials(), start, end)

        assertEquals(emptyList(), database.eventDao().observeEvents(calendarId).first())
    }

    @Test
    fun downloadEventsByRange_dropsInvalidRecurrence_keepsEvent_andLogsReason() = runTest {
        val accountId = AccountId(8)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/rrule/"
        val calendarId = CalendarId(calendarUrl)
        // Valid event whose RRULE is missing FREQ: the recurrence is dropped, but the event must still be persisted.
        val event = remoteEvent(url = "${calendarUrl}bad-rrule.ics", uid = "u", rrule = "COUNT=5")
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = listOf(event)
        }
        val crashReport = RecordingCrashReport()
        val repository = CalendarRepository(
            caldavClient = remote,
            accountDao = database.accountDao(),
            calendarDao = database.calendarDao(),
            crashReport = crashReport,
            eventDao = database.eventDao(),
        )

        val start = Instant.parse("2026-06-15T00:00:00Z")
        val end = Instant.parse("2026-06-16T00:00:00Z")
        repository.downloadEventsByRange(accountId, fakeCredentials(), start, end)

        val stored = database.eventDao().observeEvents(calendarId).first().single()
        assertEquals(event.url, stored.id.url)
        assertNull(stored.rrule, "The invalid recurrence must be dropped, not the whole event")

        val captured = crashReport.captures.single()
        assertEquals("Dropped RRULE", captured.message)
        assertEquals(event.url, captured.data?.get("eventUrl"))
        assertEquals(RecurrenceRuleFailureReason.MissingFrequency.name, captured.data?.get("reason"))
    }

    @Test
    fun downloadEventsByRange_honorsCancellation_stopsBeforeProcessingEvents() = runTest {
        val accountId = AccountId(7)
        database.accountDao().insert(AccountEntity(accountId))
        val calendarUrl = "https://dav.example/cal/cancel/"
        val calendarId = CalendarId(calendarUrl)
        var syncJob: Job? = null
        // Each event has an invalid RRULE that would be dropped and logged if the loop ever processed it.
        val events = (1..3).map { remoteEvent(url = "${calendarUrl}e$it.ics", uid = "u$it", rrule = "COUNT=5") }
        val remote = FakeCalendarSyncRemoteSource(
            calendars = listOf(RemoteDavCalendar(url = calendarUrl, displayName = "Cal", isDefaultCalendar = true)),
        ).apply {
            rangeEvents[calendarUrl] = events
            // Cancel the parent sync job right after events are fetched, before the per-event loop runs.
            onGetEventsInRange = { syncJob?.cancel() }
        }
        val crashReport = RecordingCrashReport()
        val repository =
            CalendarRepository(remote, database.accountDao(), database.calendarDao(), crashReport, database.eventDao())

        syncJob = launch {
            repository.downloadEventsByRange(
                accountId,
                fakeCredentials(),
                Instant.parse("2026-06-15T00:00:00Z"),
                Instant.parse("2026-06-16T00:00:00Z"),
            )
        }
        syncJob.join()

        assertTrue(syncJob.isCancelled, "The cancelled sync should stop instead of completing")
        assertEquals(emptyList(), database.eventDao().observeEvents(calendarId).first())
        assertTrue(crashReport.captures.isEmpty(), "No per-event work should run once the sync is cancelled")
    }

    // ---- helpers --------------------------------------------------------------------------------

    private fun fakeCredentials() = DavAccount(baseUrl = "https://dav.example", username = "u", password = "p")

    private fun remoteEvent(
        url: String,
        uid: String,
        dtstart: String? = "20260615T140000Z",
        etag: String = "etag",
        rrule: String? = null,
        icsData: String = "BEGIN:VEVENT\nUID:$uid\nEND:VEVENT",
    ) = RemoteDavEvent(
        url = url,
        etag = etag,
        icsData = icsData,
        uid = uid,
        rrule = rrule,
        content = RemoteDavEventContent(
            summary = "S",
            description = null,
            location = null,
            dtstart = dtstart,
            dtStartTzid = null,
            dtend = null,
            dtEndTzid = null,
            duration = null,
            created = null,
            lastModified = null,
            dtstamp = null,
            status = null,
            transp = null,
            classification = null,
            priority = null,
            sequence = null,
            categories = null,
            colorHex = null,
            colorIcalName = null,
            attendees = emptyList(),
        ),
    )

    private class FakeCalendarSyncRemoteSource(
        private val calendars: List<RemoteDavCalendar>,
        private val userEmails: List<String>? = emptyList(),
    ) : CalendarSyncRemoteSource {
        val syncResults: MutableMap<String, RemoteEventSyncDelta> = mutableMapOf()
        val syncCollectionCallsByCalendar: MutableMap<String, Int> = mutableMapOf()
        var syncCollectionHandler: (suspend (calendarUrl: String, syncToken: String?) -> RemoteEventSyncDelta)? = null
        val eventsByUrls: MutableMap<String, List<RemoteDavEvent>> = mutableMapOf()
        val eventsByUrl: MutableMap<String, RemoteDavEvent> = mutableMapOf()
        val rangeEvents: MutableMap<String, List<RemoteDavEvent>> = mutableMapOf()
        val rangeRefs: MutableMap<String, List<RemoteDavEventRef>> = mutableMapOf()
        val multigetRequests: MutableList<List<String>> = mutableListOf()
        var lastRangeStart: String? = null
        var lastRangeEnd: String? = null
        var fullRangeRequestCount: Int = 0
        var refRangeRequestCount: Int = 0
        var lastMultigetUrls: List<String> = emptyList()
        val rangedCalendarUrls: MutableList<String> = mutableListOf()
        var onDiscover: (suspend () -> Unit)? = null
        var onGetEventsInRange: (suspend () -> Unit)? = null

        override suspend fun discover(credentials: DavAccount): RemoteDavDiscovery {
            onDiscover?.invoke()
            return RemoteDavDiscovery(userEmails, calendars)
        }

        override suspend fun getEventsInRange(
            credentials: DavAccount,
            calendarUrl: String,
            start: String,
            end: String,
        ): List<RemoteDavEvent> {
            fullRangeRequestCount++
            rangedCalendarUrls += calendarUrl
            lastRangeStart = start
            lastRangeEnd = end
            onGetEventsInRange?.invoke()
            return rangeEvents[calendarUrl].orEmpty()
        }

        override suspend fun getEventRefsInRange(
            credentials: DavAccount,
            calendarUrl: String,
            start: String,
            end: String,
        ): List<RemoteDavEventRef> {
            refRangeRequestCount++
            lastRangeStart = start
            lastRangeEnd = end
            return rangeRefs[calendarUrl].orEmpty()
        }

        override suspend fun syncCollection(
            credentials: DavAccount,
            calendarUrl: String,
            syncToken: String?,
        ): RemoteEventSyncDelta {
            syncCollectionCallsByCalendar[calendarUrl] = (syncCollectionCallsByCalendar[calendarUrl] ?: 0) + 1
            syncCollectionHandler?.let { return it(calendarUrl, syncToken) }
            val configured = syncResults[calendarUrl]
            if (configured != null && syncToken == configured.syncToken) {
                return RemoteEventSyncDelta(syncToken = syncToken, items = emptyList())
            }
            return configured ?: RemoteEventSyncDelta(syncToken = syncToken, items = emptyList())
        }

        override suspend fun getEventsByUrls(credentials: DavAccount, calendarUrl: String, eventUrls: List<String>) =
            (eventsByUrls[chainedKey(calendarUrl, eventUrls)] ?: eventUrls.mapNotNull(eventsByUrl::get)).also {
                multigetRequests += eventUrls.toList()
                lastMultigetUrls = eventUrls
            }

        override suspend fun updateCalendar(credentials: DavAccount, calendarUrl: String, edit: RemoteCalendarEdit) = Unit
        override suspend fun patchEventIcs(icsData: String, edit: RemoteEventEdit) = error("not used")
        override suspend fun buildEventIcs(edit: RemoteEventEdit, seed: RemoteVeventSeed?) = error("not used")
        override suspend fun splitIcs(icsData: String) = error("not used")
        override suspend fun prepareImportIcs(icsData: String, cleanup: RemoteImportCleanup) = error("not used")
        override fun parseScheduledAbsence(icsData: String) = error("not used")
        override suspend fun upsertOverrideIcs(
            icsData: String,
            recurrenceId: RemoteRecurrenceId,
            edit: RemoteEventEdit,
            seed: RemoteVeventSeed?,
        ) =
            error("not used")

        override suspend fun setParticipationStatus(
            icsData: String,
            scope: RemoteReplyScope,
            emails: List<String>,
            partStat: String,
            stamp: String,
        ) =
            error("not used")

        override suspend fun createEvent(
            credentials: DavAccount,
            calendarUrl: String,
            icsData: String,
            notifyAttendees: Boolean,
        ) = error("not used")

        override suspend fun importEvent(credentials: DavAccount, calendarUrl: String, uid: String, icsData: String) =
            error("not used")

        override suspend fun updateEvent(
            credentials: DavAccount,
            eventUrl: String,
            etag: String,
            icsData: String,
            notifyAttendees: Boolean,
        ) = error("not used")

        override suspend fun deleteEvent(credentials: DavAccount, eventUrl: String, etag: String, notifyAttendees: Boolean) = Unit
    }
}

private fun chainedKey(calendarUrl: String, eventUrls: List<String>): String {
    return "$calendarUrl|${eventUrls.sorted().joinToString(",")}"
}
