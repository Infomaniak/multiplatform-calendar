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

import com.infomaniak.multiplatform_calendar.core.data.local.entity.AbsenceEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceTarget
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceScope
import com.infomaniak.multiplatform_calendar.core.domain.model.exceptions.CalendarSdkException
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CaldavHttpException
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteScheduledAbsence
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

internal class EventRepositoryAbsenceTest : EventRepositoryTestBase() {

    private val eventId = EventId("https://cal/main/absence.ics")
    private val occurrence = occurrenceOf(eventId, LocalDateTime(2026, 6, 16, 10, 0))

    private suspend fun seedSeries(isAbsence: Boolean) {
        seedCalendar()
        val master = dailyMasterEntity(eventId, CALENDAR_ID)
        val absence = if (isAbsence) AbsenceEntity(
            eventId = eventId,
            absenceId = "absence-id",
            statusEmoji = "palm_tree",
            statusText = null,
            autoReplyContent = null,
            autoDeclineInvitation = false,
        ) else null
        eventDao().upsert(listOf(EventWithRawIcs(master, "LOCAL-ICS", absence = absence)))
    }

    private suspend fun rename(scope: RecurrenceScope) = repository.updateEvent(
        CREDENTIALS,
        CREDENTIALS,
        OccurrenceTarget.Recurring(occurrence, scope),
        checkNotNull(repository.getEditData(occurrence)).copy(title = "Renamed"),
        notifyAttendees = true,
    )

    @Test
    fun update_refusesEveryScopeOfAnAbsence() = runTest {
        seedSeries(isAbsence = true)

        RecurrenceScope.entries.forEach { scope ->
            assertFailsWith<CalendarSdkException>(scope.name) { rename(scope) }
        }

        assertEquals(emptyList(), fakeCaldav.updates)
        assertEquals(emptyList(), fakeCaldav.creates)
    }

    @Test
    fun update_refusesToMoveAnAbsenceToAnotherCalendar() = runTest {
        seedSeries(isAbsence = true)
        val destination = CalendarId("calendar://other")
        seedCalendar(calendarId = destination)
        val edit = checkNotNull(repository.getEditData(OccurrenceId.Master(eventId))).copy(calendarId = destination)

        assertFailsWith<CalendarSdkException> {
            repository.updateEvent(CREDENTIALS, CREDENTIALS, eventId, edit, notifyAttendees = true)
        }

        assertEquals(emptyList(), fakeCaldav.creates)
        assertEquals(emptyList(), fakeCaldav.deletes)
    }

    @Test
    fun update_refusesAnEventTheServerTurnedIntoAnAbsence() = runTest {
        seedSeries(isAbsence = false)
        fakeCaldav.storedEvents = listOf(
            remoteDavEvent(icsData = "SERVER-ICS", rrule = "FREQ=DAILY;COUNT=5").copy(
                url = eventId.url,
                etag = "2",
                scheduledAbsence = RemoteScheduledAbsence(
                    id = "absence-id",
                    statusEmoji = null,
                    statusText = null,
                    autoReplyContent = null,
                    autoDeclineInvitation = false,
                ),
            ),
        )
        fakeCaldav.updateFailures += CaldavHttpException(
            statusCode = HttpStatusCode.PreconditionFailed.value,
            operation = "Update",
            message = "Precondition Failed",
            cause = null,
        )

        assertFailsWith<CalendarSdkException> { rename(RecurrenceScope.ThisOccurrence) }

        assertEquals(1, fakeCaldav.updates.size)
        assertNotNull(eventDao().getAbsenceOf(eventId))
    }

    @Test
    fun delete_removesAnAbsence() = runTest {
        seedSeries(isAbsence = true)

        repository.deleteEvent(CREDENTIALS, OccurrenceTarget.Recurring(occurrence, RecurrenceScope.AllOccurrences))

        assertEquals(listOf(eventId.url to "1"), fakeCaldav.deletes)
        assertNull(eventDao().getEvent(eventId))
    }
}
