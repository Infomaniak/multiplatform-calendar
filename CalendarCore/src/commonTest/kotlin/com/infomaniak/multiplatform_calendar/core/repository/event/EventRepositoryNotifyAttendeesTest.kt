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
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventEditData
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceTarget
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParticipationReply
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceScope
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CaldavHttpException
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

internal class EventRepositoryNotifyAttendeesTest : EventRepositoryTestBase() {

    private val seriesId = EventId("https://cal/main/series.ics")
    private val plainId = EventId("https://cal/main/plain.ics")

    @Test
    fun createEvent_forwardsNotifyAttendees() = runTest {
        seedCalendar()
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/main/new.ics", etag = "1")

        repository.createEvent(CREDENTIALS, editData(title = "Silent"), notifyAttendees = false)

        assertEquals(listOf(false), fakeCaldav.notifiedWrites)
    }

    @Test
    fun updateEvent_notifiesTheAttendeesWhenAsked() = runTest {
        seedSeries()

        updateSeries(RecurrenceScope.AllOccurrences, editData(title = "Renamed"), notifyAttendees = true)

        assertEquals(listOf(true), fakeCaldav.notifiedWrites)
    }

    @Test
    fun updateEvent_allOccurrences_forwardsNotifyAttendees() = runTest {
        seedSeries()

        updateSeries(RecurrenceScope.AllOccurrences, silentEdit())

        assertEquals(listOf(false), fakeCaldav.notifiedWrites)
    }

    @Test
    fun updateEvent_thisOccurrence_forwardsNotifyAttendees() = runTest {
        seedSeries()

        updateSeries(RecurrenceScope.ThisOccurrence, silentEdit())

        assertEquals(listOf(false), fakeCaldav.notifiedWrites)
    }

    @Test
    fun updateEvent_thisAndFollowing_forwardsNotifyAttendeesToTheTailAndTheMaster() = runTest {
        seedSeries()

        updateSeries(
            RecurrenceScope.ThisAndFollowing,
            silentEdit(recurrence = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3)),
        )

        assertEquals(listOf(false, false), fakeCaldav.notifiedWrites)
    }

    @Test
    fun updateEvent_nonRecurring_forwardsNotifyAttendees() = runTest {
        seedPlainEvent()

        repository.updateEvent(CREDENTIALS, CREDENTIALS, plainId, silentEdit(), notifyAttendees = false)

        assertEquals(listOf(false), fakeCaldav.notifiedWrites)
    }

    @Test
    fun updateEvent_crossCalendarMove_forwardsNotifyAttendeesToTheCreateAndTheSourceDelete() = runTest {
        seedSeries()
        val target = CalendarId("calendar://target")
        seedCalendar(calendarId = target)
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/target/series.ics", etag = "2")

        repository.updateEvent(
            CREDENTIALS,
            CREDENTIALS,
            seriesId,
            silentEdit(calendarId = target),
            notifyAttendees = false,
        )

        assertEquals(listOf(false, false), fakeCaldav.notifiedWrites)
        assertEquals(listOf(seriesId.url to "1"), fakeCaldav.deletes)
    }

    @Test
    fun updateEvent_retriedAfterAConflict_stillForwardsNotifyAttendees() = runTest {
        seedSeries()
        fakeCaldav.storedEvents = listOf(
            remoteDavEvent(icsData = "SERVER-ICS", rrule = "FREQ=DAILY;COUNT=5").copy(url = seriesId.url, etag = "2"),
        )
        fakeCaldav.updateFailures += CaldavHttpException(
            statusCode = HttpStatusCode.PreconditionFailed.value,
            operation = "Update",
            message = "Precondition Failed",
            cause = null,
        )
        val data = checkNotNull(repository.getEditData(OccurrenceId.Master(seriesId)))

        repository.updateEvent(CREDENTIALS, CREDENTIALS, seriesId, data.copy(title = "Silent"), notifyAttendees = false)

        assertEquals(listOf(false, false), fakeCaldav.notifiedWrites)
    }

    @Test
    fun deleteEvent_notifiesTheAttendees() = runTest {
        seedPlainEvent()

        repository.deleteEvent(CREDENTIALS, plainId)

        assertEquals(listOf(true), fakeCaldav.notifiedWrites)
    }

    @Test
    fun deleteEvent_thisOccurrence_notifiesTheAttendees() = runTest {
        seedSeries()

        repository.deleteEvent(CREDENTIALS, seriesTarget(RecurrenceScope.ThisOccurrence))

        assertEquals(listOf(true), fakeCaldav.notifiedWrites)
    }

    @Test
    fun deleteEvent_thisAndFollowing_notifiesTheAttendees() = runTest {
        seedSeries()

        repository.deleteEvent(CREDENTIALS, seriesTarget(RecurrenceScope.ThisAndFollowing))

        assertEquals(listOf(true), fakeCaldav.notifiedWrites)
    }

    @Test
    fun updateParticipationStatus_notifiesTheOrganizer() = runTest {
        seedPlainEvent()

        repository.updateParticipationStatus(CREDENTIALS, OccurrenceTarget.Single(OccurrenceId.Master(plainId)), ParticipationReply.Accepted)

        assertEquals(listOf(true), fakeCaldav.notifiedWrites)
    }

    private suspend fun seedPlainEvent() {
        seedCalendar()
        val event = dailyMasterEntity(plainId, CALENDAR_ID).copy(rrule = null, hasRecurrence = false, recurrenceBounds = null)
        eventDao().upsert(listOf(EventWithRawIcs(event, "BEGIN:VEVENT")))
    }

    private suspend fun seedSeries() {
        seedCalendar()
        val master = recurringColorMaster(
            eventId = seriesId,
            dtStart = LocalDateTime(2026, 6, 15, 10, 0),
            rrule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 5),
        )
        eventDao().upsert(listOf(EventWithRawIcs(master, "BEGIN:VEVENT")))
    }

    private suspend fun updateSeries(scope: RecurrenceScope, data: EventEditData, notifyAttendees: Boolean = false) =
        repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            target = seriesTarget(scope),
            data = data,
            notifyAttendees = notifyAttendees,
        )

    private fun seriesTarget(scope: RecurrenceScope) =
        OccurrenceTarget.Recurring(occurrenceOf(seriesId, LocalDateTime(2026, 6, 17, 10, 0)), scope)

    private fun silentEdit(calendarId: CalendarId = CALENDAR_ID, recurrence: RecurrenceRule? = null) =
        editData(title = "Silent", calendarId = calendarId, recurrence = recurrence)
}
