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

import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.IcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.Occurrence
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey.AllDay
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey.Floating
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey.Utc
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey.Zoned
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.hasRecurrenceSet
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.recurrenceKeyAt
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionLimits
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionOutcome
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionOutcome.Completed
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.MasterTiming
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.RecurrenceExpander
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Replace every recurring master in this list by the concrete occurrences its `RRULE` generates within
 * `[rangeStart, rangeEnd[` (see [RecurrenceExpander]), leaving non-recurring events untouched. Runs
 * **before** the day split ([groupDaySlicesByDay]) so each occurrence is then sliced like any other event.
 *
 * Each occurrence is a copy of its master made by [ExpansionAccess.occurrenceOf], identified by an
 * [OccurrenceId.Recurrence] (stable per instance) and timed at the occurrence's own bounds (wall-clock
 * preserved across DST, `end` exclusive). The master's `RRULE` is kept on the instance's timing so consumers
 * can still tell it belongs to a series — the expander is never re-run on an already-materialised occurrence.
 *
 * Applies the recurrence set semantics `(RRULE ∪ RDATE ∪ {DTSTART for RDATE-only}) − EXDATE`.
 *
 * A slot carrying a `RECURRENCE-ID` override is never emitted from the rule: the override *is* the
 * instance, and is emitted in its place. See [addRuleOccurrences] and [addOverriddenInstances].
 *
 * [onExpansionTruncated] is invoked with the master's [EventId] whenever the expander stops on a safety cap
 * (outcome other than [ExpansionOutcome.Completed]) so the caller can surface it (e.g. to Sentry); the
 * partial occurrences gathered so far are still returned.
 *
 * [onOrphanOverrideDropped] reports each override [addOverriddenInstances] rejected, so corrupt server
 * data surfaces instead of being silently hidden.
 */
internal suspend fun <T> List<EventWithOverrides<T>>.expandRecurrencesInWindow(
    access: ExpansionAccess<T>,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    limits: ExpansionLimits = ExpansionLimits(),
    onExpansionTruncated: (masterId: EventId, outcome: ExpansionOutcome) -> Unit = { _, _ -> },
    onOrphanOverrideDropped: (masterId: EventId, slot: RecurrenceKey) -> Unit = { _, _ -> },
): List<T> {
    val expanded = ArrayList<T>(size)
    val occurrences = ArrayList<Occurrence>()
    for ((event, overrides) in this) {
        currentCoroutineContext().ensureActive()
        val masterId = access.idOf(event)
        occurrences.clear()
        val masterTiming = access.timingOf(event)
        val hasRecurringExpansion = masterTiming.expandRecurrenceOccurrencesInWindow(
            masterId = masterId,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            timeZone = timeZone,
            target = occurrences,
            limits = limits,
            onExpansionTruncated = onExpansionTruncated,
        )
        if (!hasRecurringExpansion) {
            expanded += event
            continue
        }
        expanded.addRuleOccurrences(access, masterId, event, occurrences, overrides)
        expanded.addOverriddenInstances(
            access = access,
            masterId = masterId,
            masterTiming = masterTiming,
            overrides = overrides,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            timeZone = timeZone,
            onOrphanOverrideDropped = onOrphanOverrideDropped,
        )
    }
    return expanded
}

/**
 * Resolve exactly one displayed occurrence of this series.
 *
 * The same recurrence semantics as [expandRecurrencesInWindow] are applied:
 * - RRULE / RDATE occurrences are materialised from the master.
 * - EXDATE removes generated occurrences.
 * - RECURRENCE-ID overrides replace their theoretical slot.
 * - STATUS:CANCELLED overrides remove their occurrence.
 * - overrides outside the current series UNTIL are dropped.
 *
 * Returns null when the requested occurrence no longer belongs to the series.
 */
internal suspend fun EventWithOverrides<Event>.resolveOccurrence(
    occurrenceId: OccurrenceId.Recurrence,
    timeZone: TimeZone,
    limits: ExpansionLimits = ExpansionLimits(),
    onExpansionTruncated: (masterId: EventId, outcome: ExpansionOutcome) -> Unit,
    onOrphanOverrideDropped: (masterId: EventId, slot: RecurrenceKey) -> Unit,
): Event? {
    val masterId = master.masterEventId
    check(occurrenceId.masterId == masterId) {
        "Occurrence $occurrenceId does not belong to master $masterId"
    }

    // A stale OccurrenceId may still be held by the UI after the event has
    // stopped being recurring.
    if (!master.timing.hasRecurrenceSet()) return null
    val recurrenceKey = occurrenceId.recurrenceKey

    overridesByOccurrenceKey[recurrenceKey]?.let { override ->
        return override.takeIf {
            shouldIncludeOverride(
                masterId = masterId,
                isCancelled = it.status == EventStatus.CANCELLED,
                recurrenceKey = recurrenceKey,
                seriesEnd = { SeriesEndFilter.of(master = master.timing, timeZone = timeZone) },
                onOrphanOverrideDropped = onOrphanOverrideDropped,
            )
        }
    }

    return master.resolveRuleOccurrence(
        recurrenceKey = recurrenceKey,
        timeZone = timeZone,
        limits = limits,
        onExpansionTruncated = onExpansionTruncated,
    )
}

private suspend fun Event.resolveRuleOccurrence(
    recurrenceKey: RecurrenceKey,
    timeZone: TimeZone,
    limits: ExpansionLimits,
    onExpansionTruncated: (
        masterId: EventId,
        outcome: ExpansionOutcome,
    ) -> Unit,
): Event? {
    val localStart = recurrenceKey.toLocalStart(master = timing, defaultZone = timeZone) ?: return null
    val masterTiming = MasterTiming.of(master = timing, defaultZone = timeZone)

    val startInstant = when (recurrenceKey) {
        is Utc -> recurrenceKey.instant
        else -> masterTiming.resolvedStartInstant(localStart)
    }

    val occurrences = ArrayList<Occurrence>(1)

    timing.expandRecurrenceOccurrencesInWindow(
        masterId = masterEventId,
        rangeStart = startInstant,
        rangeEnd = startInstant + 1.seconds,
        timeZone = timeZone,
        target = occurrences,
        limits = limits,
        onExpansionTruncated = onExpansionTruncated,
    )

    val occurrence = occurrences.firstOrNull { it.key == recurrenceKey } ?: return null
    return copy(
        occurrenceId = OccurrenceId.Recurrence(masterEventId, occurrence.key),
        recurrenceMasterBounds = timing.bounds,
        content = content.copy(timing = timing.copy(bounds = occurrence.bounds)),
    )
}

/**
 * Add the occurrences [master]'s rule generated, skipping every slot one of [overrides] claims: the
 * override *is* that instance, and [addOverriddenInstances] adds it in its place.
 */
private suspend fun <T> MutableList<T>.addRuleOccurrences(
    access: ExpansionAccess<T>,
    masterId: EventId,
    master: T,
    occurrences: List<Occurrence>,
    overrides: Map<RecurrenceKey, T>,
) {
    for (occurrence in occurrences) {
        currentCoroutineContext().ensureActive()
        if (occurrence.key in overrides) continue
        this += access.occurrenceOf(master, OccurrenceId.Recurrence(masterId, occurrence.key), occurrence.bounds)
    }
}

/**
 * Add each of [overrides] at its own position rather than at the slot it replaces. Since that position
 * may have been moved, an override can fall outside `[rangeStart, rangeEnd[` — or inside it while the
 * rule generates nothing there — hence the overlap test rather than a plain add.
 *
 * A `STATUS:CANCELLED` override is dropped instead: [addRuleOccurrences] already left its slot empty,
 * so dropping it here is what leaves that single occurrence deleted, the iCalendar way of removing one.
 *
 * An override whose slot is no longer part of the series is dropped too, see [SeriesEndFilter].
 */
private suspend fun <T> MutableList<T>.addOverriddenInstances(
    access: ExpansionAccess<T>,
    masterId: EventId,
    masterTiming: EventTiming,
    overrides: Map<RecurrenceKey, T>,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    onOrphanOverrideDropped: (masterId: EventId, slot: RecurrenceKey) -> Unit,
) {
    if (overrides.isEmpty()) return
    val seriesEnd = SeriesEndFilter.of(masterTiming, timeZone)

    for ((slot, override) in overrides) {
        currentCoroutineContext().ensureActive()
        val shouldIncludeOverride = shouldIncludeOverride(
            masterId = masterId,
            isCancelled = access.isCancelled(override),
            recurrenceKey = slot,
            seriesEnd = { seriesEnd },
            onOrphanOverrideDropped = onOrphanOverrideDropped,
        )
        if (!shouldIncludeOverride) continue

        if (access.timingOf(override).overlaps(rangeStart, rangeEnd, timeZone)) this += override
    }
}

private fun shouldIncludeOverride(
    masterId: EventId,
    isCancelled: Boolean,
    recurrenceKey: RecurrenceKey,
    seriesEnd: () -> SeriesEndFilter?,
    onOrphanOverrideDropped: (masterId: EventId, slot: RecurrenceKey) -> Unit,
): Boolean {
    if (isCancelled) return false

    if (seriesEnd()?.isOrphan(recurrenceKey) == true) {
        onOrphanOverrideDropped(masterId, recurrenceKey)
        return false
    }

    return true
}

/** Same `[rangeStart, rangeEnd[` overlap rule as [buildOccurrenceAt], for an already-positioned instance. */
private fun EventTiming.overlaps(rangeStart: Instant, rangeEnd: Instant, timeZone: TimeZone): Boolean {
    return startInstant(timeZone) < rangeEnd && endInstant(timeZone) > rangeStart
}

/**
 * Expand this timing's RRULE into [target] for `[rangeStart, rangeEnd[` in [timeZone].
 *
 * [target] is caller-owned: callers must clear it before each expansion when reusing the same buffer.
 *
 * Returns `true` when this timing is recurring (`recurrenceRule != null` or `rDates` non-empty) and occurrences have been appended
 * into [target], `false` otherwise (non-recurring timing, [target] left untouched).
 */
internal suspend fun EventTiming.expandRecurrenceOccurrencesInWindow(
    masterId: EventId,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    target: MutableList<Occurrence>,
    limits: ExpansionLimits = ExpansionLimits(),
    onExpansionTruncated: (masterId: EventId, outcome: ExpansionOutcome) -> Unit = { _, _ -> },
): Boolean {
    if (!hasRecurrenceSet()) return false

    if (rDates.isEmpty() && exDates.isEmpty()) {
        val outcome = expandRRuleDirectlyInto(
            target = target,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            timeZone = timeZone,
            limits = limits,
        )
        if (outcome != Completed) onExpansionTruncated(masterId, outcome)
        return true
    }

    val masterTiming = MasterTiming.of(this, timeZone)
    val occurrencesByKey = LinkedHashMap<RecurrenceKey, Occurrence>()
    val outcome = expandRRuleOccurrencesInWindow(
        target = occurrencesByKey,
        rangeStart = rangeStart,
        rangeEnd = rangeEnd,
        timeZone = timeZone,
        limits = limits,
    )

    addMasterOccurrenceWhenRDateOnly(
        target = occurrencesByKey,
        masterTiming = masterTiming,
        rangeStart = rangeStart,
        rangeEnd = rangeEnd,
        timeZone = timeZone,
    )
    addRDateOccurrences(
        target = occurrencesByKey,
        masterTiming = masterTiming,
        rangeStart = rangeStart,
        rangeEnd = rangeEnd,
        timeZone = timeZone,
    )
    removeExDateOccurrences(target = occurrencesByKey)

    target += occurrencesByKey.values.sortedBy { it.bounds.startWallClock }
    if (outcome != Completed) onExpansionTruncated(masterId, outcome)
    return true
}

private suspend fun EventTiming.expandRRuleDirectlyInto(
    target: MutableList<Occurrence>,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    limits: ExpansionLimits,
): ExpansionOutcome {
    val rrule = recurrenceRule ?: return Completed
    return RecurrenceExpander.expandInto(
        target = target,
        master = this,
        rrule = rrule,
        inputStart = rangeStart,
        inputEnd = rangeEnd,
        defaultZone = timeZone,
        limits = limits,
    )
}

private suspend fun EventTiming.expandRRuleOccurrencesInWindow(
    target: MutableMap<RecurrenceKey, Occurrence>,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
    limits: ExpansionLimits,
): ExpansionOutcome {
    val rrule = recurrenceRule ?: return Completed
    val generatedByRRule = ArrayList<Occurrence>()
    val outcome = RecurrenceExpander.expandInto(
        target = generatedByRRule,
        master = this,
        rrule = rrule,
        inputStart = rangeStart,
        inputEnd = rangeEnd,
        defaultZone = timeZone,
        limits = limits,
    )
    generatedByRRule.forEach { occurrence -> target[occurrence.key] = occurrence }
    return outcome
}

private fun EventTiming.addMasterOccurrenceWhenRDateOnly(
    target: MutableMap<RecurrenceKey, Occurrence>,
    masterTiming: MasterTiming,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
) {
    if (recurrenceRule != null) return
    buildOccurrenceAt(
        key = recurrenceKeyAt(bounds.startWallClock, startInstant(timeZone)),
        masterTiming = masterTiming,
        defaultZone = timeZone,
        rangeStart = rangeStart,
        rangeEnd = rangeEnd,
    )?.let { target[it.key] = it }
}

private fun EventTiming.addRDateOccurrences(
    target: MutableMap<RecurrenceKey, Occurrence>,
    masterTiming: MasterTiming,
    rangeStart: Instant,
    rangeEnd: Instant,
    timeZone: TimeZone,
) {
    rDates.forEach { dateValue ->
        val key = dateValue.toRecurrenceKey(this) ?: return@forEach
        buildOccurrenceAt(
            key = key,
            masterTiming = masterTiming,
            defaultZone = timeZone,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
        )?.let { target[key] = it }
    }
}

private fun EventTiming.removeExDateOccurrences(target: MutableMap<RecurrenceKey, Occurrence>) {
    exDates.forEach { dateValue ->
        // Mapper-side validation keeps EXDATE value forms aligned with DTSTART. If a future change
        // breaks that invariant, `toRecurrenceKey` returns null and we keep this explicit no-op path.
        val key = dateValue.toRecurrenceKey(this) ?: return@forEach
        target.remove(key)
    }
}

internal fun EventTiming.buildOccurrenceAt(
    key: RecurrenceKey,
    masterTiming: MasterTiming,
    defaultZone: TimeZone,
    rangeStart: Instant,
    rangeEnd: Instant,
): Occurrence? {
    val localStart = key.toLocalStart(this@buildOccurrenceAt, defaultZone) ?: return null
    val instantStart = when (key) {
        is Utc -> key.instant
        else -> masterTiming.resolvedStartInstant(localStart)
    }
    if (!masterTiming.existsAt(localStart, instantStart)) return null

    val (localEnd, instantEnd) = masterTiming.occurrenceEnd(localStart, instantStart)
    if (instantStart >= rangeEnd || instantEnd <= rangeStart) return null

    return Occurrence(key = key, bounds = bounds.movedTo(localStart, localEnd))
}

/**
 * The occurrence this `RDATE`/`EXDATE` value designates on [master], or `null` when its form can't
 * designate one. Shared with the write path so an edit re-emits a value that still matches.
 *
 * The value only carries *where* the occurrence starts; which key form identifies it is the master's
 * business, hence the delegation to [recurrenceKeyAt].
 */
internal fun IcalDateValue.toRecurrenceKey(master: EventTiming): RecurrenceKey? {
    val bounds = master.bounds
    val (localStart, instantStart) = when (this) {
        // A bare DATE designates the occurrence falling on that day, which starts at the master's time.
        is IcalDateValue.AllDay -> {
            val local = LocalDateTime(date, bounds.startWallClock.time)
            local to local.toInstant(bounds.startZoneOr(TimeZone.UTC))
        }
        // Only a DATE can designate an occurrence of an all-day master.
        is IcalDateValue.Floating -> when (bounds) {
            is EventBounds.Floating -> localDateTime to localDateTime.toInstant(TimeZone.UTC)
            is EventBounds.AllDay, is EventBounds.Zoned -> return null
        }
        is IcalDateValue.Zoned -> when (bounds) {
            is EventBounds.Zoned -> instant.toLocalDateTime(bounds.start.timeZone) to instant
            is EventBounds.Unanchored -> return null
        }
    }
    return master.recurrenceKeyAt(localStart, instantStart)
}

internal fun RecurrenceKey.toLocalStart(master: EventTiming, defaultZone: TimeZone): LocalDateTime? = when (this) {
    is AllDay -> LocalDateTime(date, master.bounds.startWallClock.time)
    is Floating -> localDateTime
    is Zoned -> if (master.bounds is EventBounds.Zoned) localDateTime else null
    is Utc -> instant.toLocalDateTime(master.bounds.startZoneOr(defaultZone))
}

/**
 * The `EXDATE`/`RDATE` value designating this occurrence of [master], the reverse of [toRecurrenceKey].
 *
 * The value takes the form of the master's `DTSTART` whatever form the key carries, since that is the
 * only form [toRecurrenceKey] reads back — writing the key's own form would exclude nothing.
 * `null` when the key designates no occurrence of [master].
 */
internal fun RecurrenceKey.toIcalDateValue(master: EventTiming): IcalDateValue? =
    toLocalStart(master, defaultZone = TimeZone.UTC)?.toIcalDateValue(master)

/**
 * The `EXDATE`/`RDATE` value this calendar-face slot takes in [master]'s own `DTSTART` form.
 *
 * Splitting a series resolves a value against the master it comes from and re-encodes it here against
 * the one it lands on, so an exception goes on designating the same slot when the two differ in form.
 */
internal fun LocalDateTime.toIcalDateValue(master: EventTiming): IcalDateValue = when (val bounds = master.bounds) {
    is EventBounds.AllDay -> IcalDateValue.AllDay(date)
    is EventBounds.Floating -> IcalDateValue.Floating(this)
    is EventBounds.Zoned -> bounds.start.timeZone.let { zone -> IcalDateValue.Zoned(toInstant(zone), zone.id) }
}
