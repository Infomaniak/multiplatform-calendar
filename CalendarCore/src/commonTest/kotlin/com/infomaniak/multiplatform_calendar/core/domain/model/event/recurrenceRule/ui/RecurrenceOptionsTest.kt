/*
 * Infomaniak Calendar - Multiplatform
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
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
            ), date.monthlyRecurrenceOptions(),
        )
    }

    @Test
    fun yearlyOptionsAreAlwaysFixedFirstLast() {
        assertEquals(
            listOf(
                YearlyMode.FixedDate(Month.DECEMBER, 21),
                YearlyMode.FirstWeekday(Month.DECEMBER, DayOfWeek.MONDAY),
                YearlyMode.LastWeekday(Month.DECEMBER, DayOfWeek.MONDAY),
            ), LocalDate(2026, 12, 21).yearlyRecurrenceOptions(),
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
        assertEquals(YearlyMode.FixedDate(Month.DECEMBER, 21), timing.yearlyRecurrenceOptions().first())
    }

    @Test
    fun floatingAndAllDayDatesComeDirectlyFromDtstart() {
        val floating = EventTiming(EventBounds.Floating(LocalDateTime(2026, 11, 13, 23, 55), LocalDateTime(2026, 11, 14, 0, 55)))
        val allDay = EventTiming(EventBounds.AllDay(LocalDate(2026, 11, 13), LocalDate(2026, 11, 14)))
        assertEquals(LocalDate(2026, 11, 13), floating.recurrenceStartDate)
        assertEquals(LocalDate(2026, 11, 13), allDay.recurrenceStartDate)
    }
}
