/*
 * Infomaniak Calendar - Multiplatform
 * Copyright (C) 2026 Infomaniak Network SA
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrenceRule.ui

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month

/** Entries of the mobile recurrence picker; Custom requires a [SimpleRecurrence]. */
public enum class RecurrencePreset { None, Daily, Weekly, Monthly, Yearly, Custom }

/** Settings exposed by the mobile custom recurrence form. */
public data class SimpleRecurrence(
    val interval: Int = 1,
    val pattern: RecurrencePattern,
    val end: RecurrenceEnd = RecurrenceEnd.Never,
)

public sealed interface RecurrencePattern {
    public data object Daily : RecurrencePattern
    public data class Weekly(val days: Set<DayOfWeek>) : RecurrencePattern
    public data class Monthly(val mode: MonthlyMode) : RecurrencePattern
    public data class Yearly(val mode: YearlyMode) : RecurrencePattern
}

public sealed interface MonthlyMode {
    public data class DayOfMonth(val day: Int) : MonthlyMode
    public data class FirstWeekday(val day: DayOfWeek) : MonthlyMode
    public data class LastWeekday(val day: DayOfWeek) : MonthlyMode
}

public sealed interface YearlyMode {
    public data class FixedDate(val month: Month, val day: Int) : YearlyMode
    public data class FirstWeekday(val month: Month, val day: DayOfWeek) : YearlyMode
    public data class LastWeekday(val month: Month, val day: DayOfWeek) : YearlyMode
}

public sealed interface RecurrenceEnd {
    public data object Never : RecurrenceEnd
    public data class After(val occurrences: Int) : RecurrenceEnd
    public data class OnDate(val date: LocalDate) : RecurrenceEnd
}
