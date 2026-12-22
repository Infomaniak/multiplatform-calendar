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
package com.infomaniak.multiplatform_calendar.core.data.repository

import com.infomaniak.multiplatform_calendar.core.data.local.dao.AccountDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.CalendarDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AlarmEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventContentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventOverrideEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.data.local.projection.EventDotColorInRange
import com.infomaniak.multiplatform_calendar.core.data.local.projection.EventSummaryInRange
import com.infomaniak.multiplatform_calendar.core.data.local.relation.EventWithCalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.mapper.importCleanup
import com.infomaniak.multiplatform_calendar.core.data.mapper.recurrenceRuleWithMatchingUntil
import com.infomaniak.multiplatform_calendar.core.data.mapper.toDomain
import com.infomaniak.multiplatform_calendar.core.data.mapper.toDomainEvent
import com.infomaniak.multiplatform_calendar.core.data.mapper.toDomainEventWithOverrides
import com.infomaniak.multiplatform_calendar.core.data.mapper.toDomainWithAlarms
import com.infomaniak.multiplatform_calendar.core.data.mapper.toEditData
import com.infomaniak.multiplatform_calendar.core.data.mapper.toEntities
import com.infomaniak.multiplatform_calendar.core.data.mapper.toImportableEvent
import com.infomaniak.multiplatform_calendar.core.data.mapper.toOccurrenceSlot
import com.infomaniak.multiplatform_calendar.core.data.mapper.toOverrideEdit
import com.infomaniak.multiplatform_calendar.core.data.mapper.toRemoteEdit
import com.infomaniak.multiplatform_calendar.core.data.mapper.toRemoteRecurrenceId
import com.infomaniak.multiplatform_calendar.core.data.mapper.toSyncedUpsert
import com.infomaniak.multiplatform_calendar.core.data.mapper.uidToLog
import com.infomaniak.multiplatform_calendar.core.data.repository.EventRepository.Companion.EVENTS_FLOW_DEBOUNCE
import com.infomaniak.multiplatform_calendar.core.data.repository.utils.foldToDailyDotColors
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.DotColor
import com.infomaniak.multiplatform_calendar.core.domain.model.event.AlarmListEdit
import com.infomaniak.multiplatform_calendar.core.domain.model.event.DateListEdit
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportOutcome
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportableEvent
import com.infomaniak.multiplatform_calendar.core.domain.model.event.MultiDayGrouping
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Event
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventDaySlice
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventEditData
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventStatus
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventSummary
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventSummaryExpansionAccess
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventSummaryWithAlarmsExpansionAccess
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventWithOverrides
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Location
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceTarget
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParsedIcs
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParticipationReply
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParticipationStatus
import com.infomaniak.multiplatform_calendar.core.domain.model.event.SeriesSplit
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmTrigger
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.EventSummaryWithAlarms
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.UpcomingAlarm
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.MAX_UTC_OFFSET_SPAN
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.offsetFromStart
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.upcomingAlarms
import com.infomaniak.multiplatform_calendar.core.domain.model.event.contactEmails
import com.infomaniak.multiplatform_calendar.core.domain.model.event.expandRecurrencesInWindow
import com.infomaniak.multiplatform_calendar.core.domain.model.event.groupDaySlicesByDay
import com.infomaniak.multiplatform_calendar.core.domain.model.event.movedTo
import com.infomaniak.multiplatform_calendar.core.domain.model.event.rebasedOnto
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.IcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceScope
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toLog
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.core.domain.model.event.resolveOccurrence
import com.infomaniak.multiplatform_calendar.core.domain.model.event.shiftedBy
import com.infomaniak.multiplatform_calendar.core.domain.model.event.splitAt
import com.infomaniak.multiplatform_calendar.core.domain.model.event.startWallClock
import com.infomaniak.multiplatform_calendar.core.domain.model.event.startsBefore
import com.infomaniak.multiplatform_calendar.core.domain.model.event.statedAlarms
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toIcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toLocalStart
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toRecurrenceKey
import com.infomaniak.multiplatform_calendar.core.domain.model.event.truncateBefore
import com.infomaniak.multiplatform_calendar.core.domain.model.event.withContacts
import com.infomaniak.multiplatform_calendar.core.domain.model.event.withSeriesChanges
import com.infomaniak.multiplatform_calendar.core.domain.model.month.MonthEvents
import com.infomaniak.multiplatform_calendar.core.domain.model.month.groupIntoMonthEvents
import com.infomaniak.multiplatform_calendar.core.domain.model.month.monthWeekDays
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionOutcome
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.MasterTiming
import com.infomaniak.multiplatform_calendar.core.extensions.shiftedBy
import com.infomaniak.multiplatform_calendar.core.extensions.toICalUtcDateTime
import com.infomaniak.multiplatform_calendar.core.extensions.wallClockShift
import com.infomaniak.multiplatform_calendar.core.forCoreKmp.cancellable
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CaldavHttpException
import com.infomaniak.multiplatform_calendar.data.remote.caldav.CalendarSyncRemoteSource
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteDavEventRef
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteImportedEvent
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteRecurrenceId
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteReplyScope
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteVeventSeed
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.crashreport.CrashReport
import com.infomaniak.multiplatform_core.crashreport.CrashReportLevel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant


@SingleIn(AppScope::class)
@Inject
internal class EventRepository(
    private val accountDao: AccountDao,
    private val caldavClient: CalendarSyncRemoteSource,
    private val calendarDao: CalendarDao,
    private val eventDao: EventDao,
    private val crashReport: CrashReport,
    private val contactsLookup: ContactsLookup,
    private val bookableResourceLookup: BookableResourceLookup,
) {

    private val importMutex = Mutex()

    /**
     * The visible masters of the window, each with the overrides redefining one of its instances.
     *
     * Identical emissions are dropped and bursts of writes are coalesced by [EVENTS_FLOW_DEBOUNCE],
     * so a sync triggers a single downstream recomputation.
     */
    @OptIn(FlowPreview::class)
    private fun observeVisibleEventsWithOverrides(
        accountIds: Set<AccountId>,
        start: Instant,
        end: Instant,
        zone: TimeZone,
    ): Flow<List<EventWithOverrides<EventSummary>>> {
        // Range bounds are compared in two ways (see EventDao.observeVisibleInRange):
        // - Absolute epoch ms for anchored events (zoned / UTC).
        // - Wall-clock strings for floating and all-day events, re-interpreted in [zone] so they stay
        //   visible at "10:00 local" (resp. on their own date) wherever the user travels. Callers that
        //   also expand or group events by day (e.g. [observeVisibleDaySlices]) must pass the *same* zone
        //   here so the SQL filter and the downstream day split agree on which events are visible.
        return eventDao.observeVisibleInRange(
            accountIds = accountIds,
            startInstantMs = start.toEpochMilliseconds(),
            endInstantMs = end.toEpochMilliseconds(),
            startLocalDateTime = start.toLocalDateTime(zone),
            endLocalDateTime = end.toLocalDateTime(zone),
        ).map { rows -> rows.map(EventSummaryInRange::toDomain) }
            .distinctUntilChanged()
            .debounce(EVENTS_FLOW_DEBOUNCE)
    }

    fun observeVisibleEvents(
        accountIds: Set<AccountId>,
        start: Instant,
        end: Instant,
        zone: TimeZone,
    ): Flow<List<EventSummary>> = observeVisibleEventsWithOverrides(accountIds, start, end, zone)
        .map { events -> events.map(EventWithOverrides<EventSummary>::master) }

    /**
     * Like [observeVisibleEvents], but recurring masters are first expanded into their occurrences
     * (see [expandRecurrencesInWindow]) and each resulting event is split into one [EventDaySlice] per
     * day it covers (see [groupDaySlicesByDay]), then grouped by day and sorted for direct planning
     * display (all-day first, then by start time).
     *
     * [timeZone] drives the SQL wall-clock filter for floating events (forwarded to
     * [observeVisibleEvents]), the recurrence expansion anchor for floating / all-day occurrences
     * (RFC 5545 FORM #1) and the day split, so all three agree on which floating events are visible.
     * [multiDayGrouping] keeps some multi-day events in one slice (see [MultiDayGrouping]).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeVisibleDaySlices(
        accountIds: Set<AccountId>,
        start: Instant,
        end: Instant,
        timeZone: TimeZone,
        multiDayGrouping: MultiDayGrouping,
    ): Flow<Map<LocalDate, List<EventDaySlice>>> {
        return observeVisibleEventsWithOverrides(accountIds, start, end, zone = timeZone)
            .mapLatest { eventsWithOverrides ->
                eventsWithOverrides
                    .expandRecurrencesInWindow(
                        access = EventSummaryExpansionAccess,
                        rangeStart = start,
                        rangeEnd = end,
                        timeZone = timeZone,
                        onExpansionTruncated = ::logTruncatedExpansion,
                        onOrphanOverrideDropped = ::logOrphanOverride,
                    )
                    .groupDaySlicesByDay(start, end, timeZone, multiDayGrouping)
            }
            .flowOn(Dispatchers.Default)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeVisibleMonthEvents(
        accountIds: Set<AccountId>,
        startMonth: YearMonth,
        endMonth: YearMonth,
        weekStart: DayOfWeek,
        timeZone: TimeZone,
    ): Flow<Map<YearMonth, MonthEvents>> {
        val days = monthWeekDays(startMonth, endMonth, weekStart)
        val start = days.start.atStartOfDayIn(timeZone)
        val end = days.endInclusive.plus(1, DateTimeUnit.DAY).atStartOfDayIn(timeZone)
        return observeVisibleDaySlices(accountIds, start, end, timeZone, MultiDayGrouping.AllEvents(weekStart))
            .mapLatest { slicesByDay -> slicesByDay.groupIntoMonthEvents(startMonth, endMonth, weekStart) }
            .flowOn(Dispatchers.Default)
    }

    /**
     * For each day of `[start, end[` (in [timeZone]) that has at least one event from a *visible* calendar of
     * [accountIds], the [DotColor] entries of those events; days with no event are omitted.
     *
     * Unlike [observeVisibleDaySlices] this never builds domain events nor [EventDaySlice]s: only the
     * [EventDotColorInRange] projection is read and folded, and each recurring master is expanded into its
     * RRULE occurrences. Multi-day events/occurrences still mark every covered day.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeVisibleDotColorsByDay(
        accountIds: Set<AccountId>,
        start: Instant,
        end: Instant,
        timeZone: TimeZone,
    ): Flow<Map<LocalDate, List<DotColor>>> {
        return eventDao.observeVisibleDotColorsInRange(
            accountIds = accountIds,
            startInstantMs = start.toEpochMilliseconds(),
            endInstantMs = end.toEpochMilliseconds(),
            startLocalDateTime = start.toLocalDateTime(timeZone),
            endLocalDateTime = end.toLocalDateTime(timeZone),
        ).mapLatest { rows ->
            rows.foldToDailyDotColors(
                rangeStart = start,
                rangeEnd = end,
                timeZone = timeZone,
                onExpansionTruncated = ::logTruncatedExpansion,
                onInvalidRange = ::logInvalidDotColorsRange,
                onOrphanOverrideDropped = ::logOrphanOverride,
            )
        }.flowOn(Dispatchers.Default)
    }

    private fun logTruncatedExpansion(masterId: EventId, outcome: ExpansionOutcome) {
        crashReport.capture(
            message = "Recurrence expansion hit a safety cap",
            data = mapOf(masterId.toLog(), "outcome" to outcome.name),
            level = CrashReportLevel.Warning,
        )
    }

    private fun logOrphanOverride(masterId: EventId, slot: RecurrenceKey) {
        crashReport.capture(
            message = "Override outside the recurrence range",
            data = mapOf(masterId.toLog(), "recurrenceKey" to slot.canonical),
            level = CrashReportLevel.Warning,
        )
    }

    private fun logInvalidDotColorsRange(
        rangeStart: Instant,
        rangeEnd: Instant,
        timeZone: TimeZone,
        fromDay: LocalDate,
        toDay: LocalDate,
    ) {
        crashReport.capture(
            message = "Invalid day range computed while building dot colors by day",
            data = mapOf(
                "rangeStart" to rangeStart.toString(),
                "rangeEnd" to rangeEnd.toString(),
                "timeZone" to timeZone.id,
                "fromDay" to fromDay.toString(),
                "toDay" to toDay.toString(),
            ),
            level = CrashReportLevel.Warning,
        )
    }

    /** This occurrence, with the contacts of its attendees and of its organizer, and its bookable room resolved. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeOccurrence(
        occurrenceId: OccurrenceId,
        timeZone: TimeZone,
    ): Flow<Event?> {
        val occurrence = when (occurrenceId) {
            is OccurrenceId.Master -> observeEvent(occurrenceId.masterId)
            is OccurrenceId.Recurrence -> observeEventWithOverrides(occurrenceId.masterId).mapLatest { eventWithOverrides ->
                eventWithOverrides?.resolveOccurrence(
                    occurrenceId = occurrenceId,
                    timeZone = timeZone,
                    onExpansionTruncated = ::logTruncatedExpansion,
                    onOrphanOverrideDropped = ::logOrphanOverride,
                )
            }.flowOn(Dispatchers.Default)
        }
        return occurrence.flatMapLatest { event ->
            if (event == null) return@flatMapLatest flowOf(null)
            combine(
                contactsLookup.observeContacts(event.contactEmails, event.accountId),
                observeResolvedLocation(event.location, event.accountId),
            ) { contacts, location ->
                event.copy(content = event.content.withContacts(contacts, location))
            }
        }
    }

    private fun observeResolvedLocation(location: Location?, accountId: AccountId): Flow<Location?> = when (location) {
        is Location.BookableRoom -> {
            bookableResourceLookup.observeResource(accountId, location.uuid).map { location.copy(resource = it) }
        }
        is Location.Place, null -> flowOf(location)
    }

    fun observeEvent(eventId: EventId): Flow<Event?> {
        return eventDao.observeEventWithCalendar(eventId).map(EventWithCalendarEntity?::toDomainEvent)
    }

    suspend fun getAccountIdByEventId(eventId: EventId): AccountId {
        return accountDao.getAccountIdByEventId(eventId) ?: error("Event $eventId not found")
    }

    suspend fun createEvent(credentials: DavAccount, data: EventEditData, notifyAttendees: Boolean): OccurrenceId {
        val now = Clock.System.now().toICalUtcDateTime()
        val built = caldavClient.buildEventIcs(data.toRemoteEdit(stamp = now, previous = null))
        val ref = caldavClient.createEvent(credentials, data.calendarId.url, built.icsData, notifyAttendees)
        val eventId = persistWrite(credentials, data.calendarId, written = built, ref = ref)
        // Update the calendar visibility if the event is created in a hidden calendar.
        calendarDao.ensureCalendarVisible(data.calendarId)
        return OccurrenceId.Master(eventId)
    }

    suspend fun updateEvent(
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        eventId: EventId,
        data: EventEditData,
        notifyAttendees: Boolean,
    ): EventId? {
        val initial = eventDao.getEventWithRawIcs(eventId) ?: return null
        val before = initial.event.toEditData().copy(alarms = AlarmListEdit.Replace(initial.event.content.alarms.toDomain()))
        return retryResourceWrite(
            credentials = sourceCredentials,
            initial = initial,
            retryAllowed = data.calendarId == initial.event.calendarId,
        ) { snapshot, conflict ->
            val (entity, previousIcs) = snapshot
            val edit = if (conflict == null) data else rebaseEdit(before, data, entity.toEditData())
            val now = Clock.System.now().toICalUtcDateTime()
            // Reparse the patched ICS so persistence uses the exact resource sent on this attempt.
            val patched = caldavClient.patchEventIcs(
                icsData = previousIcs,
                edit = edit.toRemoteEdit(stamp = now, previous = entity, alarmOrigin = initial.event.content.alarms),
            )
            writePatchedEvent(
                sourceCredentials,
                destinationCredentials,
                eventId,
                entity,
                edit,
                patched,
                notifyAttendees,
            )
        }
    }

    /** Send a patched resource off, moving it to another calendar when that is what the edit asks. */
    private suspend fun writePatchedEvent(
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        eventId: EventId,
        entity: EventEntity,
        data: EventEditData,
        patched: RemoteDavEvent,
        notifyAttendees: Boolean,
    ): EventId {
        return if (data.calendarId == entity.calendarId) {
            val ref = updateEventRemote(sourceCredentials, eventId, entity.etag, patched.icsData, notifyAttendees)
            persistWrite(sourceCredentials, entity.calendarId, written = patched, ref = ref)
        } else {
            updateCrossCalendarEvent(sourceCredentials, destinationCredentials, entity, data, patched, notifyAttendees)
        }
    }

    suspend fun deleteEvent(credentials: DavAccount, eventId: EventId) {
        eventDao.getEvent(eventId)?.let { event ->
            deleteEventWithPreconditionRetry(
                credentials = credentials,
                eventId = eventId,
                calendarId = event.calendarId,
                etag = event.etag,
            )
        }
    }

    /**
     * Delete what [target] designates: the whole resource, or as far along its series as the scope it
     * carries reaches.
     *
     * A scoped delete is refused unless the target still names a live occurrence: the id travels
     * through clients as a string ([OccurrenceId.parse]), and both scoped paths read the date it
     * carries as a pivot, so a stale one would bound the series on a slot it never had. Revalidate
     * against the refreshed snapshot on retry. An already excluded single occurrence needs no write;
     * a missing truncation pivot is a conflict because the remaining tail may still exist.
     */
    suspend fun deleteEvent(credentials: DavAccount, target: OccurrenceTarget) {
        if (target !is OccurrenceTarget.Recurring) return deleteEvent(credentials, target.occurrenceId.masterId)
        val occurrenceId = target.recurrenceId
        if (target.scope == RecurrenceScope.AllOccurrences) return deleteEvent(credentials, occurrenceId.masterId)

        val initial = eventDao.getEventWithRawIcs(occurrenceId.masterId) ?: return
        retryResourceWrite(credentials, initial, missingIsSuccess = true) { snapshot, conflict ->
            if (!namesALiveOccurrence(occurrenceId, snapshot)) {
                if (conflict != null && target.scope == RecurrenceScope.ThisAndFollowing) throw conflict
                return@retryResourceWrite
            }
            when (target.scope) {
                RecurrenceScope.ThisOccurrence -> excludeOccurrence(credentials, occurrenceId, snapshot)
                RecurrenceScope.ThisAndFollowing -> truncateSeriesFrom(credentials, occurrenceId, snapshot, notifyAttendees = true)
                RecurrenceScope.AllOccurrences -> error("Whole-resource deletes are handled separately")
            }
        }
    }

    /** Whether the series still hands [occurrenceId] out, using the write snapshot when provided. */
    private suspend fun namesALiveOccurrence(
        occurrenceId: OccurrenceId.Recurrence,
        snapshot: EventWithRawIcs? = null,
    ): Boolean {
        val relation = if (snapshot == null) {
            eventDao.getEventWithCalendar(occurrenceId.masterId) ?: return false
        } else {
            val calendar = calendarDao.findById(snapshot.event.calendarId) ?: return false
            EventWithCalendarEntity(event = snapshot.event, calendar = calendar, overrides = snapshot.overrides)
        }
        return relation.toDomainEventWithOverrides().resolveOccurrence(
            occurrenceId = occurrenceId,
            timeZone = TimeZone.currentSystemDefault(),
            onExpansionTruncated = ::logTruncatedExpansion,
            onOrphanOverrideDropped = ::logOrphanOverride,
        ) != null
    }

    /**
     * Exclude one occurrence from its series: its date joins the master's `EXDATE`, and the override
     * redefining it — if any — is dropped in the very same PUT, so the resource never holds an
     * instance the rule no longer generates.
     */
    private suspend fun excludeOccurrence(
        credentials: DavAccount,
        occurrenceId: OccurrenceId.Recurrence,
        snapshot: EventWithRawIcs,
    ) {
        val masterId = occurrenceId.masterId
        val (entity, previousIcs, overrides) = snapshot
        val editData = entity.toEditData()
        val excluded = occurrenceId.recurrenceKey.toIcalDateValue(editData.timing) ?: return

        val now = Clock.System.now().toICalUtcDateTime()
        val patched = caldavClient.patchEventIcs(
            previousIcs,
            editData.toRemoteEdit(
                stamp = now,
                previous = entity,
                exDates = DateListEdit.Set(entity.exDates + excluded),
                droppedOverrides = listOf(occurrenceId.recurrenceKey),
                knownOverrides = overrides,
            ),
        )
        val ref = updateEventRemote(credentials, masterId, entity.etag, patched.icsData, notifyAttendees = true)
        persistWrite(credentials, entity.calendarId, written = patched, ref = ref)
    }

    /**
     * End the series right before [occurrenceId]: the rule is bounded on the preceding instance and
     * everything the dropped tail carried — its `EXDATE`/`RDATE` values and its overrides — goes in
     * the very same PUT, so no exception outlives the instances it applied to.
     *
     * When nothing at all precedes the pivot the whole resource is deleted instead: no recurrence
     * set describes a series with no instance.
     */
    private suspend fun truncateSeriesFrom(
        credentials: DavAccount,
        occurrenceId: OccurrenceId.Recurrence,
        snapshot: EventWithRawIcs,
        notifyAttendees: Boolean,
    ) {
        val masterId = occurrenceId.masterId
        val (entity, previousIcs, overrides) = snapshot
        val editData = entity.toEditData()
        val timing = editData.timing
        val zone = TimeZone.currentSystemDefault()
        val pivotStart = occurrenceId.recurrenceKey.toLocalStart(timing, zone) ?: return
        val truncated = timing.truncateBefore(pivotStart, zone)
            ?: return deleteEventRemoteAndLocal(credentials, masterId, entity.etag, notifyAttendees)

        val now = Clock.System.now().toICalUtcDateTime()
        val patched = caldavClient.patchEventIcs(
            previousIcs,
            editData.copy(timing = timing.copy(recurrenceRule = truncated.rule)).toRemoteEdit(
                stamp = now,
                previous = entity,
                exDates = DateListEdit.Set(timing.exDates.filter { it.startsBefore(pivotStart, timing) }),
                rDates = DateListEdit.Set(timing.rDates.filter { it.startsBefore(pivotStart, timing) }),
                droppedOverrides = overrides
                    .map(EventOverrideEntity::recurrenceKey)
                    .filterNot { it.startsBefore(pivotStart, timing) },
                knownOverrides = overrides,
            ),
        )
        val ref = updateEventRemote(credentials, masterId, entity.etag, patched.icsData, notifyAttendees)
        persistWrite(credentials, entity.calendarId, written = patched, ref = ref)
    }

    /**
     * Apply [data] to what [target] designates: the whole resource — which is all a plain event, and
     * a series named by its master, can mean — or as far along the series as the scope it carries.
     */
    suspend fun updateEvent(
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        target: OccurrenceTarget,
        data: EventEditData,
        notifyAttendees: Boolean,
    ): OccurrenceId? {
        val written = when (target) {
            is OccurrenceTarget.Recurring ->
                updateRecurringEvent(target, sourceCredentials, destinationCredentials, data, notifyAttendees)
            else -> updateEvent(
                sourceCredentials,
                destinationCredentials,
                target.occurrenceId.masterId,
                data,
                notifyAttendees,
            )?.let(OccurrenceId::Master)
        }

        calendarDao.ensureCalendarVisible(data.calendarId)
        return written
    }

    private suspend fun updateRecurringEvent(
        target: OccurrenceTarget.Recurring,
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        data: EventEditData,
        notifyAttendees: Boolean,
    ): OccurrenceId? {
        val occurrenceId = target.recurrenceId
        return when (target.scope) {
            RecurrenceScope.AllOccurrences ->
                updateSeriesFrom(sourceCredentials, destinationCredentials, occurrenceId, data, notifyAttendees)
                    ?.let(OccurrenceId::Master)
            RecurrenceScope.ThisOccurrence -> overrideOccurrence(sourceCredentials, occurrenceId, data, notifyAttendees)
            RecurrenceScope.ThisAndFollowing ->
                splitSeriesAt(sourceCredentials, destinationCredentials, occurrenceId, data, notifyAttendees)
                    ?.let(OccurrenceId::Master)
        }
    }

    /**
     * Split the series at [occurrenceId]: the instances from there on leave for a resource of their
     * own carrying [data], while the master is ended right before the pivot.
     *
     * RFC 5545 gives a series a single `RRULE` (§3.8.5.3), so a tail that reads differently cannot
     * stay in place. The new resource is written first: should the second request fail, the tail then
     * shows twice — visible, and undoable — where the other order would have lost it outright.
     *
     * Everything the tail carried travels with it, its `EXDATE`/`RDATE` values and its overrides, each
     * moved by however far the edit moved the pivot so they go on designating what they designated.
     *
     * Refused when the rule does not generate the pivot, see [SeriesSplit.pivotFollowsTheRule].
     * Once the tail is created, the head must use the original snapshot and ETag. A conflict is
     * surfaced instead of truncating a newer version whose changes were never carried into the tail.
     */
    private suspend fun splitSeriesAt(
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        occurrenceId: OccurrenceId.Recurrence,
        data: EventEditData,
        notifyAttendees: Boolean,
    ): EventId? {
        val masterId = occurrenceId.masterId
        val snapshot = eventDao.getEventWithRawIcs(masterId) ?: return null
        val (entity, sourceIcs, overrides) = snapshot
        val master = entity.toEditData().timing
        val zone = TimeZone.currentSystemDefault()
        val pivotStart = occurrenceId.recurrenceKey.toLocalStart(master, defaultZone = zone) ?: return null
        // A stale target: the instance was excluded since, so there is no longer anything to split there.
        if (master.excludes(pivotStart)) return null
        val split = master.splitAt(pivotStart, defaultZone = zone)
        // Nothing precedes the pivot, so there is no head to leave behind: the whole series is moving.
        if (split.head == null) {
            return updateSeriesFrom(sourceCredentials, destinationCredentials, occurrenceId, data, notifyAttendees)
        }
        require(split.pivotFollowsTheRule) {
            "Cannot split $masterId at an occurrence its rule does not generate: re-anchoring on it would move the rest"
        }

        // The tail stands for the pivot, so a detached pivot is what it has to be seeded from.
        val pivotSeed = overrides.firstOrNull { it.recurrenceKey == occurrenceId.recurrenceKey }
        // The alarms the edit names were read from the occurrence it was prepared on, unless it leaves
        // them to the master, see [statingAlarmsOf].
        val seedContent = pivotSeed?.content ?: entity.content
        val alarmOrigin = if (data.alarms is AlarmListEdit.Replace) seedContent.alarms else entity.content.alarms
        val tailId = createTail(
            destinationCredentials,
            tail = SeriesTail.of(master, pivotStart, edit = data.statingAlarmsOf(entity), split),
            carried = overrides.mapNotNull { it.carriedAfter(pivotStart, master) },
            source = SeriesSource(sourceIcs, pivotSeed?.toRemoteRecurrenceId(master)),
            seedContent = seedContent,
            alarmOrigin = alarmOrigin,
            notifyAttendees = notifyAttendees,
        )

        // What the master keeps is exactly what a "delete this and following" would have left it.
        truncateSeriesFrom(sourceCredentials, occurrenceId, snapshot, notifyAttendees)
        return tailId
    }

    /**
     * This edit with its alarms spelled out from [master], for a resource that does not exist yet.
     *
     * [AlarmListEdit.Preserve] leaves a resource's own `VALARM`s alone, which a tail about to be created
     * has none of: left as is, it would be born without the alarms the series carries.
     *
     * Restating them goes through the domain model, which a `VALARM` whose `TRIGGER` is malformed cannot
     * be read into: such an alarm survives every edit that patches the resource in place, but not a split,
     * whose tail is built from scratch. It is invisible to the whole app already, [toDomain]
     * being how alarms are read everywhere, so the tail is born without it rather than the split refused.
     */
    private fun EventEditData.statingAlarmsOf(master: EventEntity): EventEditData = when (alarms) {
        is AlarmListEdit.Replace -> this
        AlarmListEdit.Preserve -> copy(
            alarms = AlarmListEdit.Replace(master.content.alarms.toDomain()),
        )
    }

    /**
     * Write [tail] as a resource of its own, the [carried] overrides included.
     *
     * Both are seeded from the VEVENTs they stand for in [source], so they keep what [EventEditData]
     * cannot represent — `STATUS`, custom properties. [seedContent] is the tail's seed as stored, and
     * [alarmOrigin] the stored alarms its stated ones take their hidden properties back from.
     */
    private suspend fun createTail(
        credentials: DavAccount,
        tail: SeriesTail,
        carried: List<CarriedOverride>,
        source: SeriesSource,
        seedContent: EventContentEntity,
        alarmOrigin: List<AlarmEntity>,
        notifyAttendees: Boolean,
    ): EventId {
        val stamp = Clock.System.now().toICalUtcDateTime()
        val built = caldavClient.buildEventIcs(
            edit = tail.toRemoteEdit(stamp, seedContent, alarmOrigin),
            seed = source.pivotSeed(),
        )
        val tailAlarms = tail.data.alarms.statedAlarms.toEntities(alarmOrigin, tail.data.title)
        val resource = carryOverridesInto(built, carried, tail, tailAlarms, stamp, source)
        val calendarId = tail.data.calendarId

        val ref = caldavClient.createEvent(credentials, calendarUrl = calendarId.url, resource.icsData, notifyAttendees)
        return persistWrite(credentials, calendarId, written = resource, ref = ref)
    }

    /** The [carried] overrides the [tail] takes over, redefined instance by instance in [built]. */
    private suspend fun carryOverridesInto(
        built: RemoteDavEvent,
        carried: List<CarriedOverride>,
        tail: SeriesTail,
        tailAlarms: List<AlarmEntity>,
        stamp: String,
        source: SeriesSource,
    ): RemoteDavEvent {
        var resource = built
        carried.forEach { (override, slot) ->
            // The slot is resolved against the master, then re-encoded in the tail's own DTSTART form.
            val recurrenceId = slot.shiftedBy(tail.delta).toRemoteRecurrenceId(master = tail.data.timing)
            val moved = override.toEditData(tail.data.calendarId)
                .let {
                    it.copy(
                        timing = it.timing.shiftedBy(tail.delta),
                        // Stated, not preserved: the tail's own alarms are not the ones it carries.
                        alarms = AlarmListEdit.Replace(override.content.alarms.toDomain()),
                    )
                }
            resource = caldavClient.upsertOverrideIcs(
                resource.icsData,
                recurrenceId,
                edit = moved.toOverrideEdit(
                    stamp = stamp,
                    previousColorArgb = tail.data.eventColor?.argb,
                    previousDescription = override.content.description,
                    previousMeetRoomUrl = override.content.meetRoomUrl,
                    previousLocation = override.content.location,
                    previousAlarms = tailAlarms,
                    previousAttendees = override.content.attendees,
                    previousOrganizer = override.content.organizer,
                    previousClassification = override.content.classification,
                    alarmOrigin = override.content.alarms,
                ),
                // Cloned from the VEVENT it already is, so its own content survives the move.
                seed = RemoteVeventSeed(source.ics, override.toRemoteRecurrenceId(master = tail.master)),
            )
        }

        return resource
    }

    /**
     * The edit that would leave the instance [occurrenceId] designates exactly as it stands, ready to
     * be handed back to [updateEvent] with whichever fields the user changed.
     *
     * Read from the stored resource rather than from the domain [Event]: an event reads its colour
     * already resolved against its calendar, which would write the calendar's colour onto the event as
     * if it were its own, and its alarms already projected, which drops the ones whose trigger cannot
     * be read. Alarms are therefore left to the resource, see [AlarmListEdit.Preserve].
     *
     * The timing is the slot the occurrence is *displayed* on, which is what [updateEvent] expects of an
     * edit prepared on an occurrence, carrying the master's rule so that a whole-series edit keeps the
     * recurrence it did not touch.
     *
     * A bookable room comes with its resource as stored locally.
     */
    suspend fun getEditData(occurrenceId: OccurrenceId): EventEditData? {
        val data = getStoredEditData(occurrenceId) ?: return null
        val room = data.location as? Location.BookableRoom ?: return data
        val accountId = accountDao.getAccountIdByEventId(occurrenceId.masterId) ?: return data
        val resource = bookableResourceLookup.observeResource(accountId, room.uuid).first()
        return data.copy(location = room.copy(resource = resource))
    }

    /**
     * The raw ICS of the resource [occurrenceId] belongs to, as last received from or written to the server.
     * An occurrence of a series yields the whole resource: its master and every `RECURRENCE-ID` override.
     */
    suspend fun getIcs(occurrenceId: OccurrenceId): String? = eventDao.getRawIcs(occurrenceId.masterId)

    /** The events [ics] holds, one per UID, sorted by start in [timeZone]; those it can't read are left out. */
    suspend fun parseIcs(ics: String, timeZone: TimeZone): ParsedIcs {
        val split = caldavClient.splitIcs(ics)
        if (split.unreadableCount > 0) {
            crashReport.capture(
                message = "Skip unreadable imported events",
                data = mapOf("count" to split.unreadableCount.toString()),
                level = CrashReportLevel.Warning,
            )
        }
        val existingUids = split.events.map { it.uid }.chunked(UID_LOOKUP_BATCH_SIZE).flatMapTo(mutableSetOf()) {
            eventDao.getExistingUids(it)
        }
        val events = split.events.mapNotNull { event ->
            currentCoroutineContext().ensureActive()
            runCatching { prepareImport(event, alreadyImported = event.uid in existingUids) }
                .cancellable()
                .onFailure {
                    crashReport.capture(message = "Skip imported event", exception = it, data = mapOf(event.uidToLog()))
                }
                .getOrNull()
        }
        val skippedCount = split.skippedDuplicateCount + split.unreadableCount + split.events.size - events.size
        return ParsedIcs(events.sortedBy { it.timing.startInstant(timeZone) }, skippedCount)
    }

    private suspend fun prepareImport(event: RemoteDavEvent, alreadyImported: Boolean): ImportableEvent = with(crashReport) {
        caldavClient.prepareImportIcs(event.icsData, event.importCleanup()).toImportableEvent(alreadyImported)
    }

    /**
     * Create [event] in [calendarId], unless an event with its UID is stored by now or the calendar holds it.
     * Once created on the server, it is imported even if storing it fails: the next sync brings it.
     */
    suspend fun importEvent(credentials: DavAccount, calendarId: CalendarId, event: ImportableEvent): ImportOutcome =
        importMutex.withLock {
            if (eventDao.getExistingUids(listOf(event.uid)).isNotEmpty()) return@withLock ImportOutcome.AlreadyImported
            when (val imported = caldavClient.importEvent(credentials, calendarId.url, event.uid, event.icsData)) {
                RemoteImportedEvent.AlreadyExists -> return@withLock ImportOutcome.AlreadyImported
                is RemoteImportedEvent.Created -> {
                    runCatching { persistWrite(credentials, calendarId, written = imported.event, ref = imported.ref) }
                        .cancellable()
                        .onFailure {
                            crashReport.capture(
                                message = "Store imported event",
                                exception = it,
                                data = mapOf(event.toLog()),
                            )
                        }
                }
            }
            calendarDao.ensureCalendarVisible(calendarId)
            ImportOutcome.Imported
        }

    private suspend fun getStoredEditData(occurrenceId: OccurrenceId): EventEditData? {
        val entity = eventDao.getEvent(occurrenceId.masterId) ?: return null
        if (occurrenceId !is OccurrenceId.Recurrence) return entity.toEditData()
        val override = eventDao.getOverrideOf(occurrenceId.masterId, occurrenceId.recurrenceKey)
        return occurrenceEditData(entity, occurrenceId, override)
    }

    private fun occurrenceEditData(
        entity: EventEntity,
        occurrenceId: OccurrenceId.Recurrence,
        override: EventOverrideEntity?,
    ): EventEditData? {
        val master = entity.toEditData()
        if (override != null) {
            val redefined = override.toEditData(entity.calendarId)
            return redefined.copy(
                timing = redefined.timing.copy(
                    recurrenceRule = master.timing.recurrenceRule,
                    rDates = master.timing.rDates,
                    exDates = master.timing.exDates,
                ),
            )
        }

        val zone = TimeZone.currentSystemDefault()
        val start = occurrenceId.recurrenceKey.toLocalStart(master.timing, defaultZone = zone) ?: return null
        // The end the expansion gives this slot, so the edit opens on the times the occurrence is shown with.
        val masterTiming = MasterTiming.of(master.timing, defaultZone = zone)
        val (end, _) = masterTiming.occurrenceEnd(start, masterTiming.resolvedStartInstant(start))

        return master.copy(timing = master.timing.copy(bounds = master.timing.bounds.movedTo(start, end)))
    }

    /**
     * Apply to the whole series an edit prepared on one of its occurrences: [data] carries that
     * occurrence's slot, so its timing is first expressed back on the master (see [rebasedOnto]).
     *
     * [data] starts from what the occurrence showed, a detached override's own fields included, so only
     * the fields changed from it are written (see [withSeriesChanges]): to the master, and to each
     * override in the same resource, so the series and its exceptions never disagree between two requests.
     */
    private suspend fun updateSeriesFrom(
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        occurrenceId: OccurrenceId.Recurrence,
        data: EventEditData,
        notifyAttendees: Boolean,
    ): EventId? {
        val initial = eventDao.getEventWithRawIcs(occurrenceId.masterId) ?: return null
        val originOverride = initial.overrides.firstOrNull { it.recurrenceKey == occurrenceId.recurrenceKey }
        val originAlarms = (originOverride?.content ?: initial.event.content).alarms
        val origin = occurrenceEditData(initial.event, occurrenceId, originOverride)
            ?.copy(alarms = AlarmListEdit.Replace(originAlarms.toDomain())) ?: return null
        return retryResourceWrite(
            credentials = sourceCredentials,
            initial = initial,
            retryAllowed = data.calendarId == initial.event.calendarId,
        ) { snapshot, conflict ->
            val currentOverride = snapshot.overrides.firstOrNull { it.recurrenceKey == occurrenceId.recurrenceKey }
            val effective = if (conflict == null) data else {
                if (!namesALiveOccurrence(occurrenceId, snapshot)) throw conflict
                val current = occurrenceEditData(snapshot.event, occurrenceId, currentOverride) ?: throw conflict
                rebaseEdit(origin, data, current)
            }
            writeSeriesFrom(
                sourceCredentials = sourceCredentials,
                destinationCredentials = destinationCredentials,
                occurrenceId = occurrenceId,
                snapshot = snapshot,
                shown = origin,
                requested = data,
                data = effective,
                shownAlarms = originAlarms,
                notifyAttendees = notifyAttendees,
            )
        }
    }

    /** Write one snapshot, propagating only the original edit's changes even after a refresh. */
    private suspend fun writeSeriesFrom(
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        occurrenceId: OccurrenceId.Recurrence,
        snapshot: EventWithRawIcs,
        shown: EventEditData,
        requested: EventEditData,
        data: EventEditData,
        shownAlarms: List<AlarmEntity>,
        notifyAttendees: Boolean,
    ): EventId? {
        val masterId = occurrenceId.masterId
        val (entity, previousIcs, overrides) = snapshot
        val before = entity.toEditData()
        val masterTiming = before.timing
        val zone = TimeZone.currentSystemDefault()
        val shownOverride = overrides.firstOrNull { it.recurrenceKey == occurrenceId.recurrenceKey }
        val shownStart = shownOverride?.content?.timing?.dtStart
            ?: occurrenceId.recurrenceKey.toLocalStart(masterTiming, zone)
            ?: return null

        val after = data.copy(timing = data.timing.rebasedOnto(masterTiming, shownStart, defaultZone = zone))
        val masterBase = before.copy(timing = after.timing, calendarId = after.calendarId)
        val masterEdit = masterBase.withSeriesChanges(shown, requested) ?: masterBase
        val now = Clock.System.now().toICalUtcDateTime()
        val masterRemoteEdit = masterEdit.toRemoteEdit(stamp = now, previous = entity, alarmOrigin = shownAlarms)
        var patched = caldavClient.patchEventIcs(previousIcs, masterRemoteEdit)

        overrides.forEach { override ->
            val carried = override.toEditData(entity.calendarId).withSeriesChanges(shown, requested) ?: return@forEach
            patched = caldavClient.upsertOverrideIcs(
                patched.icsData,
                override.toRemoteRecurrenceId(masterTiming),
                carried.toOverrideEdit(
                    stamp = now,
                    previousColorArgb = override.content.colorArgb,
                    previousDescription = override.content.description,
                    previousMeetRoomUrl = override.content.meetRoomUrl,
                    previousLocation = override.content.location,
                    previousAlarms = override.content.alarms,
                    previousAttendees = override.content.attendees,
                    previousOrganizer = override.content.organizer,
                    previousClassification = override.content.classification,
                    alarmOrigin = shownAlarms,
                ),
            )
        }

        return writePatchedEvent(
            sourceCredentials,
            destinationCredentials,
            masterId,
            entity,
            masterEdit,
            patched,
            notifyAttendees,
        )
    }

    /**
     * Redefine one occurrence, as an override VEVENT living in its master's resource: the instance is
     * addressed by the `RECURRENCE-ID` the resource already names it with, and the whole object —
     * master and every override — is PUT back in one request.
     *
     * The calendar cannot change: an override has no resource of its own to move.
     */
    private suspend fun overrideOccurrence(
        credentials: DavAccount,
        occurrenceId: OccurrenceId.Recurrence,
        data: EventEditData,
        notifyAttendees: Boolean,
    ): OccurrenceId? {
        val initial = eventDao.getEventWithRawIcs(occurrenceId.masterId) ?: return null
        require(data.calendarId == initial.event.calendarId) {
            "Cannot move a single occurrence to another calendar: its override lives in ${occurrenceId.masterId}"
        }
        val originOverride = initial.overrides.firstOrNull { it.recurrenceKey == occurrenceId.recurrenceKey }
        val originAlarms = (originOverride?.content ?: initial.event.content).alarms
        val origin = occurrenceEditData(initial.event, occurrenceId, originOverride)
            ?.copy(alarms = AlarmListEdit.Replace(originAlarms.toDomain())) ?: return null
        return retryResourceWrite(credentials, initial) { snapshot, conflict ->
            val existing = snapshot.overrides.firstOrNull { it.recurrenceKey == occurrenceId.recurrenceKey }
            val edit = if (conflict == null) data else {
                if (!namesALiveOccurrence(occurrenceId, snapshot)) throw conflict
                val current = occurrenceEditData(snapshot.event, occurrenceId, existing) ?: throw conflict
                rebaseEdit(origin, data, current)
            }
            writeOverride(credentials, occurrenceId, snapshot, existing, edit, originAlarms, notifyAttendees)
        }
    }

    private suspend fun writeOverride(
        credentials: DavAccount,
        occurrenceId: OccurrenceId.Recurrence,
        snapshot: EventWithRawIcs,
        existing: EventOverrideEntity?,
        data: EventEditData,
        originAlarms: List<AlarmEntity>,
        notifyAttendees: Boolean,
    ): OccurrenceId? {
        val masterId = occurrenceId.masterId
        val (entity, previousIcs) = snapshot
        val masterTiming = entity.toEditData().timing
        val recurrenceId = existing?.toRemoteRecurrenceId(masterTiming)
            ?: occurrenceId.recurrenceKey.toRemoteRecurrenceId(masterTiming)
            ?: return null

        val shown = existing?.content ?: entity.content
        val now = Clock.System.now().toICalUtcDateTime()
        val patched = caldavClient.upsertOverrideIcs(
            previousIcs,
            recurrenceId,
            data.toOverrideEdit(
                stamp = now,
                previousColorArgb = shown.colorArgb,
                previousDescription = shown.description,
                previousMeetRoomUrl = shown.meetRoomUrl,
                previousLocation = shown.location,
                previousAlarms = shown.alarms,
                previousAttendees = shown.attendees,
                previousOrganizer = shown.organizer,
                previousClassification = shown.classification,
                alarmOrigin = originAlarms,
            ),
        )
        val ref = updateEventRemote(credentials, masterId, entity.etag, patched.icsData, notifyAttendees)
        persistWrite(credentials, entity.calendarId, written = patched, ref = ref)
        return occurrenceId
    }

    /**
     * Answer the invitation as [reply], for the whole resource or as far along the series as [target] says.
     *
     * Only the user's `PARTSTAT` changes, the server relaying it to the organizer (RFC 6638 §3.2.2).
     * The server may rewrite the attendee's copy once the organizer got the reply, after the write
     * returned: on a precondition failure, the version it now holds is stored and answered again, unless
     * it no longer invites the user.
     */
    suspend fun updateParticipationStatus(credentials: DavAccount, target: OccurrenceTarget, reply: ParticipationReply) {
        val scope = (target as? OccurrenceTarget.Recurring)?.scope
        require(scope != RecurrenceScope.ThisAndFollowing) { "An attendee cannot split the series of the organizer" }

        val masterId = target.occurrenceId.masterId
        val emails = accountDao.getAccount(getAccountIdByEventId(masterId))?.emails.orEmpty()
        try {
            answerInvitation(credentials, target, reply, emails)
        } catch (e: CaldavHttpException) {
            if (e.statusCode != HttpStatusCode.PreconditionFailed.value) throw e
            if (!storeServerVersion(credentials, masterId, conflict = e)) throw e
            if (!isInvited(target, emails)) return
            if (!answerInvitation(credentials, target, reply, emails)) throw e
        }
    }

    private suspend fun isInvited(target: OccurrenceTarget, emails: List<String>): Boolean {
        val masterId = target.occurrenceId.masterId
        val master = eventDao.getEvent(masterId) ?: return false
        val contents = if (target is OccurrenceTarget.Recurring && target.scope == RecurrenceScope.ThisOccurrence) {
            listOf(eventDao.getOverrideOf(masterId, target.recurrenceId.recurrenceKey)?.content ?: master.content)
        } else {
            listOf(master.content) + eventDao.getOverridesOf(masterId).map { it.content }
        }
        return contents.any { content ->
            content.attendees.any { attendee -> emails.any { it.equals(attendee.email, ignoreCase = true) } }
        }
    }

    private suspend fun storeServerVersion(credentials: DavAccount, eventId: EventId, conflict: Throwable): Boolean {
        val calendarId = eventDao.getEvent(eventId)?.calendarId ?: return false
        val stored = runCatching { caldavClient.getEventsByUrls(credentials, calendarId.url, listOf(eventId.url)).singleOrNull() }
            .cancellable()
            .onFailure(conflict::addSuppressed)
            .getOrNull() ?: return false
        eventDao.upsertEventWithRawIcs(
            with(crashReport) {
                stored.toSyncedUpsert(ref = RemoteDavEventRef(url = eventId.url, etag = stored.etag), calendarId = calendarId)
            },
        )
        return true
    }

    /**
     * Retry one resource write at most once after a 412. Only a successful empty multiget means the
     * resource is gone; a failed or ambiguous fetch retains the original conflict.
     * The second attempt is not caught, and multi-resource operations must not enter this helper.
     */
    private suspend fun <T> withPreconditionRetry(
        credentials: DavAccount,
        eventId: EventId,
        calendarId: CalendarId,
        missingIsSuccess: Boolean,
        firstAttempt: suspend () -> T,
        retry: suspend (RemoteDavEvent, CaldavHttpException) -> T,
    ): T {
        try {
            return firstAttempt()
        } catch (conflict: CaldavHttpException) {
            if (conflict.statusCode != HttpStatusCode.PreconditionFailed.value) throw conflict
            val events = runCatching {
                caldavClient.getEventsByUrls(credentials, calendarId.url, listOf(eventId.url))
            }.cancellable()
                .onFailure(conflict::addSuppressed)
                .getOrElse { throw conflict }
            if (events.isEmpty()) {
                // TODO: When missingIsSuccess is true, delete the local event and return
                //  only if the remote resource is confirmed missing. An empty multiget
                //  result is not sufficient, as missing calendar data and unparseable
                //  ICS are filtered out by the CalDAV bridge.
                throw conflict
            }
            val remote = events.singleOrNull() ?: throw conflict
            if (remote.etag.isEmpty()) throw conflict
            return retry(remote, conflict)
        }
    }

    /** Rebuild and persist the operation from the same snapshot as its conditional PUT. */
    private suspend fun <T> retryResourceWrite(
        credentials: DavAccount,
        initial: EventWithRawIcs,
        retryAllowed: Boolean = true,
        missingIsSuccess: Boolean = false,
        write: suspend (EventWithRawIcs, CaldavHttpException?) -> T,
    ): T {
        if (!retryAllowed) return write(initial, null)
        val eventId = initial.event.id
        val calendarId = initial.event.calendarId
        return withPreconditionRetry(
            credentials = credentials,
            eventId = eventId,
            calendarId = calendarId,
            missingIsSuccess = missingIsSuccess,
            firstAttempt = { write(initial, null) },
        ) { remote, conflict ->
            val refreshed = with(crashReport) {
                remote.toSyncedUpsert(ref = RemoteDavEventRef(url = eventId.url, etag = remote.etag), calendarId = calendarId)
            }
            eventDao.upsertEventWithRawIcs(refreshed)
            write(refreshed, conflict)
        }
    }

    /**
     * Replay only fields changed from the first write snapshot, not the full stale form. For a field
     * changed on both sides the requested value wins (bounds and lists are edited as units).
     * Recurrence dates are owned by the series.
     * A form already stale before the first snapshot needs a caller-provided baseline to detect it.
     */
    private fun rebaseEdit(before: EventEditData, requested: EventEditData, current: EventEditData): EventEditData {
        val carried = current.withSeriesChanges(before, requested) ?: current
        return carried.copy(
            timing = current.timing.copy(
                bounds = if (requested.timing.bounds != before.timing.bounds) requested.timing.bounds else current.timing.bounds,
                recurrenceRule = if (requested.timing.recurrenceRule != before.timing.recurrenceRule) {
                    requested.timing.recurrenceRule
                } else {
                    current.timing.recurrenceRule
                },
            ),
            calendarId = if (requested.calendarId != before.calendarId) requested.calendarId else current.calendarId,
        )
    }

    /** A whole-resource delete is idempotent when the server confirms its absence. */
    private suspend fun deleteEventWithPreconditionRetry(
        credentials: DavAccount,
        eventId: EventId,
        calendarId: CalendarId,
        etag: String,
    ) {
        withPreconditionRetry(
            credentials = credentials,
            eventId = eventId,
            calendarId = calendarId,
            missingIsSuccess = true,
            firstAttempt = { deleteEventRemoteAndLocal(credentials, eventId, etag, notifyAttendees = true) },
        ) { remote, _ ->
            deleteEventRemoteAndLocal(credentials, eventId, remote.etag, notifyAttendees = true)
        }
    }

    private suspend fun deleteEventRemoteAndLocal(
        credentials: DavAccount,
        eventId: EventId,
        etag: String,
        notifyAttendees: Boolean,
    ) {
        deleteEventRemote(credentials, eventId, etag, notifyAttendees)
        eventDao.deleteEvent(eventId)
    }

    private suspend fun updateEventRemote(
        credentials: DavAccount,
        eventId: EventId,
        etag: String,
        icsData: String,
        notifyAttendees: Boolean,
    ): RemoteDavEventRef {
        return caldavClient.updateEvent(
            credentials = credentials,
            eventUrl = eventId.url,
            etag = etag,
            icsData = icsData,
            notifyAttendees = notifyAttendees,
        )
    }

    private suspend fun deleteEventRemote(credentials: DavAccount, eventId: EventId, etag: String, notifyAttendees: Boolean) {
        caldavClient.deleteEvent(
            credentials = credentials,
            eventUrl = eventId.url,
            etag = etag,
            notifyAttendees = notifyAttendees,
        )
    }

    /** Whether there was something to answer: the event and, for a single occurrence, that occurrence. */
    private suspend fun answerInvitation(
        credentials: DavAccount,
        target: OccurrenceTarget,
        reply: ParticipationReply,
        emails: List<String>,
    ): Boolean {
        val masterId = target.occurrenceId.masterId
        val (entity, previousIcs) = eventDao.getEventWithRawIcs(masterId) ?: return false
        val replyScope = when {
            target is OccurrenceTarget.Recurring && target.scope == RecurrenceScope.ThisOccurrence ->
                occurrenceReplyScope(target.recurrenceId, entity)
            else -> RemoteReplyScope.Series
        } ?: return false

        val patched = caldavClient.setParticipationStatus(
            icsData = previousIcs,
            scope = replyScope,
            emails = emails,
            partStat = reply.toStatus().icalValue,
            stamp = Clock.System.now().toICalUtcDateTime(),
        )
        val ref = updateEventRemote(
            credentials = credentials,
            eventId = masterId,
            etag = entity.etag,
            icsData = patched.icsData,
            notifyAttendees = true,
        )
        persistWrite(credentials, entity.calendarId, written = patched, ref = ref)
        return true
    }

    private fun ParticipationReply.toStatus(): ParticipationStatus = when (this) {
        ParticipationReply.Accepted -> ParticipationStatus.Accepted
        ParticipationReply.Declined -> ParticipationStatus.Declined
        ParticipationReply.Tentative -> ParticipationStatus.Tentative
    }

    private suspend fun occurrenceReplyScope(
        occurrenceId: OccurrenceId.Recurrence,
        master: EventEntity,
    ): RemoteReplyScope.Occurrence? {
        if (!namesALiveOccurrence(occurrenceId)) return null
        val masterTiming = master.toEditData().timing
        val existing = eventDao.getOverrideOf(occurrenceId.masterId, occurrenceId.recurrenceKey)
        val recurrenceId = existing?.toRemoteRecurrenceId(masterTiming)
            ?: occurrenceId.recurrenceKey.toRemoteRecurrenceId(masterTiming)
            ?: return null
        val slot = getStoredEditData(occurrenceId)?.timing?.toOccurrenceSlot() ?: return null
        return RemoteReplyScope.Occurrence(recurrenceId, slot)
    }

    /**
     * Create first, then delete only the source version copied to the destination. No automatic retry:
     * if deletion conflicts, keep both local resources and surface the failure rather than lose either copy.
     */
    private suspend fun updateCrossCalendarEvent(
        sourceCredentials: DavAccount,
        destinationCredentials: DavAccount,
        entity: EventEntity,
        data: EventEditData,
        patched: RemoteDavEvent,
        notifyAttendees: Boolean,
    ): EventId {
        val ref = caldavClient.createEvent(destinationCredentials, data.calendarId.url, patched.icsData, notifyAttendees)
        val eventId = persistWrite(destinationCredentials, data.calendarId, written = patched, ref = ref)
        deleteEventRemoteAndLocal(sourceCredentials, entity.id, entity.etag, notifyAttendees)
        return eventId
    }

    /**
     * Store what a write left on the server. A server stating no ETag stored something else than [written]
     * (RFC 4791 §5.3.4), e.g. a `SCHEDULE-STATUS` added while delivering a reply, so that version is read
     * back. Should the read fail, [written] is kept without an ETag until the next sync replaces it.
     */
    private suspend fun persistWrite(
        credentials: DavAccount,
        calendarId: CalendarId,
        written: RemoteDavEvent,
        ref: RemoteDavEventRef,
    ): EventId {
        val stored = if (ref.etag.isEmpty()) readStoredVersion(credentials, calendarId, ref.url) else null
        val upsert = with(crashReport) {
            stored?.toSyncedUpsert(ref = ref.copy(etag = stored.etag), calendarId = calendarId)
                ?: written.toSyncedUpsert(ref = ref, calendarId = calendarId)
        }
        eventDao.upsertEventWithRawIcs(upsert)
        return upsert.event.id
    }

    private suspend fun readStoredVersion(credentials: DavAccount, calendarId: CalendarId, eventUrl: String): RemoteDavEvent? {
        return runCatching { caldavClient.getEventsByUrls(credentials, calendarId.url, listOf(eventUrl)).singleOrNull() }
            .cancellable()
            .getOrNull()
    }

    /**
     * The alarms of the *visible* calendars of [accountIds] going off in `[from, from + horizon]`,
     * soonest first, capped at [limit] and restricted to the [actions] asked for.
     *
     * An alarm does not go off when its event happens, so events are read, then expanded, over a window
     * each one widens for itself by what its own alarms reach — see
     * [EventDao.observeAlarmedInRange][com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao.observeAlarmedInRange].
     * A margin shared by all of them could only be a guess: too short and a reminder set further out is
     * lost, too long and a dense series spends its whole expansion budget before the window it fires in.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeUpcomingAlarms(
        accountIds: Set<AccountId>,
        from: Instant,
        horizon: Duration,
        limit: Int,
        actions: Set<AlarmAction>,
        timeZone: TimeZone,
    ): Flow<List<UpcomingAlarm>> {
        val until = from + horizon

        return observeAlarmedEventsWithOverrides(accountIds, from, until, zone = timeZone)
            .mapLatest { eventsWithOverrides ->
                val occurrences = eventsWithOverrides.flatMap { eventWithOverrides ->
                    val window = eventWithOverrides.alarmWindow(from, until, timeZone)
                    listOf(eventWithOverrides).expandRecurrencesInWindow(
                        access = EventSummaryWithAlarmsExpansionAccess,
                        rangeStart = window.start,
                        rangeEnd = window.endExclusive,
                        timeZone = timeZone,
                        onExpansionTruncated = ::logTruncatedExpansion,
                        onOrphanOverrideDropped = ::logOrphanOverride,
                    )
                }

                upcomingAlarms(
                    occurrences = occurrences,
                    storedRows = eventsWithOverrides.flatMap { it.ringingRows() },
                    from = from,
                    until = until,
                    limit = limit,
                    actions = actions,
                    defaultZone = timeZone,
                )
            }
            .flowOn(Dispatchers.Default)
    }

    /**
     * The local bounds are widened by [MAX_UTC_OFFSET_SPAN]: a clock going back repeats wall-clock times,
     * so those of the window's ends need not bound the ones in between.
     */
    private fun observeAlarmedEventsWithOverrides(
        accountIds: Set<AccountId>,
        start: Instant,
        end: Instant,
        zone: TimeZone,
    ): Flow<List<EventWithOverrides<EventSummaryWithAlarms>>> {
        // Same deduplication and debouncing as [observeVisibleEventsWithOverrides].
        @OptIn(FlowPreview::class)
        return eventDao.observeAlarmedInRange(
            accountIds = accountIds,
            startInstantMs = start.toEpochMilliseconds(),
            endInstantMs = end.toEpochMilliseconds(),
            startLocalDateTime = (start - MAX_UTC_OFFSET_SPAN).toLocalDateTime(zone),
            endLocalDateTime = (end + MAX_UTC_OFFSET_SPAN).toLocalDateTime(zone),
        ).map { rows -> rows.map(EventSummaryInRange::toDomainWithAlarms) }
            .distinctUntilChanged()
            .debounce(EVENTS_FLOW_DEBOUNCE)
    }

    private fun observeEventWithOverrides(eventId: EventId): Flow<EventWithOverrides<Event>?> {
        return eventDao.observeEventWithCalendar(eventId).map { relation -> relation?.toDomainEventWithOverrides() }
    }

    companion object {
        private val EVENTS_FLOW_DEBOUNCE = 100.milliseconds
        private const val UID_LOOKUP_BATCH_SIZE = 500
    }
}

/**
 * The window this event must be expanded over for its alarms to be caught in `[from, until]`: the
 * pendant of the shift the query applies, overrides included, since their alarms are their own. Only
 * relative triggers widen it — an absolute one rings off [ringingRows], unexpanded. An all-day event's alarms
 * ring on the wall-clock, so a clock change moves them by up to [MAX_UTC_OFFSET_SPAN] from their offset.
 */
private fun EventWithOverrides<EventSummaryWithAlarms>.alarmWindow(
    from: Instant,
    until: Instant,
    zone: TimeZone,
): OpenEndRange<Instant> {
    var minOffset = Duration.ZERO
    var maxOffset = Duration.ZERO

    fun widenBy(event: EventSummaryWithAlarms) {
        val timing = event.summary.timing
        val slack = if (timing.isAllDay) MAX_UTC_OFFSET_SPAN else Duration.ZERO
        for (alarm in event.alarms) {
            val offset = (alarm.trigger as? AlarmTrigger.Relative)?.offsetFromStart(timing, zone) ?: continue
            minOffset = minOf(minOffset, offset - slack)
            maxOffset = maxOf(maxOffset, offset + slack)
        }
    }

    widenBy(master)
    overridesByOccurrenceKey.values.forEach(::widenBy)

    // The expander's window is half-open, hence the nudge past the last start that can still ring.
    return (from - maxOffset)..<(until - minOffset + 1.nanoseconds)
}

/**
 * The rows an absolute trigger may ring from: the event as stored, plus the overrides holding an
 * instance of it. A `STATUS:CANCELLED` override holds none, so its alarms have nothing to announce.
 */
private fun EventWithOverrides<EventSummaryWithAlarms>.ringingRows(): List<EventSummaryWithAlarms> {
    return listOf(master) + overridesByOccurrenceKey.values.filter { it.summary.status != EventStatus.CANCELLED }
}

/**
 * The resource a split reads from: its whole [ics], and the `RECURRENCE-ID` of the pivot when that
 * occurrence is already detached — the VEVENT the tail then stands for.
 */
private data class SeriesSource(val ics: String, val pivotRecurrenceId: RemoteRecurrenceId?) {
    fun pivotSeed() = RemoteVeventSeed(ics, pivotRecurrenceId)
}

/** An override a tail takes over, with the calendar face it starts on in the master it comes from. */
private data class CarriedOverride(val entity: EventOverrideEntity, val slot: LocalDateTime)

/** Whether an `EXDATE` of this series drops the instance starting at [start]. */
private fun EventTiming.excludes(start: LocalDateTime) = exDates.any {
    it.toRecurrenceKey(master = this)?.toLocalStart(master = this, defaultZone = TimeZone.UTC) == start
}

/**
 * This override as one a tail starting at [pivotStart] takes over, its slot resolved once against
 * [master] for the migration to re-encode.
 *
 * `null` when it stays behind: an override at the pivot is not carried, the tail is built from it, and
 * one designating no occurrence of [master] — a zoned key on a floating series, say — cannot be placed.
 */
private fun EventOverrideEntity.carriedAfter(pivotStart: LocalDateTime, master: EventTiming): CarriedOverride? {
    val slot = recurrenceKey.toLocalStart(master, defaultZone = TimeZone.UTC) ?: return null
    return if (slot > pivotStart) CarriedOverride(this, slot) else null
}

/** Where a series is cut, how far the edit moves what follows, and what that tail becomes. */
private data class SeriesTail(
    val master: EventTiming,
    val pivotStart: LocalDateTime,
    val delta: Duration,
    val data: EventEditData,
) {
    companion object {
        fun of(master: EventTiming, pivotStart: LocalDateTime, edit: EventEditData, split: SeriesSplit): SeriesTail {
            val delta = wallClockShift(from = pivotStart, to = edit.timing.bounds.startWallClock)
            val timing = edit.timing.copy(recurrenceRule = edit.tailRuleAfter(split, stored = master, delta))

            return SeriesTail(
                master = master,
                pivotStart = pivotStart,
                delta = delta,
                data = edit.copy(timing = timing),
            )
        }
    }
}

/**
 * The rule the tail carries: the one the edit asks for when it redefines it, the head's leftovers otherwise.
 *
 * [EventEditData] replaces a whole event, so it restates the recurrence even when the user left it alone —
 * and what it restates is the *series'* rule, which outruns the tail. Only an actual change may be taken
 * verbatim; an untouched rule has to be the one [SeriesSplit] measured against the pivot, moved by [delta]
 * so its end date bounds the tail where the series it comes from ended.
 */
private fun EventEditData.tailRuleAfter(split: SeriesSplit, stored: EventTiming, delta: Duration): RecurrenceRule? {
    val edited = timing.recurrenceRuleWithMatchingUntil()

    return if (edited == stored.recurrenceRuleWithMatchingUntil()) split.tail?.shiftedBy(delta) else edited
}

/** This tail as the edit creating its resource from [seed], the date lists it takes over moved along with it. */
private fun SeriesTail.toRemoteEdit(
    stamp: String,
    seed: EventContentEntity,
    alarmOrigin: List<AlarmEntity>,
) = data.toRemoteEdit(
    stamp = stamp,
    previous = null,
    previousDescription = seed.description,
    previousMeetRoomUrl = seed.meetRoomUrl,
    previousLocation = seed.location,
    exDates = DateListEdit.Set(master.exDates.movedTail(tail = this)),
    rDates = DateListEdit.Set(master.rDates.movedTail(tail = this)),
    previousAttendees = seed.attendees,
    previousOrganizer = seed.organizer,
    previousClassification = seed.classification,
    alarmOrigin = alarmOrigin,
)

/**
 * The values of this list the [tail] takes over — those the pivot does not leave behind — each moved by
 * its delta so it goes on designating the instance it designated on the master.
 *
 * Each is resolved against the master it comes from before being re-encoded in the tail's own form, so
 * it survives an edit turning the series zoned, floating or all-day. A value designating no occurrence
 * of the master excludes and adds nothing, and stays behind.
 */
private fun List<IcalDateValue>.movedTail(tail: SeriesTail): List<IcalDateValue> = mapNotNull { value ->
    val slot = value.toRecurrenceKey(tail.master)?.toLocalStart(tail.master, defaultZone = TimeZone.UTC)
    slot?.takeIf { it >= tail.pivotStart }?.shiftedBy(tail.delta)?.toIcalDateValue(master = tail.data.timing)
}
