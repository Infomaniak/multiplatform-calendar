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
package com.infomaniak.multiplatform_calendar.core.data.mapper.timezone

import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toLog
import com.infomaniak.multiplatform_core.crashreport.CrashReport
import com.infomaniak.multiplatform_core.crashreport.CrashReportLevel
import com.infomaniak.multiplatform_core.timezones.timeZoneOf
import kotlinx.datetime.TimeZone

/**
 * Resolve the [kotlinx.datetime.TimeZone] anchoring an iCalendar date/date-time value (RFC 5545):
 * - `VALUE=DATE` (all-day) → `null` (no time-zone applies).
 * - `Z` suffix              → `TimeZone.UTC`.
 * - `TZID` parameter         → resolved in this order:
 *     1. `timeZoneOf(tzid)` — canonical IANA identifier.
 *     2. RFC 5545 §3.2.19 "globally unique" prefixed form (e.g. Thunderbird / Mozilla
 *        `/mozilla.org/20050126_1/Europe/Paris`): strip the leading `/domain/version/` prefix
 *        and retry with the trailing path (e.g. `Europe/Paris`), which is usually a valid IANA id.
 *     3. [MS_TO_IANA_TIME_ZONES] fallback for Microsoft's non-IANA names
 *        (e.g. `Romance Standard Time` → `Europe/Paris`).
 *   If none match, the TZID is reported to [CrashReport] and the value falls back to `TimeZone.UTC`.
 * - otherwise (floating)     → `null` (the recipient supplies its local zone at display time).
 */
context(crashReport: CrashReport)
internal fun resolveTimeZone(
    isAllDay: Boolean,
    rawValue: String,
    tzid: String?,
    eventUrl: String,
    propertyName: String,
): TimeZone? = when {
    isAllDay -> null
    isICalUtcDateTime(rawValue) -> TimeZone.UTC
    tzid != null -> runCatching { timeZoneOf(tzid) }
        .recoverCatching { timeZoneOf(stripGloballyUniqueTzidPrefix(tzid)) }
        .recoverCatching { timeZoneOf(MS_TO_IANA_TIME_ZONES.getValue(tzid)) }
        .recoverCatching {
            crashReport.capture(
                message = "Unknown $propertyName TZID",
                data = mapOf("tzid" to tzid, EventId(eventUrl).toLog()),
                level = CrashReportLevel.Warning,
            )
            TimeZone.UTC
        }
        .getOrNull()
    else -> null // Floating: no time-zone anchor (RFC 5545 FORM #1).
}

/**
 * Strip the RFC 5545 §3.2.19 "globally unique" TZID prefix (`/domain/version/…`) to expose the trailing
 * component, which is usually a valid IANA identifier. Example (Thunderbird / Mozilla):
 * `/mozilla.org/20050126_1/Europe/Paris` → `Europe/Paris`. Returns the input unchanged when it does not
 * start with `/` or does not have enough segments (caller will simply fall through to the next fallback).
 */
private fun stripGloballyUniqueTzidPrefix(tzid: String): String =
    tzid.takeIf { it.startsWith('/') }
        ?.run { removePrefix("/").split('/', limit = 3).getOrNull(2) }
        ?: tzid

/**
 * Whether an iCalendar `DATE-TIME` value is anchored in UTC (RFC 5545 FORM #2: `Z` suffix).
 *
 * Returns `false` for `DATE`, floating local time (FORM #1) and local time with a `TZID` reference (FORM #3).
 */
internal fun isICalUtcDateTime(value: String?): Boolean = value != null && value.endsWith('Z')
