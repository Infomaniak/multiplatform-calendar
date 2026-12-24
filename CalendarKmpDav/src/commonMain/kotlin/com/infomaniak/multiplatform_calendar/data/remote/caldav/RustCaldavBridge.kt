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
package com.infomaniak.multiplatform_calendar.data.remote.caldav

import com.infomaniak.multiplatform_calendar.data.remote.caldav.CaldavBridgeException.Companion.toCaldavBridgeException
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteAlarmEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteAlarmRepetition
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteAttendeeEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteAttendeesChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteCalendarEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteClassificationChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteColorChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDateListChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDateListLine
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavAlarm
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavAttendee
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavCalendar
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavDiscovery
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventContent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventOverride
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavOrganizer
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventChangeRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventEdit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventSyncDelta
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcalDateValue
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcalDateValueType
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteNameChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteOccurrenceSlot
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteEventAttachment
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteIcsSplit
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportCleanup
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportedEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteOrganizerChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteOverrideRemoval
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange.Cleared
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange.Set
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceChange.Unchanged
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceId
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteReplyScope
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteScheduledAbsence
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteVTimeZone
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteVeventSeed
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.caldav_bridge.AlarmEntry
import uniffi.caldav_bridge.AlarmRepetitionSpec
import uniffi.caldav_bridge.AttendeeEdit
import uniffi.caldav_bridge.AttendeeEntry
import uniffi.caldav_bridge.AttendeesChange
import uniffi.caldav_bridge.CaldavException
import uniffi.caldav_bridge.CalendarEdit
import uniffi.caldav_bridge.ClassificationChange
import uniffi.caldav_bridge.ColorChange
import uniffi.caldav_bridge.DateListChange
import uniffi.caldav_bridge.DateListLine
import uniffi.caldav_bridge.EventContentEntry
import uniffi.caldav_bridge.EventEdit
import uniffi.caldav_bridge.EventEntry
import uniffi.caldav_bridge.EventOverrideEntry
import uniffi.caldav_bridge.IcalDateValueEntry
import uniffi.caldav_bridge.IcalDateValueKind
import uniffi.caldav_bridge.ImportCleanup
import uniffi.caldav_bridge.ImportedEvent
import uniffi.caldav_bridge.InfomaniakAttachEntry
import uniffi.caldav_bridge.NameChange
import uniffi.caldav_bridge.OccurrenceSlot
import uniffi.caldav_bridge.OrganizerChange
import uniffi.caldav_bridge.OrganizerEntry
import uniffi.caldav_bridge.OverrideRemoval
import uniffi.caldav_bridge.RecurrenceChange
import uniffi.caldav_bridge.RecurrenceIdSpec
import uniffi.caldav_bridge.ReplyScope
import uniffi.caldav_bridge.ScheduledAbsenceEntry
import uniffi.caldav_bridge.VTimeZoneSpec
import uniffi.caldav_bridge.VeventSeed
import uniffi.caldav_bridge.AlarmEdit as RustAlarmEdit
import uniffi.caldav_bridge.AlarmsChange as RustAlarmsChange
import uniffi.caldav_bridge.DavAccount as RustDavAccount
import uniffi.caldav_bridge.buildEventIcs as rustBuildEventIcs
import uniffi.caldav_bridge.calendarMultiget as rustCalendarMultiget
import uniffi.caldav_bridge.calendarQueryTimerange as rustCalendarQueryTimerange
import uniffi.caldav_bridge.calendarQueryTimerangeRefs as rustCalendarQueryTimerangeRefs
import uniffi.caldav_bridge.createEvent as rustCreateEvent
import uniffi.caldav_bridge.deleteEvent as rustDeleteEvent
import uniffi.caldav_bridge.discover as rustDiscover
import uniffi.caldav_bridge.importEvent as rustImportEvent
import uniffi.caldav_bridge.patchEventIcs as rustPatchEventIcs
import uniffi.caldav_bridge.parseScheduledAbsence as rustParseScheduledAbsence
import uniffi.caldav_bridge.prepareImportIcs as rustPrepareImportIcs
import uniffi.caldav_bridge.setParticipationStatus as rustSetParticipationStatus
import uniffi.caldav_bridge.splitIcs as rustSplitIcs
import uniffi.caldav_bridge.syncCollection as rustSyncCollection
import uniffi.caldav_bridge.updateCalendar as rustUpdateCalendar
import uniffi.caldav_bridge.updateEvent as rustUpdateEvent
import uniffi.caldav_bridge.upsertOverrideVevent as rustUpsertOverrideVevent

/**
 * Typed CalDAV client backed by Rust — lives entirely in commonMain.
 *
 * Uses UniFFI-generated bindings to call Rust functions directly.
 * Returns typed records (data classes) — no opaque handles, no manual FFI.
 */
internal class RustCaldavBridge(
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : CalendarSyncRemoteSource {

    override suspend fun discover(credentials: DavAccount): RemoteDavDiscovery {
        try {
            val discovery = rustDiscover(account = credentials.toRust())
            return RemoteDavDiscovery(
                userEmails = discovery.userEmails,
                calendars = discovery.calendars.map { entry ->
                    RemoteDavCalendar(
                        url = entry.url,
                        displayName = entry.displayName,
                        color = entry.color,
                        description = entry.description,
                        ctag = entry.ctag,
                        accessLevel = entry.accessLevel,
                        organisationId = entry.accountId,
                        calendarType = entry.calendarType,
                        isDefaultCalendar = entry.defaultCalendar,
                    )
                },
            )
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("discover")
        }
    }

    override suspend fun updateCalendar(
        credentials: DavAccount,
        calendarUrl: String,
        edit: RemoteCalendarEdit,
    ) {
        if (!edit.hasChanges) return
        try {
            rustUpdateCalendar(
                account = credentials.toRust(),
                calendarUrl = calendarUrl,
                edit = CalendarEdit(displayName = edit.displayName, color = edit.color),
            )
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("updateCalendar")
        }
    }

    override suspend fun getEventsInRange(
        credentials: DavAccount,
        calendarUrl: String,
        start: String,
        end: String,
    ): List<RemoteDavEvent> {
        try {
            val entries = rustCalendarQueryTimerange(account = credentials.toRust(), calendarUrl, start, end)
            return entries.map(EventEntry::toRemoteEvent)
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("getEventsInRange")
        }
    }

    override suspend fun getEventRefsInRange(
        credentials: DavAccount,
        calendarUrl: String,
        start: String,
        end: String,
    ): List<RemoteDavEventRef> {
        try {
            return rustCalendarQueryTimerangeRefs(credentials.toRust(), calendarUrl, start, end).map { ref ->
                RemoteDavEventRef(url = ref.href, etag = ref.etag)
            }
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("getEventRefsInRange")
        }
    }

    override suspend fun syncCollection(
        credentials: DavAccount,
        calendarUrl: String,
        syncToken: String?,
    ): RemoteEventSyncDelta {
        try {
            val result = rustSyncCollection(account = credentials.toRust(), calendarUrl, syncToken)
            return RemoteEventSyncDelta(
                syncToken = result.syncToken,
                items = result.items.map { item ->
                    RemoteEventChangeRef(
                        eventUrl = item.href,
                        isDeleted = item.isDeleted,
                    )
                },
            )
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("syncCollection")
        }
    }

    override suspend fun getEventsByUrls(
        credentials: DavAccount,
        calendarUrl: String,
        eventUrls: List<String>,
    ): List<RemoteDavEvent> {
        if (eventUrls.isEmpty()) return emptyList()
        try {
            val entries = rustCalendarMultiget(account = credentials.toRust(), calendarUrl, hrefs = eventUrls)
            return entries.map(EventEntry::toRemoteEvent)
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("getEventsByUrls")
        }
    }

    override suspend fun createEvent(
        credentials: DavAccount,
        calendarUrl: String,
        icsData: String,
        notifyAttendees: Boolean,
    ): RemoteDavEventRef {
        try {
            val result = rustCreateEvent(account = credentials.toRust(), calendarUrl, icsData, notifyAttendees)
            return RemoteDavEventRef(url = result.href, etag = result.etag)
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("createEvent")
        }
    }

    override suspend fun updateEvent(
        credentials: DavAccount,
        eventUrl: String,
        etag: String,
        icsData: String,
        notifyAttendees: Boolean,
    ): RemoteDavEventRef {
        try {
            val result = rustUpdateEvent(account = credentials.toRust(), eventUrl, etag, icsData, notifyAttendees)
            return RemoteDavEventRef(url = result.href, etag = result.etag)
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("updateEvent")
        }
    }

    override suspend fun deleteEvent(credentials: DavAccount, eventUrl: String, etag: String, notifyAttendees: Boolean) {
        try {
            rustDeleteEvent(account = credentials.toRust(), eventUrl, etag, notifyAttendees)
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("deleteEvent")
        }
    }

    override suspend fun patchEventIcs(icsData: String, edit: RemoteEventEdit): RemoteDavEvent = withContext(cpuDispatcher) {
        try {
            rustPatchEventIcs(icsData = icsData, edit = edit.toRust()).toRemoteEvent()
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("patchEventIcs")
        }
    }

    override suspend fun buildEventIcs(edit: RemoteEventEdit, seed: RemoteVeventSeed?): RemoteDavEvent =
        withContext(cpuDispatcher) {
            try {
                rustBuildEventIcs(edit = edit.toRust(), seed = seed?.toRust()).toRemoteEvent()
            } catch (e: CaldavException) {
                throw e.toCaldavBridgeException("buildEventIcs")
            }
        }

    override suspend fun splitIcs(icsData: String): RemoteIcsSplit = withContext(cpuDispatcher) {
        try {
            rustSplitIcs(icsData = icsData).let { split ->
                RemoteIcsSplit(
                    events = split.events.map { it.toRemoteEvent() },
                    skippedDuplicateCount = split.skippedDuplicateCount.toInt(),
                    unreadableCount = split.unreadableCount.toInt(),
                )
            }
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("splitIcs")
        }
    }

    override fun parseScheduledAbsence(icsData: String): RemoteScheduledAbsence? =
        rustParseScheduledAbsence(icsData = icsData)?.toRemote()

    override suspend fun prepareImportIcs(icsData: String, cleanup: RemoteImportCleanup): RemoteDavEvent =
        withContext(cpuDispatcher) {
            try {
                val rustCleanup = ImportCleanup(
                    dropsRrule = cleanup.dropsRrule,
                    dropsRdates = cleanup.dropsRDates,
                    dropsExdates = cleanup.dropsExDates,
                )
                rustPrepareImportIcs(icsData = icsData, cleanup = rustCleanup).toRemoteEvent()
            } catch (e: CaldavException) {
                throw e.toCaldavBridgeException("prepareImportIcs")
            }
        }

    override suspend fun importEvent(
        credentials: DavAccount,
        calendarUrl: String,
        uid: String,
        icsData: String,
    ): RemoteImportedEvent {
        try {
            return when (val imported = rustImportEvent(account = credentials.toRust(), calendarUrl, uid, icsData)) {
                is ImportedEvent.Created -> RemoteImportedEvent.Created(
                    ref = RemoteDavEventRef(url = imported.href, etag = imported.etag),
                    event = imported.event.toRemoteEvent(),
                )
                ImportedEvent.AlreadyExists -> RemoteImportedEvent.AlreadyExists
            }
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("importEvent")
        }
    }

    override suspend fun upsertOverrideIcs(
        icsData: String,
        recurrenceId: RemoteRecurrenceId,
        edit: RemoteEventEdit,
        seed: RemoteVeventSeed?,
    ): RemoteDavEvent = withContext(cpuDispatcher) {
        try {
            rustUpsertOverrideVevent(
                icsData = icsData,
                recurrenceId = recurrenceId.toRust(),
                edit = edit.toRust(),
                seed = seed?.toRust(),
            ).toRemoteEvent()
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("upsertOverrideIcs")
        }
    }

    override suspend fun setParticipationStatus(
        icsData: String,
        scope: RemoteReplyScope,
        emails: List<String>,
        partStat: String,
        stamp: String,
    ): RemoteDavEvent = withContext(cpuDispatcher) {
        try {
            rustSetParticipationStatus(
                icsData = icsData,
                scope = scope.toRust(),
                emails = emails,
                partstat = partStat,
                stamp = stamp,
            ).toRemoteEvent()
        } catch (e: CaldavException) {
            throw e.toCaldavBridgeException("setParticipationStatus")
        }
    }
}

private fun DavAccount.toRust() = RustDavAccount(
    baseUrl = baseUrl,
    username = username,
    password = password,
)

private fun RemoteEventEdit.toRust() = EventEdit(
    summary = summary,
    dtstart = dtStart,
    dtstartTzid = dtStartTzid,
    dtend = dtEnd,
    dtendTzid = dtEndTzid,
    allDay = allDay,
    location = location,
    description = description,
    transp = transp,
    meetRoomUrl = meetRoomUrl,
    bookableUuid = bookableUuid,
    timezones = timeZones.map { it.toRust() },
    colorChange = colorChange.toRust(),
    classificationChange = classificationChange.toRust(),
    recurrenceChange = recurrenceChange.toRust(),
    exDateChange = exDateChange.toRust(),
    rDateChange = rDateChange.toRust(),
    overrideRemoval = overrideRemoval.toRust(),
    alarmsChange = alarms.toRustAlarmsChange(),
    attendeesChange = attendeesChange.toRust(),
    organizerChange = organizerChange.toRust(),
    stamp = stamp,
)

private fun List<RemoteAlarmEdit>?.toRustAlarmsChange(): RustAlarmsChange =
    if (this == null) RustAlarmsChange.Unchanged else RustAlarmsChange.Set(map { it.toRust() })

private fun RemoteAlarmEdit.toRust() = RustAlarmEdit(
    uid = uid,
    action = action,
    triggerDuration = triggerDuration,
    triggerAbsolute = triggerAbsolute,
    triggerRelatedTo = triggerRelatedTo,
    description = description,
    summary = summary,
    attendees = attendees,
    attach = attach,
    repetition = repetition?.let { AlarmRepetitionSpec(count = it.count.toUInt(), interval = it.interval) },
)

private fun RemoteAttendeesChange.toRust(): AttendeesChange = when (this) {
    RemoteAttendeesChange.Unchanged -> AttendeesChange.Unchanged
    is RemoteAttendeesChange.Set -> AttendeesChange.Set(attendees.map { it.toRust() })
}

private fun RemoteAttendeeEdit.toRust(): AttendeeEdit = when (this) {
    is RemoteAttendeeEdit.Kept -> AttendeeEdit.Kept(email)
    is RemoteAttendeeEdit.Written -> AttendeeEdit.Written(email, displayName.toRust(), role, userType)
}

private fun RemoteNameChange.toRust(): NameChange = when (this) {
    RemoteNameChange.Unchanged -> NameChange.Unchanged
    is RemoteNameChange.Set -> NameChange.Set(name)
    RemoteNameChange.Cleared -> NameChange.Cleared
}

private fun RemoteOrganizerChange.toRust(): OrganizerChange = when (this) {
    RemoteOrganizerChange.Unchanged -> OrganizerChange.Unchanged
    is RemoteOrganizerChange.Set -> OrganizerChange.Set(email, displayName)
    RemoteOrganizerChange.Cleared -> OrganizerChange.Cleared
}

private fun RemoteColorChange.toRust(): ColorChange = when (this) {
    RemoteColorChange.Unchanged -> ColorChange.Unchanged
    is RemoteColorChange.Set -> ColorChange.Set(hex)
    RemoteColorChange.Cleared -> ColorChange.Cleared
}

private fun RemoteClassificationChange.toRust(): ClassificationChange = when (this) {
    RemoteClassificationChange.Unchanged -> ClassificationChange.Unchanged
    is RemoteClassificationChange.Set -> ClassificationChange.Set(value)
    RemoteClassificationChange.Cleared -> ClassificationChange.Cleared
}

private fun RemoteRecurrenceChange.toRust(): RecurrenceChange = when (this) {
    Unchanged -> RecurrenceChange.Unchanged
    is Set -> RecurrenceChange.Set(value)
    Cleared -> RecurrenceChange.Cleared
}

private fun RemoteDateListChange.toRust(): DateListChange = when (this) {
    RemoteDateListChange.Unchanged -> DateListChange.Unchanged
    is RemoteDateListChange.Set -> DateListChange.Set(lines.map { it.toRust() })
    RemoteDateListChange.Cleared -> DateListChange.Cleared
}

private fun RemoteOverrideRemoval.toRust(): OverrideRemoval = when (this) {
    RemoteOverrideRemoval.Unchanged -> OverrideRemoval.Unchanged
    is RemoteOverrideRemoval.Instances -> OverrideRemoval.Instances(recurrenceIds.map { it.toRust() })
}

private fun RemoteDateListLine.toRust() = DateListLine(tzid = tzid, isDateOnly = isDateOnly, values = values)

private fun RemoteRecurrenceId.toRust() = RecurrenceIdSpec(tzid = tzid, isDateOnly = isDateOnly, value = value)

private fun RemoteReplyScope.toRust(): ReplyScope = when (this) {
    RemoteReplyScope.Series -> ReplyScope.Series
    is RemoteReplyScope.Occurrence -> ReplyScope.Occurrence(recurrenceId.toRust(), slot.toRust())
}

private fun RemoteOccurrenceSlot.toRust() = OccurrenceSlot(
    dtstart = dtStart,
    dtstartTzid = dtStartTzid,
    dtend = dtEnd,
    dtendTzid = dtEndTzid,
    allDay = allDay,
)

private fun RemoteVeventSeed.toRust() = VeventSeed(ics = icsData, recurrenceId = recurrenceId?.toRust())

private fun RemoteVTimeZone.toRust() = VTimeZoneSpec(tzid = tzid, offset = offset)

private fun EventEntry.toRemoteEvent() = RemoteDavEvent(
    url = url,
    etag = etag,
    icsData = icsData,
    uid = uid,
    rrule = rrule,
    rDates = rdates.map(IcalDateValueEntry::toRemote),
    exDates = exdates.map(IcalDateValueEntry::toRemote),
    content = content.toRemote(),
    overrides = overrides.map(EventOverrideEntry::toRemote),
    scheduledAbsence = scheduledAbsence?.toRemote(),
)

private fun ScheduledAbsenceEntry.toRemote() = RemoteScheduledAbsence(
    id = id,
    statusEmoji = statusEmoji,
    statusText = statusText,
    autoReplyContent = autoReplyContent,
    autoDeclineInvitation = autoDeclineInvitation,
)

private fun EventOverrideEntry.toRemote() = RemoteDavEventOverride(
    recurrenceId = recurrenceId,
    recurrenceIdTzid = recurrenceIdTzid,
    recurrenceIdValueType = recurrenceIdValueType.toRemote(),
    isThisAndFuture = recurrenceIdRange.equals("THISANDFUTURE", ignoreCase = true),
    content = content.toRemote(),
)

private fun EventContentEntry.toRemote() = RemoteDavEventContent(
    summary = summary,
    description = description,
    location = location,
    dtstart = dtstart,
    dtStartTzid = dtstartTzid,
    dtend = dtend,
    dtEndTzid = dtendTzid,
    duration = duration,
    created = created,
    lastModified = lastModified,
    dtstamp = dtstamp,
    status = status,
    transp = transp,
    classification = classification,
    priority = priority,
    sequence = sequence,
    categories = categories,
    meetRoomUrl = meetRoomUrl,
    bookableUuid = bookableUuid,
    infomaniakAttach = attachments.map(InfomaniakAttachEntry::toRemote),
    colorHex = colorHex,
    colorIcalName = colorIcalName,
    attendees = attendees.map(AttendeeEntry::toRemote),
    organizer = organizer?.toRemote(),
    alarms = alarms.map(AlarmEntry::toRemote),
)

private fun AttendeeEntry.toRemote() = RemoteDavAttendee(
    email = email,
    displayName = displayName,
    status = status,
    role = role,
    userType = userType,
    responseNeeded = responseNeeded,
)

private fun OrganizerEntry.toRemote() = RemoteDavOrganizer(email = email, displayName = displayName)

private fun AlarmEntry.toRemote() = RemoteDavAlarm(
    uid = uid,
    action = action,
    triggerDuration = triggerDuration,
    triggerAbsolute = triggerAbsolute,
    triggerRelatedTo = triggerRelatedTo,
    description = description,
    summary = summary,
    attendees = attendees,
    attach = attach,
    repetition = repetition?.let { RemoteAlarmRepetition(count = it.count.toInt(), interval = it.interval) },
)

private fun InfomaniakAttachEntry.toRemote() = RemoteEventAttachment(
    url = url,
    filename = filename,
    mimetype = mimeType,
)

private fun IcalDateValueEntry.toRemote() = RemoteIcalDateValue(
    value = value,
    valueType = valueType.toRemote(),
    tzid = tzid,
)

private fun IcalDateValueKind.toRemote() = when (this) {
    IcalDateValueKind.DATE -> RemoteIcalDateValueType.Date
    IcalDateValueKind.DATE_TIME -> RemoteIcalDateValueType.DateTime
    IcalDateValueKind.PERIOD -> RemoteIcalDateValueType.Period
}

