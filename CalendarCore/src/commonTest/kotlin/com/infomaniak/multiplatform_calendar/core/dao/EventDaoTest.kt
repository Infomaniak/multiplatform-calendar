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
package com.infomaniak.multiplatform_calendar.core.dao

import com.infomaniak.multiplatform_calendar.core.RobolectricTestsBase
import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.dao.AccountDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.CalendarDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventContentEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventOverrideEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventTimingEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AbsenceEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.data.local.entity.toUpsertBatch
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.mapper.toRecurrenceBoundsEntity
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.IcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_calendar.core.utils.RecordingSQLiteDriver
import com.infomaniak.multiplatform_calendar.core.utils.seedEvents
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class EventDaoTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase
    private lateinit var recordingDriver: RecordingSQLiteDriver
    private lateinit var accountDao: AccountDao
    private lateinit var calendarDao: CalendarDao
    private lateinit var eventDao: EventDao

    @BeforeTest
    fun setUp() {
        val databaseConfig = DatabaseProviderFactory.createTestDatabaseConfig()
        recordingDriver = RecordingSQLiteDriver(DatabaseProviderFactory.driver())
        database = databaseConfig.getCalendarDatabase(driver = recordingDriver, inMemory = true) { null }
        accountDao = database.accountDao()
        calendarDao = database.calendarDao()
        eventDao = database.eventDao()
    }

    @AfterTest
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun upsertAndGetEvent_returnsPersistedEvent() = runTest {
        val accountId = AccountId(1)
        val calendarId = CalendarId("calendar://visible")
        val event = createEvent(
            eventId = EventId("event://1"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)

        seedEvents(listOf(event))

        assertEquals(event, eventDao.getEvent(event.id))
    }

    @Test
    fun upsertEventsWithRawIcsIfCalendarExists_onlyWritesWhenCalendarExists() = runTest {
        val accountId = AccountId(1)
        val existingCalendarId = CalendarId("calendar://existing")
        val missingCalendarId = CalendarId("calendar://missing")
        seedCalendar(accountId = accountId, calendarId = existingCalendarId, isVisible = true)
        val existingEvent = createEvent(
            eventId = EventId("event://existing-calendar"),
            calendarId = existingCalendarId,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        val missingEvent = createEvent(
            eventId = EventId("event://missing-calendar"),
            calendarId = missingCalendarId,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )

        eventDao.upsertEventsWithRawIcsIfCalendarExists(
            calendarId = existingCalendarId,
            batch = listOf(EventWithRawIcs(existingEvent, rawIcs = "", overrides = emptyList())).toUpsertBatch(),
        )
        eventDao.upsertEventsWithRawIcsIfCalendarExists(
            calendarId = missingCalendarId,
            batch = listOf(EventWithRawIcs(missingEvent, rawIcs = "", overrides = emptyList())).toUpsertBatch(),
        )

        assertEquals(existingEvent, eventDao.getEvent(existingEvent.id))
        assertNull(eventDao.getEvent(missingEvent.id))
    }

    @Test
    fun upsertEventsWithRawIcs_replacesTheWholeOverrideSetOfTheMaster() = runTest {
        val accountId = AccountId(1)
        val calendarId = CalendarId("calendar://visible")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        val master = createEvent(
            eventId = EventId("event://series"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 15, 10, 0),
            dtEndEffective = LocalDateTime(2026, 6, 15, 11, 0),
        )

        eventDao.upsert(
            listOf(
                EventWithRawIcs(
                    master,
                    "",
                    listOf(
                        createOverride(master.id, LocalDateTime(2026, 6, 17, 10, 0)),
                        createOverride(master.id, LocalDateTime(2026, 6, 18, 10, 0)),
                    ),
                ),
            ),
        )

        assertEquals(2, eventDao.getOverridesOf(master.id).size)

        // The 06-18 instance disappeared server-side: leaving no tombstone, only the rewrite removes it.
        val moved = createOverride(master.id, LocalDateTime(2026, 6, 17, 10, 0), movedTo = LocalDateTime(2026, 6, 17, 15, 0))
        eventDao.upsert(listOf(EventWithRawIcs(master, "", listOf(moved))))

        assertEquals(listOf(moved), eventDao.getOverridesOf(master.id))

        eventDao.upsert(listOf(EventWithRawIcs(master, "", overrides = emptyList())))

        assertTrue(eventDao.getOverridesOf(master.id).isEmpty())
    }

    @Test
    fun upsertEventsWithRawIcs_onlyPrunesOverridesOfTheirOwnMaster() = runTest {
        val accountId = AccountId(1)
        val calendarId = CalendarId("calendar://visible")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        val start = LocalDateTime(2026, 6, 15, 10, 0)
        val masters = List(2) { index ->
            createEvent(
                eventId = EventId("event://series$index"),
                calendarId = calendarId,
                dtStart = start,
                dtEndEffective = LocalDateTime(2026, 6, 15, 11, 0),
            )
        }
        // Both series are overridden on the very same instance, so the keys collide across masters.
        val sharedKeyOverrides = masters.map { createOverride(it.id, start) }

        eventDao.upsert(masters.mapIndexed { index, master -> EventWithRawIcs(master, "", listOf(sharedKeyOverrides[index])) })

        eventDao.upsert(listOf(EventWithRawIcs(masters[0], "", overrides = emptyList())))

        assertTrue(eventDao.getOverridesOf(masters[0].id).isEmpty())
        assertEquals(listOf(sharedKeyOverrides[1]), eventDao.getOverridesOf(masters[1].id))
    }

    @Test
    fun observeEvents_returnsEventsOrderedByStart() = runTest {
        val accountId = AccountId(1)
        val calendarId = CalendarId("calendar://visible")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)

        val lateEvent = createEvent(
            eventId = EventId("event://late"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 12, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 13, 0),
        )
        val earlyEvent = createEvent(
            eventId = EventId("event://early"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 8, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 9, 0),
        )
        seedEvents(listOf(lateEvent, earlyEvent))

        val observed = eventDao.observeEvents(calendarId).first()

        assertEquals(listOf(earlyEvent.id, lateEvent.id), observed.map(EventEntity::id))
    }

    @Test
    fun observeVisibleInRange_filtersByAccountVisibilityAndOverlap() = runTest {
        val account1 = AccountId(1)
        val account2 = AccountId(2)
        val visibleCalendar = CalendarId("calendar://visible")
        val hiddenCalendar = CalendarId("calendar://hidden")
        val otherAccountCalendar = CalendarId("calendar://other")

        seedCalendar(accountId = account1, calendarId = visibleCalendar, isVisible = true)
        seedCalendar(accountId = account1, calendarId = hiddenCalendar, isVisible = false)
        seedCalendar(accountId = account2, calendarId = otherAccountCalendar, isVisible = true)

        val inRangeVisible = createEvent(
            eventId = EventId("event://in-range-visible"),
            calendarId = visibleCalendar,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        val inRangeHidden = createEvent(
            eventId = EventId("event://in-range-hidden"),
            calendarId = hiddenCalendar,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        val inRangeOtherAccount = createEvent(
            eventId = EventId("event://in-range-other-account"),
            calendarId = otherAccountCalendar,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        val outsideRange = createEvent(
            eventId = EventId("event://outside-range"),
            calendarId = visibleCalendar,
            dtStart = LocalDateTime(2026, 6, 29, 15, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 16, 0),
        )
        seedEvents(listOf(inRangeVisible, inRangeHidden, inRangeOtherAccount, outsideRange))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account1),
            startInstantMs = LocalDateTime(2026, 6, 29, 8, 30).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 29, 12, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 29, 8, 30),
            endLocalDateTime = LocalDateTime(2026, 6, 29, 12, 0),
        ).first()

        assertEquals(listOf(inRangeVisible.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_zonedEvent_overlapsBasedOnUtcInstant() = runTest {
        // Query range in device (Tokyo) wall-clock 09:00-12:00 = 00:00-03:00 UTC.
        // Two events stored in Paris (UTC+2 in summer):
        //   in-range: Paris 02:00-03:00 (= UTC 00:00-01:00) → OVERLAPS
        //   out-of-range: Paris 12:00-13:00 (= UTC 10:00-11:00) → does not overlap
        val account = AccountId(10)
        val calendarId = CalendarId("calendar://zoned")
        val paris = TimeZone.of("Europe/Paris")
        val tokyo = TimeZone.of("Asia/Tokyo")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val inRange = createEvent(
            eventId = EventId("event://paris-inrange"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 2, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 3, 0),
            startZone = paris,
            endZone = paris,
        )
        val outside = createEvent(
            eventId = EventId("event://paris-outside"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 12, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 13, 0),
            startZone = paris,
            endZone = paris,
        )
        seedEvents(listOf(inRange, outside))

        val queryStart = LocalDateTime(2026, 6, 29, 9, 0)
        val queryEnd = LocalDateTime(2026, 6, 29, 12, 0)
        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = queryStart.toEpochMs(tokyo),
            endInstantMs = queryEnd.toEpochMs(tokyo),
            startLocalDateTime = queryStart,
            endLocalDateTime = queryEnd,
        ).first()

        assertEquals(listOf(inRange.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_floatingEvent_overlapsBasedOnWallClock() = runTest {
        // Floating events have no absolute instant — comparison must fall back to the wall-clock
        // branch that uses the device zone at query time (re-anchors automatically on travel).
        val account = AccountId(11)
        val calendarId = CalendarId("calendar://floating")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val inRange = createEvent(
            eventId = EventId("event://float-inrange"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 10, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 11, 0),
            startZone = null,
            endZone = null,
        )
        val outside = createEvent(
            eventId = EventId("event://float-outside"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 20, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 21, 0),
            startZone = null,
            endZone = null,
        )
        seedEvents(listOf(inRange, outside))

        // Absolute bounds are arbitrary here since the floating branch ignores them; only the
        // wall-clock ones matter for these rows.
        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = 0L,
            endInstantMs = Long.MAX_VALUE,
            startLocalDateTime = LocalDateTime(2026, 6, 29, 9, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 29, 12, 0),
        ).first()

        assertEquals(listOf(inRange.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_mixesAnchoredAndFloating_inSameQuery() = runTest {
        // Both branches must contribute; ordering puts anchored (non-null dtStartInstantMs) first
        // then floating, sorted by their respective wall-clock.
        val account = AccountId(12)
        val calendarId = CalendarId("calendar://mixed")
        val paris = TimeZone.of("Europe/Paris")
        val tokyo = TimeZone.of("Asia/Tokyo")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val zoned = createEvent(
            eventId = EventId("event://mixed-zoned"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 2, 30),
            dtEndEffective = LocalDateTime(2026, 6, 29, 3, 0),
            startZone = paris,
            endZone = paris,
        )
        val floating = createEvent(
            eventId = EventId("event://mixed-floating"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 10, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 11, 0),
            startZone = null,
            endZone = null,
        )
        seedEvents(listOf(zoned, floating))

        val queryStart = LocalDateTime(2026, 6, 29, 9, 0)
        val queryEnd = LocalDateTime(2026, 6, 29, 12, 0)
        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = queryStart.toEpochMs(tokyo),
            endInstantMs = queryEnd.toEpochMs(tokyo),
            startLocalDateTime = queryStart,
            endLocalDateTime = queryEnd,
        ).first()

        assertTrue(observed.map { it.id }.containsAll(listOf(zoned.id, floating.id)))
        assertEquals(2, observed.size)
        // Anchored (non-null dtStartInstantMs) sorts before floating regardless of wall-clock.
        assertEquals(listOf(zoned.id, floating.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_ordersAnchoredBeforeFloating_eachSortedInternally() = runTest {
        // ORDER BY dtStartInstantMs IS NULL, dtStartInstantMs ASC, dtStart ASC:
        // anchored events first (by absolute instant), then floating events (by wall-clock).
        val account = AccountId(13)
        val calendarId = CalendarId("calendar://ordering")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val anchoredEarly = createEvent(
            eventId = EventId("event://anchored-early"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 8, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 9, 0),
        ) // UTC anchored by default
        val anchoredLate = createEvent(
            eventId = EventId("event://anchored-late"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 10, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 11, 0),
        )
        val floatingEarly = createEvent(
            eventId = EventId("event://floating-early"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 7, 0), // earlier wall-clock than the anchored ones...
            dtEndEffective = LocalDateTime(2026, 6, 29, 8, 0),
            startZone = null,
            endZone = null,
        )
        val floatingLate = createEvent(
            eventId = EventId("event://floating-late"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 12, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 13, 0),
            startZone = null,
            endZone = null,
        )
        // Insert scrambled to prove the ORDER BY (not insertion order) drives the result.
        seedEvents(listOf(floatingLate, anchoredLate, floatingEarly, anchoredEarly))

        val queryStart = LocalDateTime(2026, 6, 29, 0, 0)
        val queryEnd = LocalDateTime(2026, 6, 30, 0, 0)
        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = queryStart.toEpochMs(TimeZone.UTC),
            endInstantMs = queryEnd.toEpochMs(TimeZone.UTC),
            startLocalDateTime = queryStart,
            endLocalDateTime = queryEnd,
        ).first()

        // ...yet floatingEarly still comes after both anchored events (anchored group is always first).
        assertEquals(
            listOf(anchoredEarly.id, anchoredLate.id, floatingEarly.id, floatingLate.id),
            observed.map { it.id },
        )
    }


    @Test
    fun observeEventWithCalendar_returnsEventAndCalendar() = runTest {
        val accountId = AccountId(7)
        val calendarId = CalendarId("calendar://single")
        val eventId = EventId("event://single")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        val event = createEvent(
            eventId = eventId,
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 11, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 12, 0),
        )
        seedEvents(listOf(event))

        val observed = eventDao.observeEventWithCalendar(eventId).first()

        assertEquals(event, observed?.event)
        assertEquals(calendarId, observed?.calendar?.id)
        assertEquals(accountId, observed?.calendar?.accountId)
    }

    @Test
    fun deleteEvent_removesEvent() = runTest {
        val accountId = AccountId(3)
        val calendarId = CalendarId("calendar://delete")
        val eventId = EventId("event://delete")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        seedEvents(
            listOf(
                createEvent(
                    eventId = eventId,
                    calendarId = calendarId,
                    dtStart = LocalDateTime(2026, 6, 29, 13, 0),
                    dtEndEffective = LocalDateTime(2026, 6, 29, 14, 0),
                ),
            ),
        )

        eventDao.deleteEvent(eventId)

        assertNull(eventDao.getEvent(eventId))
    }

    @Test
    fun deleteEvent_cascadeDeletesRawIcs() = runTest {
        val accountId = AccountId(4)
        val calendarId = CalendarId("calendar://cascade")
        val eventId = EventId("event://cascade")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        val event = createEvent(
            eventId = eventId,
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        eventDao.upsert(listOf(EventWithRawIcs(event, "BEGIN:VEVENT")))
        assertEquals("BEGIN:VEVENT", eventDao.getRawIcs(eventId))

        eventDao.deleteEvent(eventId)

        assertNull(eventDao.getEvent(eventId))
        assertNull(eventDao.getRawIcs(eventId))
    }

    @Test
    fun upsert_updatesRawIcs_whenEventIsReupserted() = runTest {
        val accountId = AccountId(5)
        val calendarId = CalendarId("calendar://update-rawics")
        val eventId = EventId("event://update-rawics")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        val event = createEvent(
            eventId = eventId,
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        eventDao.upsert(listOf(EventWithRawIcs(event, "BEGIN:VEVENT\nV1")))
        assertEquals("BEGIN:VEVENT\nV1", eventDao.getRawIcs(eventId))

        eventDao.upsert(listOf(EventWithRawIcs(event, "BEGIN:VEVENT\nV2")))

        assertEquals("BEGIN:VEVENT\nV2", eventDao.getRawIcs(eventId))
    }

    @Test
    fun upsertEventsWithRawIcs_replacesTheAbsenceOfTheEvent() = runTest {
        val calendarId = CalendarId("calendar://absence")
        seedCalendar(accountId = AccountId(6), calendarId = calendarId, isVisible = true)
        val event = createEvent(
            eventId = EventId("event://absence"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
        )
        val absence = AbsenceEntity(
            eventId = event.id,
            absenceId = "absence-id",
            statusEmoji = "palm_tree",
            statusText = "On holiday",
            autoReplyContent = null,
            autoDeclineInvitation = true,
        )

        eventDao.upsert(listOf(EventWithRawIcs(event, "", absence = absence)))

        assertEquals(absence, eventDao.getEventWithRawIcs(event.id)?.absence)

        eventDao.upsert(listOf(EventWithRawIcs(event, "")))

        assertNull(eventDao.getAbsenceOf(event.id))

        eventDao.upsert(listOf(EventWithRawIcs(event, "", absence = absence)))
        eventDao.deleteEvent(event.id)

        assertNull(eventDao.getAbsenceOf(event.id))
    }

    @Test
    fun upsertEventsWithRawIcs_with64EventsAnd5OverrideMasters_issues6OverrideCleanupQueries() = runTest {
        val accountId = AccountId(71)
        val calendarId = CalendarId("calendar://bulk-upsert")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        val batch = (1..64).map { index ->
            val start = LocalDateTime(2026, 6, 15 + ((index - 1) / 20), (index - 1) % 20, 0)
            val event = createEvent(
                eventId = EventId("event://bulk-$index"),
                calendarId = calendarId,
                dtStart = start,
                dtEndEffective = LocalDateTime(start.date, LocalTime(start.hour + 1, 0)),
            )
            val overrides = if (index <= 5) listOf(createOverride(event.id, start)) else emptyList()
            EventWithRawIcs(event, "", overrides)
        }

        recordingDriver.clear()
        eventDao.upsert(batch)

        val deleteAllCount = recordingDriver.preparedSql.countContains("DELETE FROM event_overrides WHERE masterId IN")
        val deleteStaleCount = recordingDriver.preparedSql.countContains("DELETE FROM event_overrides WHERE masterId =")
        assertEquals(1, deleteAllCount)
        // Some native drivers cache prepared statements and reuse the same SQL across executions,
        // so we assert the logical range instead of an exact prepare-count per master.
        assertTrue(deleteStaleCount in 1..5)
        assertTrue((deleteAllCount + deleteStaleCount) in 2..6)
    }

    @Test
    fun upsertEventsWithRawIcs_whenNoMasterHasOverrides_callsDeleteAllOverridesOnlyOnce() = runTest {
        val accountId = AccountId(72)
        val calendarId = CalendarId("calendar://bulk-upsert-no-overrides")
        seedCalendar(accountId = accountId, calendarId = calendarId, isVisible = true)
        val batch = (1..64).map { index ->
            val start = LocalDateTime(2026, 6, 20 + ((index - 1) / 20), (index - 1) % 20, 0)
            val event = createEvent(
                eventId = EventId("event://bulk-no-override-$index"),
                calendarId = calendarId,
                dtStart = start,
                dtEndEffective = LocalDateTime(start.date, LocalTime(start.hour + 1, 0)),
            )
            EventWithRawIcs(event, "", overrides = emptyList())
        }

        recordingDriver.clear()
        eventDao.upsert(batch)

        val deleteAllCount = recordingDriver.preparedSql.countContains("DELETE FROM event_overrides WHERE masterId IN")
        val deleteStaleCount = recordingDriver.preparedSql.countContains("DELETE FROM event_overrides WHERE masterId =")
        assertEquals(1, deleteAllCount)
        assertEquals(0, deleteStaleCount)
    }

    private suspend fun seedEvents(events: List<EventEntity>) {
        eventDao.seedEvents(events)
    }

    @Test
    fun getExistingUids_findsTheUidsStoredInAnyCalendar() = runTest {
        val firstCalendarId = CalendarId("calendar://first")
        val secondCalendarId = CalendarId("calendar://second")
        seedCalendar(accountId = AccountId(1), calendarId = firstCalendarId, isVisible = true)
        seedCalendar(accountId = AccountId(2), calendarId = secondCalendarId, isVisible = false)
        val start = LocalDateTime(2026, 6, 29, 9, 0)
        val end = LocalDateTime(2026, 6, 29, 10, 0)
        seedEvents(
            listOf(
                createEvent(EventId("event://a"), firstCalendarId, start, end, uid = "uid-a"),
                createEvent(EventId("event://b"), secondCalendarId, start, end, uid = "uid-b"),
                createEvent(EventId("event://b-copy"), firstCalendarId, start, end, uid = "uid-b"),
            ),
        )

        val existingUids = eventDao.getExistingUids(listOf("uid-a", "uid-b", "uid-unknown"))

        assertEquals(setOf("uid-a", "uid-b"), existingUids.toSet())
        assertEquals(2, existingUids.size)
    }

    private suspend fun seedCalendar(accountId: AccountId, calendarId: CalendarId, isVisible: Boolean) {
        accountDao.insert(AccountEntity(id = accountId))
        calendarDao.upsert(
            listOf(
                CalendarEntity(
                    id = calendarId,
                    accountId = accountId,
                    displayName = "Calendar ${calendarId.url}",
                    color = null,
                    isVisible = isVisible,
                ),
            ),
        )
    }

    @Test
    fun observeVisibleInRange_recurringMaster_matchesOnLaterOccurrenceBeyondDtStart() = runTest {
        val account = AccountId(30)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // DAILY infinite series starting far before the window: dtStart's own occurrence is out of
        // range but the series still overlaps → the master must be returned.
        val master = createRecurringEvent(
            eventId = EventId("event://daily-infinite"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2020, 1, 1, 9, 0),
            dtEndEffective = LocalDateTime(2020, 1, 1, 10, 0),
            rrule = RecurrenceRule(freq = Frequency.Daily),
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 29, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 30, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 29, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 30, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_recurringMaster_windowBeforeDtStart_excluded() = runTest {
        val account = AccountId(31)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val master = createRecurringEvent(
            eventId = EventId("event://daily-future"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
            rrule = RecurrenceRule(freq = Frequency.Daily),
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 1, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 2, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 1, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 2, 0, 0),
        ).first()

        assertTrue(observed.isEmpty())
    }

    @Test
    fun observeVisibleInRange_recurringMaster_finiteUntil_excludedAfterUpperBound() = runTest {
        val account = AccountId(32)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // DAILY UNTIL 2026-06-10 → the whole series ends well before the July window.
        val master = createRecurringEvent(
            eventId = EventId("event://daily-until"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = RecurrenceRule(
                freq = Frequency.Daily,
                until = RecurrenceUntil.DateTimeUtc(
                    LocalDateTime(2026, 6, 10, 9, 0).toInstant(TimeZone.UTC),
                ),
            ),
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 7, 1, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 7, 2, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 7, 1, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 7, 2, 0, 0),
        ).first()

        assertTrue(observed.isEmpty())
    }

    @Test
    fun observeVisibleInRange_recurringMaster_finiteUntil_includedWithinBound() = runTest {
        val account = AccountId(33)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val master = createRecurringEvent(
            eventId = EventId("event://daily-until-in"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = RecurrenceRule(
                freq = Frequency.Daily,
                until = RecurrenceUntil.DateTimeUtc(
                    LocalDateTime(2026, 6, 30, 9, 0).toInstant(TimeZone.UTC),
                ),
            ),
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 15, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 16, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 15, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 16, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_recurringFloatingMaster_matchesOnWallClock() = runTest {
        val account = AccountId(34)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // Floating DAILY series (no time-zone) starting before the window → matches on wall-clock.
        val master = createRecurringEvent(
            eventId = EventId("event://daily-floating"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2020, 1, 1, 9, 0),
            dtEndEffective = LocalDateTime(2020, 1, 1, 10, 0),
            rrule = RecurrenceRule(freq = Frequency.Daily),
            startZone = null,
            endZone = null,
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 29, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 30, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 29, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 30, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_recurringMaster_countUnknown_includedInFarFutureWindow() = runTest {
        val account = AccountId(35)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // COUNT without UNTIL → FiniteDeferred upper bound (open at sync); the range keeps the master and lets
        // the expander apply the cut-off later.
        val master = createRecurringEvent(
            eventId = EventId("event://daily-count"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2027, 1, 1, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2027, 1, 2, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2027, 1, 1, 0, 0),
            endLocalDateTime = LocalDateTime(2027, 1, 2, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_recurringAllDayMaster_matchedWithinDeviceZonePadding() = runTest {
        val account = AccountId(36)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // All-day bounds are computed at UTC midnight but padded by ±14h (widest UTC offset) so a device zone
        // ahead of UTC — where 2026-06-15 starts before UTC midnight — still matches. A window on 2026-06-14,
        // before the unpadded first-occurrence instant but inside that padding, must keep the master; the
        // expander decides afterwards. Without the padding the low bound would be 2026-06-15T00:00Z and exclude it.
        val dtStart = LocalDateTime(2026, 6, 15, 0, 0)
        val dtEnd = LocalDateTime(2026, 6, 16, 0, 0)
        val timing = EventTimingEntity(
            dtStart = dtStart,
            dtEnd = dtEnd,
            dtEndEffective = dtEnd,
            startTimeZone = null,
            endTimeZone = null,
            dtStartInstantMs = dtStart.toEpochMs(TimeZone.UTC),
            dtEndInstantMs = dtEnd.toEpochMs(TimeZone.UTC),
            isAllDay = true,
        )
        val rrule = RecurrenceRule(freq = Frequency.Daily)
        val master = EventEntity(
            id = EventId("event://all-day-daily"),
            calendarId = calendarId,
            uid = "uid",
            content = EventContentEntity(
                summary = "All-day daily",
                timing = timing,
            ),
            rrule = rrule,
            hasRecurrence = true,
            recurrenceBounds = checkNotNull(
                toRecurrenceBoundsEntity(
                    timing = timing,
                    recurrenceRule = rrule,
                    rDates = emptyList(),
                ),
            ),
            etag = "etag-all-day-daily",
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 14, 12, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 14, 20, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 14, 12, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 14, 20, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_rdateOnlyMaster_isIncludedWithoutRrule() = runTest {
        val account = AccountId(37)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val timing = EventTimingEntity(
            dtStart = LocalDateTime(2026, 6, 29, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 29, 10, 0),
            startTimeZone = TimeZone.UTC.id,
            endTimeZone = TimeZone.UTC.id,
            dtStartInstantMs = LocalDateTime(2026, 6, 29, 9, 0).toEpochMs(TimeZone.UTC),
            dtEndInstantMs = LocalDateTime(2026, 6, 29, 10, 0).toEpochMs(TimeZone.UTC),
        )
        val rDates = listOf(IcalDateValue.Zoned(Instant.parse("2026-07-10T09:00:00Z"), TimeZone.UTC.id))
        val master = EventEntity(
            id = EventId("event://rdate-only"),
            calendarId = calendarId,
            uid = "uid",
            content = EventContentEntity(
                summary = "RDATE only",
                timing = timing,
            ),
            rDates = rDates,
            hasRecurrence = true,
            recurrenceBounds = toRecurrenceBoundsEntity(timing, recurrenceRule = null, rDates = rDates),
            etag = "etag-rdate-only",
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 7, 10, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 7, 11, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 7, 10, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 7, 11, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_rdateBeforeDtStart_usesFirstOccurrenceLowBound() = runTest {
        val account = AccountId(38)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val timing = EventTimingEntity(
            dtStart = LocalDateTime(2026, 7, 10, 9, 0),
            dtEndEffective = LocalDateTime(2026, 7, 10, 10, 0),
            startTimeZone = TimeZone.UTC.id,
            endTimeZone = TimeZone.UTC.id,
            dtStartInstantMs = LocalDateTime(2026, 7, 10, 9, 0).toEpochMs(TimeZone.UTC),
            dtEndInstantMs = LocalDateTime(2026, 7, 10, 10, 0).toEpochMs(TimeZone.UTC),
        )
        val rDates = listOf(IcalDateValue.Zoned(Instant.parse("2026-06-10T09:00:00Z"), TimeZone.UTC.id))
        val master = EventEntity(
            id = EventId("event://rdate-before-dtstart"),
            calendarId = calendarId,
            uid = "uid",
            content = EventContentEntity(
                summary = "RDATE before DTSTART",
                timing = timing,
            ),
            rDates = rDates,
            hasRecurrence = true,
            recurrenceBounds = toRecurrenceBoundsEntity(timing, recurrenceRule = null, rDates = rDates),
            etag = "etag-rdate-before",
        )
        seedEvents(listOf(master))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 10, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 11, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 10, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 11, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_overrideMovedPastTheSeriesEnd_keepsItsMasterVisible() = runTest {
        val account = AccountId(39)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // DAILY UNTIL 06-10, but the 06-03 instance was moved to August: the series bounds end in
        // June, so only the override branch can bring the master back for an August window.
        val master = createRecurringEvent(
            eventId = EventId("event://moved-instance"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = RecurrenceRule(
                freq = Frequency.Daily,
                until = RecurrenceUntil.DateTimeUtc(LocalDateTime(2026, 6, 10, 9, 0).toInstant(TimeZone.UTC)),
            ),
        )
        val moved = createOverride(master.id, LocalDateTime(2026, 6, 3, 9, 0), movedTo = LocalDateTime(2026, 8, 20, 9, 0))
        eventDao.upsert(listOf(EventWithRawIcs(master, "", listOf(moved))))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 8, 20, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 8, 21, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 8, 20, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 8, 21, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_windowOnTheVacatedSlot_isCoveredByTheSeriesBoundsAlone() = runTest {
        val account = AccountId(40)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // Mirror of the test above, on the slot the instance *left*. No override branch can match
        // there — the effective position is in August — yet the master must still be returned so
        // the expander can hide the vacated occurrence.
        val master = createRecurringEvent(
            eventId = EventId("event://vacated-slot"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = RecurrenceRule(
                freq = Frequency.Daily,
                until = RecurrenceUntil.DateTimeUtc(LocalDateTime(2026, 6, 10, 9, 0).toInstant(TimeZone.UTC)),
            ),
        )
        val moved = createOverride(master.id, LocalDateTime(2026, 6, 3, 9, 0), movedTo = LocalDateTime(2026, 8, 20, 9, 0))
        eventDao.upsert(listOf(EventWithRawIcs(master, "", listOf(moved))))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 3, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 4, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 3, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 4, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_movedOverrideOfANonRecurringEvent_doesNotWidenItsRange() = runTest {
        val account = AccountId(41)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // A dropped recurrence (RANGE=THISANDFUTURE, unsupported RRULE…) leaves `hasRecurrence = 0`
        // with its overrides still stored. The series is suspended, so they must not be rendered.
        val master = createEvent(
            eventId = EventId("event://dropped-recurrence"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
        )
        val moved = createOverride(master.id, LocalDateTime(2026, 6, 3, 9, 0), movedTo = LocalDateTime(2026, 8, 20, 9, 0))
        eventDao.upsert(listOf(EventWithRawIcs(master, "", listOf(moved))))

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 8, 20, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 8, 21, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 8, 20, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 8, 21, 0, 0),
        ).first()

        assertTrue(observed.isEmpty())
    }

    @Test
    fun observeVisibleInRange_loadsEachMasterWithItsOwnOverrides() = runTest {
        val account = AccountId(42)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        val rrule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 10)
        val first = createRecurringEvent(
            eventId = EventId("event://series-a"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = rrule,
        )
        val second = createRecurringEvent(
            eventId = EventId("event://series-b"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 14, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 15, 0),
            rrule = rrule,
        )
        val firstOverride = createOverride(first.id, LocalDateTime(2026, 6, 3, 9, 0), movedTo = LocalDateTime(2026, 6, 3, 11, 0))
        eventDao.upsert(
            listOf(
                EventWithRawIcs(first, "", listOf(firstOverride)),
                EventWithRawIcs(second, "", overrides = emptyList()),
            ),
        )

        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 6, 3, 0, 0).toEpochMs(TimeZone.UTC),
            endInstantMs = LocalDateTime(2026, 6, 4, 0, 0).toEpochMs(TimeZone.UTC),
            startLocalDateTime = LocalDateTime(2026, 6, 3, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 6, 4, 0, 0),
        ).first()

        assertEquals(listOf(first.id, second.id), observed.map { it.id })
        assertEquals(
            listOf(firstOverride.recurrenceKey),
            observed.single { it.id == first.id }.overrides.map { it.recurrenceKey },
        )
        assertTrue(observed.single { it.id == second.id }.overrides.isEmpty())
    }

    @Test
    fun observeVisibleInRange_movedAllDayOverride_matchedWithinDeviceZonePadding() = runTest {
        val account = AccountId(43)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // An all-day override is stored at UTC midnight but rendered in the reader's zone, so in UTC-10
        // its 2026-08-20 spans 08-20T10:00Z..08-21T10:00Z. An evening window there starts after the
        // unpadded stored end (08-21T00:00Z) and would miss it, exactly as for an all-day series.
        val master = createRecurringEvent(
            eventId = EventId("event://all-day-override"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = RecurrenceRule(
                freq = Frequency.Daily,
                until = RecurrenceUntil.DateTimeUtc(LocalDateTime(2026, 6, 10, 9, 0).toInstant(TimeZone.UTC)),
            ),
        )
        val movedStart = LocalDateTime(2026, 8, 20, 0, 0)
        val movedEnd = LocalDateTime(2026, 8, 21, 0, 0)
        val allDayOverride = createOverride(master.id, LocalDateTime(2026, 6, 3, 9, 0)).let { override ->
            override.copy(
                content = override.content.copy(
                    timing = EventTimingEntity(
                        dtStart = movedStart,
                        dtEnd = movedEnd,
                        dtEndEffective = movedEnd,
                        startTimeZone = null,
                        endTimeZone = null,
                        dtStartInstantMs = movedStart.toEpochMs(TimeZone.UTC),
                        dtEndInstantMs = movedEnd.toEpochMs(TimeZone.UTC),
                        isAllDay = true,
                    ),
                ),
            )
        }
        eventDao.upsert(listOf(EventWithRawIcs(master, "", listOf(allDayOverride))))

        val zone = TimeZone.of("Pacific/Honolulu") // UTC-10, no DST
        val start = LocalDateTime(2026, 8, 20, 20, 0).toInstant(zone)
        val end = LocalDateTime(2026, 8, 20, 23, 0).toInstant(zone)
        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = start.toEpochMilliseconds(),
            endInstantMs = end.toEpochMilliseconds(),
            startLocalDateTime = start.toLocalDateTime(zone),
            endLocalDateTime = end.toLocalDateTime(zone),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
    }

    @Test
    fun observeVisibleInRange_movedFloatingOverride_keepsItsFloatingMasterVisible() = runTest {
        val account = AccountId(44)
        val calendarId = CalendarId("calendar://recurring")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)

        // Floating counterpart of the anchored test above: a floating series carries no instant at all,
        // so only the wall-clock override branch can bring its master back for an August window.
        val master = createRecurringEvent(
            eventId = EventId("event://floating-moved-instance"),
            calendarId = calendarId,
            dtStart = LocalDateTime(2026, 6, 1, 9, 0),
            dtEndEffective = LocalDateTime(2026, 6, 1, 10, 0),
            rrule = RecurrenceRule(
                freq = Frequency.Daily,
                until = RecurrenceUntil.Floating(LocalDateTime(2026, 6, 10, 9, 0)),
            ),
            startZone = null,
            endZone = null,
        )
        val moved = createOverride(
            masterId = master.id,
            originalStart = LocalDateTime(2026, 6, 3, 9, 0),
            movedTo = LocalDateTime(2026, 8, 20, 9, 0),
            floating = true,
        )
        eventDao.upsert(listOf(EventWithRawIcs(master, "", listOf(moved))))

        // Wall-clock window read from a zone far from UTC: a floating instance ignores it entirely.
        val zone = TimeZone.of("Pacific/Honolulu")
        val observed = eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = LocalDateTime(2026, 8, 20, 0, 0).toEpochMs(zone),
            endInstantMs = LocalDateTime(2026, 8, 21, 0, 0).toEpochMs(zone),
            startLocalDateTime = LocalDateTime(2026, 8, 20, 0, 0),
            endLocalDateTime = LocalDateTime(2026, 8, 21, 0, 0),
        ).first()

        assertEquals(listOf(master.id), observed.map { it.id })
        assertEquals(listOf(moved.recurrenceKey), observed.single().overrides.map { it.recurrenceKey })
    }

    @Test
    fun observeVisibleInRange_allDayEvent_matchedOnWallClockInAWesternZone() = runTest {
        val account = AccountId(91)
        val calendarId = CalendarId("calendar://all-day")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)
        seedEvents(listOf(allDayEvent(calendarId)))

        // All-day rows are stored at UTC midnight but render as a plain wall-clock date, so in UTC-10 this
        // event occupies 08-20T10:00Z..08-21T10:00Z. Matching it on the stored instants would end it at
        // 08-21T00:00Z and miss an evening window that it visibly covers.
        val zone = TimeZone.of("Pacific/Honolulu")
        val observed = observeVisibleIn(account, LocalDateTime(2026, 8, 20, 20, 0), LocalDateTime(2026, 8, 20, 23, 0), zone)

        assertEquals(listOf(EventId("event://all-day")), observed)
    }

    @Test
    fun observeVisibleInRange_allDayEvent_notWidenedIntoNeighbouringDays() = runTest {
        val account = AccountId(92)
        val calendarId = CalendarId("calendar://all-day")
        seedCalendar(accountId = account, calendarId = calendarId, isVisible = true)
        seedEvents(listOf(allDayEvent(calendarId)))

        // The mirror case: widening the stored instants by the maximum UTC offset instead of comparing
        // wall-clocks would drag this 08-20 event into a window that ends the previous evening.
        val observed =
            observeVisibleIn(account, LocalDateTime(2026, 8, 19, 12, 0), LocalDateTime(2026, 8, 19, 18, 0), TimeZone.UTC)

        assertTrue(observed.isEmpty(), "an all-day event must not leak into a day it does not cover")
    }

    private fun allDayEvent(calendarId: CalendarId): EventEntity {
        val dtStart = LocalDateTime(2026, 8, 20, 0, 0)
        val dtEnd = LocalDateTime(2026, 8, 21, 0, 0)
        return EventEntity(
            id = EventId("event://all-day"),
            calendarId = calendarId,
            uid = "uid",
            content = EventContentEntity(
                summary = "All-day",
                timing = EventTimingEntity(
                    dtStart = dtStart,
                    dtEnd = dtEnd,
                    dtEndEffective = dtEnd,
                    startTimeZone = null,
                    endTimeZone = null,
                    dtStartInstantMs = dtStart.toEpochMs(TimeZone.UTC),
                    dtEndInstantMs = dtEnd.toEpochMs(TimeZone.UTC),
                    isAllDay = true,
                ),
            ),
            etag = "1",
        )
    }

    private suspend fun observeVisibleIn(
        account: AccountId,
        from: LocalDateTime,
        to: LocalDateTime,
        zone: TimeZone,
    ): List<EventId> {
        val start = from.toInstant(zone)
        val end = to.toInstant(zone)
        return eventDao.observeVisibleInRange(
            accountIds = setOf(account),
            startInstantMs = start.toEpochMilliseconds(),
            endInstantMs = end.toEpochMilliseconds(),
            startLocalDateTime = from,
            endLocalDateTime = to,
        ).first().map { it.id }
    }

    private fun createEvent(
        eventId: EventId,
        calendarId: CalendarId,
        dtStart: LocalDateTime,
        dtEndEffective: LocalDateTime,
        startZone: TimeZone? = TimeZone.UTC,
        endZone: TimeZone? = TimeZone.UTC,
        uid: String = "uid-${eventId.url}",
    ) = EventEntity(
        id = eventId,
        calendarId = calendarId,
        uid = uid,
        content = EventContentEntity(
            summary = "Summary ${eventId.url}",
            timing = EventTimingEntity(
                dtStart = dtStart,
                dtEndEffective = dtEndEffective,
                startTimeZone = startZone?.id,
                endTimeZone = endZone?.id,
                dtStartInstantMs = startZone?.let { dtStart.toEpochMs(it) },
                dtEndInstantMs = endZone?.let { dtEndEffective.toEpochMs(it) },
            ),
        ),
        etag = "etag-${eventId.url}",
    )

    private fun createRecurringEvent(
        eventId: EventId,
        calendarId: CalendarId,
        dtStart: LocalDateTime,
        dtEndEffective: LocalDateTime,
        rrule: RecurrenceRule,
        startZone: TimeZone? = TimeZone.UTC,
        endZone: TimeZone? = TimeZone.UTC,
    ): EventEntity {
        val timing = EventTimingEntity(
            dtStart = dtStart,
            dtEndEffective = dtEndEffective,
            startTimeZone = startZone?.id,
            endTimeZone = endZone?.id,
            dtStartInstantMs = startZone?.let { dtStart.toEpochMs(it) },
            dtEndInstantMs = endZone?.let { dtEndEffective.toEpochMs(it) },
        )
        return EventEntity(
            id = eventId,
            calendarId = calendarId,
            uid = "uid",
            content = EventContentEntity(
                summary = "Summary ${eventId.url}",
                timing = timing,
            ),
            rrule = rrule,
            hasRecurrence = true,
            recurrenceBounds = checkNotNull(
                toRecurrenceBoundsEntity(
                    timing = timing,
                    recurrenceRule = rrule,
                    rDates = emptyList(),
                ),
            ),
            etag = "etag-${eventId.url}",
        )
    }

    private fun LocalDateTime.toEpochMs(zone: TimeZone): Long = toInstant(zone).toEpochMilliseconds()

    private fun createOverride(
        masterId: EventId,
        originalStart: LocalDateTime,
        movedTo: LocalDateTime = originalStart,
        floating: Boolean = false,
    ): EventOverrideEntity {
        val originalEnd = LocalDateTime(originalStart.date, LocalTime(originalStart.hour + 1, originalStart.minute))
        val movedEnd = LocalDateTime(movedTo.date, LocalTime(movedTo.hour + 1, movedTo.minute))
        return EventOverrideEntity(
            masterId = masterId,
            recurrenceKey = if (floating) {
                RecurrenceKey.Floating(originalStart)
            } else {
                RecurrenceKey.Utc(originalStart.toInstant(TimeZone.UTC))
            },
            recurrenceIdValue = originalStart.toString(),
            recurrenceIdTzid = null,
            originalStartInstantMs = originalStart.toEpochMs(TimeZone.UTC).takeUnless { floating },
            originalEndInstantMs = originalEnd.toEpochMs(TimeZone.UTC).takeUnless { floating },
            originalStartLocalDateTime = originalStart,
            originalEndLocalDateTime = originalEnd,
            content = EventContentEntity(
                summary = "Moved instance",
                timing = EventTimingEntity(
                    dtStart = movedTo,
                    dtEndEffective = movedEnd,
                    startTimeZone = TimeZone.UTC.id.takeUnless { floating },
                    endTimeZone = TimeZone.UTC.id.takeUnless { floating },
                    dtStartInstantMs = movedTo.toEpochMs(TimeZone.UTC).takeUnless { floating },
                    dtEndInstantMs = movedEnd.toEpochMs(TimeZone.UTC).takeUnless { floating },
                ),
            ),
        )
    }

    private fun List<String>.countContains(fragment: String): Int {
        return count { sql -> sql.contains(fragment) }
    }
}
