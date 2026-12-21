/*
 * Infomaniak Calendar - Multiplatform
 * Copyright (C) 2026-2026 Infomaniak Network SA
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
package com.infomaniak.multiplatform_calendar.core.data.mapper

import com.infomaniak.multiplatform_calendar.bookable_resources.domain.model.BookableResourceUuid
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AbsenceEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AttendeeEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventContentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventTimingEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.OrganizerEntity
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.Calendar
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarColors
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.AttendeeRole
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventKind
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventSourceColor
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Location
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParticipationStatus
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.core.utils.ColorComputation
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.datetime.LocalDateTime
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EventEntityToDomainTest {
    @BeforeTest
    fun setUp() {
        ColorComputation.resetCache()
    }

    @Test
    fun blankDescriptionAndLocation_areNormalizedToNull() {
        val event = eventEntity(description = "   ", location = "").toDomain(calendar, absence = null)

        assertNull(event.description)
        assertNull(event.location)
    }

    @Test
    fun nonBlankDescriptionAndLocation_arePreserved() {
        val event = eventEntity(description = "Some notes", location = "Paris").toDomain(calendar, absence = null)

        assertEquals("Some notes", event.description)
        assertEquals(Location.Place("Paris"), event.location)
    }

    @Test
    fun absentDescriptionAndLocation_stayNull() {
        val event = eventEntity(description = null, location = null).toDomain(calendar, absence = null)

        assertNull(event.description)
        assertNull(event.location)
    }

    @Test
    fun meetRoomUrl_isExposedOnDomainEvent() {
        val event = eventEntity(meetRoomUrl = "https://kmeet.infomaniak.com/room").toDomain(calendar, absence = null)

        assertEquals("https://kmeet.infomaniak.com/room", event.meetRoomUrl)
    }

    @Test
    fun blankMeetRoomUrl_isNormalizedToNull() {
        val event = eventEntity(meetRoomUrl = "   ").toDomain(calendar, absence = null)

        assertNull(event.meetRoomUrl)
    }

    @Test
    fun bookableUuid_takesPrecedenceOverTheLocationText() {
        val event = eventEntity(location = "Paris", bookableUuid = "bookable-id").toDomain(calendar, absence = null)

        assertEquals(Location.BookableRoom(BookableResourceUuid("bookable-id"), resource = null), event.location)
    }

    @Test
    fun blankBookableUuid_fallsBackToTheLocationText() {
        val event = eventEntity(location = "Paris", bookableUuid = "   ").toDomain(calendar, absence = null)

        assertEquals(Location.Place("Paris"), event.location)
    }

    @Test
    fun blankCategoryEntries_areDropped() {
        val event = eventEntity(categories = listOf("work", "  ", "", "personal")).toDomain(calendar, absence = null)

        assertEquals(listOf("work", "personal"), event.categories)
    }

    @Test
    fun categoriesLeftEmptyAfterFiltering_becomeEmptyList() {
        val event = eventEntity(categories = listOf("  ", "")).toDomain(calendar, absence = null)

        assertEquals(emptyList(), event.categories)
    }

    // ---- Colors ---------------------------------------------------------------------------------

    @Test
    fun eventWithoutColorArgb_inheritsCalendarColors() {
        val event = eventEntity(colorArgb = null).toDomain(calendar, absence = null)
        assertEquals(calendar.colors.sourceColor, event.colors.sourceColor)
    }

    @Test
    fun eventWithColorArgb_exposesItAsEventSourceColor() {
        val eventColor = 0xFFE53935.toInt()

        val event = eventEntity(colorArgb = eventColor).toDomain(calendar, absence = null)

        assertEquals(eventColor, event.colors.sourceColor)
    }

    @Test
    fun eventWithChangedContentColor_exposesTheNewColor() {
        val eventColor = 0xFFE53935.toInt()
        val event = eventEntity(colorArgb = null).toDomain(calendar, absence = null)

        val recolored = event.copy(content = event.content.copy(color = EventSourceColor(eventColor)))

        assertEquals(eventColor, recolored.colors.sourceColor)
        assertEquals(calendar.colors.sourceColor, recolored.colors.calendarSourceColor.argb)
    }

    @Test
    fun eventsSharingColorArgb_reuseSameCachedColorContrast() {
        val shared = 0xFF1E88E5.toInt()

        val a = eventEntity(id = "a", colorArgb = shared).toDomain(calendar, absence = null)
        val b = eventEntity(id = "b", colorArgb = shared).toDomain(calendar, absence = null)

        assertSame(a.colors.onContainerColor, b.colors.onContainerColor)
        assertSame(a.colors.onContainerVariantColor, b.colors.onContainerVariantColor)
    }

    @Test
    fun eventsWithDistinctColorArgb_doNotReuseCachedColorContrast() {
        val a = eventEntity(id = "a", colorArgb = 0xFF1E88E5.toInt()).toDomain(calendar, absence = null)
        val b = eventEntity(id = "b", colorArgb = 0xFFE53935.toInt()).toDomain(calendar, absence = null)

        assertNotSame(a.colors.onContainerColor, b.colors.onContainerColor)
        assertNotSame(a.colors.onContainerVariantColor, b.colors.onContainerVariantColor)
    }

    // ---- Organizer / attendees ------------------------------------------------------------------

    @Test
    fun organizerEntity_isMappedToDomainOrganizer() {
        val event = eventEntity(
            organizer = OrganizerEntity(email = "boss@example.com", displayName = "Boss"),
        ).toDomain(calendar, absence = null)

        val organizer = event.organizer
        assertNotNull(organizer)
        assertEquals("boss@example.com", organizer.email)
        assertEquals("Boss", organizer.displayName)
    }

    @Test
    fun absentOrganizer_isNull() {
        val event = eventEntity(organizer = null).toDomain(calendar, absence = null)

        assertNull(event.organizer)
    }

    @Test
    fun organizerThatIsNotAnAttendee_isExposedWithoutPollutingAttendees() {
        val event = eventEntity(
            organizer = OrganizerEntity(email = "boss@example.com", displayName = "Boss"),
            attendees = emptyList(),
        ).toDomain(calendar, absence = null)

        assertEquals("boss@example.com", event.organizer?.email)
        assertEquals(emptyList(), event.attendees)
    }

    @Test
    fun organizerThatIsAlsoAnAttendee_isNotDuplicatedIntoAttendees() {
        val event = eventEntity(
            organizer = OrganizerEntity(email = "boss@example.com", displayName = "Boss"),
            attendees = listOf(
                AttendeeEntity(
                    email = "boss@example.com",
                    displayName = "Boss",
                    status = ParticipationStatus.Accepted,
                    role = AttendeeRole.Chair,
                ),
            ),
        ).toDomain(calendar, absence = null)

        assertEquals("boss@example.com", event.organizer?.email)
        assertEquals(1, event.attendees.size)
        assertEquals(ParticipationStatus.Accepted, event.attendees.single().status)
        assertTrue(event.attendees.single().isOrganizer)
    }

    @Test
    fun attendeeThatIsNotTheOrganizer_isNotFlaggedAsOrganizer() {
        val event = eventEntity(
            organizer = OrganizerEntity(email = "boss@example.com", displayName = "Boss"),
            attendees = listOf(
                AttendeeEntity(
                    email = "guest@example.com",
                    status = ParticipationStatus.NeedsAction,
                    role = AttendeeRole.Requested,
                ),
            ),
        ).toDomain(calendar, absence = null)

        assertFalse(event.attendees.single().isOrganizer)
    }

    private val calendarId = CalendarId("calendar://tests")
    private val accountId = AccountId(1L)
    private val calendar = Calendar(
        id = calendarId,
        accountId = accountId,
        displayName = "Tests",
        colors = CalendarColors.from(0xFF0000FF.toInt()),
        isVisible = true,
    )

    @Test
    fun absence_isMappedIntoTheKind() {
        val absence = AbsenceEntity(
            eventId = EventId("event-1"),
            absenceId = "absence-id",
            statusEmoji = "palm_tree",
            statusText = "On holiday",
            autoReplyContent = "Back on Monday",
            autoDeclineInvitation = true,
        )

        val event = eventEntity().toDomain(calendar, absence)

        assertEquals(
            EventKind.Absence(
                id = "absence-id",
                statusEmoji = "palm_tree",
                statusText = "On holiday",
                autoReplyContent = "Back on Monday",
                autoDeclineInvitation = true,
            ),
            event.kind,
        )
    }

    @Test
    fun eventWithoutAbsence_isStandard() {
        assertEquals(EventKind.Standard, eventEntity().toDomain(calendar, absence = null).kind)
    }

    @Test
    fun recurrenceRule_isMappedIntoTiming() {
        val rule = RecurrenceRule(freq = Frequency.Daily)
        val event = eventEntity(rrule = rule).toDomain(calendar, absence = null)

        assertEquals(rule, event.timing.recurrenceRule)
    }

    private fun eventEntity(
        id: String = "https://cal/tests/1.ics",
        description: String? = null,
        location: String? = null,
        meetRoomUrl: String? = null,
        bookableUuid: String? = null,
        categories: List<String>? = null,
        colorArgb: Int? = null,
        attendees: List<AttendeeEntity> = emptyList(),
        organizer: OrganizerEntity? = null,
        rrule: RecurrenceRule? = null,
    ) = EventEntity(
        id = EventId(id),
        calendarId = calendarId,
        uid = "uid",
        content = EventContentEntity(
            summary = "Test",
            description = description,
            location = location,
            meetRoomUrl = meetRoomUrl,
            bookableUuid = bookableUuid,
            timing = EventTimingEntity(
                dtStart = LocalDateTime(2026, 6, 15, 10, 0),
                dtEndEffective = LocalDateTime(2026, 6, 15, 11, 0),
                dtStartInstantMs = null,
                dtEndInstantMs = null,
            ),
            categories = categories,
            attendees = attendees,
            organizer = organizer,
            colorArgb = colorArgb,
        ),
        etag = "etag-1",
        rrule = rrule,
    )
}
