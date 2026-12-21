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
package com.infomaniak.multiplatform_calendar.core.data.local.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao.Companion.ANCHORED_TIMING
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao.Companion.FLOATING_TIMING
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao.Companion.OVERRIDE_ANCHORED
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao.Companion.OVERRIDE_FLOATING
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao.Companion.RECURRING_ANCHORED
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao.Companion.RECURRING_FLOATING
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AbsenceEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AlarmBoundsEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventOverrideEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventRawIcsEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventTimingEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventUpsertBatch
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.data.local.entity.MAX_UTC_OFFSET_MS
import com.infomaniak.multiplatform_calendar.core.data.local.entity.NotificationTopicColumn
import com.infomaniak.multiplatform_calendar.core.data.local.entity.toUpsertBatch
import com.infomaniak.multiplatform_calendar.core.data.local.projection.EventDotColorInRange
import com.infomaniak.multiplatform_calendar.core.data.local.projection.EventSummaryInRange
import com.infomaniak.multiplatform_calendar.core.data.local.projection.LocalEventRef
import com.infomaniak.multiplatform_calendar.core.data.local.relation.EventWithCalendarEntity
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDateTime

@Dao
internal abstract class EventDao {

    @Query("SELECT * FROM events WHERE calendarId = :calendarId ORDER BY dtStart ASC")
    abstract fun observeEvents(calendarId: CalendarId): Flow<List<EventEntity>>

    /**
     * Events from all *visible* calendars of [accountIds] that overlap
     * the [`[startInstantMs, endInstantMs[`] range. An event overlaps when it starts before [endInstantMs]
     * and its resolved end ([EventTimingEntity.dtEndInstantMs], which already accounts for `DTEND`/`DURATION`)
     * is at/after [startInstantMs].
     *
     * Non-recurring events use two branches, unioned:
     * - **Anchored events** (zoned / UTC): comparison on absolute UTC epoch milliseconds.
     *   Correct across mixed time-zones since bounds are absolute.
     * - **Wall-clock events**: comparison on wall-clock strings, using [startLocalDateTime]/[endLocalDateTime]
     *   which are the range bounds re-interpreted in the recipient's *current* zone. This branch re-anchors
     *   automatically on device zone change (travel, DST). It covers **floating** events (RFC 5545 FORM #1,
     *   [EventTimingEntity.dtStartInstantMs] `IS NULL`), which have no fixed absolute instant by definition,
     *   and **all-day** events, which are stored at UTC midnight but rendered as-is in the reader's zone.
     *
     * **Recurring masters** (`hasRecurrence = 1`) match on the *whole series* bounds populated at sync
     * (see `recurrenceBounds`), not just their first occurrence. Two symmetric branches:
     * - **Anchored series**: `firstOccurrenceInstantMs` as low bound, `lastPossibleOccurrenceEndInstantMs`
     *   (an over-approximation of the last end) as high bound. `Infinite`/`FiniteDeferred` series have an open
     *   upper bound. Masters are returned whenever the series *could* overlap the window; the expander
     *   later materialises the actual occurrences and drops any that fall outside.
     * - **Floating series**: `dtStart` as low bound (first occurrence == `DTSTART` for RRULE-only) and
     *   `lastOccurrenceEndLocalDateTime` as high bound, both wall-clock.
     *
     * **Overridden instances** finally add a third pair of branches: a `RECURRENCE-ID` override that
     * was *moved* can land outside the series bounds entirely, so the master is also returned when
     * one of its overrides overlaps the window at its effective position.
     */
    @Transaction
    @Query(
        """
        SELECT event.id AS id,
               event.calendarId AS calendarId,
               calendar.color AS calendarColorArgb,
               calendar.accessLevel AS calendarAccessLevel,
               account.emails AS accountEmails,
               event.summary, event.location, event.status, event.attendees, event.colorArgb, event.alarms,
               event.meetRoomUrl, event.bookableUuid,
               event.dtStart, event.dtEnd, event.duration, event.dtEndEffective, event.startTimeZone,
               event.endTimeZone, event.dtStartInstantMs, event.dtEndInstantMs, event.isAllDay,
               event.rrule, event.rDates, event.exDates,
               absence.absenceId AS absence_id, absence.statusEmoji AS absence_statusEmoji
        FROM events event
        INNER JOIN calendars calendar ON event.calendarId = calendar.id
        INNER JOIN accounts account ON calendar.accountId = account.id
        LEFT JOIN event_absences absence ON absence.eventId = event.id
        WHERE calendar.accountId IN(:accountIds)
          AND calendar.isVisible = 1
          AND (
            (event.hasRecurrence = 0 AND $ANCHORED_TIMING)
            OR (event.hasRecurrence = 0 AND $FLOATING_TIMING)
            OR $RECURRING_ANCHORED
            OR $RECURRING_FLOATING
            OR $OVERRIDE_ANCHORED
            OR $OVERRIDE_FLOATING
          )
        ORDER BY event.dtStartInstantMs IS NULL, event.dtStartInstantMs ASC, event.dtStart ASC
        """,
    )
    abstract fun observeVisibleInRange(
        accountIds: Set<AccountId>,
        startInstantMs: Long,
        endInstantMs: Long,
        startLocalDateTime: LocalDateTime,
        endLocalDateTime: LocalDateTime,
    ): Flow<List<EventSummaryInRange>>

    /**
     * Events from all *visible* calendars of [accountIds] whose alarms may go
     * off in the [`[startInstantMs, endInstantMs]`] window, unless their reminders are turned off.
     *
     * An alarm does not go off when its event happens, so the branches of [observeVisibleInRange] are
     * reused on bounds widened **per row** by what that row's own alarms reach ([AlarmBoundsEntity]),
     * plus two branches for the absolute triggers, which answer to no timing at all.
     *
     * Kept apart from [observeVisibleInRange]: bounds that depend on the row are not indexable, and the
     * display path has no reason to pay for it.
     */
    @Transaction
    @Query(
        """
        SELECT event.id AS id,
               event.calendarId AS calendarId,
               calendar.color AS calendarColorArgb,
               calendar.accessLevel AS calendarAccessLevel,
               account.emails AS accountEmails,
               event.summary, event.location, event.status, event.attendees, event.colorArgb, event.alarms,
               event.meetRoomUrl, event.bookableUuid,
               event.dtStart, event.dtEnd, event.duration, event.dtEndEffective, event.startTimeZone,
               event.endTimeZone, event.dtStartInstantMs, event.dtEndInstantMs, event.isAllDay,
               event.rrule, event.rDates, event.exDates,
               absence.absenceId AS absence_id, absence.statusEmoji AS absence_statusEmoji
        FROM events event
        INNER JOIN calendars calendar ON event.calendarId = calendar.id
        INNER JOIN accounts account ON calendar.accountId = account.id
        LEFT JOIN event_absences absence ON absence.eventId = event.id
        WHERE calendar.accountId IN(:accountIds)
          AND calendar.isVisible = 1
          AND $REMINDERS_ENABLED
          AND (
            (event.hasRecurrence = 0 AND $ALARMED_ANCHORED_TIMING)
            OR (event.hasRecurrence = 0 AND $ALARMED_FLOATING_TIMING)
            OR $ALARMED_RECURRING_ANCHORED
            OR $ALARMED_RECURRING_FLOATING
            OR $ALARMED_OVERRIDE_ANCHORED
            OR $ALARMED_OVERRIDE_FLOATING
            OR $EVENT_ABSOLUTE_ALARM
            OR $OVERRIDE_ABSOLUTE_ALARM
          )
        ORDER BY event.dtStartInstantMs IS NULL, event.dtStartInstantMs ASC, event.dtStart ASC
        """,
    )
    abstract fun observeAlarmedInRange(
        accountIds: Set<AccountId>,
        startInstantMs: Long,
        endInstantMs: Long,
        startLocalDateTime: LocalDateTime,
        endLocalDateTime: LocalDateTime,
    ): Flow<List<EventSummaryInRange>>

    /**
     * Same *visible calendars* + *range overlap* filter as [observeVisibleInRange], but returns only the
     * lightweight [EventDotColorInRange] projection (event + calendar colors and wall-clock bounds), never a
     * full event. Meant to feed a per-day dot-color map (e.g. a month grid): no event body, attendees or
     * raw ICS is read, so large months stay cheap. Day placement is done in Kotlin from the wall-clock columns
     * (mirroring `EventTiming.startIn`/`endIn`) since day boundaries depend on the caller's display zone.
     *
     * Overrides ride along through the same batched relation as [observeVisibleInRange], projected down to
     * [OverrideDotColorInRange], so a moved instance dots the day it landed on rather than the one it left.
     */
    @Transaction
    @Query(
        """
        SELECT event.id AS eventId,
               event.calendarId AS calendarId,
               calendar.color AS calendarColorArgb,
               event.colorArgb AS eventColorArgb,
               event.dtStart AS dtStart,
               event.dtEndEffective AS dtEndEffective,
               event.startTimeZone AS startZoneId,
               event.endTimeZone AS endZoneId,
               event.isAllDay AS isAllDay,
               event.rrule AS rrule,
               event.rDates AS rDates,
               event.exDates AS exDates
        FROM events event
        INNER JOIN calendars calendar ON event.calendarId = calendar.id
        WHERE calendar.accountId IN(:accountIds)
          AND calendar.isVisible = 1
          AND (
            (event.hasRecurrence = 0 AND $ANCHORED_TIMING)
            OR (event.hasRecurrence = 0 AND $FLOATING_TIMING)
            OR $RECURRING_ANCHORED
            OR $RECURRING_FLOATING
            OR $OVERRIDE_ANCHORED
            OR $OVERRIDE_FLOATING
          )
        ORDER BY event.dtStartInstantMs IS NULL, event.dtStartInstantMs ASC, event.dtStart ASC
        """,
    )
    abstract fun observeVisibleDotColorsInRange(
        accountIds: Set<AccountId>,
        startInstantMs: Long,
        endInstantMs: Long,
        startLocalDateTime: LocalDateTime,
        endLocalDateTime: LocalDateTime,
    ): Flow<List<EventDotColorInRange>>

    @Transaction
    open suspend fun upsertEventsWithRawIcs(batch: EventUpsertBatch) {
        upsertEvents(batch.events)
        upsertRawIcs(batch.rawIcs)
        upsertOverrides(batch.overrides)
        deleteAbsencesOf(batch.eventIdsWithoutAbsence)
        upsertAbsences(batch.absences)
        // Overrides have no ETag of their own, so a server-side removal leaves no tombstone: the
        // incoming list is authoritative for its master, and whatever is missing from it is stale.
        val incomingKeys = batch.overrides.groupBy(EventOverrideEntity::masterId)
        val masterIdsWithoutOverrides = ArrayList<EventId>(batch.events.size)

        batch.events.forEach { event ->
            val keptOverrides = incomingKeys[event.id]

            if (keptOverrides.isNullOrEmpty()) {
                masterIdsWithoutOverrides.add(event.id)
            } else {
                deleteStaleOverridesOf(
                    masterId = event.id,
                    keptKeys = keptOverrides.map(EventOverrideEntity::recurrenceKey),
                )
            }
        }

        if (masterIdsWithoutOverrides.isNotEmpty()) {
            deleteAllOverridesOf(masterIdsWithoutOverrides)
        }
    }

    @Transaction
    open suspend fun upsertEventsWithRawIcsIfCalendarExists(calendarId: CalendarId, batch: EventUpsertBatch) {
        if (!hasCalendar(calendarId)) return
        upsertEventsWithRawIcs(batch)
    }

    /** Single-event convenience for the edit paths, which write one resource at a time. */
    @Transaction
    open suspend fun upsertEventWithRawIcs(event: EventWithRawIcs) {
        upsertEventsWithRawIcs(listOf(event).toUpsertBatch())
    }

    @Upsert
    protected abstract suspend fun upsertEvents(events: List<EventEntity>)

    @Upsert
    protected abstract suspend fun upsertRawIcs(rawIcs: List<EventRawIcsEntity>)

    @Upsert
    protected abstract suspend fun upsertOverrides(overrides: List<EventOverrideEntity>)

    @Upsert
    protected abstract suspend fun upsertAbsences(absences: List<AbsenceEntity>)

    @Query("DELETE FROM event_absences WHERE eventId IN (:eventIds)")
    protected abstract suspend fun deleteAbsencesOf(eventIds: List<EventId>)

    @Query("SELECT * FROM event_absences WHERE eventId = :eventId LIMIT 1")
    abstract suspend fun getAbsenceOf(eventId: EventId): AbsenceEntity?

    @Query("DELETE FROM event_overrides WHERE masterId = :masterId AND recurrenceKey NOT IN (:keptKeys)")
    protected abstract suspend fun deleteStaleOverridesOf(masterId: EventId, keptKeys: List<RecurrenceKey>)

    @Query("DELETE FROM event_overrides WHERE masterId IN (:masterIds)")
    protected abstract suspend fun deleteAllOverridesOf(masterIds: List<EventId>)

    @Query("SELECT * FROM event_overrides WHERE masterId = :masterId ORDER BY recurrenceKey")
    abstract suspend fun getOverridesOf(masterId: EventId): List<EventOverrideEntity>

    @Query("SELECT * FROM event_overrides WHERE masterId = :masterId AND recurrenceKey = :recurrenceKey LIMIT 1")
    abstract suspend fun getOverrideOf(masterId: EventId, recurrenceKey: RecurrenceKey): EventOverrideEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM calendars WHERE id = :calendarId)")
    protected abstract suspend fun hasCalendar(calendarId: CalendarId): Boolean

    @Query("SELECT id FROM events WHERE calendarId = :calendarId AND id IN (:eventIds)")
    abstract suspend fun getExistingEventIds(calendarId: CalendarId, eventIds: List<EventId>): List<EventId>

    @Query("SELECT DISTINCT uid FROM events WHERE uid IN (:uids) AND uid != ''")
    abstract suspend fun getExistingUids(uids: List<String>): List<String>

    @Query(
        """
        SELECT event.id, event.etag FROM events event
        WHERE event.calendarId = :calendarId AND ($ANCHORED_TIMING OR $FLOATING_TIMING)
        """,
    )
    abstract suspend fun getEventRefsInRange(
        calendarId: CalendarId,
        startInstantMs: Long,
        endInstantMs: Long,
        startLocalDateTime: LocalDateTime,
        endLocalDateTime: LocalDateTime,
    ): List<LocalEventRef>

    @Query("SELECT * FROM events WHERE id = :eventId LIMIT 1")
    abstract suspend fun getEvent(eventId: EventId): EventEntity?

    @Query("SELECT rawIcs FROM event_raw_ics WHERE eventId = :eventId LIMIT 1")
    abstract suspend fun getRawIcs(eventId: EventId): String?

    /**
     * Reads the event, raw ICS, overrides and absence in a single transaction so every write uses the ETag
     * and recurrence state belonging to the ICS it patches, even if sync commits meanwhile.
     */
    @Transaction
    open suspend fun getEventWithRawIcs(eventId: EventId): EventWithRawIcs? {
        val event = getEvent(eventId) ?: return null
        val rawIcs = getRawIcs(eventId) ?: return null
        return EventWithRawIcs(event, rawIcs, getOverridesOf(eventId), getAbsenceOf(eventId))
    }

    @Transaction
    @Query("SELECT * FROM events WHERE id = :eventId LIMIT 1")
    abstract fun observeEventWithCalendar(eventId: EventId): Flow<EventWithCalendarEntity?>

    @Transaction
    @Query("SELECT * FROM events WHERE id = :eventId LIMIT 1")
    abstract suspend fun getEventWithCalendar(eventId: EventId): EventWithCalendarEntity?

    @Query("DELETE FROM events WHERE id = :eventId")
    abstract suspend fun deleteEvent(eventId: EventId)

    @Query("DELETE FROM events WHERE calendarId = :calendarId AND id IN (:eventIds)")
    abstract suspend fun deleteEvents(calendarId: CalendarId, eventIds: List<EventId>)

    private companion object {

        /**
         * Keeps the calendar's reminders unless one of the three switches turns them off: the account's
         * notifications, the calendar's notifications, or the calendar's reminders topic.
         * Without a settings row, a switch is on, so a new account, calendar or topic notifies.
         */
        private const val REMINDERS_ENABLED = """(
            NOT EXISTS (SELECT 1 FROM account_settings s
                        WHERE s.accountId = calendar.accountId AND s.notificationsEnabled = 0)
            AND NOT EXISTS (SELECT 1 FROM calendar_settings s
                            WHERE s.calendarId = calendar.id AND s.notificationsEnabled = 0)
            AND NOT EXISTS (SELECT 1 FROM calendar_disabled_notification_topics t
                            WHERE t.calendarId = calendar.id AND t.topic = '${NotificationTopicColumn.REMINDERS}'))"""

        /**
         * Widens all-day overrides by [MAX_UTC_OFFSET_MS]: an all-day instant is stored at UTC midnight,
         * but the expander re-anchors it in the reader's zone, so the instant actually tested sits up to
         * 14 h away.
         *
         * Series bounds carry that same widening pre-computed — they live in `RecurrenceBoundsEntity`,
         * whose columns exist only to filter. An override can't: its instants come from
         * `EventContentEntity`, shared as-is with the master row, so the widening happens here instead.
         * [ANCHORED_TIMING] needs none at all — `hasRecurrence = 0` rows never reach the expander.
         *
         * `CASE` on `isAllDay` keeps zoned overrides exact — they already carry a true instant — while
         * the surplus rows an all-day match lets through are discarded by the expander.
         */
        private const val ALL_DAY_PADDING = "(CASE WHEN override.isAllDay THEN $MAX_UTC_OFFSET_MS ELSE 0 END)"

        /** Non-recurring / master timing overlap on absolute UTC epoch ms (zoned / UTC rows). */
        private const val ANCHORED_TIMING = """(
            event.isAllDay = 0
              AND event.dtStartInstantMs IS NOT NULL
              AND event.dtStartInstantMs < :endInstantMs
              AND event.dtEndInstantMs >= :startInstantMs)"""

        /**
         * Non-recurring / master timing overlap on wall-clock strings.
         *
         * Covers floating DATE-TIME rows **and all-day rows**: both render zone-independently
         * (`EventBounds.startIn` returns the wall-clock of `Unanchored` bounds as-is), so
         * matching them on the UTC-midnight instants they are stored at would disagree with what the
         * caller ends up displaying.
         */
        private const val FLOATING_TIMING = """(
            (event.isAllDay = 1 OR event.dtStartInstantMs IS NULL)
              AND event.dtStart < :endLocalDateTime
              AND event.dtEndEffective >= :startLocalDateTime)"""

        /** Anchored recurrence set: series bounds in absolute epoch ms; open upper bound unless `Finite`. */
        private const val RECURRING_ANCHORED = """(
            event.hasRecurrence = 1
              AND event.firstOccurrenceInstantMs IS NOT NULL
              AND event.firstOccurrenceInstantMs < :endInstantMs
              AND (event.recurrenceBoundKind != 'Finite'
                OR event.lastPossibleOccurrenceEndInstantMs >= :startInstantMs))"""

        /** Floating recurrence set: series bounds in wall-clock; open upper bound unless `Finite`. */
        private const val RECURRING_FLOATING = """(
            event.hasRecurrence = 1
              AND event.firstOccurrenceInstantMs IS NULL
              AND event.dtStart < :endLocalDateTime
              AND (event.recurrenceBoundKind != 'Finite'
                OR event.lastOccurrenceEndLocalDateTime >= :startLocalDateTime))"""

        /**
         * A moved override drags its master back in: the series bounds above only cover the
         * *theoretical* slots, so an instance pushed past `UNTIL` would otherwise never be read.
         * The reverse case needs no branch — a theoretical slot inside the window means the series
         * itself overlaps it, so [RECURRING_ANCHORED]/[RECURRING_FLOATING] already match.
         *
         * Both branches mirror [ANCHORED_TIMING]/[FLOATING_TIMING], on the override's *effective*
         * position: an all-day override is anchored, like any all-day row. It is padded like an
         * all-day *series* though (see `RecurrenceRuleToBoundsEntity`): stored at UTC midnight but
         * rendered in the reader's zone, an all-day instance must stay a safe superset across zones.
         */
        private const val OVERRIDE_ANCHORED = """(
            event.hasRecurrence = 1
              AND EXISTS(SELECT 1 FROM event_overrides override
                WHERE override.masterId = event.id
                  AND override.dtStartInstantMs IS NOT NULL
                  AND override.dtStartInstantMs - $ALL_DAY_PADDING < :endInstantMs
                  AND override.dtEndInstantMs + $ALL_DAY_PADDING >= :startInstantMs))"""

        private const val OVERRIDE_FLOATING = """(
            event.hasRecurrence = 1
              AND EXISTS(SELECT 1 FROM event_overrides override
                WHERE override.masterId = event.id
                  AND override.dtStartInstantMs IS NULL
                  AND override.dtStart < :endLocalDateTime
                  AND override.dtEndEffective >= :startLocalDateTime))"""

        // ---- Alarm window (see [observeAlarmedInRange]) ---------------------------------------------

        /**
         * How far past the window a row must be read for its alarms, in milliseconds. `[from, until]`
         * catches the alarm `start + offset` exactly when `start` sits in
         * `[from - maxAlarmOffsetMs, until - minAlarmOffsetMs]`. Each shift is clamped to `0` so that a
         * row whose alarms all trail its start keeps the plain window rather than a narrower one.
         */
        private const val EVENT_WINDOW_START_MS = "(:startInstantMs - MAX(event.maxAlarmOffsetMs, 0))"
        private const val EVENT_WINDOW_END_MS = "(:endInstantMs - MIN(event.minAlarmOffsetMs, 0))"

        private const val OVERRIDE_WINDOW_START_MS =
            "(:startInstantMs - MAX(override.maxAlarmOffsetMs, 0))"
        private const val OVERRIDE_WINDOW_END_MS =
            "(:endInstantMs - MIN(override.minAlarmOffsetMs, 0))"

        /**
         * Wall-clock pendants of the shifts above, for the floating / all-day branches, which compare ISO
         * text rather than instants. Both sides go through `strftime` because the stored strings come from
         * `LocalDateTime.toString()`, which drops zero seconds (`2026-06-17T10:00`) where the `datetime`
         * modifier always yields them.
         */
        private const val WALL_CLOCK = "'%Y-%m-%dT%H:%M:%f'"
        private const val EVENT_WINDOW_START_WALL =
            "strftime($WALL_CLOCK, :startLocalDateTime, (-MAX(event.maxAlarmOffsetMs, 0) / 1000.0) || ' seconds')"
        private const val EVENT_WINDOW_END_WALL =
            "strftime($WALL_CLOCK, :endLocalDateTime, (-MIN(event.minAlarmOffsetMs, 0) / 1000.0) || ' seconds')"
        private const val OVERRIDE_WINDOW_START_WALL =
            "strftime($WALL_CLOCK, :startLocalDateTime, (-MAX(override.maxAlarmOffsetMs, 0) / 1000.0) || ' seconds')"
        private const val OVERRIDE_WINDOW_END_WALL =
            "strftime($WALL_CLOCK, :endLocalDateTime, (-MIN(override.minAlarmOffsetMs, 0) / 1000.0) || ' seconds')"

        /**
         * Whether the row holds an alarm the timing branches answer for, i.e. a relative one. Sits inside
         * each branch rather than next to them: a master with no alarm still has to be read when one of
         * its overrides carries one.
         */
        private const val EVENT_HAS_ALARM = "event.minAlarmOffsetMs IS NOT NULL"
        private const val OVERRIDE_HAS_ALARM = "override.minAlarmOffsetMs IS NOT NULL"

        /** An absolute trigger names a fixed instant, so the row is read whether or not it happens near it. */
        private const val EVENT_ABSOLUTE_ALARM = """(
            event.minAbsoluteAlarmMs <= :endInstantMs
              AND event.maxAbsoluteAlarmMs >= :startInstantMs)"""

        private const val OVERRIDE_ABSOLUTE_ALARM = """(
            event.hasRecurrence = 1
              AND EXISTS(SELECT 1 FROM event_overrides override
                WHERE override.masterId = event.id
                  AND override.minAbsoluteAlarmMs <= :endInstantMs
                  AND override.maxAbsoluteAlarmMs >= :startInstantMs))"""

        /** [ANCHORED_TIMING] over the alarm window. Its upper bound is inclusive, as `until` is. */
        private const val ALARMED_ANCHORED_TIMING = """(
            event.isAllDay = 0
              AND event.dtStartInstantMs IS NOT NULL
              AND $EVENT_HAS_ALARM
              AND event.dtStartInstantMs <= $EVENT_WINDOW_END_MS
              AND event.dtEndInstantMs >= $EVENT_WINDOW_START_MS)"""

        /** [FLOATING_TIMING] over the alarm window. */
        private const val ALARMED_FLOATING_TIMING = """(
            (event.isAllDay = 1 OR event.dtStartInstantMs IS NULL)
              AND $EVENT_HAS_ALARM
              AND strftime($WALL_CLOCK, event.dtStart) <= $EVENT_WINDOW_END_WALL
              AND strftime($WALL_CLOCK, event.dtEndEffective) >= $EVENT_WINDOW_START_WALL)"""

        /** [RECURRING_ANCHORED] over the alarm window. */
        private const val ALARMED_RECURRING_ANCHORED = """(
            event.hasRecurrence = 1
              AND $EVENT_HAS_ALARM
              AND event.firstOccurrenceInstantMs IS NOT NULL
              AND event.firstOccurrenceInstantMs <= $EVENT_WINDOW_END_MS
              AND (event.recurrenceBoundKind != 'Finite'
                OR event.lastPossibleOccurrenceEndInstantMs >= $EVENT_WINDOW_START_MS))"""

        /** [RECURRING_FLOATING] over the alarm window. */
        private const val ALARMED_RECURRING_FLOATING = """(
            event.hasRecurrence = 1
              AND $EVENT_HAS_ALARM
              AND event.firstOccurrenceInstantMs IS NULL
              AND strftime($WALL_CLOCK, event.dtStart) <= $EVENT_WINDOW_END_WALL
              AND (event.recurrenceBoundKind != 'Finite'
                OR strftime($WALL_CLOCK, event.lastOccurrenceEndLocalDateTime) >= $EVENT_WINDOW_START_WALL))"""

        /** [OVERRIDE_ANCHORED] over the alarm window, shifted by the override's own alarms. */
        private const val ALARMED_OVERRIDE_ANCHORED = """(
            event.hasRecurrence = 1
              AND EXISTS(SELECT 1 FROM event_overrides override
                WHERE override.masterId = event.id
                  AND $OVERRIDE_HAS_ALARM
                  AND override.dtStartInstantMs IS NOT NULL
                  AND override.dtStartInstantMs - $ALL_DAY_PADDING <= $OVERRIDE_WINDOW_END_MS
                  AND override.dtEndInstantMs + $ALL_DAY_PADDING >= $OVERRIDE_WINDOW_START_MS))"""

        /** [OVERRIDE_FLOATING] over the alarm window, shifted by the override's own alarms. */
        private const val ALARMED_OVERRIDE_FLOATING = """(
            event.hasRecurrence = 1
              AND EXISTS(SELECT 1 FROM event_overrides override
                WHERE override.masterId = event.id
                  AND $OVERRIDE_HAS_ALARM
                  AND override.dtStartInstantMs IS NULL
                  AND strftime($WALL_CLOCK, override.dtStart) <= $OVERRIDE_WINDOW_END_WALL
                  AND strftime($WALL_CLOCK, override.dtEndEffective) >= $OVERRIDE_WINDOW_START_WALL))"""
    }
}
