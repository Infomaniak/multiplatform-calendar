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
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

/** Unsupported must retain its original RRULE when an unrelated field is edited. */
public sealed interface UiRecurrence {
    public data object None : UiRecurrence
    public data class Preset(val type: RecurrencePreset) : UiRecurrence
    public data class Custom(val value: SimpleRecurrence) : UiRecurrence
    public data class Unsupported(val original: RecurrenceRule) : UiRecurrence
}

/** Converts supported rules without losing uncommon RFC fields or UNTIL semantics. */
public fun RecurrenceRule?.toUiRecurrence(timing: EventTiming): UiRecurrence {
    if (this == null) return UiRecurrence.None
    val rule = this
    val occurrenceCount = rule.occurrenceCount
    val until = rule.until
    // Exception dates remain on EventTiming; UI must preserve them when saving an edit.
    if (rule.interval < 1 || occurrenceCount != null && occurrenceCount <= 0 ||
        occurrenceCount != null && until != null ||
        rule.byOccurrencePosition.isNotEmpty() || rule.weekStart != null ||
        rule.byHour.isNotEmpty() || rule.byMinute.isNotEmpty() || rule.bySecond.isNotEmpty() ||
        rule.byYearDay.isNotEmpty() || rule.byWeekNumber.isNotEmpty()
    ) return UiRecurrence.Unsupported(rule)

    // Avoid silently normalizing unusual rule combinations.
    val start = timing.recurrenceStartDate
    val pattern: RecurrencePattern = when (rule.freq) {
        Frequency.Daily -> {
            if (rule.byDay.isNotEmpty() || rule.byMonthDay.isNotEmpty() || rule.byMonth.isNotEmpty()) return UiRecurrence.Unsupported(
                rule,
            )
            RecurrencePattern.Daily
        }
        Frequency.Weekly -> {
            if (rule.byMonthDay.isNotEmpty() || rule.byMonth.isNotEmpty() || rule.byDay.any { it.ordinal != null } ||
                rule.byDay.isEmpty() || rule.byDay.map { it.dayOfWeek }.toSet().size != rule.byDay.size
            ) return UiRecurrence.Unsupported(rule)
            RecurrencePattern.Weekly(rule.byDay.map { it.dayOfWeek }.toSet())
        }
        Frequency.Monthly -> {
            if (rule.byMonth.isNotEmpty()) return UiRecurrence.Unsupported(rule)
            val mode = when {
                rule.byMonthDay == listOf(start.day) && rule.byDay.isEmpty() -> MonthlyMode.DayOfMonth(start.day)
                rule.byMonthDay.isEmpty() && rule.byDay.size == 1 && rule.byDay.single().dayOfWeek == start.dayOfWeek ->
                    when (rule.byDay.single().ordinal) {
                        1 -> MonthlyMode.FirstWeekday(start.dayOfWeek)
                        -1 -> MonthlyMode.LastWeekday(start.dayOfWeek)
                        else -> return UiRecurrence.Unsupported(rule)
                    }
                else -> return UiRecurrence.Unsupported(rule)
            }
            RecurrencePattern.Monthly(mode)
        }
        Frequency.Yearly -> {
            if (rule.byMonth.size != 1 || rule.byMonth.single() != start.month.number) return UiRecurrence.Unsupported(rule)
            val mode = when {
                rule.byMonthDay == listOf(start.day) && rule.byDay.isEmpty() -> YearlyMode.FixedDate(start.month, start.day)
                rule.byMonthDay.isEmpty() && rule.byDay.size == 1 && rule.byDay.single().dayOfWeek == start.dayOfWeek ->
                    when (rule.byDay.single().ordinal) {
                        1 -> YearlyMode.FirstWeekday(start.month, start.dayOfWeek)
                        -1 -> YearlyMode.LastWeekday(start.month, start.dayOfWeek)
                        else -> return UiRecurrence.Unsupported(rule)
                    }
                else -> return UiRecurrence.Unsupported(rule)
            }
            RecurrencePattern.Yearly(mode)
        }
        else -> return UiRecurrence.Unsupported(rule)
    }
    val end = when {
        occurrenceCount != null -> RecurrenceEnd.After(occurrenceCount)
        until != null -> {
            val date = when (until) {
                is RecurrenceUntil.DateOnly -> until.date.takeIf { timing.bounds is EventBounds.AllDay }
                is RecurrenceUntil.Floating -> until.dateTime.date.takeIf { timing.bounds is EventBounds.Floating }
                is RecurrenceUntil.DateTimeUtc -> (timing.bounds as? EventBounds.Zoned)
                    ?.let { until.instant.toLocalDateTime(it.start.timeZone).date }
            } ?: return UiRecurrence.Unsupported(rule)
            if (date < start || date.toUntil(timing) != until) return UiRecurrence.Unsupported(rule)
            RecurrenceEnd.OnDate(date)
        }
        else -> RecurrenceEnd.Never
    }
    val simple = SimpleRecurrence(interval = rule.interval, pattern = pattern, end = end)
    // Only expose rules whose full meaning can survive a round trip through the mobile UI.
    if (simple.toRecurrenceRule(timing) != rule.copy(byDay = rule.byDay.sortedBy { it.dayOfWeek.ordinal })) {
        return UiRecurrence.Unsupported(rule)
    }
    if (end == RecurrenceEnd.Never && rule.interval == 1) {
        val preset = when (pattern) {
            RecurrencePattern.Daily -> RecurrencePreset.Daily
            is RecurrencePattern.Weekly -> RecurrencePreset.Weekly.takeIf { pattern.days == setOf(start.dayOfWeek) }
            is RecurrencePattern.Monthly -> RecurrencePreset.Monthly.takeIf { pattern.mode == MonthlyMode.DayOfMonth(start.day) }
            is RecurrencePattern.Yearly -> RecurrencePreset.Yearly.takeIf {
                pattern.mode == YearlyMode.FixedDate(
                    start.month,
                    start.day,
                )
            }
        }
        if (preset != null) return UiRecurrence.Preset(preset)
    }
    return UiRecurrence.Custom(simple)
}
