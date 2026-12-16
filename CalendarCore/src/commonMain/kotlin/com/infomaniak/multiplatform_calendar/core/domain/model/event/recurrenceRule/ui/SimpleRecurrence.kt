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

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month

/** Predefined recurrence options for the mobile picker (excluding None and Custom). */
public enum class RecurrencePreset { Daily, Weekly, Monthly, Yearly }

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
