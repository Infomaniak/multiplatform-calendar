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

import com.infomaniak.multiplatform_calendar.core.data.local.entity.AttendeeEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventContentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventTimingEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.AttendeeRole
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Classification
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventStatus
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceTarget
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParticipationStatus
import com.infomaniak.multiplatform_calendar.core.domain.model.event.TimeBlocking
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmTrigger
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.EventAlarm
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.TriggerRelation
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceScope
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CaldavHttpException
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavAttendee
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.WeekDayNum
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

internal class EventRepositoryCreateUpdateTest : EventRepositoryTestBase() {

    /**
     * Regression: a cross-calendar move persists the patched event **reparsed from its final ICS**,
     * so every server-only field (attendees, categories, rrule, status, sequence, refreshed
     * revision metadata, …) lands in the new local row, rebound to the new href/calendar/etag.
     */
    @Test
    fun updateEvent_crossCalendarMove_preservesServerOnlyFields_andRebindsRow() = runTest {
        val source = CalendarId("calendar://source")
        val target = CalendarId("calendar://target")
        seedCalendar(calendarId = source)
        seedCalendar(calendarId = target)

        val oldId = EventId("https://cal/source/event.ics")
        eventDao().upsert(listOf(EventWithRawIcs(richEvent(id = oldId, calendarId = source, etag = "etag-old"), "BEGIN:VEVENT")))

        // The bridge reparses the patched ICS; the fake returns that parsed event directly.
        fakeCaldav.patchedEvent = remoteDavEvent(
            icsData = "BEGIN:VEVENT\nUID:1\nSUMMARY:Renamed\nEND:VEVENT",
            summary = "Renamed",
            created = "20260101T080000Z",
            lastModified = "20260615T090000Z",
            dtstamp = "20260615T090000Z",
            rrule = "FREQ=WEEKLY;BYDAY=MO",
            status = "CONFIRMED",
            transp = "OPAQUE",
            classification = "PRIVATE",
            priority = "5",
            sequence = "4",
            categories = "work,urgent",
            attendees = listOf(
                RemoteDavAttendee(
                    email = "guest@example.com",
                    displayName = null,
                    status = "ACCEPTED",
                    role = "REQ-PARTICIPANT",
                    userType = null,
                    responseNeeded = false,
                ),
            ),
        )
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/target/event.ics", etag = "etag-new")

        val written = repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            eventId = oldId,
            data = editData(title = "Renamed", calendarId = target),
            notifyAttendees = true,
        )

        assertEquals(EventId("https://cal/target/event.ics"), written)
        // Remote choreography: create on the target (with the patched ICS), then delete the source.
        assertEquals(listOf("calendar://target" to fakeCaldav.patchedEvent.icsData), fakeCaldav.creates)
        assertEquals(listOf(oldId.url to "etag-old"), fakeCaldav.deletes)

        // Old local row is gone; new row lives at the new href in the target calendar.
        assertNull(database.eventDao().getEvent(oldId))
        val moved = database.eventDao().getEvent(EventId("https://cal/target/event.ics"))!!
        assertEquals(target, moved.calendarId)
        assertEquals("etag-new", moved.etag)
        assertEquals(fakeCaldav.patchedEvent.icsData, database.eventDao().getRawIcs(EventId("https://cal/target/event.ics")))
        assertEquals("Renamed", moved.content.summary)
        assertTrue(moved.isSynced)

        // Every parsed field from the patched event is persisted.
        assertEquals(
            RecurrenceRule(freq = Frequency.Weekly, byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY))),
            moved.rrule,
        )
        assertEquals(EventStatus.CONFIRMED, moved.content.status)
        assertEquals(TimeBlocking.Blocks, moved.content.timeBlocking)
        assertEquals(Classification.Private, moved.content.classification)
        assertEquals(5, moved.content.priority)
        assertEquals(listOf("work", "urgent"), moved.content.categories)
        assertEquals("guest@example.com", moved.content.attendees.single().email)

        // Revision metadata comes straight from the reparsed ICS (bumped by Rust's bump_revision).
        assertEquals(4, moved.content.sequence)
        assertEquals(LocalDateTime(2026, 6, 15, 9, 0), moved.content.dtStamp)
        assertEquals(LocalDateTime(2026, 6, 15, 9, 0), moved.content.lastModified)
        assertEquals(LocalDateTime(2026, 1, 1, 8, 0), moved.content.created)
    }

    /**
     * The CSS3 `COLOR` name survives a move because the local row is rebuilt from the patched ICS:
     * whatever color the ICS carries (here an unchanged `COLOR:royalblue`) round-trips into the row.
     */
    @Test
    fun updateEvent_crossCalendarMove_persistsIcalColorNameFromPatchedIcs() = runTest {
        val source = CalendarId("calendar://source")
        val target = CalendarId("calendar://target")
        seedCalendar(calendarId = source)
        seedCalendar(calendarId = target)

        val oldId = EventId("https://cal/source/event.ics")
        eventDao().upsert(listOf(EventWithRawIcs(richEvent(id = oldId, calendarId = source, etag = "etag-old"), "BEGIN:VEVENT")))

        fakeCaldav.patchedEvent = remoteDavEvent(
            icsData = "BEGIN:VEVENT\nUID:1\nCOLOR:royalblue\nEND:VEVENT",
            colorIcalName = "royalblue",
        )
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/target/event.ics", etag = "etag-new")

        repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            eventId = oldId,
            data = editData(title = "Original", calendarId = target),
            notifyAttendees = true,
        )

        val moved = database.eventDao().getEvent(EventId("https://cal/target/event.ics"))!!
        assertEquals("royalblue", moved.content.colorIcalName)
    }

    @Test
    fun updateEvent_crossAccountMove_createsWithTheDestinationAndDeletesWithTheSource() = runTest {
        val source = CalendarId("calendar://source")
        val target = CalendarId("calendar://target")
        seedCalendar(calendarId = source)
        seedCalendar(accountId = OTHER_ACCOUNT_ID, calendarId = target)

        val oldId = EventId("https://cal/source/event.ics")
        eventDao().upsert(listOf(EventWithRawIcs(richEvent(id = oldId, calendarId = source, etag = "etag-old"), "BEGIN:VEVENT")))
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/target/event.ics", etag = "etag-new")

        repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = OTHER_CREDENTIALS,
            eventId = oldId,
            data = editData(title = "Original", calendarId = target),
            notifyAttendees = true,
        )

        assertEquals(
            listOf("calendar://target" to OTHER_CREDENTIALS, oldId.url to CREDENTIALS),
            fakeCaldav.writeCredentials,
        )
    }

    /**
     * A same-calendar update persists the patched event reparsed from its ICS, so the refreshed
     * revision metadata (SEQUENCE bumped, DTSTAMP/LAST-MODIFIED rewritten by Rust) lands verbatim.
     */
    @Test
    fun updateEvent_sameCalendar_persistsRefreshedRevisionFromPatchedIcs() = runTest {
        seedCalendar()

        val eventId = EventId("https://cal/main/event.ics")
        eventDao().upsert(
            listOf(
                EventWithRawIcs(
                    richEvent(id = eventId, calendarId = CALENDAR_ID, etag = "etag-old"),
                    "BEGIN:VEVENT",
                ),
            ),
        )

        fakeCaldav.patchedEvent = remoteDavEvent(
            icsData = "BEGIN:VEVENT\nUID:1\nSUMMARY:Renamed\nEND:VEVENT",
            summary = "Renamed",
            sequence = "4",
            dtstamp = "20260615T090000Z",
            lastModified = "20260615T090000Z",
        )

        val written = repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            eventId = eventId,
            data = editData(title = "Renamed"),
            notifyAttendees = true,
        )

        assertEquals(eventId, written)
        val updated = database.eventDao().getEvent(eventId)!!
        assertEquals("Renamed", updated.content.summary)
        assertEquals(fakeCaldav.patchedEvent.icsData, database.eventDao().getRawIcs(eventId))
        assertEquals(4, updated.content.sequence)
        assertEquals(LocalDateTime(2026, 6, 15, 9, 0), updated.content.dtStamp)
        assertEquals(LocalDateTime(2026, 6, 15, 9, 0), updated.content.lastModified)
    }

    @Test
    fun updateEvent_sameCalendar_preconditionFailed_persistsServerVersionAndRetries() = runTest {
        seedCalendar()

        val eventId = EventId("https://cal/main/event.ics")
        eventDao().upsert(
            listOf(
                EventWithRawIcs(
                    richEvent(id = eventId, calendarId = CALENDAR_ID, etag = "etag-old"),
                    "BEGIN:VEVENT",
                ),
            ),
        )
        fakeCaldav.patchedEvent = remoteDavEvent(
            icsData = "BEGIN:VEVENT\nUID:1\nSUMMARY:Renamed\nEND:VEVENT",
            summary = "Renamed",
        )
        fakeCaldav.updateFailures += CaldavHttpException(
            statusCode = HttpStatusCode.PreconditionFailed.value,
            operation = "Update",
            message = "Precondition Failed",
            cause = null,
        )
        fakeCaldav.storedEvents = listOf(remoteDavEvent(icsData = "SERVER-ICS").copy(url = eventId.url, etag = "etag-server"))

        repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            eventId = eventId,
            data = editData(title = "Renamed"),
            notifyAttendees = true,
        )

        assertEquals(listOf("etag-old", "etag-server"), fakeCaldav.updates.map { it.first })
        assertEquals(listOf(CALENDAR_ID.url to listOf(eventId.url)), fakeCaldav.fetches)
        assertEquals("etag-server", eventDao().getEvent(eventId)!!.etag)
    }

    /** createEvent persists the built event reparsed from its ICS, bound to the server ref. */
    @Test
    fun createEvent_persistsBuiltEventBoundToServerRef() = runTest {
        seedCalendar()

        fakeCaldav.patchedEvent = remoteDavEvent(
            icsData = "BEGIN:VEVENT\nUID:new\nSUMMARY:Fresh\nEND:VEVENT",
            summary = "Fresh",
            sequence = "0",
            dtstamp = "20260615T090000Z",
        )
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/main/new.ics", etag = "etag-1")

        val written = repository.createEvent(
            credentials = CREDENTIALS,
            data = editData(title = "Fresh"),
            notifyAttendees = true,
        )

        assertEquals(OccurrenceId.Master(EventId("https://cal/main/new.ics")), written)
        assertEquals(listOf("calendar://main" to fakeCaldav.patchedEvent.icsData), fakeCaldav.creates)
        val created = database.eventDao().getEvent(EventId("https://cal/main/new.ics"))!!
        assertEquals(CALENDAR_ID, created.calendarId)
        assertEquals("etag-1", created.etag)
        assertEquals("Fresh", created.content.summary)
        assertEquals(0, created.content.sequence)
        assertTrue(created.isSynced)
    }

    @Test
    fun createEvent_whenCalendarIsHidden_marksCalendarVisible() = runTest {
        seedCalendar()
        database.calendarDao().updateVisibility(CALENDAR_ID, false)
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/main/new.ics", etag = "etag-1")

        repository.createEvent(
            credentials = CREDENTIALS,
            data = editData(title = "Fresh"),
            notifyAttendees = true,
        )

        assertEquals(true, database.calendarDao().findById(CALENDAR_ID)!!.isVisible)
    }

    /**
     * End-to-end wiring on the create path: the edited RRULE and alarm flow through `toRemoteEdit` into the
     * bridge (emulated here), then the reparsed event is persisted. We read the row back from the DB and assert
     * the recurrence rule and alarm landed — proving the repository forwards the edit AND stores the result.
     */
    @Test
    fun createEvent_persistsEditedRecurrenceRuleAndAlarm() = runTest {
        seedCalendar()
        fakeCaldav.applyEdit = ::bridgeApplyingEdit
        fakeCaldav.patchedEvent = remoteDavEvent(icsData = "BEGIN:VEVENT\nUID:new\nEND:VEVENT", summary = "Fresh")
        fakeCaldav.createdRef = RemoteDavEventRef(url = "https://cal/main/new.ics", etag = "etag-1")

        repository.createEvent(
            credentials = CREDENTIALS,
            data = editData(
                title = "Fresh",
                recurrence = RecurrenceRule(freq = Frequency.Daily),
                alarms = listOf(
                    EventAlarm(
                        action = AlarmAction.Display,
                        trigger = AlarmTrigger.Relative(offset = -(15.minutes), relatedTo = TriggerRelation.Start),
                    ),
                ),
            ),
            notifyAttendees = true,
        )

        val stored = eventDao().getEvent(EventId("https://cal/main/new.ics"))!!
        assertEquals(RecurrenceRule(freq = Frequency.Daily), stored.rrule)
        val alarm = stored.content.alarms.single()
        assertEquals("DISPLAY", alarm.action)
        assertEquals(TriggerRelation.Start, alarm.triggerRelatedTo)
        assertEquals(-(15.minutes), alarm.triggerRelative, "the 15-min-before offset must survive the ICS duration round-trip")
        assertTrue(stored.isSynced)
    }

    /**
     * End-to-end wiring on the update path: dropping the RRULE of a previously WEEKLY event emits `Cleared`,
     * which the bridge honors by removing it; the persisted row must then have no recurrence rule. Starting the
     * bridge's reparse from a WEEKLY event proves the clear is driven by the edit, not by an empty fixture.
     */
    @Test
    fun updateEvent_persistsClearedRecurrenceRule() = runTest {
        seedCalendar()

        val eventId = EventId("https://cal/main/event.ics")
        eventDao().upsert(
            listOf(
                EventWithRawIcs(
                    richEvent(id = eventId, calendarId = CALENDAR_ID, etag = "etag-old"),
                    "BEGIN:VEVENT",
                ),
            ),
        )
        assertEquals(Frequency.Weekly, eventDao().getEvent(eventId)!!.rrule?.freq, "precondition: event starts recurring")

        fakeCaldav.applyEdit = ::bridgeApplyingEdit
        fakeCaldav.patchedEvent = remoteDavEvent(
            icsData = "BEGIN:VEVENT\nUID:1\nEND:VEVENT",
            summary = "Renamed",
            rrule = "FREQ=WEEKLY;BYDAY=MO",
        )

        repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            eventId = eventId,
            data = editData(title = "Renamed"), // no recurrence, no alarms,
            notifyAttendees = true,
        )

        assertNull(eventDao().getEvent(eventId)!!.rrule, "cleared recurrence must not survive in the DB")
    }

    @Test
    fun updateEvent_allOccurrences_whenCalendarIsHidden_marksCalendarVisible() = runTest {
        seedCalendar()
        database.calendarDao().updateVisibility(CALENDAR_ID, false)
        val eventId = EventId("https://cal/main/event.ics")
        eventDao().upsert(
            listOf(
                EventWithRawIcs(
                    richEvent(id = eventId, calendarId = CALENDAR_ID, etag = "etag-old"),
                    "BEGIN:VEVENT",
                ),
            ),
        )

        repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            target = OccurrenceTarget.Recurring(
                occurrenceOf(eventId, LocalDateTime(2026, 6, 15, 10, 0)),
                RecurrenceScope.AllOccurrences,
            ),
            data = editData(title = "Renamed"),
            notifyAttendees = true,
        )

        assertEquals(true, database.calendarDao().findById(CALENDAR_ID)!!.isVisible)
    }

    @Test
    fun updateEvent_singleTarget_whenCalendarIsHidden_marksCalendarVisible() = runTest {
        seedCalendar()
        database.calendarDao().updateVisibility(CALENDAR_ID, false)
        val eventId = EventId("https://cal/main/event.ics")
        eventDao().upsert(
            listOf(
                EventWithRawIcs(
                    richEvent(id = eventId, calendarId = CALENDAR_ID, etag = "etag-old"),
                    "BEGIN:VEVENT",
                ),
            ),
        )

        val written = repository.updateEvent(
            sourceCredentials = CREDENTIALS,
            destinationCredentials = CREDENTIALS,
            target = OccurrenceTarget.Single(OccurrenceId.Master(eventId)),
            data = editData(title = "Renamed"),
            notifyAttendees = true,
        )

        assertEquals(OccurrenceId.Master(eventId), written)
        assertEquals(true, database.calendarDao().findById(CALENDAR_ID)!!.isVisible)
    }

    private fun richEvent(id: EventId, calendarId: CalendarId, etag: String): EventEntity = EventEntity(
        id = id,
        calendarId = calendarId,
        uid = "uid",
        content = EventContentEntity(
            summary = "Original",
            timing = EventTimingEntity(
                dtStart = LocalDateTime(2026, 6, 15, 10, 0),
                dtEndEffective = LocalDateTime(2026, 6, 15, 11, 0),
                dtStartInstantMs = LocalDateTime(2026, 6, 15, 10, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(),
                dtEndInstantMs = LocalDateTime(2026, 6, 15, 11, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(),
            ),
            created = LocalDateTime(2026, 1, 1, 8, 0),
            lastModified = LocalDateTime(2026, 1, 2, 9, 0),
            dtStamp = LocalDateTime(2026, 1, 2, 9, 0),
            status = EventStatus.CONFIRMED,
            timeBlocking = TimeBlocking.Blocks,
            classification = Classification.Private,
            priority = 5,
            sequence = 3,
            categories = listOf("work", "urgent"),
            attendees = listOf(
                AttendeeEntity(
                    email = "guest@example.com",
                    status = ParticipationStatus.Accepted,
                    role = AttendeeRole.Requested,
                ),
            ),
        ),
        rrule = RecurrenceRule(freq = Frequency.Weekly, byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY))),
        etag = etag,
    )
}
