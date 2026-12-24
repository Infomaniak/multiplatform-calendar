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
package com.infomaniak.multiplatform_calendar.core.repository.event

import com.infomaniak.multiplatform_calendar.data.remote.caldav.CalendarSyncRemoteSource
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteAlarmEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteCalendarEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavAlarm
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavAttendee
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavDiscovery
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventContent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventSyncDelta
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcsSplit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportCleanup
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportedEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceId
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteReplyScope
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteScheduledAbsence
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteVeventSeed

/** Fake remote source: records create/delete calls and returns [patchedEvent] for patch/build,
 *  optionally folding the [RemoteEventEdit] into it via [applyEdit] to emulate the Rust bridge. */
internal class FakeCaldavClient : CalendarSyncRemoteSource {
    var patchedEvent: RemoteDavEvent = remoteDavEvent(icsData = "BEGIN:VEVENT\nUID:1\nEND:VEVENT")
    var createdRef: RemoteDavEventRef = RemoteDavEventRef(url = "", etag = "")
    /** The ETag an update answers with; null echoes the one it was sent. */
    var updatedEtag: String? = null
    /** What [getEventsByUrls] finds on the server, unless [fetchFailure] makes it throw. */
    var storedEvents: List<RemoteDavEvent> = emptyList()
    var fetchFailure: Throwable? = null
    /** Thrown by the next updates, one per update, before they succeed again. */
    val updateFailures = ArrayDeque<Throwable>()
    /** Thrown by the next creates, one per create, before they succeed again. */
    val createFailures = ArrayDeque<Throwable>()
    var onCreate: (suspend () -> Unit)? = null
    /** Thrown by the next deletes, one per delete, before they succeed again. */
    val deleteFailures = ArrayDeque<Throwable>()
    val updates = mutableListOf<Pair<String, String>>()
    val fetches = mutableListOf<Pair<String, List<String>>>()
    /**
     * When set, emulates the real Rust bridge: it rewrites the ICS from the edit and reparses it, so the
     * returned event reflects the edited recurrence/alarms. Null (default) returns [patchedEvent] verbatim,
     * matching the "bridge already reparsed this" fixtures the other tests rely on.
     */
    var applyEdit: ((base: RemoteDavEvent, edit: RemoteEventEdit) -> RemoteDavEvent)? = null
    /** Optional input-sensitive bridge response, including suspension to simulate sync during patching. */
    var patchFromIcs: (suspend (String, RemoteEventEdit) -> RemoteDavEvent)? = null
    var overrideFromIcs: (suspend (String, RemoteRecurrenceId, RemoteEventEdit) -> RemoteDavEvent)? = null
    val patchInputs = mutableListOf<String>()
    val overrideInputs = mutableListOf<String>()
    val creates = mutableListOf<Pair<String, String>>()
    val deletes = mutableListOf<Pair<String, String>>()
    val patches = mutableListOf<RemoteEventEdit>()
    val builds = mutableListOf<RemoteEventEdit>()
    /** What each build/override was seeded from, so the tests can assert the source ICS reaches the bridge. */
    val buildSeeds = mutableListOf<RemoteVeventSeed?>()
    val overrideSeeds = mutableListOf<RemoteVeventSeed?>()
    var splitEvents: List<RemoteDavEvent> = emptyList()
    var splitDuplicateCount = 0
    var splitUnreadableCount = 0
    val importCleanups = mutableListOf<RemoteImportCleanup>()
    /** What preparing an import returns; null returns the split event holding the ICS. */
    var prepareImport: ((icsData: String, cleanup: RemoteImportCleanup) -> RemoteDavEvent)? = null
    private val preparedEvents = mutableMapOf<String, RemoteDavEvent>()
    /** Makes an import find the event already in the calendar. */
    var importFindsItExisting = false
    /** What a successful import returns as created; null returns the prepared event. */
    var importedEvent: RemoteDavEvent? = null
    val overrideUpserts = mutableListOf<Pair<RemoteRecurrenceId, RemoteEventEdit>>()
    val replies = mutableListOf<Reply>()
    /** Every write in the order it was issued, for the tests that care about which one lands first. */
    val calls = mutableListOf<String>()
    /** The credentials of each remote write, keyed by the calendar url for a create and the event url otherwise. */
    val writeCredentials = mutableListOf<Pair<String, DavAccount>>()
    /** Whether each create/update/delete asked the server to notify the attendees, in the order they were issued. */
    val notifiedWrites = mutableListOf<Boolean>()

    data class Reply(val icsData: String, val scope: RemoteReplyScope, val emails: List<String>, val partStat: String)

    override suspend fun discover(credentials: DavAccount) = RemoteDavDiscovery(emptyList(), emptyList())
    override suspend fun updateCalendar(credentials: DavAccount, calendarUrl: String, edit: RemoteCalendarEdit) = Unit
    override suspend fun getEventsInRange(credentials: DavAccount, calendarUrl: String, start: String, end: String) =
        emptyList<RemoteDavEvent>()

    override suspend fun getEventRefsInRange(credentials: DavAccount, calendarUrl: String, start: String, end: String) =
        emptyList<RemoteDavEventRef>()

    override suspend fun syncCollection(credentials: DavAccount, calendarUrl: String, syncToken: String?) =
        RemoteEventSyncDelta(syncToken = syncToken, items = emptyList())

    override suspend fun getEventsByUrls(credentials: DavAccount, calendarUrl: String, eventUrls: List<String>): List<RemoteDavEvent> {
        fetches += calendarUrl to eventUrls
        fetchFailure?.let { throw it }
        return storedEvents.filter { it.url in eventUrls }
    }

    override suspend fun patchEventIcs(icsData: String, edit: RemoteEventEdit): RemoteDavEvent {
        patches += edit
        patchInputs += icsData
        calls += "patch"
        return patchFromIcs?.invoke(icsData, edit) ?: applyEdit?.invoke(patchedEvent, edit) ?: patchedEvent
    }

    override suspend fun buildEventIcs(edit: RemoteEventEdit, seed: RemoteVeventSeed?): RemoteDavEvent {
        builds += edit
        buildSeeds += seed
        calls += "build"
        return applyEdit?.invoke(patchedEvent, edit) ?: patchedEvent
    }

    override suspend fun splitIcs(icsData: String): RemoteIcsSplit =
        RemoteIcsSplit(splitEvents, skippedDuplicateCount = splitDuplicateCount, unreadableCount = splitUnreadableCount)

    override fun parseScheduledAbsence(icsData: String): RemoteScheduledAbsence? = null

    override suspend fun prepareImportIcs(icsData: String, cleanup: RemoteImportCleanup): RemoteDavEvent {
        importCleanups += cleanup
        val prepared = prepareImport?.invoke(icsData, cleanup) ?: splitEvents.first { it.icsData == icsData }
        preparedEvents[prepared.icsData] = prepared
        return prepared
    }

    override suspend fun upsertOverrideIcs(
        icsData: String,
        recurrenceId: RemoteRecurrenceId,
        edit: RemoteEventEdit,
        seed: RemoteVeventSeed?,
    ): RemoteDavEvent {
        overrideUpserts += recurrenceId to edit
        overrideInputs += icsData
        overrideSeeds += seed
        calls += "override"
        return overrideFromIcs?.invoke(icsData, recurrenceId, edit) ?: applyEdit?.invoke(patchedEvent, edit) ?: patchedEvent
    }

    override suspend fun setParticipationStatus(
        icsData: String,
        scope: RemoteReplyScope,
        emails: List<String>,
        partStat: String,
        stamp: String,
    ): RemoteDavEvent {
        replies += Reply(icsData, scope, emails, partStat)
        calls += "reply"
        return patchedEvent
    }

    override suspend fun createEvent(
        credentials: DavAccount,
        calendarUrl: String,
        icsData: String,
        notifyAttendees: Boolean,
    ): RemoteDavEventRef {
        createFailures.removeFirstOrNull()?.let { throw it }
        creates += calendarUrl to icsData
        notifiedWrites += notifyAttendees
        onCreate?.invoke()
        calls += "create"
        writeCredentials += calendarUrl to credentials
        return createdRef
    }

    override suspend fun importEvent(credentials: DavAccount, calendarUrl: String, uid: String, icsData: String): RemoteImportedEvent {
        createFailures.removeFirstOrNull()?.let { throw it }
        creates += calendarUrl to icsData
        onCreate?.invoke()
        calls += "import"
        writeCredentials += calendarUrl to credentials
        if (importFindsItExisting) return RemoteImportedEvent.AlreadyExists
        return RemoteImportedEvent.Created(ref = createdRef, event = importedEvent ?: preparedEvents.getValue(icsData))
    }

    override suspend fun updateEvent(
        credentials: DavAccount,
        eventUrl: String,
        etag: String,
        icsData: String,
        notifyAttendees: Boolean,
    ): RemoteDavEventRef {
        writeCredentials += eventUrl to credentials
        updates += etag to icsData
        notifiedWrites += notifyAttendees
        updateFailures.removeFirstOrNull()?.let { throw it }
        return RemoteDavEventRef(url = eventUrl, etag = updatedEtag ?: etag)
    }

    override suspend fun deleteEvent(credentials: DavAccount, eventUrl: String, etag: String, notifyAttendees: Boolean) {
        deletes += eventUrl to etag
        notifiedWrites += notifyAttendees
        writeCredentials += eventUrl to credentials
        deleteFailures.removeFirstOrNull()?.let { throw it }
    }
}

internal fun remoteDavEvent(
    icsData: String,
    summary: String? = "Event",
    dtstart: String? = "20260615T100000Z",
    dtend: String? = "20260615T110000Z",
    created: String? = null,
    lastModified: String? = null,
    dtstamp: String? = null,
    rrule: String? = null,
    status: String? = null,
    transp: String? = null,
    classification: String? = null,
    priority: String? = null,
    sequence: String? = null,
    categories: String? = null,
    colorHex: String? = null,
    colorIcalName: String? = null,
    attendees: List<RemoteDavAttendee> = emptyList(),
) = RemoteDavEvent(
    url = "",
    etag = "",
    icsData = icsData,
    uid = "uid",
    rrule = rrule,
    content = RemoteDavEventContent(
        summary = summary,
        description = null,
        location = null,
        dtstart = dtstart,
        dtStartTzid = null,
        dtend = dtend,
        dtEndTzid = null,
        duration = null,
        created = created,
        lastModified = lastModified,
        dtstamp = dtstamp,
        status = status,
        transp = transp,
        classification = classification,
        priority = priority,
        sequence = sequence,
        categories = categories,
        colorHex = colorHex,
        colorIcalName = colorIcalName,
        attendees = attendees,
    ),
)

/**
 * Emulates the Rust bridge's edit round-trip, narrowly: RRULE set/cleared/untouched, VALARM list replaced or kept,
 * kMeet room URL and bookable set or cleared. Other fields keep the values of [base].
 */
internal fun bridgeApplyingEdit(base: RemoteDavEvent, edit: RemoteEventEdit): RemoteDavEvent = base.copy(
    rrule = when (val change = edit.recurrenceChange) {
        is RemoteRecurrenceChange.Set -> change.value
        RemoteRecurrenceChange.Cleared -> null
        RemoteRecurrenceChange.Unchanged -> base.rrule
    },
    content = base.content.copy(
        alarms = edit.alarms?.map { it.toRemoteDavAlarm() } ?: base.content.alarms,
        meetRoomUrl = edit.meetRoomUrl,
        bookableUuid = edit.bookableUuid,
    ),
)

private fun RemoteAlarmEdit.toRemoteDavAlarm() = RemoteDavAlarm(
    uid = uid,
    action = action,
    triggerDuration = triggerDuration,
    triggerAbsolute = triggerAbsolute,
    triggerRelatedTo = triggerRelatedTo,
    description = description,
    summary = summary,
    attendees = attendees,
    attach = attach,
    repetition = repetition,
)
