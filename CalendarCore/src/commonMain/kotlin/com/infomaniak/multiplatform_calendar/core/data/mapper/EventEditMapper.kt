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
package com.infomaniak.multiplatform_calendar.core.data.mapper

import com.infomaniak.multiplatform_calendar.core.data.local.entity.AlarmEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AttendeeEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventOverrideEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.OrganizerEntity
import com.infomaniak.multiplatform_calendar.core.data.remote.model.toRgbHex
import com.infomaniak.multiplatform_calendar.core.domain.model.event.AlarmListEdit
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Classification
import com.infomaniak.multiplatform_calendar.core.domain.model.event.DateListEdit
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.event.exclusiveEnd
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventEditData
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Location
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ZonedWallClock
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.IcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleSerializer
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil.DateOnly
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil.DateTimeUtc
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil.Floating
import com.infomaniak.multiplatform_calendar.core.domain.model.event.startWallClock
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toIcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toLocalStart
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toRecurrenceKey
import com.infomaniak.multiplatform_calendar.core.extensions.withMarkedBlocksFrom
import com.infomaniak.multiplatform_calendar.core.extensions.withMeetRoomBlock
import com.infomaniak.multiplatform_calendar.core.extensions.toICalDate
import com.infomaniak.multiplatform_calendar.core.extensions.toICalLocalDateTime
import com.infomaniak.multiplatform_calendar.core.extensions.toICalUtcDateTime
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteClassificationChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteColorChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDateListChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDateListLine
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteOccurrenceSlot
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteOverrideRemoval
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange.Cleared
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange.Set
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange.Unchanged
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceId
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteVTimeZone
import com.infomaniak.multiplatform_core.timezones.timeZoneOf
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZone.Companion.UTC
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atTime
import kotlinx.datetime.format
import kotlinx.datetime.offsetIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * [exDates]/[rDates]/[droppedOverrides] stay out of [EventEditData] on purpose — only occurrence-level
 * operations touch a series' recurrence set, so a plain edit leaves it alone (see [DateListEdit]).
 *
 * [droppedOverrides] travels with the patch rather than in a call of its own so a series is never
 * left, between two requests, with overrides its rule no longer generates.
 *
 * [previousAttendees] and [previousOrganizer] are the seed's when a resource is built from one.
 */
internal fun EventEditData.toRemoteEdit(
    stamp: String,
    previous: EventEntity?,
    exDates: DateListEdit = DateListEdit.Preserve,
    rDates: DateListEdit = DateListEdit.Preserve,
    droppedOverrides: List<RecurrenceKey> = emptyList(),
    knownOverrides: List<EventOverrideEntity> = emptyList(),
    previousDescription: String? = previous?.content?.description,
    previousMeetRoomUrl: String? = previous?.content?.meetRoomUrl,
    previousLocation: String? = previous?.content?.location,
    previousAttendees: List<AttendeeEntity> = previous?.content?.attendees.orEmpty(),
    previousOrganizer: OrganizerEntity? = previous?.content?.organizer,
    previousClassification: Classification = previous?.content?.classification ?: Classification.Public,
    alarmOrigin: List<AlarmEntity> = previous?.content?.alarms.orEmpty(),
): RemoteEventEdit {
    val dtStart = timing.bounds.icalStart()
    val dtEnd = timing.bounds.icalEnd()
    return RemoteEventEdit(
        summary = title.ifBlank { null },
        dtStart = dtStart.value,
        dtStartTzid = dtStart.tzid,
        dtEnd = dtEnd.value,
        dtEndTzid = dtEnd.tzid,
        allDay = timing.isAllDay,
        location = location.toIcalLocation(previousLocation),
        description = description.withMarkedBlocksFrom(previousDescription.withMeetRoomBlock(previousMeetRoomUrl, meetRoom)),
        transp = timeBlocking?.toIcalString(),
        meetRoomUrl = meetRoom?.url,
        bookableUuid = (location as? Location.BookableRoom)?.uuid?.value,
        timeZones = timing.bounds.vTimeZones(),
        colorChange = resolveColorChange(previous?.content?.colorArgb),
        classificationChange = resolveClassificationChange(previousClassification),
        recurrenceChange = resolveRecurrenceChange(previous?.rrule),
        exDateChange = timing.resolveDateListChange(exDates, previous, previous?.exDates),
        rDateChange = timing.resolveDateListChange(rDates, previous, previous?.rDates),
        overrideRemoval = droppedOverrides.toOverrideRemoval(timing, knownOverrides),
        alarms = when (val alarmEdit = alarms) {
            AlarmListEdit.Preserve -> null
            is AlarmListEdit.Replace -> resolveAlarmEdits(
                alarms = alarmEdit.alarms,
                previous = previous?.content?.alarms.orEmpty(),
                eventTitle = title,
                origin = alarmOrigin,
            )
        },
        attendeesChange = resolveAttendeesChange(previousAttendees),
        organizerChange = resolveOrganizerChange(previousOrganizer),
        stamp = stamp,
    )
}

/**
 * The edit redefining a single instance, as one override VEVENT.
 *
 * An override carries no recurrence set of its own (RFC 5545 §3.8.5): the rule and its `EXDATE`/`RDATE`
 * belong to the master, so every recurrence-shaped change is pinned to `Unchanged` here.
 *
 * [previousColorArgb], [previousAlarms], [previousAttendees], [previousOrganizer] and [previousClassification]
 * are what the instance already shows — the override's own when one exists, its master's when this edit is
 * what detaches it — so an untouched field stays untouched in the resource instead of being rewritten.
 */
internal fun EventEditData.toOverrideEdit(
    stamp: String,
    previousColorArgb: Int?,
    previousDescription: String?,
    previousMeetRoomUrl: String?,
    previousLocation: String?,
    previousAlarms: List<AlarmEntity>,
    previousAttendees: List<AttendeeEntity>,
    previousOrganizer: OrganizerEntity?,
    previousClassification: Classification,
    alarmOrigin: List<AlarmEntity> = previousAlarms,
): RemoteEventEdit {
    val dtStart = timing.bounds.icalStart()
    val dtEnd = timing.bounds.icalEnd()
    return RemoteEventEdit(
        summary = title.ifBlank { null },
        dtStart = dtStart.value,
        dtStartTzid = dtStart.tzid,
        dtEnd = dtEnd.value,
        dtEndTzid = dtEnd.tzid,
        allDay = timing.isAllDay,
        location = location.toIcalLocation(previousLocation),
        description = description.withMarkedBlocksFrom(previousDescription.withMeetRoomBlock(previousMeetRoomUrl, meetRoom)),
        transp = timeBlocking?.toIcalString(),
        meetRoomUrl = meetRoom?.url,
        bookableUuid = (location as? Location.BookableRoom)?.uuid?.value,
        timeZones = timing.bounds.vTimeZones(),
        colorChange = resolveColorChange(previousColorArgb),
        classificationChange = resolveClassificationChange(previousClassification),
        recurrenceChange = Unchanged,
        exDateChange = RemoteDateListChange.Unchanged,
        rDateChange = RemoteDateListChange.Unchanged,
        overrideRemoval = RemoteOverrideRemoval.Unchanged,
        alarms = when (val alarmEdit = alarms) {
            AlarmListEdit.Preserve -> null
            is AlarmListEdit.Replace -> resolveAlarmEdits(
                alarms = alarmEdit.alarms,
                previous = previousAlarms,
                eventTitle = title,
                origin = alarmOrigin,
            )
        },
        attendeesChange = resolveAttendeesChange(previousAttendees),
        organizerChange = resolveOrganizerChange(previousOrganizer),
        stamp = stamp,
    )
}

/** A room leaves the `LOCATION` text as it is: the server writes it when the room is booked. */
private fun Location?.toIcalLocation(previousLocation: String?): String? {
    val text = when (this) {
        is Location.Place -> text
        is Location.BookableRoom -> previousLocation
        null -> null
    }
    return text?.ifBlank { null }
}

/** The bounds of this timing, in the forms [RemoteEventEdit] describes. */
internal fun EventTiming.toOccurrenceSlot(): RemoteOccurrenceSlot {
    val dtStart = bounds.icalStart()
    val dtEnd = bounds.icalEnd()
    return RemoteOccurrenceSlot(
        dtStart = dtStart.value,
        dtStartTzid = dtStart.tzid,
        dtEnd = dtEnd.value,
        dtEndTzid = dtEnd.tzid,
        allDay = isAllDay,
    )
}

/**
 * The overrides to drop, addressed the way the resource names them: a recorded override lends its own
 * `RECURRENCE-ID`, and a key claimed by none falls back on [toRemoteRecurrenceId]'s master form. A key
 * designating no occurrence of the master is left out: it can match no override either.
 */
private fun List<RecurrenceKey>.toOverrideRemoval(
    timing: EventTiming,
    knownOverrides: List<EventOverrideEntity>,
): RemoteOverrideRemoval {
    if (isEmpty()) return RemoteOverrideRemoval.Unchanged

    val recordedByKey = knownOverrides.associateBy(EventOverrideEntity::recurrenceKey)
    return RemoteOverrideRemoval.Instances(
        mapNotNull { key -> recordedByKey[key]?.toRemoteRecurrenceId(timing) ?: key.toRemoteRecurrenceId(timing) },
    )
}

/** The `RECURRENCE-ID` this override carries in its resource, kept verbatim (see [EventOverrideEntity]). */
internal fun EventOverrideEntity.toRemoteRecurrenceId(master: EventTiming) = RemoteRecurrenceId(
    tzid = recurrenceIdTzid,
    isDateOnly = master.isAllDay,
    value = recurrenceIdValue,
)

private fun EventEditData.resolveColorChange(previousColorArgb: Int?): RemoteColorChange = when {
    eventColor?.argb == previousColorArgb -> RemoteColorChange.Unchanged
    eventColor == null -> RemoteColorChange.Cleared
    else -> RemoteColorChange.Set(hex = eventColor.argb.toRgbHex())
}

/**
 * Tri-state like [resolveColorChange]: an unchanged classification leaves `CLASS` as stored, so a value it
 * folds into [Classification.Private] (`CONFIDENTIAL`, an `X-` token) is not rewritten.
 */
private fun EventEditData.resolveClassificationChange(previous: Classification): RemoteClassificationChange =
    when (classification) {
        previous -> RemoteClassificationChange.Unchanged
        Classification.Public -> RemoteClassificationChange.Cleared
        Classification.Private -> RemoteClassificationChange.Set(value = Classification.Private.icalValue)
    }

/**
 * Tri-state mirror of [resolveColorChange], with the rule's `UNTIL` first coerced to the value type
 * this edit's `DTSTART` requires (RFC 5545 §3.3.10) — otherwise toggling e.g. all-day would emit an
 * `RRULE` that [resolveRecurrence] rejects on reparse. Coercing before the equality check also lets a
 * type-only change re-emit the rule instead of being masked as [RemoteRecurrenceChange.Unchanged].
 */
private fun EventEditData.resolveRecurrenceChange(previousRule: RecurrenceRule?): RemoteRecurrenceChange {
    return when (val rule = timing.recurrenceRuleWithMatchingUntil()) {
        previousRule -> Unchanged
        null -> Cleared
        else -> Set(value = RecurrenceRuleSerializer.serialize(rule))
    }
}

/**
 * This timing's [recurrenceRule][EventTiming.recurrenceRule] (or `null`) with its `UNTIL` coerced to the
 * value type this timing's `DTSTART` requires (RFC 5545 §3.3.10): all-day → `DATE`, floating → local
 * `DATE-TIME`, otherwise UTC `DATE-TIME`. The calendar-face value is reinterpreted across forms (zone-free,
 * deterministic) rather than converted across zones.
 */
internal fun EventTiming.recurrenceRuleWithMatchingUntil(): RecurrenceRule? {
    val rule = recurrenceRule ?: return null
    val current = rule.until ?: return rule
    val normalized = when (bounds) {
        is EventBounds.AllDay -> DateOnly(current.calendarDate())
        is EventBounds.Floating -> Floating(current.calendarDateTime())
        is EventBounds.Zoned -> DateTimeUtc(current.calendarDateTime().toInstant(UTC))
    }
    return if (normalized == current) rule else rule.copy(until = normalized)
}

private fun RecurrenceUntil.calendarDate(): LocalDate = when (this) {
    is DateOnly -> date
    is Floating -> dateTime.date
    is DateTimeUtc -> instant.toLocalDateTime(UTC).date
}

private fun RecurrenceUntil.calendarDateTime(): LocalDateTime = when (this) {
    is DateOnly -> date.atTime(0, 0)
    is Floating -> dateTime
    is DateTimeUtc -> instant.toLocalDateTime(UTC)
}

/**
 * Tri-state `EXDATE`/`RDATE` change. [DateListEdit.Set] values are first coerced to the value type this
 * edit's `DTSTART` requires (see [coercedToDtStartForm]) — [resolveRecurrence] rejects a mismatched form
 * on reparse, and coercing before the equality check lets a type-only change re-emit instead of being
 * masked as [RemoteDateListChange.Unchanged].
 *
 * All values then share one form and one zone, so a single line is enough (RFC 5545 §3.2.19).
 */
private fun EventTiming.resolveDateListChange(
    edit: DateListEdit,
    previous: EventEntity?,
    previousValues: List<IcalDateValue>?,
): RemoteDateListChange {
    val values = when (edit) {
        DateListEdit.Preserve -> return RemoteDateListChange.Unchanged
        DateListEdit.Clear -> emptyList()
        is DateListEdit.Set -> edit.values
    }
    // The values designate occurrences of the master as it stands *before* this edit.
    val reference = previous?.content?.timing?.toDomain() ?: this
    val coerced = values.mapNotNull { it.coercedToDtStartForm(reference, target = this) }
    return when {
        coerced == previousValues.orEmpty() -> RemoteDateListChange.Unchanged
        coerced.isEmpty() -> RemoteDateListChange.Cleared
        else -> RemoteDateListChange.Set(
            lines = listOf(
                RemoteDateListLine(
                    tzid = bounds.icalStart().tzid,
                    isDateOnly = isAllDay,
                    values = coerced.map { bounds.icalStartAt(it.calendarDateTime()).value },
                ),
            ),
        )
    }
}

/**
 * This value re-expressed in the form [target]'s `DTSTART` requires, still
 * designating the occurrence it designated on [reference] (the master as stored before this edit).
 *
 * A value only excludes — or adds — an occurrence when it equals that occurrence's start, so the
 * emitted form has to preserve the wall-clock [reference] resolved it to. Reading the value on its own
 * instead would silently move it: a date-only value would land on midnight rather than the master's
 * time of day, and a value carrying a foreign `TZID` would be reinterpreted in the master's zone.
 *
 * Returns `null` when the value designates nothing on [reference] — the expander ignores it too.
 */
private fun IcalDateValue.coercedToDtStartForm(reference: EventTiming, target: EventTiming): IcalDateValue? =
    toRecurrenceKey(reference)?.toLocalStart(reference, defaultZone = UTC)?.toIcalDateValue(target)

private fun IcalDateValue.calendarDateTime(): LocalDateTime = when (this) {
    is IcalDateValue.AllDay -> date.atTime(0, 0)
    is IcalDateValue.Floating -> localDateTime
    is IcalDateValue.Zoned -> instant.toLocalDateTime(timeZoneOf(timeZoneId))
}

/**
 * The `RECURRENCE-ID` designating this occurrence of [master].
 *
 * RFC 5545 §3.8.4.4 ties the value type to the master's `DTSTART`, so the key is re-expressed in that
 * form rather than in its own: the server pairs an override with the instance it replaces on that
 * exact value, and a mismatched form would detach it into a second, orphan instance.
 *
 * Only a *fallback*, for an instance no override claims yet: the zone stays free, so an existing
 * override must be addressed with [EventOverrideEntity.recurrenceIdValue], the very text it carries.
 *
 * Returns `null` when the key designates no occurrence of [master] — a zoned key against a floating
 * master, say — since there would be nothing to override.
 */
internal fun RecurrenceKey.toRemoteRecurrenceId(master: EventTiming): RemoteRecurrenceId? =
    toLocalStart(master, defaultZone = UTC)?.toRemoteRecurrenceId(master)

/**
 * The `RECURRENCE-ID` this calendar-face slot takes in [master]'s own `DTSTART` form.
 *
 * Splitting a series resolves an override's slot against the master it comes from and re-encodes it
 * here against the one it lands on, so it goes on designating the same instance when the two differ
 * in form — a zoned override moving onto a floating tail, say.
 */
internal fun LocalDateTime.toRemoteRecurrenceId(master: EventTiming): RemoteRecurrenceId {
    val ical = master.bounds.icalStartAt(this)
    return RemoteRecurrenceId(tzid = ical.tzid, isDateOnly = master.isAllDay, value = ical.value)
}

/** An RFC 5545 `DATE` / `DATE-TIME` value, with the `TZID` parameter to emit alongside it, if any. */
private data class IcalValue(val value: String, val tzid: String? = null)

private fun EventBounds.icalStart(): IcalValue = icalStartAt(startWallClock)

private fun EventBounds.icalEnd(): IcalValue = when (this) {
    is EventBounds.AllDay -> IcalValue(exclusiveEnd.toICalDate())
    is EventBounds.Floating -> IcalValue(end.toICalLocalDateTime())
    is EventBounds.Zoned -> end.toIcal()
}

/** The calendar-face [wallClock] in the form of these bounds' `DTSTART`. */
private fun EventBounds.icalStartAt(wallClock: LocalDateTime): IcalValue = when (this) {
    is EventBounds.AllDay -> IcalValue(wallClock.date.toICalDate())
    is EventBounds.Floating -> IcalValue(wallClock.toICalLocalDateTime())
    is EventBounds.Zoned -> ZonedWallClock(wallClock, start.timeZone).toIcal()
}

/** FORM #2 (`...Z` suffix) in UTC, FORM #3 (local value + `TZID`) in any other zone. */
private fun ZonedWallClock.toIcal(): IcalValue = when (timeZone) {
    UTC -> IcalValue(instant.toICalUtcDateTime())
    else -> IcalValue(wallClock.toICalLocalDateTime(), tzid = timeZone.id)
}

/**
 * `VTIMEZONE` definitions to embed so the emitted iCalendar references self-contained zones
 * (RFC 5545 §3.6.5). Only a `TZID` (FORM #3) needs one: all-day, floating and UTC bounds need none.
 *
 * `DTSTART` and `DTEND` can reference different `TZID`s (RFC 5545 §3.8.2.2), so both zones are
 * emitted when distinct. Each offset is sampled at its own wall-clock — a single-offset
 * approximation that resolves this event's wall-clocks correctly everywhere (see [RemoteVTimeZone]).
 */
private fun EventBounds.vTimeZones(): List<RemoteVTimeZone> = when (this) {
    is EventBounds.Unanchored -> emptyList()
    is EventBounds.Zoned -> listOfNotNull(start.vTimeZone(), end.vTimeZone()).distinctBy(RemoteVTimeZone::tzid)
}

private fun ZonedWallClock.vTimeZone(): RemoteVTimeZone? =
    timeZone.takeUnless { it == UTC }?.let { RemoteVTimeZone(tzid = it.id, offset = it.icalOffsetAt(wallClock)) }

/**
 * Format the UTC offset valid at [local] in this zone as an RFC 5545 `TZOFFSETTO` value (e.g. "+0200").
 *
 * Uses [UtcOffset.Formats.FOUR_DIGITS] (always `±HHMM`, never `Z`, sub-minute LMT offsets
 * truncated) which matches RFC 5545 §3.3.14 `utc-offset = ("+" / "-") time-hour time-minute`.
 */
private fun TimeZone.icalOffsetAt(local: LocalDateTime): String =
    local.toInstant(this).offsetIn(this).format(UtcOffset.Formats.FOUR_DIGITS)
