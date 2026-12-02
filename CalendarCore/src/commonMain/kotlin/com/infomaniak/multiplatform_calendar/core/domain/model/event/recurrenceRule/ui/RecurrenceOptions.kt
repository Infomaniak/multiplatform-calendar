/*
 * Infomaniak Calendar - Multiplatform
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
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
