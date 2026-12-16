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
package com.infomaniak.multiplatform_calendar.core.domain.recurrence

import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.exclusiveEnd
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * The invariant timing model of a recurrence master, resolved once so the per-instance loop only has
 * to compute each varying start. [occurrenceEnd] preserves the master's nominal wall-clock duration (or its
 * whole-day span), matching RFC 5545 DST semantics (a 1-hour event stays 1 hour of wall-clock).
 */
internal class MasterTiming private constructor(
    val startZone: TimeZone,
    private val endZone: TimeZone,
    private val isAllDay: Boolean,
    private val nominalDuration: Duration,
    private val allDaySpanDays: Int,
) {
    /** The worst-case wall-clock span of an occurrence, bounding how far before the window one may still overlap it. */
    val maxOccurrenceDuration: Duration get() = if (isAllDay) allDaySpanDays.days else nominalDuration

    /**
     * The instant [startLocal] resolves to for ordering and termination, even across a spring-forward DST
     * gap (which resolves forward). Never `null`, so COUNT/UNTIL/window bounds can be evaluated before a
     * gap instance is discarded.
     */
    fun resolvedStartInstant(startLocal: LocalDateTime): Instant = startLocal.toInstant(startZone)

    /**
     * Whether [startLocal] (already resolved to [resolvedInstant]) is a real wall-clock in [startZone].
     * A spring-forward DST gap (e.g. 02:30 in Europe/Paris) is not; callers skip it without counting it
     * (RFC 5545 §3.3.10). All-day masters are date-identified, so they always exist.
     */
    fun existsAt(startLocal: LocalDateTime, resolvedInstant: Instant): Boolean =
        isAllDay || resolvedInstant.toLocalDateTime(startZone) == startLocal

    /** The end wall-clock and instant of an occurrence starting at [startLocal] / [startInstant]. */
    fun occurrenceEnd(startLocal: LocalDateTime, startInstant: Instant): Pair<LocalDateTime, Instant> = if (isAllDay) {
        val endLocal = LocalDateTime(startLocal.date.plus(allDaySpanDays, DateTimeUnit.DAY), startLocal.time)
        endLocal to endLocal.toInstant(endZone)
    } else {
        val endInstant = startInstant + nominalDuration
        endInstant.toLocalDateTime(endZone) to endInstant
    }

    companion object {
        fun of(master: EventTiming, defaultZone: TimeZone): MasterTiming {
            val bounds = master.bounds
            val nominalDuration = bounds.endInstant(defaultZone) - bounds.startInstant(defaultZone)
            return when (bounds) {
                is EventBounds.AllDay -> MasterTiming(
                    startZone = defaultZone,
                    endZone = defaultZone,
                    isAllDay = true,
                    nominalDuration = nominalDuration,
                    allDaySpanDays = bounds.start.daysUntil(bounds.exclusiveEnd),
                )
                is EventBounds.Floating -> MasterTiming(
                    startZone = defaultZone,
                    endZone = defaultZone,
                    isAllDay = false,
                    nominalDuration = nominalDuration,
                    allDaySpanDays = 0,
                )
                is EventBounds.Zoned -> MasterTiming(
                    startZone = bounds.start.timeZone,
                    endZone = bounds.end.timeZone,
                    isAllDay = false,
                    nominalDuration = nominalDuration,
                    allDaySpanDays = 0,
                )
            }
        }
    }
}
