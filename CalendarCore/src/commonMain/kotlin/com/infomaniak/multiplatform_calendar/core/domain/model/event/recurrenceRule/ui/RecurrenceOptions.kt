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
import kotlinx.datetime.LocalDate

/** Fixed order: date of month, first weekday, last weekday. Labels belong to the UI. */
public fun LocalDate.monthlyRecurrenceOptions(): List<MonthlyMode> = listOf(
    MonthlyMode.DayOfMonth(day),
    MonthlyMode.FirstWeekday(dayOfWeek),
    MonthlyMode.LastWeekday(dayOfWeek),
)

/** Fixed order: date of year, first weekday of month, last weekday of month. */
public fun LocalDate.yearlyRecurrenceOptions(): List<YearlyMode> = listOf(
    YearlyMode.FixedDate(month, day),
    YearlyMode.FirstWeekday(month, dayOfWeek),
    YearlyMode.LastWeekday(month, dayOfWeek),
)

/** Read DTSTART as authored, never through the device's current time zone. */
public val EventTiming.recurrenceStartDate: LocalDate
    get() = when (val value = bounds) {
        is EventBounds.AllDay -> value.start
        is EventBounds.Floating -> value.start.date
        is EventBounds.Zoned -> value.start.wallClock.date
    }

public fun EventTiming.monthlyRecurrenceOptions(): List<MonthlyMode> = recurrenceStartDate.monthlyRecurrenceOptions()
public fun EventTiming.yearlyRecurrenceOptions(): List<YearlyMode> = recurrenceStartDate.yearlyRecurrenceOptions()
