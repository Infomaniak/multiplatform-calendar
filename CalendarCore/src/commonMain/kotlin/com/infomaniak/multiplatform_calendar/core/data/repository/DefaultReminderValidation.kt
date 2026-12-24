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
package com.infomaniak.multiplatform_calendar.core.data.repository

import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

internal const val MAX_DEFAULT_REMINDERS = 5

internal fun AlarmAction.isSupportedByDefaultReminders(): Boolean = this == AlarmAction.Display || this == AlarmAction.Email

internal fun requireValidDefaultReminders(reminders: List<DefaultReminder>, minOffset: Duration) {
    require(reminders.size <= MAX_DEFAULT_REMINDERS) { "At most $MAX_DEFAULT_REMINDERS default reminders: ${reminders.size}" }
    val offsetRange = minOffset..Int.MAX_VALUE.minutes
    reminders.forEach { reminder ->
        require(reminder.action.isSupportedByDefaultReminders()) {
            "The default reminder action must be display or email: ${reminder.action}"
        }
        require(reminder.offset == reminder.offset.inWholeMinutes.minutes) {
            "The default reminder offset must be whole minutes: ${reminder.offset}"
        }
        require(reminder.offset in offsetRange) { "The default reminder offset must be within $offsetRange: ${reminder.offset}" }
    }
}
