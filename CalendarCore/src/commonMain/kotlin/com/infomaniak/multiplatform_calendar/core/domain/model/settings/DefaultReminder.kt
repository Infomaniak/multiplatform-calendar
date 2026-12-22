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
package com.infomaniak.multiplatform_calendar.core.domain.model.settings

import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import kotlin.time.Duration

/**
 * [id] is `null` for a reminder not saved yet or of an all-day event; [offset] is how long before the event start it
 * fires, negative when after it.
 */
public data class DefaultReminder(
    val id: DefaultReminderId?,
    val action: AlarmAction,
    val offset: Duration,
)
