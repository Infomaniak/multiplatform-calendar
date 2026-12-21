/*
 * Infomaniak Calendar - Multiplatform
 * Copyright (C) 2026-2026 Infomaniak Network SA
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

import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarSourceColor
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceScope
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

@OptIn(ExperimentalObjCRefinement::class)
@ConsistentCopyVisibility
public data class Event internal constructor(
    @HiddenFromObjC
    val masterEventId: EventId,
    @HiddenFromObjC
    val occurrenceId: OccurrenceId,
    @HiddenFromObjC
    val calendarId: CalendarId,
    @HiddenFromObjC
    val accountId: AccountId,
    internal val content: EventContentData,
    internal val calendarSourceColor: CalendarSourceColor,
    val kind: EventKind,
    val canEdit: Boolean,
    internal val recurrenceMasterBounds: EventBounds? = null, // `null` for master and standalone events
) : EventContent by content {
    val colors: EventColors by lazy { EventColors.from(content.color?.argb, calendarSourceColor.argb) }

    /**
     * Whether this event is one materialized instance of a recurring series.
     *
     * [occurrenceId] is the source of truth: occurrences and overrides may carry the master's recurrence
     * rule in the domain model, so [EventTiming.recurrenceRule] must not be used to distinguish them.
     */
    val isOccurrence: Boolean
        get() = occurrenceId is OccurrenceId.Recurrence

    /**
     * What a mutation of this event reaches with [scope], ignored unless [isOccurrence].
     * Says nothing about whether it may be mutated at all: that is [canEdit].
     */
    public fun targetFor(scope: RecurrenceScope): OccurrenceTarget = when (val id = occurrenceId) {
        is OccurrenceId.Recurrence -> OccurrenceTarget.Recurring(id, scope)
        else -> OccurrenceTarget.Single(id)
    }

}
