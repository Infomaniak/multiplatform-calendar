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

public val EventTiming.uiRecurrence: UiRecurrence
    inline get() = recurrenceRule.toUiRecurrence(this)

/** Converts supported rules without losing uncommon RFC fields or UNTIL semantics. */
public fun RecurrenceRule?.toUiRecurrence(timing: EventTiming): UiRecurrence {
    if (this == null) return UiRecurrence.None
    val rule = this
    val occurrenceCount = rule.occurrenceCount
    val until = rule.until
    val start = timing.recurrenceStartDate
    // Exception dates remain on EventTiming; UI must preserve them when saving an edit.
    if (rule.isUnsupportedByUiBasics(occurrenceCount, until)) return UiRecurrence.Unsupported(rule)

    // Avoid silently normalizing unusual rule combinations.
    val pattern = rule.toSupportedPattern(start) ?: return UiRecurrence.Unsupported(rule)
    val end = toSupportedEnd(timing, start, occurrenceCount, until) ?: return UiRecurrence.Unsupported(rule)

    val simple = SimpleRecurrence(interval = rule.interval, pattern = pattern, end = end)
    // Only expose rules whose full meaning can survive a round trip through the mobile UI.
    if (!rule.isRoundTripSafe(simple, timing)) {
        return UiRecurrence.Unsupported(rule)
    }
    rule.toPresetIfApplicable(pattern, end, start)?.let { return UiRecurrence.Preset(it) }

    return UiRecurrence.Custom(simple)
}

private fun RecurrenceRule.isUnsupportedByUiBasics(
    occurrenceCount: Int?,
    until: RecurrenceUntil?,
): Boolean {
    return interval < 1 ||
            occurrenceCount != null && occurrenceCount <= 0 ||
            occurrenceCount != null && until != null ||
            byOccurrencePosition.isNotEmpty() ||
            weekStart != null ||
            byHour.isNotEmpty() ||
            byMinute.isNotEmpty() ||
            bySecond.isNotEmpty() ||
            byYearDay.isNotEmpty() ||
            byWeekNumber.isNotEmpty()
}

private fun RecurrenceRule.toSupportedPattern(start: kotlinx.datetime.LocalDate): RecurrencePattern? = when (freq) {
    Frequency.Daily -> toDailyPattern()
    Frequency.Weekly -> toWeeklyPattern()
    Frequency.Monthly -> toMonthlyPattern(start)
    Frequency.Yearly -> toYearlyPattern(start)
    else -> null
}

private fun RecurrenceRule.toDailyPattern(): RecurrencePattern? {
    if (byDay.isNotEmpty() || byMonthDay.isNotEmpty() || byMonth.isNotEmpty()) return null
    return RecurrencePattern.Daily
}

private fun RecurrenceRule.toWeeklyPattern(): RecurrencePattern? {
    if (byMonthDay.isNotEmpty() || byMonth.isNotEmpty() || byDay.any { it.ordinal != null }) return null
    if (byDay.isEmpty() || byDay.map { it.dayOfWeek }.toSet().size != byDay.size) return null
    return RecurrencePattern.Weekly(byDay.map { it.dayOfWeek }.toSet())
}

private fun RecurrenceRule.toMonthlyPattern(start: kotlinx.datetime.LocalDate): RecurrencePattern? {
    if (byMonth.isNotEmpty()) return null

    val mode = when {
        byMonthDay == listOf(start.day) && byDay.isEmpty() -> MonthlyMode.DayOfMonth(start.day)
        byMonthDay.isEmpty() && byDay.size == 1 && byDay.single().dayOfWeek == start.dayOfWeek -> when (byDay.single().ordinal) {
            1 -> MonthlyMode.FirstWeekday(start.dayOfWeek)
            -1 -> MonthlyMode.LastWeekday(start.dayOfWeek)
            else -> null
        }
        else -> null
    } ?: return null

    return RecurrencePattern.Monthly(mode)
}

private fun RecurrenceRule.toYearlyPattern(start: kotlinx.datetime.LocalDate): RecurrencePattern? {
    if (byMonth.size != 1 || byMonth.single() != start.month.number) return null

    val mode = when {
        byMonthDay == listOf(start.day) && byDay.isEmpty() -> YearlyMode.FixedDate(start.month, start.day)
        byMonthDay.isEmpty() && byDay.size == 1 && byDay.single().dayOfWeek == start.dayOfWeek ->
            when (byDay.single().ordinal) {
                1 -> YearlyMode.FirstWeekday(start.month, start.dayOfWeek)
                -1 -> YearlyMode.LastWeekday(start.month, start.dayOfWeek)
                else -> null
            }
        else -> null
    } ?: return null

    return RecurrencePattern.Yearly(mode)
}

private fun toSupportedEnd(
    timing: EventTiming,
    start: kotlinx.datetime.LocalDate,
    occurrenceCount: Int?,
    until: RecurrenceUntil?,
): RecurrenceEnd? {
    if (occurrenceCount != null) return RecurrenceEnd.After(occurrenceCount)
    if (until == null) return RecurrenceEnd.Never

    val date = when (until) {
        is RecurrenceUntil.DateOnly -> until.date.takeIf { timing.bounds is EventBounds.AllDay }
        is RecurrenceUntil.Floating -> until.dateTime.date.takeIf { timing.bounds is EventBounds.Floating }
        is RecurrenceUntil.DateTimeUtc -> (timing.bounds as? EventBounds.Zoned)
            ?.let { until.instant.toLocalDateTime(it.start.timeZone).date }
    } ?: return null

    if (date < start || date.toUntil(timing) != until) return null
    return RecurrenceEnd.OnDate(date)
}

private fun RecurrenceRule.isRoundTripSafe(simple: SimpleRecurrence, timing: EventTiming): Boolean =
    simple.toRecurrenceRule(timing) == copy(byDay = byDay.sortedBy { it.dayOfWeek.ordinal })

private fun RecurrenceRule.toPresetIfApplicable(
    pattern: RecurrencePattern,
    end: RecurrenceEnd,
    start: kotlinx.datetime.LocalDate,
): RecurrencePreset? {
    if (end != RecurrenceEnd.Never || interval != 1) return null

    return when (pattern) {
        RecurrencePattern.Daily -> RecurrencePreset.Daily
        is RecurrencePattern.Weekly -> RecurrencePreset.Weekly.takeIf { pattern.days == setOf(start.dayOfWeek) }
        is RecurrencePattern.Monthly -> RecurrencePreset.Monthly.takeIf { pattern.mode == MonthlyMode.DayOfMonth(start.day) }
        is RecurrencePattern.Yearly -> RecurrencePreset.Yearly.takeIf {
            pattern.mode == YearlyMode.FixedDate(start.month, start.day)
        }
    }
}
