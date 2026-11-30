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
package com.infomaniak.multiplatform_calendar.core.repository.event

import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportOutcome
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcalDateValue
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcalDateValueType
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportCleanup
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal class EventRepositoryImportTest : EventRepositoryTestBase() {

    private companion object {
        val CREDENTIALS = DavAccount(baseUrl = "https://dav.example", username = "user", password = "secret")
    }

    @Test
    fun parseIcs_mapsEachEvent() = runTest {
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "ics", summary = "Standup", rrule = "FREQ=DAILY;COUNT=3").copy(uid = "standup"),
        )

        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()

        assertEquals("standup", event.uid)
        assertEquals("Standup", event.title)
        assertEquals(Frequency.Daily, event.timing.recurrenceRule?.freq)
    }

    @Test
    fun parseIcs_flagsTheEventsAlreadyStored() = runTest {
        seedCalendar()
        val stored = dailyMasterEntity(EventId("https://cal/main/stored.ics"), CALENDAR_ID)
        eventDao().upsert(listOf(EventWithRawIcs(stored, rawIcs = "")))
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "stored").copy(uid = stored.uid),
            remoteDavEvent(icsData = "new").copy(uid = "new"),
        )

        val events = repository.parseIcs("ics", TimeZone.UTC).events

        assertEquals(mapOf(stored.uid to true, "new" to false), events.associate { it.uid to it.alreadyImported })
    }

    @Test
    fun parseIcs_sortsTheEventsByStart() = runTest {
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "late", dtstart = "20260616T100000Z", dtend = "20260616T110000Z").copy(uid = "late"),
            remoteDavEvent(icsData = "early", dtstart = "20260615T100000Z", dtend = "20260615T110000Z").copy(uid = "early"),
        )

        assertEquals(listOf("early", "late"), repository.parseIcs("ics", TimeZone.UTC).events.map { it.uid })
    }

    @Test
    fun parseIcs_leavesOutTheEventsItCannotRead() = runTest {
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "broken", dtstart = "not a date").copy(uid = "broken"),
            remoteDavEvent(icsData = "valid").copy(uid = "valid"),
        )

        val parsed = repository.parseIcs("ics", TimeZone.UTC)

        assertEquals(listOf("valid"), parsed.events.map { it.uid })
        assertEquals(1, parsed.skippedCount)
    }

    @Test
    fun parseIcs_countsTheEventsLeftOutBySplitting() = runTest {
        fakeCaldav.splitEvents = listOf(remoteDavEvent(icsData = "valid").copy(uid = "valid"))
        fakeCaldav.splitDuplicateCount = 2
        fakeCaldav.splitUnreadableCount = 1

        assertEquals(3, repository.parseIcs("ics", TimeZone.UTC).skippedCount)
    }

    @Test
    fun parseIcs_withoutEvents_isEmpty() = runTest {
        assertTrue(repository.parseIcs("ics", TimeZone.UTC).events.isEmpty())
    }

    @Test
    fun importEvent_createsTheResourceAndStoresIt() = runTest {
        seedCalendar()
        val eventUrl = "https://cal/main/imported.ics"
        fakeCaldav.createdRef = RemoteDavEventRef(url = eventUrl, etag = "etag")
        fakeCaldav.splitEvents = listOf(remoteDavEvent(icsData = "imported ics").copy(uid = "imported"))
        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()

        val outcome = repository.importEvent(CREDENTIALS, CALENDAR_ID, event)

        assertEquals(ImportOutcome.Imported, outcome)
        assertEquals(listOf(CALENDAR_ID.url to "imported ics"), fakeCaldav.creates)
        assertEquals("imported", eventDao().getEvent(EventId(eventUrl))?.uid)
        assertEquals("imported ics", repository.getIcs(OccurrenceId.Master(EventId(eventUrl))))
    }

    @Test
    fun importEvent_whenItsUidIsStoredMeanwhile_leavesItAsItIs() = runTest {
        seedCalendar()
        fakeCaldav.splitEvents = listOf(remoteDavEvent(icsData = "ics").copy(uid = "uid-stored-meanwhile"))
        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()
        val stored = dailyMasterEntity(EventId("https://cal/main/stored.ics"), CALENDAR_ID).copy(uid = event.uid)
        eventDao().upsert(listOf(EventWithRawIcs(stored, rawIcs = "")))

        val outcome = repository.importEvent(CREDENTIALS, CALENDAR_ID, event)

        assertEquals(ImportOutcome.AlreadyImported, outcome)
        assertTrue(fakeCaldav.creates.isEmpty())
    }

    @Test
    fun importEvent_whileTheSameEventIsBeingImported_waitsThenLeavesItAsItIs() = runTest {
        val otherCalendarId = CalendarId("calendar://other")
        seedCalendar()
        seedCalendar(calendarId = otherCalendarId)
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/main/imported.ics", etag = "etag")
        fakeCaldav.splitEvents = listOf(remoteDavEvent(icsData = "ics").copy(uid = "imported"))
        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()
        val firstIsCreating = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        fakeCaldav.onCreate = {
            firstIsCreating.complete(Unit)
            releaseFirst.await()
        }

        val first = async(Dispatchers.Default) { repository.importEvent(CREDENTIALS, CALENDAR_ID, event) }
        firstIsCreating.await()
        val second = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            repository.importEvent(CREDENTIALS, otherCalendarId, event)
        }
        releaseFirst.complete(Unit)

        assertEquals(ImportOutcome.Imported, first.await())
        assertEquals(ImportOutcome.AlreadyImported, second.await())
        assertEquals(listOf(CALENDAR_ID.url to "ics"), fakeCaldav.creates)
    }

    @Test
    fun parseIcs_dropsTheRecurrencePartsItCannotRead() = runTest {
        val event = remoteDavEvent(icsData = "ics", rrule = "FREQ=SOMETIMES").copy(
            uid = "partial",
            rDates = listOf(
                RemoteIcalDateValue(value = "20260620T100000Z", valueType = RemoteIcalDateValueType.DateTime, tzid = null),
                RemoteIcalDateValue(value = "20260621T100000Z/PT1H", valueType = RemoteIcalDateValueType.Period, tzid = null),
            ),
            exDates = listOf(RemoteIcalDateValue(value = "garbage", valueType = RemoteIcalDateValueType.DateTime, tzid = null)),
        )
        fakeCaldav.splitEvents = listOf(event)
        val prepared = remoteDavEvent(icsData = "prepared", summary = "Prepared").copy(uid = "partial")
        fakeCaldav.prepareImport = { _, _ -> prepared }

        val importable = repository.parseIcs("ics", TimeZone.UTC).events.single()

        assertEquals(
            listOf(RemoteImportCleanup(dropsRrule = true, dropsRDates = false, dropsExDates = true)),
            fakeCaldav.importCleanups,
        )
        assertEquals("Prepared", importable.title)
    }

    @Test
    fun parseIcs_withAnUnknownTimeZone_fallsBackToUtc() = runTest {
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "ics", dtstart = "20260615T100000", dtend = "20260615T110000")
                .let { it.copy(uid = "custom", content = it.content.copy(dtStartTzid = "Custom/Zone", dtEndTzid = "Custom/Zone")) },
        )

        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()

        assertEquals(LocalDateTime(2026, 6, 15, 10, 0).toInstant(TimeZone.UTC), event.timing.startInstant(TimeZone.UTC))
    }

    @Test
    fun importEvent_whenTheCalendarHoldsIt_isAlreadyImported() = runTest {
        seedCalendar()
        fakeCaldav.splitEvents = listOf(remoteDavEvent(icsData = "ics").copy(uid = "on-server"))
        fakeCaldav.importFindsItExisting = true
        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()

        assertEquals(ImportOutcome.AlreadyImported, repository.importEvent(CREDENTIALS, CALENDAR_ID, event))
        assertTrue(eventDao().getExistingUids(listOf("on-server")).isEmpty())
    }

    @Test
    fun importEvent_whenStoringItFails_isImported() = runTest {
        seedCalendar()
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/main/imported.ics", etag = "etag")
        fakeCaldav.splitEvents = listOf(remoteDavEvent(icsData = "ics").copy(uid = "imported"))
        fakeCaldav.importedEvent = remoteDavEvent(icsData = "ics", dtstart = "not a date").copy(uid = "imported")
        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()

        assertEquals(ImportOutcome.Imported, repository.importEvent(CREDENTIALS, CALENDAR_ID, event))
        assertTrue(eventDao().getExistingUids(listOf("imported")).isEmpty())
    }
}
