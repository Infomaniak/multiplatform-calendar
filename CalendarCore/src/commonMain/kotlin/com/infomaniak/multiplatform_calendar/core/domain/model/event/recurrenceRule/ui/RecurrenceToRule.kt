/*
 * Infomaniak Calendar - Multiplatform
 * Copyright (C) 2026 Infomaniak Network SA
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrenceRule.ui

import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.WeekDayNum
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.time.ExperimentalTime

/** None returns null; Custom must use SimpleRecurrence.toRecurrenceRule instead. */
public fun RecurrencePreset.toRecurrenceRule(timing: EventTiming): RecurrenceRule? {
    val start = timing.recurrenceStartDate
    return when (this) {
        RecurrencePreset.None -> null
        RecurrencePreset.Daily -> RecurrenceRule(freq = Frequency.Daily)
        RecurrencePreset.Weekly -> RecurrenceRule(freq = Frequency.Weekly, byDay = listOf(WeekDayNum(dayOfWeek = start.dayOfWeek)))
        RecurrencePreset.Monthly -> RecurrenceRule(freq = Frequency.Monthly, byMonthDay = listOf(start.day))
        RecurrencePreset.Yearly -> RecurrenceRule(freq = Frequency.Yearly, byMonth = listOf(start.monthNumber), byMonthDay = listOf(start.day))
        RecurrencePreset.Custom -> error("Custom recurrence requires SimpleRecurrence.toRecurrenceRule(timing)")
    }
}

/** Creates a rule without modifying EventEditData/EventTiming or exception dates. */
public fun SimpleRecurrence.toRecurrenceRule(timing: EventTiming): RecurrenceRule {
    require(interval >= 1) { "interval must be positive" }
    val base = when (val p = pattern) {
        RecurrencePattern.Daily -> RecurrenceRule(freq = Frequency.Daily, interval = interval)
        is RecurrencePattern.Weekly -> {
            require(p.days.isNotEmpty()) { "at least one weekday is required" }
            RecurrenceRule(
                freq = Frequency.Weekly,
                interval = interval,
                byDay = p.days.sortedBy { it.ordinal }.map { WeekDayNum(dayOfWeek = it) },
            )
        }
        is RecurrencePattern.Monthly -> when (val m = p.mode) {
            is MonthlyMode.DayOfMonth -> {
                require(m.day in 1..31) { "invalid day of month" }
                RecurrenceRule(freq = Frequency.Monthly, interval = interval, byMonthDay = listOf(m.day))
            }
            is MonthlyMode.FirstWeekday -> RecurrenceRule(freq = Frequency.Monthly, interval = interval, byDay = listOf(WeekDayNum(1, m.day)))
            is MonthlyMode.LastWeekday -> RecurrenceRule(freq = Frequency.Monthly, interval = interval, byDay = listOf(WeekDayNum(-1, m.day)))
        }
        is RecurrencePattern.Yearly -> when (val y = p.mode) {
            is YearlyMode.FixedDate -> {
                require(validMonthDay(y.month.ordinal + 1, y.day)) { "invalid annual date" }
                RecurrenceRule(freq = Frequency.Yearly, interval = interval, byMonth = listOf(y.month.ordinal + 1), byMonthDay = listOf(y.day))
            }
            is YearlyMode.FirstWeekday -> RecurrenceRule(freq = Frequency.Yearly, interval = interval, byMonth = listOf(y.month.ordinal + 1), byDay = listOf(WeekDayNum(1, y.day)))
            is YearlyMode.LastWeekday -> RecurrenceRule(freq = Frequency.Yearly, interval = interval, byMonth = listOf(y.month.ordinal + 1), byDay = listOf(WeekDayNum(-1, y.day)))
        }
    }
    return when (val bound = end) {
        RecurrenceEnd.Never -> base
        is RecurrenceEnd.After -> {
            require(bound.occurrences >= 1) { "occurrence count must be positive" }
            base.copy(occurrenceCount = bound.occurrences)
        }
        is RecurrenceEnd.OnDate -> {
            require(bound.date >= timing.recurrenceStartDate) { "end date precedes DTSTART" }
            base.copy(until = bound.date.toUntil(timing))
        }
    }
}

internal fun validMonthDay(month: Int, day: Int): Boolean = day in 1..when (month) {
    2 -> 29 // February 29 is permitted in leap years, skipped otherwise.
    4, 6, 9, 11 -> 30
    else -> 31
}

/** UNTIL is inclusive and matches the DTSTART value kind (RFC 5545). */
@OptIn(ExperimentalTime::class)
internal fun LocalDate.toUntil(timing: EventTiming): RecurrenceUntil = when (val b = timing.bounds) {
    is EventBounds.AllDay -> RecurrenceUntil.DateOnly(this)
    is EventBounds.Floating -> RecurrenceUntil.Floating(atTime(LocalTime(23, 59, 59)))
    is EventBounds.Zoned -> RecurrenceUntil.DateTimeUtc(atTime(LocalTime(23, 59, 59)).toInstant(b.start.timeZone))
}
