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
package com.infomaniak.multiplatform_calendar.core.data.repository.utils

import com.infomaniak.multiplatform_calendar.core.data.local.projection.EventDotColorInRange
import com.infomaniak.multiplatform_calendar.core.data.mapper.eventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.DotColor
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventStatus
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.SeriesEndFilter
import com.infomaniak.multiplatform_calendar.core.domain.model.event.buildOccurrenceAt
import com.infomaniak.multiplatform_calendar.core.domain.model.event.comparePerDayDisplayOrder
import com.infomaniak.multiplatform_calendar.core.domain.model.event.lastInclusiveDay
import com.infomaniak.multiplatform_calendar.core.domain.model.event.movedTo
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.recurrenceKeyAt
import com.infomaniak.multiplatform_calendar.core.domain.model.event.startWallClock
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toRecurrenceKey
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionLimits
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionOutcome
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.MasterTiming
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.RecurrenceExpander
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.RecurrenceScanBudget
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_core.timezones.timeZoneOf
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetIn
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Fold the lightweight [EventDotColorInRange] rows into `day -> dot colors` over `[rangeStart, rangeEnd[`
 * (in [timeZone]).
 *
 * Only days that actually own events are kept; each maps to the [DotColor] entries of that day, reduced per
 * calendar **and** per color (see [DotColor]). Non-recurring rows are handled as direct spans; recurring masters
 * stream their RFC instances directly into the daily reduction, without an occurrence list.
 * This keeps RRULE parity with planning while avoiding a full domain event graph.
 *
 * Overrides are substituted exactly as in the planning flow, and for the same reason: the two views must agree on
 * which day owns an instance. A slot carrying an override is skipped, and the override dots its own days — with
 * its own color — instead, unless it is `STATUS:CANCELLED`. A master whose recurrence was suspended never
 * reaches that step, so its stale overrides stay hidden.
 *
 * Per-day dot order mirrors planning's event order: all-day first, then by slice display start time, then by a
 * stable occurrence id. For each day+calendar+color, the earliest event of that pair defines its position.
 */
internal suspend fun List<EventDotColorInRange>.foldToDailyDotColors(
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    limits: ExpansionLimits = ExpansionLimits(),
    onExpansionTruncated: (masterId: EventId, outcome: ExpansionOutcome) -> Unit = { _, _ -> },
    onInvalidRange: (rangeStart: Instant, rangeEnd: Instant, timeZone: TimeZone, fromDay: LocalDate, toDay: LocalDate) -> Unit = { _, _, _, _, _ -> },
    onOrphanOverrideDropped: (masterId: EventId, slot: RecurrenceKey) -> Unit = { _, _ -> },
): Map<LocalDate, List<DotColor>> {
    val fromDay = rangeStart.toLocalDateTime(timeZone).date
    val toDay = rangeEnd.toLocalDateTime(timeZone).lastInclusiveDay(notBefore = fromDay)
    if (fromDay > toDay) {
        onInvalidRange(rangeStart, rangeEnd, timeZone, fromDay, toDay)
        return emptyMap()
    }

    val dotOrderByDay: DotOrderByDay = LinkedHashMap()
    val visibleDays = fromDay..toDay

    for (row in this@foldToDailyDotColors) {
        currentCoroutineContext().ensureActive()
        val dotColor = DotColor.of(row.calendarId, row.eventColorArgb, row.calendarColorArgb)
        val timing = row.toTiming()

        if (timing.recurrenceRule == null && timing.rDates.isEmpty()) {
            dotOrderByDay.recordPlainEvent(row, timing, dotColor, visibleDays, timeZone)
            continue
        }

        // Only exception keys are materialized. The RRULE instance stream allocates no occurrence list.
        val overriddenKeys = row.overrides.canonicalKeySet { it.recurrenceKey.canonical }
        val excludedKeys = timing.exDates.canonicalKeySet { it.toRecurrenceKey(timing)?.canonical }

        timing.recurrenceRule?.let { rule ->
            dotOrderByDay.recordRuleOccurrences(
                row, timing, rule, overriddenKeys, excludedKeys, dotColor,
                visibleDays, rangeStart, rangeEnd, timeZone, limits, onExpansionTruncated,
            )
        }
        dotOrderByDay.recordAdditionalOccurrences(
            row, timing, overriddenKeys, excludedKeys, dotColor,
            visibleDays, rangeStart, rangeEnd, timeZone,
        )
        dotOrderByDay.recordOverriddenInstances(
            row = row,
            seriesEnd = SeriesEndFilter.of(timing, timeZone),
            visibleDays = visibleDays,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            timeZone = timeZone,
            onOrphanOverrideDropped = onOrphanOverrideDropped,
        )
    }

    return dotOrderByDay.toDotColorsByDay()
}

private inline fun <T> List<T>.canonicalKeySet(keyOf: (T) -> String?): Set<String> {
    if (isEmpty()) return emptySet()
    val keys = HashSet<String>(size)
    for (item in this) {
        val key = keyOf(item)
        if (key != null) keys.add(key)
    }
    return keys
}

private fun EventDotColorInRange.toTiming() = EventTiming(
    bounds = eventBounds(
        start = dtStart,
        end = dtEndEffective,
        startZone = startZoneId?.let(::timeZoneOf),
        endZone = endZoneId?.let(::timeZoneOf),
        isAllDay = isAllDay,
    ),
    recurrenceRule = rrule,
    rDates = rDates,
    exDates = exDates,
)

/** Record a non-recurring event, whose single span is [timing] itself. */
private fun DotOrderByDay.recordPlainEvent(
    row: EventDotColorInRange,
    timing: EventTiming,
    dotColor: DotColor,
    visibleDays: ClosedRange<LocalDate>,
    timeZone: TimeZone,
) {
    recordCoveredDays(
        start = timing.startIn(timeZone),
        end = timing.endIn(timeZone),
        visibleDays = visibleDays,
        dotColor = dotColor,
        isAllDay = row.isAllDay,
        occurrenceSortId = row.eventId.url,
    )
}

/** Stream RFC starts directly to day colors; no Occurrence or intermediate list is materialized. */
private suspend fun DotOrderByDay.recordRuleOccurrences(
    row: EventDotColorInRange,
    timing: EventTiming,
    rule: RecurrenceRule,
    overriddenKeys: Set<String>,
    excludedKeys: Set<String>,
    dotColor: DotColor,
    visibleDays: ClosedRange<LocalDate>,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    limits: ExpansionLimits,
    onExpansionTruncated: (EventId, ExpansionOutcome) -> Unit,
) {
    var notifiedTruncation = false
    suspend fun scan(
        start: Instant,
        end: Instant,
        days: ClosedRange<LocalDate>,
        stopAtFirst: Boolean,
        budget: RecurrenceScanBudget? = null,
    ): Boolean {
        var found = false
        val outcome = RecurrenceExpander.forEachInstance(
            master = timing,
            rrule = rule,
            inputStart = start,
            inputEnd = end,
            defaultZone = timeZone,
            limits = limits,
            // Streaming can consume any number of starts without growing a result buffer.
            stopWhen = if (stopAtFirst) ({ found }) else null,
            scanBudget = budget,
        ) { startLocal, startInstant, endLocal ->
            if (!stopAtFirst && !row.isAllDay) {
                val displayStart = startInstant.toLocalDateTime(timeZone)
                val existing = this[displayStart.date]?.get(dotColor)
                if (existing != null && existing.displayStart < displayStart) {
                    // This start cannot win its own day's earliest-slot reduction anymore; only the
                    // later days of a multi-day instance can still gain a dot, so record those
                    // without re-touching the start day or building an occurrence key for it.
                    val bounds = timing.bounds.movedTo(startLocal, endLocal)
                    val end = bounds.endIn(timeZone)
                    if (minOf(end.lastInclusiveDay(notBefore = displayStart.date), days.endInclusive) > displayStart.date) {
                        val key = timing.recurrenceKeyAt(startLocal, startInstant)
                        if (key.canonical !in excludedKeys && key.canonical !in overriddenKeys) {
                            recordCoveredDays(
                                start = bounds.startIn(timeZone),
                                end = end,
                                visibleDays = displayStart.date.plus(1, DateTimeUnit.DAY)..days.endInclusive,
                                dotColor = dotColor,
                                isAllDay = row.isAllDay,
                                occurrenceSortId = OccurrenceId.Recurrence(row.eventId, key).value,
                            )
                        }
                    }
                    return@forEachInstance
                }
            }
            val key = timing.recurrenceKeyAt(startLocal, startInstant)
            if (key.canonical !in excludedKeys && key.canonical !in overriddenKeys) {
                val bounds = timing.bounds.movedTo(startLocal, endLocal)
                recordCoveredDays(
                    start = bounds.startIn(timeZone),
                    end = bounds.endIn(timeZone),
                    visibleDays = days,
                    dotColor = dotColor,
                    isAllDay = row.isAllDay,
                    occurrenceSortId = OccurrenceId.Recurrence(row.eventId, key).value,
                )
                found = true
            }
        }
        if (outcome != ExpansionOutcome.Completed && !notifiedTruncation) {
            notifiedTruncation = true
            onExpansionTruncated(row.eventId, outcome)
        }
        return outcome == ExpansionOutcome.Completed
    }

    if (!rule.needsDailyPresenceScan() || (!row.isAllDay && row.dtStart == row.dtEndEffective)) {
        // Sparse sub-daily rules also benefit from one streaming pass. Restarting the RFC
        // walker for every day costs more than processing their few real instances.
        // COUNT must stay on one pass so it is counted from DTSTART.
        // A zero-duration timed instance landing on an internal midnight starts at the
        // previous per-day window's end and ends at the next one's start, so it fits no
        // per-day window; those series keep the original range boundaries instead.
        scan(rangeStart, rangeEnd, visibleDays, stopAtFirst = false)
    } else {
        // Bound the total candidate work for this master, not independently per day.
        val budget = RecurrenceScanBudget(
            remainingInstances = limits.maxScannedInstances,
            remainingPeriods = limits.maxScannedPeriods,
        )
        var day = visibleDays.start
        while (day <= visibleDays.endInclusive) {
            currentCoroutineContext().ensureActive()
            val dayStart = LocalDateTime(day, MIDNIGHT).toInstant(timeZone)
            val nextDay = day.plus(1, DateTimeUnit.DAY)
            val dayEnd = LocalDateTime(nextDay, MIDNIGHT).toInstant(timeZone)
            val start = maxOf(rangeStart, dayStart)
            val end = minOf(rangeEnd, dayEnd)
            if (start < end) {
                // A fall-back day repeats a wall-clock hour, so instants reach the screen out of
                // chronological order and the first instance is not the earliest displayed start;
                // keep scanning so the per-day reduction can pick the earliest displayed one.
                val displaysMoveBackward = start.offsetIn(timeZone).totalSeconds > end.offsetIn(timeZone).totalSeconds
                if (!scan(start, end, day..day, stopAtFirst = !displaysMoveBackward, budget = budget)) break
            }
            day = nextDay
        }
    }
}

/**
 * Whether restarting the RFC walker once per day beats one streaming pass for [rule].
 *
 * Daily restarts pay a per-day seek (fast-forward plus the master span) but can stop at the first
 * instance of each day; a single pass pays no seek but walks every period between instances. For
 * sub-daily rules the daily path only stays cheaper while instances remain dense, hence the
 * conservative interval bound. Explicit time selectors can expand or suppress candidates within
 * each period, so their density cannot be read from `FREQ`/`INTERVAL` alone; they keep the daily
 * path, whose first-instance stop bounds the cost of the periods their filters empty out. Rules
 * whose time filters leave only a few candidates per day can still exhaust the shared scan budget
 * on long windows — skipping those empty periods one by one would need selector jumping, which is
 * out of scope; the truncation is reported and dots degrade by missing days, never wrong colors.
 *
 * The interval bound is a performance heuristic measured on the JVM; another platform may cross
 * over at a different interval, and one shared threshold keeps every platform on the same code
 * path. Classification is allocation-free and does not alter RFC recurrence semantics.
 */
private fun RecurrenceRule.needsDailyPresenceScan(): Boolean {
    if (occurrenceCount != null) return false
    if (byHour.isNotEmpty() || byMinute.isNotEmpty() || bySecond.isNotEmpty() || byOccurrencePosition.isNotEmpty()) {
        return freq == Frequency.Secondly || freq == Frequency.Minutely || freq == Frequency.Hourly
    }
    return when (freq) {
        Frequency.Secondly -> interval <= DAILY_SCAN_MAX_INTERVAL_HOURS * 3_600
        Frequency.Minutely -> interval <= DAILY_SCAN_MAX_INTERVAL_HOURS * 60
        Frequency.Hourly -> interval <= DAILY_SCAN_MAX_INTERVAL_HOURS
        else -> false
    }
}

/** RDATE and the DTSTART of an RDATE-only series are handled without an occurrence buffer. */
private fun DotOrderByDay.recordAdditionalOccurrences(
    row: EventDotColorInRange,
    timing: EventTiming,
    overriddenKeys: Set<String>,
    excludedKeys: Set<String>,
    dotColor: DotColor,
    visibleDays: ClosedRange<LocalDate>,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
) {
    if (timing.rDates.isEmpty()) return
    val masterTiming = MasterTiming.of(timing, timeZone)

    fun record(key: RecurrenceKey) {
        if (key.canonical in excludedKeys || key.canonical in overriddenKeys) return
        // Reuse the same RFC/date-resolution logic as the planning expander.
        // One Occurrence is allocated per explicit RDATE, never per generated RRULE instance.
        val occurrence = timing.buildOccurrenceAt(key, masterTiming, timeZone, rangeStart, rangeEnd) ?: return
        recordCoveredDays(
            start = occurrence.bounds.startIn(timeZone),
            end = occurrence.bounds.endIn(timeZone),
            visibleDays = visibleDays,
            dotColor = dotColor,
            isAllDay = row.isAllDay,
            occurrenceSortId = OccurrenceId.Recurrence(row.eventId, key).value,
        )
    }

    if (timing.recurrenceRule == null) {
        val start = timing.bounds.startWallClock
        record(timing.recurrenceKeyAt(start, masterTiming.resolvedStartInstant(start)))
    }
    for (rDate in timing.rDates) {
        rDate.toRecurrenceKey(timing)?.let(::record)
    }
}

/**
 * Record each override on the days it actually lands on, which may differ from the slot it replaces, and with
 * its own color.
 *
 * A `STATUS:CANCELLED` override is dropped instead: [recordRuleOccurrences] already left its slot
 * undotted, so dropping it here is what leaves that single occurrence deleted. An override whose slot the
 * series no longer holds is dropped too, so a day never gets a dot planning would not show.
 */
private suspend fun DotOrderByDay.recordOverriddenInstances(
    row: EventDotColorInRange,
    seriesEnd: SeriesEndFilter?,
    visibleDays: ClosedRange<LocalDate>,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    onOrphanOverrideDropped: (masterId: EventId, slot: RecurrenceKey) -> Unit,
) {
    for (override in row.overrides) {
        currentCoroutineContext().ensureActive()
        if (override.status == EventStatus.CANCELLED) continue
        if (seriesEnd?.isOrphan(override.recurrenceKey) == true) {
            onOrphanOverrideDropped(row.eventId, override.recurrenceKey)
            continue
        }

        val bounds = eventBounds(
            start = override.dtStart,
            end = override.dtEndEffective,
            startZone = override.startTimeZone?.let(::timeZoneOf),
            endZone = override.endTimeZone?.let(::timeZoneOf),
            isAllDay = override.isAllDay,
        )
        val start = bounds.startIn(timeZone)
        val end = bounds.endIn(timeZone)
        // The relation carries *every* override of the master, and the range branches are a deliberate
        // superset, so re-apply the `[rangeStart, rangeEnd[` overlap rule the planning flow uses.
        if (start.toInstant(timeZone) >= rangeEnd || end.toInstant(timeZone) <= rangeStart) continue

        recordCoveredDays(
            start = start,
            end = end,
            visibleDays = visibleDays,
            dotColor = DotColor.of(row.calendarId, override.colorArgb, row.calendarColorArgb),
            isAllDay = override.isAllDay,
            occurrenceSortId = OccurrenceId.Recurrence(row.eventId, override.recurrenceKey).value,
        )
    }
}

/**
 * Step 2 (final ordering): each day now holds one key per dot, the earliest event carrying it. Sort on it
 * so the output mirrors planning's per-day event order, [DotColor.id] breaking the ties.
 */
private fun DotOrderByDay.toDotColorsByDay(): Map<LocalDate, List<DotColor>> {
    return mapValues { (_, sortKeyByDot) ->
        sortKeyByDot.entries
            .sortedWith(compareBy({ it.value }, { it.key.id }))
            .map { (dotColor, _) -> dotColor }
    }
}

private typealias DotOrderByDay = MutableMap<LocalDate, MutableMap<DotColor, DayColorSortKey>>

private data class DayColorSortKey(
    val isAllDay: Boolean,
    val displayStart: LocalDateTime,
    val occurrenceSortId: String,
) : Comparable<DayColorSortKey> {
    override fun compareTo(other: DayColorSortKey): Int {
        return comparePerDayDisplayOrder(
            leftIsAllDay = isAllDay,
            leftDisplayStart = displayStart,
            leftOccurrenceSortId = occurrenceSortId,
            rightIsAllDay = other.isAllDay,
            rightDisplayStart = other.displayStart,
            rightOccurrenceSortId = other.occurrenceSortId,
        )
    }
}

/**
 * Record [dotColor] on every visible day the `[start, end]` span covers, keying the first day on the
 * event itself and the following ones on midnight.
 */
private fun DotOrderByDay.recordCoveredDays(
    start: LocalDateTime,
    end: LocalDateTime,
    visibleDays: ClosedRange<LocalDate>,
    dotColor: DotColor,
    isAllDay: Boolean,
    occurrenceSortId: String,
) {
    val firstDay = start.date
    val lastDay = end.lastInclusiveDay(notBefore = firstDay)
    val from = maxOf(firstDay, visibleDays.start)
    val to = minOf(lastDay, visibleDays.endInclusive)
    if (from > to) return

    var day = from
    while (day <= to) {
        val displayStart = if (day == firstDay) start else LocalDateTime(day, MIDNIGHT)
        val sortKey = DayColorSortKey(isAllDay, displayStart, occurrenceSortId)

        val sortKeyByDot = getOrPut(day) { LinkedHashMap() }
        val previous = sortKeyByDot[dotColor]
        // Step 1 (per-calendar+color reduction): a day can contain multiple events sharing a dot.
        // Keep only the earliest event key for that dot (min sort key), because this key drives
        // the final per-day ordering once all events have been folded.
        if (previous == null || sortKey < previous) sortKeyByDot[dotColor] = sortKey

        day = day.plus(1, DateTimeUnit.DAY)
    }
}

// Largest sub-daily interval (in hours) that still benefits from restarting the walker per day;
// see [needsDailyPresenceScan] for the rationale behind this measured threshold.
private const val DAILY_SCAN_MAX_INTERVAL_HOURS = 6

private val MIDNIGHT = LocalTime(0, 0)
