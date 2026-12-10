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
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.WeekDayNum
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RecurrenceUnsupportedTest {
    private val timing = EventTiming(EventBounds.AllDay(LocalDate(2026, 12, 21), LocalDate(2026, 12, 22)))

    @Test
    fun advancedRulesAreNotSilentlySimplified() {
        val advanced = listOf(
            RecurrenceRule(Frequency.Hourly),
            RecurrenceRule(Frequency.Monthly, byDay = listOf(WeekDayNum(3, DayOfWeek.MONDAY))),
            RecurrenceRule(Frequency.Monthly, byMonthDay = listOf(10)), // Only date from DTSTART is offered.
            RecurrenceRule(Frequency.Yearly, byMonth = listOf(11), byMonthDay = listOf(21)),
            RecurrenceRule(Frequency.Weekly, byMonth = listOf(12), byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY))),
            RecurrenceRule(Frequency.Weekly, byDay = listOf(WeekDayNum(1, DayOfWeek.MONDAY))),
            RecurrenceRule(
                Frequency.Monthly,
                byOccurrencePosition = listOf(-1),
                byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY)),
            ),
            RecurrenceRule(Frequency.Daily, byHour = listOf(10)),
            RecurrenceRule(Frequency.Daily, byMinute = listOf(0)),
            RecurrenceRule(Frequency.Daily, byYearDay = listOf(1)),
            RecurrenceRule(Frequency.Yearly, byWeekNumber = listOf(4)),
            RecurrenceRule(
                Frequency.Weekly,
                weekStart = DayOfWeek.SUNDAY,
                byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY)),
            ),
            RecurrenceRule(Frequency.Weekly, byDay = emptyList()),
            RecurrenceRule(
                Frequency.Weekly,
                byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY), WeekDayNum(dayOfWeek = DayOfWeek.MONDAY)),
            ),
            RecurrenceRule(Frequency.Daily, interval = 0),
            RecurrenceRule(Frequency.Daily, occurrenceCount = 0),
            RecurrenceRule(Frequency.Daily, occurrenceCount = 3, until = RecurrenceUntil.DateOnly(LocalDate(2027, 1, 1))),
            RecurrenceRule(Frequency.Daily, until = RecurrenceUntil.Floating(LocalDateTime(2027, 1, 1, 23, 59, 59))),
        )
        for (rule in advanced) {
            assertEquals(UiRecurrence.Unsupported(rule), rule.toUiRecurrence(timing), "Must preserve $rule")
        }
    }

    @Test
    fun unexpectedUntilTimeIsPreservedAsUnsupported() {
        val timed = EventTiming(EventBounds.Floating(LocalDateTime(2026, 12, 21, 10, 0), LocalDateTime(2026, 12, 21, 11, 0)))
        val customUntil = RecurrenceRule(Frequency.Daily, until = RecurrenceUntil.Floating(LocalDateTime(2027, 1, 1, 12, 30)))
        assertIs<UiRecurrence.Unsupported>(customUntil.toUiRecurrence(timed))
    }

    @Test
    fun dailyWithoutEndIsDetectedAsPresetEvenWithOtherEventFields() {
        val result = RecurrenceRule(Frequency.Daily).toUiRecurrence(timing)
        assertEquals(UiRecurrence.Preset(RecurrencePreset.Daily), result)
    }
}
