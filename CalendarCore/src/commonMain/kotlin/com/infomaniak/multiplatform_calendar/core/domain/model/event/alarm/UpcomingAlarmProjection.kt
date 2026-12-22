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
package com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm

import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventSummary
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.endWallClock
import com.infomaniak.multiplatform_calendar.core.domain.model.event.startWallClock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * The alarms of these events going off in `[from, until]`, soonest first, capped at [limit].
 *
 * Only the [actions] asked for are projected. Since an action is part of what tells two alarms apart
 * (see [alarmKey]), filtering one out never shifts the identity of the ones kept.
 *
 * The two kinds of trigger come from two lists: a **relative** one fires per occurrence, so it is read
 * from [occurrences], while an **absolute** one names a fixed instant that RFC 5545 §3.8.6.3 fires once
 * for the whole series, so it is read from [storedRows] — the masters and overrides as stored — and
 * rings whether or not an occurrence stands in the window. A non-recurring event is in both lists, but
 * each trigger is read from one only.
 */
internal fun upcomingAlarms(
    occurrences: List<EventSummaryWithAlarms>,
    storedRows: List<EventSummaryWithAlarms>,
    from: Instant,
    until: Instant,
    limit: Int,
    actions: Set<AlarmAction>,
    defaultZone: TimeZone,
): List<UpcomingAlarm> {
    val projected = ArrayList<UpcomingAlarm>()
    occurrences.projectInto(projected, from, until, actions, defaultZone) { it is AlarmTrigger.Relative }
    storedRows.projectInto(projected, from, until, actions, defaultZone) { it is AlarmTrigger.Absolute }

    return projected
        // Collapses the copies an absolute trigger cloned onto the overrides of its series, see [alarmKey].
        .distinctBy(UpcomingAlarm::id)
        .sortedBy(UpcomingAlarm::firesAt)
        .take(limit)
}

private fun List<EventSummaryWithAlarms>.projectInto(
    projected: MutableList<UpcomingAlarm>,
    from: Instant,
    until: Instant,
    actions: Set<AlarmAction>,
    defaultZone: TimeZone,
    triggers: (AlarmTrigger) -> Boolean,
) {
    for ((event, alarms) in this) {
        // Ordinals count within one event, per key, so that reordering an event's alarm list permutes
        // the ordinals of alarms already indistinguishable instead of renaming unrelated ones.
        // Filtering first is safe: alarms sharing a key fire at the very same instant, so no window and
        // no set of actions can ever keep one of a group and drop another.
        val ordinals = HashMap<String, Int>()
        for (alarm in alarms) {
            if (!triggers(alarm.trigger) || alarm.action !in actions) continue
            val firesAt = alarm.firesAt(event.timing, defaultZone)
            if (firesAt < from || firesAt > until) continue

            val key = alarm.alarmKey(event, firesAt)
            val ordinal = ordinals.getOrElse(key) { 0 }
            ordinals[key] = ordinal + 1

            projected += UpcomingAlarm(
                id = UpcomingAlarmId("$key|$ordinal"),
                firesAt = firesAt,
                alarm = alarm,
                event = event,
            )
        }
    }
}

/**
 * The widest gap between two UTC offsets, from UTC−12 to UTC+14, hence the most the elapsed time of an
 * all-day alarm can stray from its wall-clock offset, whatever the zone's rules.
 */
internal val MAX_UTC_OFFSET_SPAN = 26.hours

/**
 * When this alarm goes off, for an event happening at [timing].
 *
 * An all-day event's relative trigger is counted on the wall-clock, so that `-PT15H` rings at 9:00 the
 * day before even across a clock change.
 */
private fun EventAlarm.firesAt(timing: EventTiming, defaultZone: TimeZone): Instant = when (val trigger = trigger) {
    is AlarmTrigger.Absolute -> trigger.instant
    is AlarmTrigger.Relative -> when (val bounds = timing.bounds) {
        is EventBounds.AllDay -> trigger.wallClockFrom(bounds).toInstant(defaultZone)
        else -> timing.startInstant(defaultZone) + trigger.offsetFromStart(timing, defaultZone)
    }
}

private fun AlarmTrigger.Relative.wallClockFrom(bounds: EventBounds.AllDay): LocalDateTime {
    val anchor = when (relatedTo) {
        TriggerRelation.Start -> bounds.startWallClock
        TriggerRelation.End -> bounds.endWallClock
    }
    return (anchor.toInstant(TimeZone.UTC) + offset).toLocalDateTime(TimeZone.UTC)
}

/**
 * How long after the start of [timing] this trigger goes off. A `RELATED=END` one is counted from the
 * start too, by adding the event's duration, so that one anchor answers for both forms — as
 * `AlarmBoundsEntity` records per row. An all-day event's is counted on the wall-clock, which the elapsed
 * time strays from by up to [MAX_UTC_OFFSET_SPAN], see [firesAt].
 */
internal fun AlarmTrigger.Relative.offsetFromStart(timing: EventTiming, defaultZone: TimeZone): Duration {
    val bounds = timing.bounds
    if (bounds is EventBounds.AllDay) {
        return wallClockFrom(bounds).toInstant(TimeZone.UTC) - bounds.startWallClock.toInstant(TimeZone.UTC)
    }
    return when (relatedTo) {
        TriggerRelation.Start -> offset
        TriggerRelation.End -> (timing.endInstant(defaultZone) - timing.startInstant(defaultZone)) + offset
    }
}

/**
 * What tells this firing apart from the others: where it belongs, when it goes off, and which alarm
 * of that event set it off.
 *
 * An absolute trigger names one fixed point in time, which RFC 5545 §3.8.6.3 fires once for the whole
 * series: keying it on the series is what collapses the copies it was cloned onto the overrides of that
 * series into a single firing.
 */
private fun EventAlarm.alarmKey(event: EventSummary, firesAt: Instant): String {
    val scope = when (trigger) {
        is AlarmTrigger.Absolute -> event.occurrenceId.masterId.url
        is AlarmTrigger.Relative -> event.occurrenceId.value
    }
    return "$scope|$firesAt|${(id as? AlarmId.Uid)?.value ?: alarmFiringKey(action, trigger)}"
}
