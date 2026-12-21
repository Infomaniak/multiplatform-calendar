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
package com.infomaniak.multiplatform_calendar.core.managers

import com.infomaniak.multiplatform_calendar.core.data.mapper.toSections
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.CalendarRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.EventRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.SyncedSettingsRepository
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.Calendar
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarEditData
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarSection
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.DotColor
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.toLog
import com.infomaniak.multiplatform_calendar.core.domain.model.color.NamedColor
import com.infomaniak.multiplatform_calendar.core.domain.model.event.Event
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventDaySlice
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventEditData
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportOutcome
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportResult
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ImportableEvent
import com.infomaniak.multiplatform_calendar.core.domain.model.event.MeetRoom
import com.infomaniak.multiplatform_calendar.core.domain.model.event.MultiDayGrouping
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.OccurrenceTarget
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParsedIcs
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ParticipationReply
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.UpcomingAlarm
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceScope
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toLog
import com.infomaniak.multiplatform_calendar.core.domain.model.exceptions.CalendarSdkException
import com.infomaniak.multiplatform_calendar.core.domain.model.month.MonthEvents
import com.infomaniak.multiplatform_calendar.core.domain.model.sync.SyncOutcome
import com.infomaniak.multiplatform_calendar.core.domain.model.sync.SyncPolicy
import com.infomaniak.multiplatform_calendar.core.extensions.SyncResult
import com.infomaniak.multiplatform_calendar.core.extensions.syncAccountsWithRestartingCollection
import com.infomaniak.multiplatform_calendar.core.extensions.syncCurrentAccounts
import com.infomaniak.multiplatform_calendar.core.forCoreKmp.cancellable
import com.infomaniak.multiplatform_calendar.core.localization.localizedColorChoices
import com.infomaniak.multiplatform_calendar.core.localization.meetRoomDescriptionBlock
import com.infomaniak.multiplatform_calendar.core.managers.utils.SdkCaller
import com.infomaniak.multiplatform_calendar.core.utils.SyncCoordinator
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_calendar.meet.HostManagedMeetApi
import com.infomaniak.multiplatform_calendar.meet.MeetManager
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.organisations.domain.model.Organisation
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@SingleIn(AppScope::class)
@Inject
public class CalendarManager internal constructor(
    private val accountRepository: AccountRepository,
    private val calendarRepository: CalendarRepository,
    private val eventRepository: EventRepository,
    private val meetManager: MeetManager,
    private val calendarBookableResourcesManager: CalendarBookableResourcesManager,
    private val calendarOrganisationsManager: CalendarOrganisationsManager,
    private val syncedSettingsRepository: SyncedSettingsRepository,
    private val sdkCaller: SdkCaller,
    private val syncCoordinator: SyncCoordinator,
) {

    private val visibleAccountIdsFlow by lazy {
        accountRepository.withoutHiddenAccounts(accountRepository.currentAccountIdsFlow)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    public fun observeCalendars(): Flow<List<CalendarSection>> {
        return sdkCaller.flow(operation = "observe calendars") {
            visibleAccountIdsFlow.flatMapLatest { accountIds ->
                combine(
                    calendarRepository.observeCalendars(accountIds),
                    observeOrganisationsByAccount(accountIds),
                ) { calendars, organisationsByAccount -> calendars.toSections(organisationsByAccount) }
            }
        }
    }

    /** The calendar [calendarId], `null` when it does not exist (anymore). */
    public fun observeCalendar(calendarId: CalendarId): Flow<Calendar?> {
        return sdkCaller.flow(operation = "observe calendar", calendarId.toLog()) {
            calendarRepository.observeCalendar(calendarId)
        }
    }

    /**
     * Observe events from all *visible* calendars of the current account overlapping [start, end[,
     * with multi-day events split into one [EventDaySlice] per day and the
     * result is grouped by day and sorted, ready for a planning grid (all-day first, then by start).
     *
     * [timeZone] is the zone the planning grid is displayed in (device zone by default); it is
     * forwarded to the repository so floating-event visibility, recurrence expansion and the day split
     * share the same zone.
     *
     * [multiDayGrouping] keeps the multi-day events it selects in one [EventDaySlice] spanning several days,
     * listed under its first day only, so multi-day and month views need not merge slices themselves.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun observeDaySlices(
        start: Instant,
        end: Instant,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
        multiDayGrouping: MultiDayGrouping = MultiDayGrouping.None,
    ): Flow<Map<LocalDate, List<EventDaySlice>>> {
        return sdkCaller.flow(
            operation = "observe day slices",
            "start" to "$start",
            "end" to "$end",
            "timeZone" to "$timeZone",
            "multiDayGrouping" to "$multiDayGrouping",
        ) {
            visibleAccountIdsFlow.flatMapLatest { accountIds ->
                eventRepository.observeVisibleDaySlices(accountIds, start, end, timeZone, multiDayGrouping)
            }
        }
    }

    /**
     * Observe the alarms about to go off in `[from, from + horizon]` across the *visible* calendars of
     * the current account, soonest first, capped at [limit]. Calendars whose reminders are turned off in
     * [SettingsManager] are left out.
     *
     * Meant to feed local notifications: each [UpcomingAlarm] carries an [UpcomingAlarmId] identifying
     * that one firing, so a client can diff two consecutive emissions and only touch what changed.
     *
     * Only the [actions] asked for are returned, defaulting to the ones a device can act on; an
     * `EMAIL` alarm is the server's job, not the client's.
     *
     * A recurring event yields one alarm per occurrence for a relative trigger, and a single one for an
     * absolute trigger, which names one fixed point in time (RFC 5545 §3.8.6.3).
     *
     * This flow re-emits on database changes, not on the passing of time, and [from] is bound once when
     * this is called — re-collecting the same flow keeps the window it was built with. To advance it, call
     * this again.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun observeUpcomingAlarms(
        limit: Int,
        actions: Set<AlarmAction> = setOf(AlarmAction.Display, AlarmAction.Audio),
        horizon: Duration = 30.days,
        from: Instant = Clock.System.now(),
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): Flow<List<UpcomingAlarm>> {
        return sdkCaller.flow(
            operation = "observe upcoming alarms",
            "limit" to "$limit",
            "from" to "$from",
            "horizon" to "$horizon",
        ) {
            visibleAccountIdsFlow.flatMapLatest { accountIds ->
                eventRepository.observeUpcomingAlarms(accountIds, from, horizon, limit, actions, timeZone)
            }
        }
    }

    /**
     * Observe per-day dot colors for months from [startMonth] to [endMonth] (inclusive).
     *
     * The result contains one entry per day having at least one event from a visible calendar,
     * mapped to the [DotColor] entries of that day, reduced per calendar and per color: an event redefining
     * its color gets a dot of its own color, and two calendars sharing a color get a dot each.
     *
     * [timeZone] defines day boundaries for the returned map.
     *
     * [startMonth] must be less than or equal to [endMonth].
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun observeMonthlyDotColors(
        startMonth: YearMonth,
        endMonth: YearMonth,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): Flow<Map<LocalDate, List<DotColor>>> {
        val start = startMonth.firstDay.atStartOfDayIn(timeZone)
        val end = endMonth.lastDay.plus(1, DateTimeUnit.DAY).atStartOfDayIn(timeZone) // Exclusive end: start of the next month

        return sdkCaller.flow(
            operation = "observe monthly dot colors",
            "startMonth" to "$startMonth",
            "endMonth" to "$endMonth",
            "timeZone" to "$timeZone",
        ) {
            require(start < end) { "Start month $startMonth must not be after end month $endMonth" }
            visibleAccountIdsFlow.flatMapLatest { accountIds ->
                eventRepository.observeVisibleDotColorsByDay(accountIds, start, end, timeZone)
            }
        }
    }

    /**
     * Observe the events of the months from [startMonth] to [endMonth] (inclusive), one [MonthEvents] per month.
     *
     * Each month lists the weeks starting on [weekStart] that overlap it, days of the neighbouring months included.
     * Events spanning several days are kept in one segment per week, each placed on its lowest free lane.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun observeMonthEvents(
        startMonth: YearMonth,
        endMonth: YearMonth,
        weekStart: DayOfWeek,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): Flow<Map<YearMonth, MonthEvents>> {
        return sdkCaller.flow(
            operation = "observe month events",
            "startMonth" to "$startMonth",
            "endMonth" to "$endMonth",
            "weekStart" to "$weekStart",
            "timeZone" to "$timeZone",
        ) {
            require(startMonth <= endMonth) { "Start month $startMonth must not be after end month $endMonth" }
            visibleAccountIdsFlow.flatMapLatest { accountIds ->
                eventRepository.observeVisibleMonthEvents(accountIds, startMonth, endMonth, weekStart, timeZone)
            }
        }
    }

    public fun observeOccurrence(
        occurrenceId: OccurrenceId,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): Flow<Event?> {
        return sdkCaller.flow(operation = "observe occurrence", occurrenceId.toLog()) {
            eventRepository.observeOccurrence(occurrenceId, timeZone)
        }
    }

    /**
     * Snapshot variant of [observeDaySlices]: returns only the first available emission.
     *
     * Throws when no account is currently initialized.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun getDaySlices(
        start: Instant,
        end: Instant,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
        multiDayGrouping: MultiDayGrouping = MultiDayGrouping.None,
    ): Map<LocalDate, List<EventDaySlice>> = withContext(Dispatchers.Default) {
        sdkCaller(
            operation = "get day slices",
            "start" to "$start",
            "end" to "$end",
            "timeZone" to "$timeZone",
            "multiDayGrouping" to "$multiDayGrouping",
        ) {
            val accountIds = accountRepository.currentAccountIdsFlow.replayCache.lastOrNull().orEmpty()
            check(accountIds.isNotEmpty()) { "No account initialized" }
            val visibleAccountIds = accountRepository.withoutHiddenAccounts(accountIds)
            eventRepository.observeVisibleDaySlices(visibleAccountIds, start, end, timeZone, multiDayGrouping).first()
        }
    }

    /** What [observeOccurrence] currently emits for [occurrenceId], `null` when it names nothing. */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun getOccurrence(
        occurrenceId: OccurrenceId,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): Event? = withContext(Dispatchers.Default) {
        sdkCaller(operation = "get occurrence", occurrenceId.toLog()) {
            eventRepository.observeOccurrence(occurrenceId, timeZone).first()
        }
    }

    /**
     * Synchronizes events across all accounts, ensuring only one sync runs at a time.
     *
     * Concurrent requests are conflated into one additional pass.
     * Callers suspend until synchronization completes.
     */
    @Deprecated(
        message = "Use syncEvents with an explicit synchronization policy.",
        replaceWith = ReplaceWith(
            expression = "syncEvents(SyncPolicy.Conflate)",
            imports = [
                "com.infomaniak.multiplatform_calendar.core.domain.model.sync.SyncPolicy"
            ],
        ),
    )
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun syncEvents() {
        val _ = syncEvents(policy = SyncPolicy.Conflate)
    }

    /**
     * Synchronizes events across all accounts according to [policy].
     *
     * @return The outcome of this synchronization request.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun syncEvents(policy: SyncPolicy): SyncOutcome = sdkCaller(
        operation = "sync events for all accounts",
    ) {
        when (policy) {
            SyncPolicy.Conflate -> {
                syncCoordinator.runConflated {
                    runSyncEventsPass()
                }
                SyncOutcome.Completed
            }

            SyncPolicy.SkipIfRunning -> {
                syncCoordinator.runIfIdle {
                    runSyncEventsPass()
                }
            }
        }
    }

    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun downloadEventsByRange(
        start: Instant,
        end: Instant,
    ): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "download events", "start" to "$start", "end" to "$end") {
            accountRepository.syncAccountsWithRestartingCollection { accountId, credentials ->
                calendarRepository.downloadEventsByRange(
                    accountId = accountId,
                    credentials = credentials,
                    start = start,
                    end = end,
                )
            }
        }
    }

    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun updateCalendar(calendarId: CalendarId, edit: CalendarEditData): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "update calendar", calendarId.toLog()) {
            if (edit.hasAnyChanges) {
                val credentials = getCredentialsForCalendar(calendarId)
                calendarRepository.updateCalendar(credentials, calendarId, edit)
            }
        }
    }

    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun updateCalendarVisibility(
        calendarId: CalendarId,
        visible: Boolean,
    ): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "update calendar visibility", calendarId.toLog(), "visible" to "$visible") {
            calendarRepository.updateCalendarVisibility(calendarId, visible)
        }
    }

    /** Make [calendarId] the only visible calendar, across all accounts, in a single local update. */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun showOnlyCalendar(calendarId: CalendarId): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "show only calendar", calendarId.toLog()) {
            calendarRepository.showOnlyCalendar(calendarId)
        }
    }

    /** Each call gives a new kMeet room, on the custom brand of the calendar's organisation if it has one. */
    @OptIn(HostManagedMeetApi::class)
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun generateMeetRoom(calendarId: CalendarId): MeetRoom = sdkCaller(
        operation = "generate a kMeet room",
        calendarId.toLog(),
    ) {
        val calendar = calendarRepository.getCalendar(calendarId)
        val organisation = calendar.organisationId?.let {
            calendarOrganisationsManager.organisationsManager.getOrganisation(calendar.accountId, it)
        }
        val url = meetManager.generateRoomUrl(organisation?.customBrand)
        MeetRoom(url, descriptionBlock = meetRoomDescriptionBlock(url))
    }

    /** A room on [url], with the same localized description block as a generated one. [url] is not validated. */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun meetRoomOf(url: String): MeetRoom = sdkCaller(operation = "create a kMeet room from its URL") {
        MeetRoom(url, descriptionBlock = meetRoomDescriptionBlock(url))
    }

    /** Whether [url] is a kMeet room on the main host or on the custom brand of an organisation of [calendarId]'s account. */
    @OptIn(HostManagedMeetApi::class)
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun isValidMeetRoomUrl(calendarId: CalendarId, url: String): Boolean = sdkCaller(
        operation = "validate a kMeet room URL",
        calendarId.toLog(),
    ) {
        val accountId = calendarRepository.getCalendar(calendarId).accountId
        meetManager.isValidRoomUrl(url, calendarOrganisationsManager.organisationsManager.getCustomBrands(accountId))
    }

    /** The colors to choose from within [calendarId], led by the calendar's own as the default one, names localized. */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun getColorChoices(calendarId: CalendarId): List<NamedColor> = sdkCaller(
        operation = "read color choices of calendar",
        calendarId.toLog(),
    ) {
        localizedColorChoices(calendarRepository.getCalendar(calendarId).colors.sourceColor)
    }

    /**
     * The occurrence id of the created event.
     *
     * @param notifyAttendees Whether the server emails the attendees about this write.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun createEvent(data: EventEditData, notifyAttendees: Boolean): OccurrenceId =
        withContext(Dispatchers.Default) {
            sdkCaller(operation = "create event", data.calendarId.toLog()) {
                val credentials = getCredentialsForCalendar(data.calendarId)
                eventRepository.createEvent(credentials, data, notifyAttendees)
            }
        }

    /**
     * Apply [data] to what [target] designates, as offered by
     * [targetFor][com.infomaniak.multiplatform_calendar.core.domain.model.event.Event.targetFor].
     *
     * Returns the id of what was written, which may differ from [target]'s once moved to another calendar:
     * the occurrence itself for [RecurrenceScope.ThisOccurrence], otherwise the whole resource (the new series
     * for [RecurrenceScope.ThisAndFollowing]). `null` when [target]'s occurrence is no longer part of its stored
     * series; throws when [target]'s event is no longer stored.
     *
     * @param notifyAttendees Whether the server emails the attendees about this write.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun updateEvent(
        target: OccurrenceTarget,
        data: EventEditData,
        notifyAttendees: Boolean,
    ): OccurrenceId? = withContext(Dispatchers.Default) {
        sdkCaller(operation = "update event", target.toLog()) {
            val sourceAccountId = eventRepository.getAccountIdByEventId(target.occurrenceId.masterId)
            val sourceCredentials = accountRepository.getCredentials(sourceAccountId)
            val destinationCredentials = getCredentialsForCalendar(data.calendarId)
            eventRepository.updateEvent(sourceCredentials, destinationCredentials, target, data, notifyAttendees)
        }
    }

    /**
     * Answer the invitation of the event [target] designates, as offered by
     * [targetFor][com.infomaniak.multiplatform_calendar.core.domain.model.event.Event.targetFor].
     *
     * Fails on [RecurrenceScope.ThisAndFollowing], an attendee being unable to split the series, and when
     * the user is not among the attendees.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun updateParticipationStatus(target: OccurrenceTarget, reply: ParticipationReply): Unit =
        withContext(Dispatchers.Default) {
            sdkCaller(operation = "reply to event", target.toLog(), "reply" to "$reply") {
                val accountId = eventRepository.getAccountIdByEventId(target.occurrenceId.masterId)
                val credentials = accountRepository.getCredentials(accountId)
                eventRepository.updateParticipationStatus(credentials, target, reply)
            }
        }

    /**
     * The edit that would leave the occurrence [occurrenceId] designates exactly as it stands, to fill
     * an edition form with and hand back to [updateEvent] once the user has changed what they wanted.
     *
     * Going through this rather than rebuilding an edit from an [Event][com.infomaniak.multiplatform_calendar.core.domain.model.event.Event]
     * is what keeps an untouched field untouched: an edit states the intended *final* state, so a field
     * left out of it is not preserved, it is cleared.
     *
     * `null` when nothing is stored under that id.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun getEditData(occurrenceId: OccurrenceId): EventEditData? = withContext(Dispatchers.Default) {
        sdkCaller(operation = "read edit data of event", occurrenceId.toLog()) {
            eventRepository.getEditData(occurrenceId)
        }
    }

    /**
     * The iCalendar text of the event [occurrenceId] belongs to, as stored locally from the last sync or
     * write, without any network call.
     *
     * An occurrence of a recurring event yields the whole series resource, not the occurrence alone: the
     * master and every `RECURRENCE-ID` override it holds.
     *
     * `null` when nothing is stored under that id.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun getIcs(occurrenceId: OccurrenceId): String? = withContext(Dispatchers.Default) {
        sdkCaller(operation = "read ICS of event", occurrenceId.toLog()) {
            eventRepository.getIcs(occurrenceId)
        }
    }

    /**
     * The events an iCalendar file holds, ready to be shown then handed to [importEvents]: one per `UID`,
     * a recurring event and its overrides being one, sorted by start in [timeZone].
     *
     * Events it can't read, and those repeating the `UID` of an earlier one, are left out and counted in
     * [ParsedIcs.skippedCount]; a text that isn't iCalendar throws.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun parseIcs(
        ics: String,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): ParsedIcs = withContext(Dispatchers.Default) {
        sdkCaller(operation = "parse ICS") {
            eventRepository.parseIcs(ics, timeZone)
        }
    }

    /**
     * Create [events] in [calendarId], keeping their UIDs, each one regardless of the others' outcome.
     *
     * An event whose UID is stored in one of the calendars, or already held by [calendarId], is left as it is.
     * Cancelling loses the results of the events already created; they come back with the next sync.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun importEvents(events: List<ImportableEvent>, calendarId: CalendarId): List<ImportResult> =
        withContext(Dispatchers.Default) {
            val credentials = sdkCaller(operation = "read credentials of calendar", calendarId.toLog()) {
                getCredentialsForCalendar(calendarId)
            }
            events.map { event ->
                val outcome = try {
                    sdkCaller(operation = "import event", event.toLog(), calendarId.toLog()) {
                        eventRepository.importEvent(credentials, calendarId, event)
                    }
                } catch (error: CalendarSdkException) {
                    ImportOutcome.Failed(error)
                }
                ImportResult(event, outcome)
            }
        }

    /**
     * Delete what [target] designates, as offered by
     * [targetFor][com.infomaniak.multiplatform_calendar.core.domain.model.event.Event.targetFor].
     *
     * A scoped delete whose occurrence the series no longer hands out does nothing.
     */
    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun deleteEvent(target: OccurrenceTarget): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "delete event", target.toLog()) {
            val accountId = eventRepository.getAccountIdByEventId(target.occurrenceId.masterId)
            val credentials = accountRepository.getCredentials(accountId)
            eventRepository.deleteEvent(credentials, target)
        }
    }

    /**
     * Performs one complete sync using the latest account snapshot.
     */
    private suspend fun runSyncEventsPass(): SyncResult = withContext(Dispatchers.Default) {
        val visibleAccountIds = accountRepository.currentVisibleAccountIds()
        if (visibleAccountIds.isNotEmpty()) {
            launch { syncOrganisations(visibleAccountIds) }
            launch { syncBookableResources(visibleAccountIds) }
            launch { syncDefaultReminders(visibleAccountIds) }
        }
        accountRepository.syncCurrentAccounts { accountId, credentials ->
            calendarRepository.syncEvents(accountId = accountId, credentials = credentials)
        }
    }

    private fun observeOrganisationsByAccount(accountIds: Set<AccountId>): Flow<Map<AccountId, List<Organisation>>> {
        if (accountIds.isEmpty()) return flowOf(emptyMap())
        return combine(
            accountIds.map { accountId ->
                calendarOrganisationsManager.organisationsManager.observeOrganisations(accountId).map { accountId to it }
            },
        ) { organisationsOfAccounts -> organisationsOfAccounts.toMap() }
    }

    /** Failures are only reported, so they never fail the calendars sync. */
    private suspend fun syncOrganisations(accountIds: Set<AccountId>) {
        runCatching {
            sdkCaller(operation = "sync organisations") { calendarOrganisationsManager.organisationsManager.sync(accountIds) }
        }.cancellable()
    }

    /** Failures are only reported, so they never fail the calendars sync. */
    private suspend fun syncBookableResources(accountIds: Set<AccountId>) {
        runCatching {
            sdkCaller(operation = "sync bookable resources") {
                calendarBookableResourcesManager.bookableResourcesManager.sync(accountIds)
            }
        }.cancellable()
    }

    private suspend fun syncDefaultReminders(accountIds: Set<AccountId>) {
        runCatching {
            sdkCaller(operation = "sync default reminders") { syncedSettingsRepository.sync(accountIds) }
        }.cancellable()
    }

    private suspend fun getCredentialsForCalendar(calendarId: CalendarId): DavAccount {
        val accountId = calendarRepository.getCalendar(calendarId).accountId
        return accountRepository.getCredentials(accountId)
    }
}
