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
package com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrenceRule.ui

import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ZonedWallClock
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

class RecurrenceOptionsTest {
    @Test
    fun monthlyOptionsAreAlwaysFixedFirstLast() {
        val date = LocalDate(2026, 12, 21)
        assertEquals(
            listOf(
                MonthlyMode.DayOfMonth(21),
                MonthlyMode.FirstWeekday(DayOfWeek.MONDAY),
                MonthlyMode.LastWeekday(DayOfWeek.MONDAY),
            ),
            date.monthlyRecurrenceOptions(),
        )
    }

    @Test
    fun yearlyOptionsAreAlwaysFixedFirstLast() {
        assertEquals(
            listOf(
                YearlyMode.FixedDate(Month.DECEMBER, 21),
                YearlyMode.FirstWeekday(Month.DECEMBER, DayOfWeek.MONDAY),
                YearlyMode.LastWeekday(Month.DECEMBER, DayOfWeek.MONDAY),
            ),
            LocalDate(2026, 12, 21).yearlyRecurrenceOptions(),
        )
    }

    @Test
    fun neverUsesActualOrdinalOfStartDate() {
        val date = LocalDate(2026, 11, 25) // Fourth Wednesday
        assertEquals(MonthlyMode.FirstWeekday(DayOfWeek.WEDNESDAY), date.monthlyRecurrenceOptions()[1])
        assertEquals(MonthlyMode.LastWeekday(DayOfWeek.WEDNESDAY), date.monthlyRecurrenceOptions()[2])
    }

    @Test
    fun allWeekdaysAndMonthsAlwaysHaveExactlyThreeOptions() {
        for (month in 1..12) {
            for (day in 1..28) {
                val date = LocalDate(2026, month, day)
                assertEquals(3, date.monthlyRecurrenceOptions().size)
                assertEquals(3, date.yearlyRecurrenceOptions().size)
                assertEquals(date.dayOfWeek, (date.monthlyRecurrenceOptions()[1] as MonthlyMode.FirstWeekday).day)
                assertEquals(date.month, (date.yearlyRecurrenceOptions()[2] as YearlyMode.LastWeekday).month)
            }
        }
    }

    @Test
    fun leapDayProducesFebruary29() {
        val date = LocalDate(2028, 2, 29)
        assertEquals(MonthlyMode.DayOfMonth(29), date.monthlyRecurrenceOptions().first())
        assertEquals(YearlyMode.FixedDate(Month.FEBRUARY, 29), date.yearlyRecurrenceOptions().first())
    }

    @Test
    fun derivesLocalDateFromAuthoritativeStartZoneNotDeviceZone() {
        val start = ZonedWallClock(LocalDateTime(2026, 12, 21, 0, 30), TimeZone.of("Pacific/Auckland"))
        val timing = EventTiming(EventBounds.Zoned(start, ZonedWallClock(LocalDateTime(2026, 12, 21, 1, 30), start.timeZone)))
        assertEquals(LocalDate(2026, 12, 21), timing.recurrenceStartDate)
        assertEquals(YearlyMode.FixedDate(Month.DECEMBER, 21), timing.recurrenceStartDate.yearlyRecurrenceOptions().first())
    }

    @Test
    fun floatingAndAllDayDatesComeDirectlyFromDtstart() {
        val floating = EventTiming(EventBounds.Floating(LocalDateTime(2026, 11, 13, 23, 55), LocalDateTime(2026, 11, 14, 0, 55)))
        val allDay = EventTiming(EventBounds.AllDay(LocalDate(2026, 11, 13), LocalDate(2026, 11, 14)))
        assertEquals(LocalDate(2026, 11, 13), floating.recurrenceStartDate)
        assertEquals(LocalDate(2026, 11, 13), allDay.recurrenceStartDate)
    }
}
