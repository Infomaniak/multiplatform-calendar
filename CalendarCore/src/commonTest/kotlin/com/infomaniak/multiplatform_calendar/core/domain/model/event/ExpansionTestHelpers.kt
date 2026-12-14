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

import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionLimits
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionOutcome
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

private val EventExpansionAccess = ExpansionAccess<Event>(
    idOf = Event::masterEventId,
    timingOf = { it.timing },
    isCancelled = { it.status == EventStatus.CANCELLED },
    occurrenceOf = { master, occurrenceId, bounds ->
        master.copy(
            occurrenceId = occurrenceId,
            recurrenceMasterBounds = master.timing.bounds,
            content = master.content.copy(
                timing = master.timing.copy(bounds = bounds),
            ),
        )
    },
)

internal suspend fun List<EventWithOverrides<Event>>.expandRecurrencesInWindow(
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    limits: ExpansionLimits = ExpansionLimits(),
    onExpansionTruncated: (masterId: EventId, outcome: ExpansionOutcome) -> Unit = { _, _ -> },
    onOrphanOverrideDropped: (masterId: EventId, slot: RecurrenceKey) -> Unit = { _, _ -> },
): List<Event> = expandRecurrencesInWindow(
    access = EventExpansionAccess,
    rangeStart = rangeStart,
    rangeEnd = rangeEnd,
    timeZone = timeZone,
    limits = limits,
    onExpansionTruncated = onExpansionTruncated,
    onOrphanOverrideDropped = onOrphanOverrideDropped,
)
