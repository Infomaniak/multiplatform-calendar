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
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportableEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcalDateValueType
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportCleanup
import com.infomaniak.multiplatform_core.crashreport.CrashReport

@Throws(CaldavParsingException::class)
context(_: CrashReport)
internal fun RemoteDavEvent.toImportableEvent(alreadyImported: Boolean): ImportableEvent {
    val recurrence = try {
        resolveRecurrenceSet()
    } catch (_: RecurrenceDroppedException) {
        ResolvedRecurrence()
    }
    return ImportableEvent(
        uid = uid,
        content = content.toContentEntity(url).toContent(
            recurrenceRule = recurrence.rule,
            rDates = recurrence.rDates,
            exDates = recurrence.exDates,
        ),
        alreadyImported = alreadyImported,
        icsData = icsData,
    )
}

/** The recurrence properties the app can't read, which an import drops; `RDATE`s of `VALUE=PERIOD` are always dropped. */
context(_: CrashReport)
internal fun RemoteDavEvent.importCleanup(): RemoteImportCleanup = RemoteImportCleanup(
    dropsRrule = isDropped { resolveRecurrence() },
    dropsRDates = isDropped { resolveRDates(rDates.filter { it.valueType != RemoteIcalDateValueType.Period }) },
    dropsExDates = isDropped { resolveExDates() },
)

private inline fun isDropped(resolve: () -> Unit): Boolean = try {
    resolve()
    false
} catch (_: RecurrenceDroppedException) {
    true
}
