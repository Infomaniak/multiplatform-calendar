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

import com.infomaniak.multiplatform_calendar.core.data.exception.CaldavParsingException
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AbsenceEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventAttachmentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventContentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.data.mapper.timezone.resolveTimeZone
import com.infomaniak.multiplatform_calendar.core.data.remote.model.parseCss3ColorName
import com.infomaniak.multiplatform_calendar.core.data.remote.model.parseHexColor
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Classification
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventStatus
import com.infomaniak.multiplatform_calendar.core.domain.model.event.TimeBlocking
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.IcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.hasRecurrenceSet
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleFailureReason.MalformedGrammar
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleFailureReason.RdatePeriodUnsupported
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleFailureReason.RecurrenceDateTypeMismatch
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleFailureReason.UntilTypeMismatch
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleParseResult.Failed
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleParseResult.Supported
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRuleParser
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil.DateOnly
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil.DateTimeUtc
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil.Floating
import com.infomaniak.multiplatform_calendar.core.extensions.isICalDateOnly
import com.infomaniak.multiplatform_calendar.core.extensions.parseICalDateTime
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventContent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventAttachment
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcalDateValue
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcalDateValueType
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteScheduledAbsence
import com.infomaniak.multiplatform_core.crashreport.CrashReport
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

@Throws(CaldavParsingException::class)
context(_: CrashReport)
internal fun RemoteDavEvent.toEntity(
    calendarId: CalendarId,
    recurrence: ResolvedRecurrence = ResolvedRecurrence(),
): EventEntity {
    val contentEntity = content.toContentEntity(url)
    return EventEntity(
        id = EventId(url),
        calendarId = calendarId,
        uid = uid,
        content = contentEntity,
        rrule = recurrence.rule,
        rDates = recurrence.rDates,
        exDates = recurrence.exDates,
        hasRecurrence = recurrence.hasRecurrence,
        recurrenceBounds = toRecurrenceBoundsEntity(
            timing = contentEntity.timing,
            recurrenceRule = recurrence.rule,
            rDates = recurrence.rDates,
        ),
        etag = etag,
    )
}

internal fun RemoteScheduledAbsence.toEntity(eventId: EventId) = AbsenceEntity(
    eventId = eventId,
    absenceId = id,
    statusEmoji = statusEmoji,
    statusText = statusText,
    autoReplyContent = autoReplyContent,
    autoDeclineInvitation = autoDeclineInvitation,
)

/** The VEVENT body, mapped identically for a master and for a `RECURRENCE-ID` override. */
@Throws(CaldavParsingException::class)
context(_: CrashReport)
internal fun RemoteDavEventContent.toContentEntity(url: String) = EventContentEntity(
    summary = summary ?: "",
    description = description,
    location = location,
    timing = toTimingEntity(url),
    created = parseICalDateTime(created),
    lastModified = parseICalDateTime(lastModified),
    dtStamp = parseICalDateTime(dtstamp),
    status = EventStatus.fromIcalString(status),
    timeBlocking = TimeBlocking.fromIcalString(transp),
    classification = Classification.fromIcalString(classification),
    priority = priority?.toIntOrNull(),
    sequence = sequence?.toIntOrNull(),
    categories = parseICalCategories(categories),
    attendees = attendees.map { it.toEntity() },
    organizer = organizer?.toEntity(),
    alarms = alarms.map { it.toEntity() },
    meetRoomUrl = meetRoomUrl,
    bookableUuid = bookableUuid,
    attachments = infomaniakAttach.map(RemoteEventAttachment::toEntity),
    colorArgb = resolveColorArgb(),
    colorIcalName = colorIcalName,
)

private fun RemoteEventAttachment.toEntity() = EventAttachmentEntity(
    url = url,
    filename = filename,
    mimetype = mimetype,
)

internal data class ResolvedRecurrence(
    val rule: RecurrenceRule? = null,
    val rDates: List<IcalDateValue> = emptyList(),
    val exDates: List<IcalDateValue> = emptyList(),
) {
    val hasRecurrence: Boolean get() = hasRecurrenceSet(rule, rDates)
}

/** Resolve the wire's color into a single ARGB: Apple hex wins over the RFC 7986 CSS3 name. */
private fun RemoteDavEventContent.resolveColorArgb(): Int? {
    return parseHexColor(colorHex) ?: parseCss3ColorName(colorIcalName)
}

/**
 * Parse the wire's `RRULE` into a typed [RecurrenceRule], `null` when there is none, or throw
 * [RecurrenceDroppedException] when a present rule must be dropped (so the sync boundary can log it).
 * Rejects a rule whose `UNTIL` value form disagrees with `DTSTART` (RFC 5545 §3.3.10).
 */
@Throws(RecurrenceDroppedException::class)
internal fun RemoteDavEvent.resolveRecurrence(): RecurrenceRule? {
    val raw = rrule ?: return null
    return when (val result = RecurrenceRuleParser.parse(raw)) {
        is Supported -> {
            val until = result.rule.until
            if (until != null && !until.matchesDtStartForm(content.dtStartForm())) {
                throw RecurrenceDroppedException(UntilTypeMismatch.name)
            }
            result.rule
        }
        is Failed -> throw RecurrenceDroppedException(result.reason.name)
    }
}

@Throws(RecurrenceDroppedException::class)
context(_: CrashReport)
internal fun RemoteDavEvent.resolveRecurrenceSet(): ResolvedRecurrence = ResolvedRecurrence(
    rule = resolveRecurrence(),
    rDates = resolveRDates(),
    exDates = resolveExDates(),
)

@Throws(RecurrenceDroppedException::class)
context(_: CrashReport)
internal fun RemoteDavEvent.resolveRDates(values: List<RemoteIcalDateValue> = rDates): List<IcalDateValue> =
    parseIcalDateValues(values = values, propertyName = "RDATE", form = content.dtStartForm())

@Throws(RecurrenceDroppedException::class)
context(_: CrashReport)
internal fun RemoteDavEvent.resolveExDates(): List<IcalDateValue> =
    parseIcalDateValues(values = exDates, propertyName = "EXDATE", form = content.dtStartForm())

internal class RecurrenceDroppedException(val reason: String) : Exception(reason)

private enum class DtStartForm { Date, Utc, Floating }

/** Classify DTSTART's value form (RFC 5545 §3.3.4/§3.3.5): bare date, UTC/zoned, or floating date-time. */
private fun RemoteDavEventContent.dtStartForm(): DtStartForm = when {
    isICalDateOnly(dtstart) -> DtStartForm.Date
    dtstart?.endsWith("Z") == true || dtStartTzid != null -> DtStartForm.Utc
    else -> DtStartForm.Floating
}

/** RFC 5545 §3.3.10: UNTIL's value type must match DTSTART's form. */
private fun RecurrenceUntil.matchesDtStartForm(form: DtStartForm): Boolean = when (this) {
    is DateOnly -> form == DtStartForm.Date
    is DateTimeUtc -> form == DtStartForm.Utc
    is Floating -> form == DtStartForm.Floating
}

@Throws(RecurrenceDroppedException::class)
context(_: CrashReport)
private fun RemoteDavEvent.parseIcalDateValues(
    values: List<RemoteIcalDateValue>,
    propertyName: String,
    form: DtStartForm,
): List<IcalDateValue> = values.map { value ->
    value.toIcalDateValue(propertyName = propertyName, form = form, eventUrl = url)
}

@Throws(RecurrenceDroppedException::class)
context(_: CrashReport)
private fun RemoteIcalDateValue.toIcalDateValue(
    propertyName: String,
    form: DtStartForm,
    eventUrl: String,
): IcalDateValue {
    return when (valueType) {
        RemoteIcalDateValueType.Date -> {
            if (!isICalDateOnly(value)) throw RecurrenceDroppedException(MalformedGrammar.name)
            val parsed = parseICalDateTime(value) ?: throw RecurrenceDroppedException(MalformedGrammar.name)
            IcalDateValue.AllDay(parsed.date)
        }
        RemoteIcalDateValueType.DateTime -> toDateTimeIcalValue(form, propertyName, eventUrl)
        RemoteIcalDateValueType.Period -> {
            // PERIOD is intentionally unsupported in this mapper: we only expand DATE/DATE-TIME.
            // Keep a dedicated reason for RDATE (product decision), while other properties are
            // treated as malformed grammar so the recurrence is dropped explicitly.
            val reason = if (propertyName == "RDATE") RdatePeriodUnsupported else MalformedGrammar
            throw RecurrenceDroppedException(reason.name)
        }
    }
}

@Throws(RecurrenceDroppedException::class)
context(_: CrashReport)
private fun RemoteIcalDateValue.toDateTimeIcalValue(
    form: DtStartForm,
    propertyName: String,
    eventUrl: String,
): IcalDateValue {
    // TODO: Evaluate RFC-tolerant support for mixed DATE-TIME forms between DTSTART and RDATE/EXDATE
    //  using master-aware key normalization in expansion, while keeping deterministic EXDATE matching.
    val parsed = parseICalDateTime(value) ?: throw RecurrenceDroppedException(MalformedGrammar.name)
    return when {
        tzid != null -> {
            // Product choice (stricter than RFC): keep DATE-TIME anchored/floating forms aligned with DTSTART
            // to preserve deterministic recurrence-key matching in expansion.
            if (form != DtStartForm.Utc) throw RecurrenceDroppedException(RecurrenceDateTypeMismatch.name)
            val zone = resolveTimeZone(
                isAllDay = false,
                rawValue = value,
                tzid = tzid,
                eventUrl = eventUrl,
                propertyName = propertyName,
            ) ?: TimeZone.UTC
            IcalDateValue.Zoned(parsed.toInstant(zone), zone.id)
        }
        value.endsWith("Z") -> {
            // Product choice (stricter than RFC): keep DATE-TIME anchored/floating forms aligned with DTSTART.
            if (form != DtStartForm.Utc) throw RecurrenceDroppedException(RecurrenceDateTypeMismatch.name)
            IcalDateValue.Zoned(parsed.toInstant(TimeZone.UTC), TimeZone.UTC.id)
        }
        else -> {
            // Product choice (stricter than RFC): keep DATE-TIME anchored/floating forms aligned with DTSTART.
            if (form != DtStartForm.Floating) throw RecurrenceDroppedException(RecurrenceDateTypeMismatch.name)
            IcalDateValue.Floating(parsed)
        }
    }
}

/**
 * Persist a freshly built/patched event (from [CalendarSyncRemoteSource.buildEventIcs] /
 * [CalendarSyncRemoteSource.patchEventIcs]) as local rows, binding it to the server-assigned
 * [ref] (href + etag) and marking it synced. All parsed fields come straight from the ICS, so the
 * rows mirror exactly what was written to the server, detached overrides included.
 */
@Throws(CaldavParsingException::class)
context(_: CrashReport)
internal fun RemoteDavEvent.toSyncedUpsert(ref: RemoteDavEventRef, calendarId: CalendarId): EventWithRawIcs {
    val synced = copy(url = ref.url, etag = ref.etag)
    val recurrence = runCatching { synced.resolveRecurrenceSet() }.getOrDefault(ResolvedRecurrence())
    val entity = synced.toEntity(calendarId, recurrence = recurrence).copy(isSynced = true)
    val overrides = if (recurrence.hasRecurrence) synced.toOverrideEntities(entity.content.timing) else emptyList()

    return EventWithRawIcs(entity, synced.icsData, overrides, synced.scheduledAbsence?.toEntity(entity.id))
}


private val CATEGORY_TOKEN = Regex("""(?:\\.|[^,])+""")
private val TEXT_ESCAPE = Regex("""\\[\\;,nN]""")

/**
 * Parse a raw iCalendar `CATEGORIES` value (RFC 5545 §3.8.1.2) into a list of individual tokens.
 *
 * Values are comma-separated per RFC 5545 §3.3.11 (TEXT list), but commas escaped as `\,` belong to
 * the token. The 4 TEXT escapes defined by the RFC are decoded: `\\` → `\`, `\;` → `;`, `\,` → `,`,
 * `\n`/`\N` → newline. Any other `\X` sequence is not defined by the grammar and is left verbatim.
 * Each token is trimmed and blanks are dropped. Returns `null` when the property is absent or yields
 * no usable token, so "no categories" stays distinct from an empty list.
 */
internal fun parseICalCategories(raw: String?): List<String>? {
    if (raw == null) return null
    return CATEGORY_TOKEN.findAll(raw)
        .map { it.value.unescapeIcalText().trim() }
        .filter(String::isNotEmpty)
        .toList()
        .takeIf(List<String>::isNotEmpty)
}

private fun String.unescapeIcalText(): String = TEXT_ESCAPE.replace(this) {
    if (it.value[1].equals('n', ignoreCase = true)) "\n" else it.value[1].toString()
}
