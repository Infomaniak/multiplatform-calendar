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
package com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule

import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency.Daily
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency.Hourly
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency.Minutely
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency.Secondly

/**
 * Converts a rule to the day-level representation used by the UI and day-based expansion.
 *
 * Sub-daily frequencies are presented as daily and their explicit time selectors are dropped.
 */
public fun RecurrenceRule.forDailyPrecision(): RecurrenceRule = copy(
    freq = when (freq) {
        Secondly, Minutely, Hourly -> Daily
        else -> freq
    },
    interval = if (freq == Secondly || freq == Minutely || freq == Hourly) 1 else interval,
    byHour = emptyList(),
    byMinute = emptyList(),
    bySecond = emptyList(),
)

