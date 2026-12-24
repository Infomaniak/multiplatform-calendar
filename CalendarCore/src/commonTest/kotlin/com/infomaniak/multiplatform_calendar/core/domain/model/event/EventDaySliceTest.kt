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
package com.infomaniak.multiplatform_calendar.core.domain.model.event

import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarSourceColor
import com.infomaniak.multiplatform_calendar.core.utils.ColorComputation
import com.infomaniak.multiplatform_calendar.core.utils.assertCancels
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class EventDaySliceTest {

    private val paris = TimeZone.of("Europe/Paris")
    private val tokyo = TimeZone.of("Asia/Tokyo")
    private val newYork = TimeZone.of("America/New_York")

    private val wideWindow = LocalDate(2026, 1, 1)..LocalDate(2026, 3, 31)

    // ---- Single day ----------------------------------------------------------------------------
    @BeforeTest
    fun setUp() {
        ColorComputation.resetCache()
    }

    @Test
    fun singleDayTimed_yieldsOneSlice() = runTest {
        val slices = timed(
            start = LocalDateTime(2026, 1, 5, 14, 0),
            end = LocalDateTime(2026, 1, 5, 15, 30),
            zone = paris,
        ).expandDaySlices(wideWindow, paris)

        assertEquals(1, slices.size)
        val slice = slices.single()
        assertEquals(LocalDate(2026, 1, 5), slice.startDate)
        assertEquals(LocalDateTime(2026, 1, 5, 14, 0), slice.displayStart)
        assertEquals(LocalDateTime(2026, 1, 5, 15, 30), slice.displayEnd)
        assertEquals(0, slice.startPosition.index)
        assertEquals(1, slice.startPosition.count)
        assertTrue(slice.isFirstDay)
        assertTrue(slice.isLastDay)
        assertFalse(slice.isAllDay)
        assertFalse(slice.fillsWholeDay)
    }

    @Test
    fun zeroLengthTimed_yieldsOneSlice() = runTest {
        val slices = timed(
            start = LocalDateTime(2026, 1, 5, 9, 0),
            end = LocalDateTime(2026, 1, 5, 9, 0),
            zone = paris,
        ).expandDaySlices(wideWindow, paris)

        val slice = slices.single()
        assertEquals(slice.displayStart, slice.displayEnd)
        assertEquals(1, slice.startPosition.count)
    }

    // ---- Multi-day timed -----------------------------------------------------------------------

    @Test
    fun multiDayTimed_splitsPerDay_withAbsoluteIndicesAndClampedBounds() = runTest {
        val slices = timed(
            start = LocalDateTime(2026, 1, 5, 14, 0),
            end = LocalDateTime(2026, 1, 7, 10, 0),
            zone = paris,
        ).expandDaySlices(wideWindow, paris)

        assertEquals(3, slices.size)
        assertEquals(listOf(0, 1, 2), slices.map { it.startPosition.index })
        assertTrue(slices.all { it.startPosition.count == 3 })
        // Human-friendly labels, e.g. "1/3", "2/3", "3/3".
        assertEquals(listOf("1/3", "2/3", "3/3"), slices.map { it.startPosition.toString() })

        val (first, middle, last) = slices
        // First day: real start → midnight.
        assertEquals(LocalDateTime(2026, 1, 5, 14, 0), first.displayStart)
        assertEquals(LocalDateTime(2026, 1, 6, 0, 0), first.displayEnd)
        assertTrue(first.isFirstDay)
        assertFalse(first.isLastDay)
        assertFalse(first.fillsWholeDay)

        // Middle day: full 00:00 → next 00:00, fills the whole day but is NOT an all-day event.
        assertEquals(LocalDateTime(2026, 1, 6, 0, 0), middle.displayStart)
        assertEquals(LocalDateTime(2026, 1, 7, 0, 0), middle.displayEnd)
        assertTrue(middle.fillsWholeDay)
        assertFalse(middle.isAllDay)

        // Last day: midnight → real end.
        assertEquals(LocalDateTime(2026, 1, 7, 0, 0), last.displayStart)
        assertEquals(LocalDateTime(2026, 1, 7, 10, 0), last.displayEnd)
        assertTrue(last.isLastDay)
    }

    @Test
    fun endExactlyOnMidnight_doesNotSpillPhantomSlice() = runTest {
        val slices = timed(
            start = LocalDateTime(2026, 1, 5, 22, 0),
            end = LocalDateTime(2026, 1, 6, 0, 0),
            zone = paris,
        ).expandDaySlices(wideWindow, paris)

        val slice = slices.single()
        assertEquals(LocalDate(2026, 1, 5), slice.startDate)
        assertEquals(LocalDateTime(2026, 1, 5, 22, 0), slice.displayStart)
        assertEquals(LocalDateTime(2026, 1, 6, 0, 0), slice.displayEnd)
    }

    // ---- All-day -------------------------------------------------------------------------------

    @Test
    fun allDaySingle_isAllDay_fillsWholeDay() = runTest {
        val slices = allDay(
            start = LocalDate(2026, 1, 5),
            endExclusive = LocalDate(2026, 1, 6),
        ).expandDaySlices(wideWindow, paris)

        val slice = slices.single()
        assertTrue(slice.isAllDay)
        assertTrue(slice.fillsWholeDay)
        assertEquals(1, slice.startPosition.count)
    }

    @Test
    fun allDayMultiDay_splitsPerDay() = runTest {
        val slices = allDay(
            start = LocalDate(2026, 1, 5),
            endExclusive = LocalDate(2026, 1, 8),
        ).expandDaySlices(wideWindow, paris)

        assertEquals(listOf(LocalDate(2026, 1, 5), LocalDate(2026, 1, 6), LocalDate(2026, 1, 7)), slices.map { it.startDate })
        assertTrue(slices.all { it.isAllDay && it.fillsWholeDay && it.startPosition.count == 3 })
    }

    // ---- Floating & cross-zone -----------------------------------------------------------------

    @Test
    fun floatingMultiDay_isExpandedOnItsWallClock_regardlessOfGridZone() = runTest {
        // Floating (no zone): wall-clock is taken as-is in the grid, per RFC 5545 FORM #1.
        val slices = floatingTiming(
            start = LocalDateTime(2026, 1, 5, 22, 0),
            end = LocalDateTime(2026, 1, 6, 2, 0),
        ).let(::eventOf).expandDaySlices(wideWindow, tokyo)

        assertEquals(2, slices.size)
        assertEquals(LocalDateTime(2026, 1, 5, 22, 0), slices[0].displayStart)
        assertEquals(LocalDateTime(2026, 1, 6, 0, 0), slices[0].displayEnd)
        assertEquals(LocalDateTime(2026, 1, 6, 0, 0), slices[1].displayStart)
        assertEquals(LocalDateTime(2026, 1, 6, 2, 0), slices[1].displayEnd)
    }

    @Test
    fun crossZoneFlight_usesPerSideZonesWhenReprojecting() = runTest {
        // 09:00 New York (UTC-5) → 21:00 Paris (UTC+1), both in January.
        val slices = zonedTiming(
            start = LocalDateTime(2026, 1, 5, 9, 0),
            end = LocalDateTime(2026, 1, 5, 21, 0),
            zone = newYork,
            endZone = paris,
        ).let(::eventOf).expandDaySlices(wideWindow, paris)

        val slice = slices.single()
        // 09:00 NY == 15:00 Paris; end already in Paris.
        assertEquals(LocalDateTime(2026, 1, 5, 15, 0), slice.displayStart)
        assertEquals(LocalDateTime(2026, 1, 5, 21, 0), slice.displayEnd)
    }

    // ---- Window clamping & DST -----------------------------------------------------------------

    @Test
    fun windowSmallerThanEvent_clampsSlicesButKeepsAbsoluteIndices() = runTest {
        val slices = allDay(
            start = LocalDate(2026, 1, 5),
            endExclusive = LocalDate(2026, 1, 10), // 5 days: 5,6,7,8,9
        ).expandDaySlices(LocalDate(2026, 1, 6)..LocalDate(2026, 1, 7), paris)

        assertEquals(listOf(LocalDate(2026, 1, 6), LocalDate(2026, 1, 7)), slices.map { it.startDate })
        // Indices stay absolute to the event (day 6 is the event's 2nd day), not window-relative.
        assertEquals(listOf(1, 2), slices.map { it.startPosition.index })
        assertTrue(slices.all { it.startPosition.count == 5 })
        assertFalse(slices.any { it.isFirstDay || it.isLastDay })
    }

    @Test
    fun dstSpringForward_dayArithmeticIsUnaffected() = runTest {
        // Europe/Paris springs forward on 2026-03-29 (02:00 → 03:00); the day is only 23h long.
        val slices = timed(
            start = LocalDateTime(2026, 3, 28, 23, 0),
            end = LocalDateTime(2026, 3, 30, 1, 0),
            zone = paris,
        ).expandDaySlices(wideWindow, paris)

        assertEquals(
            listOf(LocalDate(2026, 3, 28), LocalDate(2026, 3, 29), LocalDate(2026, 3, 30)),
            slices.map { it.startDate },
        )
        // The short DST day is still a full-day continuation slice.
        assertTrue(slices[1].fillsWholeDay)
    }

    // ---- Grouping / sorting (groupDaySlicesByDay) ----------------------------------------------

    @Test
    fun groupDaySlicesByDay_groupsAscending_andMultiDayEventAppearsInEachDay() = runTest {
        val events = listOf(
            timed(LocalDateTime(2026, 1, 5, 14, 0), LocalDateTime(2026, 1, 7, 10, 0), paris, id = "event://timed"),
            allDay(LocalDate(2026, 1, 6), LocalDate(2026, 1, 7), id = "event://allday"),
        )

        val byDay = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 5, 0, 0),
            rangeEnd = parisInstant(2026, 1, 8, 0, 0),
            timeZone = paris,
            grouping = MultiDayGrouping.None,
        )

        assertEquals(listOf(LocalDate(2026, 1, 5), LocalDate(2026, 1, 6), LocalDate(2026, 1, 7)), byDay.keys.toList())
        assertEquals(1, byDay.getValue(LocalDate(2026, 1, 5)).size)
        // Day 6: the all-day event sorts before the timed continuation slice.
        val day6 = byDay.getValue(LocalDate(2026, 1, 6))
        assertEquals(2, day6.size)
        assertTrue(day6[0].isAllDay)
        assertFalse(day6[1].isAllDay)
        assertEquals(1, byDay.getValue(LocalDate(2026, 1, 7)).size)
    }

    @Test
    fun groupDaySlicesByDay_withinDay_allDayFirstThenTimedByStart() = runTest {
        val events = listOf(
            timed(LocalDateTime(2026, 1, 5, 14, 0), LocalDateTime(2026, 1, 5, 15, 0), paris, id = "event://afternoon"),
            allDay(LocalDate(2026, 1, 5), LocalDate(2026, 1, 6), id = "event://allday"),
            timed(LocalDateTime(2026, 1, 5, 9, 0), LocalDateTime(2026, 1, 5, 10, 0), paris, id = "event://morning"),
        )

        val day = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 5, 0, 0),
            rangeEnd = parisInstant(2026, 1, 6, 0, 0),
            timeZone = paris,
            grouping = MultiDayGrouping.None,
        ).getValue(LocalDate(2026, 1, 5))

        assertEquals(
            listOf("event://allday", "event://morning", "event://afternoon"),
            day.map { it.event.occurrenceId.value },
        )
    }

    @Test
    fun groupDaySlicesByDay_tieBreaksByEventIdUrl() = runTest {
        val events = listOf(
            timed(LocalDateTime(2026, 1, 5, 10, 0), LocalDateTime(2026, 1, 5, 11, 0), paris, id = "event://b"),
            timed(LocalDateTime(2026, 1, 5, 10, 0), LocalDateTime(2026, 1, 5, 11, 0), paris, id = "event://a"),
        )

        val day = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 5, 0, 0),
            rangeEnd = parisInstant(2026, 1, 6, 0, 0),
            timeZone = paris,
            grouping = MultiDayGrouping.None,
        ).getValue(LocalDate(2026, 1, 5))

        assertEquals(listOf("event://a", "event://b"), day.map { it.event.occurrenceId.value })
    }

    @Test
    fun groupDaySlicesByDay_rangeEndOnMidnight_excludesFollowingDay() = runTest {
        val events = listOf(
            allDay(LocalDate(2026, 1, 5), LocalDate(2026, 1, 6), id = "event://day5"),
            allDay(LocalDate(2026, 1, 6), LocalDate(2026, 1, 7), id = "event://day6"),
        )

        val byDay = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 5, 0, 0),
            rangeEnd = parisInstant(2026, 1, 6, 0, 0), // exclusive: day 6 must not appear
            timeZone = paris,
            grouping = MultiDayGrouping.None,
        )

        assertEquals(listOf(LocalDate(2026, 1, 5)), byDay.keys.toList())
    }

    @Test
    fun groupDaySlicesByDay_preservesAscendingDayOrder_withInterleavedMultiDayEvents() = runTest {
        // Regression pin: interleave events that produce slices on overlapping days to guarantee the
        // returned map still emits days in ascending order and each day is properly sorted internally
        // (continuation-of-multi-day at 00:00 before same-day timed slices). Locks the ordering
        // contract independently of the internal expansion / sort strategy.
        val events = listOf(
            timed(LocalDateTime(2026, 1, 7, 9, 0), LocalDateTime(2026, 1, 7, 10, 0), paris, id = "event://c"),
            timed(LocalDateTime(2026, 1, 5, 14, 0), LocalDateTime(2026, 1, 7, 10, 0), paris, id = "event://a"),
            timed(LocalDateTime(2026, 1, 6, 9, 0), LocalDateTime(2026, 1, 6, 10, 0), paris, id = "event://b"),
        )

        val result = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 5, 0, 0),
            rangeEnd = parisInstant(2026, 1, 8, 0, 0),
            timeZone = paris,
            grouping = MultiDayGrouping.None,
        )

        // Ascending day iteration order.
        assertEquals(
            listOf(LocalDate(2026, 1, 5), LocalDate(2026, 1, 6), LocalDate(2026, 1, 7)),
            result.keys.toList(),
        )
        // Day 6: continuation of `a` (00:00) comes before timed `b` (09:00).
        assertEquals(
            listOf("event://a", "event://b"),
            result.getValue(LocalDate(2026, 1, 6)).map { it.event.occurrenceId.value },
        )
        // Day 7: continuation of `a` (00:00, ends 10:00) comes before timed `c` (09:00).
        assertEquals(
            listOf("event://a", "event://c"),
            result.getValue(LocalDate(2026, 1, 7)).map { it.event.occurrenceId.value },
        )
    }

    // ---- Grouping (MultiDayGrouping) -----------------------------------------------------------

    @Test
    fun allDayGrouping_keepsAMultiDayAllDayEventInOneSlice_acrossWeeks() = runTest {
        // Thursday 2026-01-08 → Tuesday 2026-01-13 (6 days), crossing a Monday.
        val slice = allDay(LocalDate(2026, 1, 8), LocalDate(2026, 1, 14))
            .expandDaySlices(wideWindow, paris, MultiDayGrouping.UntimedEvents)
            .single()

        assertEquals(LocalDate(2026, 1, 8), slice.startDate)
        assertEquals(LocalDate(2026, 1, 13), slice.endDate)
        assertEquals(6, slice.dayCount)
        assertEquals(LocalDateTime(2026, 1, 8, 0, 0), slice.displayStart)
        assertEquals(LocalDateTime(2026, 1, 14, 0, 0), slice.displayEnd)
        assertTrue(slice.isFirstDay)
        assertTrue(slice.isLastDay)
        assertTrue(slice.fillsWholeDay)
    }

    @Test
    fun allDayGrouping_stillSplitsATimedMultiDayEventPerDay() = runTest {
        val slices = timed(LocalDateTime(2026, 1, 5, 14, 0), LocalDateTime(2026, 1, 7, 10, 0), paris)
            .expandDaySlices(wideWindow, paris, MultiDayGrouping.UntimedEvents)

        assertEquals(3, slices.size)
        assertTrue(slices.all { it.dayCount == 1 })
    }

    @Test
    fun multiDayGrouping_splitsAtEachWeekStart() = runTest {
        // Friday 2026-01-09 14:00 → Wednesday 2026-01-14 10:00, weeks starting on Monday.
        val slices = timed(LocalDateTime(2026, 1, 9, 14, 0), LocalDateTime(2026, 1, 14, 10, 0), paris)
            .expandDaySlices(wideWindow, paris, MultiDayGrouping.AllEvents(weekStart = DayOfWeek.MONDAY))

        assertEquals(2, slices.size)
        val (firstWeek, secondWeek) = slices

        assertEquals(LocalDate(2026, 1, 9), firstWeek.startDate)
        assertEquals(LocalDate(2026, 1, 11), firstWeek.endDate)
        assertEquals(LocalDateTime(2026, 1, 9, 14, 0), firstWeek.displayStart)
        assertEquals(LocalDateTime(2026, 1, 12, 0, 0), firstWeek.displayEnd)
        assertTrue(firstWeek.isFirstDay)
        assertFalse(firstWeek.isLastDay)

        assertEquals(LocalDate(2026, 1, 12), secondWeek.startDate)
        assertEquals(LocalDate(2026, 1, 14), secondWeek.endDate)
        assertEquals(LocalDateTime(2026, 1, 12, 0, 0), secondWeek.displayStart)
        assertEquals(LocalDateTime(2026, 1, 14, 10, 0), secondWeek.displayEnd)
        assertEquals(DaySpanPosition(index = 3, count = 6), secondWeek.startPosition)
        assertFalse(secondWeek.isFirstDay)
        assertTrue(secondWeek.isLastDay)
    }

    @Test
    fun multiDayGrouping_followsTheGivenWeekStart() = runTest {
        // Friday 2026-01-09 → Tuesday 2026-01-13, weeks starting on Sunday.
        val slices = allDay(LocalDate(2026, 1, 9), LocalDate(2026, 1, 14))
            .expandDaySlices(wideWindow, paris, MultiDayGrouping.AllEvents(weekStart = DayOfWeek.SUNDAY))

        assertEquals(listOf(LocalDate(2026, 1, 9), LocalDate(2026, 1, 11)), slices.map { it.startDate })
        assertEquals(listOf(LocalDate(2026, 1, 10), LocalDate(2026, 1, 13)), slices.map { it.endDate })
    }

    @Test
    fun grouping_clampsTheSliceToTheVisibleDays_withAbsolutePosition() = runTest {
        val slice = allDay(LocalDate(2026, 1, 5), LocalDate(2026, 1, 10))
            .expandDaySlices(LocalDate(2026, 1, 6)..LocalDate(2026, 1, 8), paris, MultiDayGrouping.UntimedEvents)
            .single()

        assertEquals(LocalDate(2026, 1, 6), slice.startDate)
        assertEquals(LocalDate(2026, 1, 8), slice.endDate)
        assertEquals(DaySpanPosition(index = 1, count = 5), slice.startPosition)
        assertFalse(slice.isFirstDay)
        assertFalse(slice.isLastDay)
    }

    @Test
    fun groupDaySlicesByDay_withGrouping_listsASliceUnderItsFirstDayOnly_longestFirst() = runTest {
        val events = listOf(
            timed(LocalDateTime(2026, 1, 6, 9, 0), LocalDateTime(2026, 1, 6, 10, 0), paris, id = "event://timed"),
            allDay(LocalDate(2026, 1, 6), LocalDate(2026, 1, 7), id = "event://allday"),
            allDay(LocalDate(2026, 1, 6), LocalDate(2026, 1, 8), id = "event://short"),
            timed(LocalDateTime(2026, 1, 6, 8, 0), LocalDateTime(2026, 1, 9, 8, 0), paris, id = "event://long"),
        )

        val byDay = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 5, 0, 0),
            rangeEnd = parisInstant(2026, 1, 12, 0, 0),
            timeZone = paris,
            grouping = MultiDayGrouping.AllEvents(weekStart = DayOfWeek.MONDAY),
        )

        assertEquals(listOf(LocalDate(2026, 1, 6)), byDay.keys.toList())
        assertEquals(
            listOf("event://long", "event://short", "event://allday", "event://timed"),
            byDay.getValue(LocalDate(2026, 1, 6)).map { it.event.occurrenceId.value },
        )
    }

    @Test
    fun groupDaySlicesByDay_withGrouping_putsTheEventStartedEarliestFirst_whateverTheRange() = runTest {
        val events = listOf(
            allDay(LocalDate(2026, 1, 6), LocalDate(2026, 1, 11), id = "event://startsInRange"),
            allDay(LocalDate(2026, 1, 3), LocalDate(2026, 1, 8), id = "event://startedBefore"),
        )

        val byDay = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 6, 0, 0),
            rangeEnd = parisInstant(2026, 1, 13, 0, 0),
            timeZone = paris,
            grouping = MultiDayGrouping.UntimedEvents,
        )

        assertEquals(
            listOf("event://startedBefore", "event://startsInRange"),
            byDay.getValue(LocalDate(2026, 1, 6)).map { it.event.occurrenceId.value },
        )
    }

    @Test
    fun groupDaySlicesByDay_withGrouping_putsTheEventEndingLatestFirst_whenCutToTheSameDays() = runTest {
        val events = listOf(
            allDay(LocalDate(2026, 1, 6), LocalDate(2026, 1, 13), id = "event://a"),
            allDay(LocalDate(2026, 1, 6), LocalDate(2026, 1, 20), id = "event://b"),
        )

        for (rangeEndDay in listOf(7, 9)) {
            val byDay = events.map(Event::toSummary).groupDaySlicesByDay(
                rangeStart = parisInstant(2026, 1, 6, 0, 0),
                rangeEnd = parisInstant(2026, 1, rangeEndDay, 0, 0),
                timeZone = paris,
                grouping = MultiDayGrouping.UntimedEvents,
            )

            assertEquals(
                listOf("event://b", "event://a"),
                byDay.getValue(LocalDate(2026, 1, 6)).map { it.event.occurrenceId.value },
                "rangeEnd = January $rangeEndDay",
            )
        }
    }

    @Test
    fun groupDaySlicesByDay_withAllEvents_keepsTimedEventsOrderedByTheirWholeEvent_overEveryWeekAndRange() = runTest {
        val events = listOf(
            timed(LocalDateTime(2026, 1, 7, 10, 0), LocalDateTime(2026, 1, 21, 12, 0), paris, "event://startsLater"),
            timed(LocalDateTime(2026, 1, 7, 9, 0), LocalDateTime(2026, 1, 21, 9, 0), paris, "event://endsEarlier"),
            timed(LocalDateTime(2026, 1, 7, 9, 0), LocalDateTime(2026, 1, 21, 10, 0), paris, "event://first"),
        )
        val expected = listOf("event://first", "event://endsEarlier", "event://startsLater")
        val ranges = listOf(
            parisInstant(2026, 1, 5, 0, 0) to parisInstant(2026, 1, 26, 0, 0),
            parisInstant(2026, 1, 13, 0, 0) to parisInstant(2026, 1, 14, 0, 0),
            parisInstant(2026, 1, 20, 0, 0) to parisInstant(2026, 1, 23, 0, 0),
        )

        for ((rangeStart, rangeEnd) in ranges) {
            val byDay = events.map(Event::toSummary).groupDaySlicesByDay(
                rangeStart = rangeStart,
                rangeEnd = rangeEnd,
                timeZone = paris,
                grouping = MultiDayGrouping.AllEvents(weekStart = DayOfWeek.MONDAY),
            )

            for ((day, slices) in byDay) {
                assertEquals(expected, slices.map { it.event.occurrenceId.value }, "$day in $rangeStart..$rangeEnd")
            }
        }
    }

    @Test
    fun groupDaySlicesByDay_withGrouping_putsTheEventStartedEarliestFirst_whenTheRangeCutsItToOneDay() = runTest {
        val events = listOf(
            allDay(LocalDate(2026, 1, 5), LocalDate(2026, 1, 10), id = "event://startsInRange"),
            allDay(LocalDate(2026, 1, 3), LocalDate(2026, 1, 6), id = "event://endsOnFirstDay"),
        )

        val byDay = events.map(Event::toSummary).groupDaySlicesByDay(
            rangeStart = parisInstant(2026, 1, 5, 0, 0),
            rangeEnd = parisInstant(2026, 1, 8, 0, 0),
            timeZone = paris,
            grouping = MultiDayGrouping.UntimedEvents,
        )

        assertEquals(
            listOf("event://endsOnFirstDay", "event://startsInRange"),
            byDay.getValue(LocalDate(2026, 1, 5)).map { it.event.occurrenceId.value },
        )
    }

    // ---- Cancellation --------------------------------------------------------------------------

    @Test
    fun groupDaySlicesByDay_throwsWhenCancelled_beforeEachEvent() = runTest {
        // Events entirely outside the visible window: each expandDaySlicesInto early-returns before its
        // inner while-loop guard, so only the per-event guard in groupDaySlicesByDay can catch cancellation.
        val events = List(50) { allDay(LocalDate(2026, 6, 5), LocalDate(2026, 6, 6), id = "event://$it") }

        assertCancels {
            events.map(Event::toSummary).groupDaySlicesByDay(
                rangeStart = parisInstant(2026, 1, 5, 0, 0),
                rangeEnd = parisInstant(2026, 1, 6, 0, 0),
                timeZone = paris,
                grouping = MultiDayGrouping.None,
            )
        }
    }

    @Test
    fun expandDaySlices_throwsWhenCancelled_insideDayLoop() = runTest {
        // A single long event: only the inner while-loop guard can catch cancellation here.
        val longEvent = timed(LocalDateTime(2026, 1, 1, 8, 0), LocalDateTime(2026, 3, 31, 18, 0), paris)

        assertCancels {
            longEvent.expandDaySlices(wideWindow, paris)
        }
    }

    // ---- lastInclusiveDay -----------------------------------------------------------------------

    @Test
    fun lastInclusiveDay_midnightOnLaterDay_returnsPreviousDay() {
        // DTEND is exclusive: midnight belongs to the day before.
        val end = LocalDateTime(2026, 1, 7, 0, 0)
        assertEquals(LocalDate(2026, 1, 6), end.lastInclusiveDay(notBefore = LocalDate(2026, 1, 5)))
    }

    @Test
    fun lastInclusiveDay_midnightOnStartDay_isClampedToNotBefore() {
        // Zero-length span at midnight: don't roll back below the start day.
        val end = LocalDateTime(2026, 1, 5, 0, 0)
        assertEquals(LocalDate(2026, 1, 5), end.lastInclusiveDay(notBefore = LocalDate(2026, 1, 5)))
    }

    @Test
    fun lastInclusiveDay_nonMidnightEnd_keepsEndDay() {
        val end = LocalDateTime(2026, 1, 6, 14, 0)
        assertEquals(LocalDate(2026, 1, 6), end.lastInclusiveDay(notBefore = LocalDate(2026, 1, 5)))
    }

    @Test
    fun lastInclusiveDay_endBeforeStart_isClampedToNotBefore() {
        // Corrupted data (DTEND < DTSTART): never go below the start day.
        val end = LocalDateTime(2026, 1, 3, 9, 0)
        assertEquals(LocalDate(2026, 1, 5), end.lastInclusiveDay(notBefore = LocalDate(2026, 1, 5)))
    }

    @Test
    fun eventDaySlice_rejectsAnEndDateBeforeItsDate() {
        assertFailsWith<IllegalArgumentException> {
            sliceOf(date = LocalDate(2026, 1, 6), endDate = LocalDate(2026, 1, 5), position = DaySpanPosition(0, 1))
        }
    }

    @Test
    fun eventDaySlice_rejectsDaysBeyondItsSpan() {
        assertFailsWith<IllegalArgumentException> {
            sliceOf(date = LocalDate(2026, 1, 5), endDate = LocalDate(2026, 1, 7), position = DaySpanPosition(1, 3))
        }
    }

    // ---- Builders ------------------------------------------------------------------------------

    private fun sliceOf(date: LocalDate, endDate: LocalDate, position: DaySpanPosition) = EventDaySlice(
        event = allDay(LocalDate(2026, 1, 5), LocalDate(2026, 1, 8)).toSummary(),
        startDate = date,
        endDate = endDate,
        displayStart = LocalDateTime(date, EventDaySlice.MIDNIGHT),
        displayEnd = LocalDateTime(endDate, EventDaySlice.MIDNIGHT),
        startPosition = position,
    )

    // Test-only convenience: production code writes straight into per-day buckets via
    // expandDaySlicesInto; here we flatten them back into a single day-ordered list.
    private suspend fun Event.expandDaySlices(
        visibleDays: ClosedRange<LocalDate>,
        timeZone: TimeZone,
        grouping: MultiDayGrouping = MultiDayGrouping.None,
    ): List<EventDaySlice> {
        val dayCount = visibleDays.start.daysUntil(visibleDays.endInclusive) + 1
        val buckets = arrayOfNulls<MutableList<EventDaySlice>>(dayCount)
        toSummary().expandDaySlicesInto(buckets, visibleDays, timeZone, grouping)
        return buckets.filterNotNull().flatten()
    }

    private fun parisInstant(year: Int, month: Int, day: Int, hour: Int, minute: Int): Instant =
        LocalDateTime(year, month, day, hour, minute).toInstant(paris)

    private fun timed(start: LocalDateTime, end: LocalDateTime, zone: TimeZone, id: String = "event://test") = eventOf(
        zonedTiming(start = start, end = end, zone = zone),
        id = id,
    )

    private fun allDay(start: LocalDate, endExclusive: LocalDate, id: String = "event://test") = eventOf(
        allDayTiming(start = start, endInclusive = endExclusive.minus(1, DateTimeUnit.DAY)),
        id = id,
    )

    private fun eventOf(timing: EventTiming, id: String = "event://test"): Event = Event(
        masterEventId = EventId(id),
        occurrenceId = OccurrenceId.Master(EventId(id)),
        calendarId = CalendarId("calendar://test"),
        accountId = AccountId(1L),
        content = EventContentData(
            title = "Test",
            timing = timing,
        ),
        calendarSourceColor = CalendarSourceColor(0xFF2196F3.toInt()),
        kind = EventKind.Standard,
        canEdit = true,
    )
}
