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
package com.infomaniak.multiplatform_calendar.core.domain.model.event

import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.EventAlarm
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * What a `VEVENT` says, independently of the calendar holding it.
 *
 * @property description Without its marked blocks.
 * @property color The event's own color, `null` when it inherits its calendar's.
 */
@OptIn(ExperimentalTime::class)
public interface EventContent {
    public val title: String
    public val description: String?
    public val location: Location?
    public val status: EventStatus?
    public val timeBlocking: TimeBlocking?
    public val classification: Classification
    public val categories: List<String>
    public val meetRoomUrl: String?
    public val attachments: List<EventAttachment>
    public val timing: EventTiming
    public val lastModified: Instant?
    public val attendees: List<Attendee>
    public val organizer: Organizer?
    public val color: EventSourceColor?
    public val alarms: List<EventAlarm>
}
