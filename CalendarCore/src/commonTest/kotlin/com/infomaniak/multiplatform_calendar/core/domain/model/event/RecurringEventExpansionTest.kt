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
package com.infomaniak.multiplatform_calendar.core.domain.model.event

import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarSourceColor
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.IcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionLimits
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionOutcome
import com.infomaniak.multiplatform_calendar.core.utils.ColorComputation
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class RecurringEventExpansionTest {
    @BeforeTest
    fun setUp() {
        ColorComputation.resetCache()
    }

    @Test
    fun reportsTruncationWithMasterIdAndOutcome() = runTest {
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily))
        val truncations = mutableListOf<Pair<EventId, ExpansionOutcome>>()

        listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
            limits = ExpansionLimits(maxGeneratedOccurrences = 3),
            onExpansionTruncated = { masterId, outcome -> truncations += masterId to outcome },
        )

        assertEquals(EventId("event://daily") to ExpansionOutcome.TruncatedByOccurrenceCap, truncations.single())
    }

    @Test
    fun doesNotReportWhenSeriesCompletes() = runTest {
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3))
        var reported = false

        listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
            onExpansionTruncated = { _, _ -> reported = true },
        )

        assertFalse(reported, "a series that terminates naturally must not be reported as truncated")
    }

    @Test
    fun reportsTruncationForScannedInstanceCapOutcome() = runTest {
        val master = dailyMaster(
            id = "event://secondly",
            rule = RecurrenceRule(freq = Frequency.Secondly, occurrenceCount = 1_000_000),
        )
        val truncations = mutableListOf<Pair<EventId, ExpansionOutcome>>()

        listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2030, 1, 1),
            rangeEnd = utc(2100, 1, 1),
            timeZone = TimeZone.UTC,
            limits = ExpansionLimits(maxScannedInstances = 100),
            onExpansionTruncated = { masterId, outcome -> truncations += masterId to outcome },
        )

        assertEquals(EventId("event://secondly") to ExpansionOutcome.StoppedByScannedInstanceCap, truncations.single())
    }

    @Test
    fun reportsTruncationForConsecutiveEmptyPeriodsOutcome() = runTest {
        // FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=31 never resolves (Feb 31): only the forced DTSTART is emitted,
        // then the empty-period streak trips the cap — which must still be reported as a truncation.
        val master = dailyMaster(
            id = "event://feb31",
            rule = RecurrenceRule(freq = Frequency.Yearly, byMonth = listOf(2), byMonthDay = listOf(31)),
        )
        val truncations = mutableListOf<Pair<EventId, ExpansionOutcome>>()

        listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2999, 1, 1),
            timeZone = TimeZone.UTC,
            limits = ExpansionLimits(maxScannedPeriods = 50),
            onExpansionTruncated = { masterId, outcome -> truncations += masterId to outcome },
        )

        assertEquals(EventId("event://feb31") to ExpansionOutcome.StoppedByConsecutiveEmptyPeriods, truncations.single())
    }

    @Test
    fun occurrenceIdIsStableRegardlessOfObservationWindow() = runTest {
        // A given occurrence must keep the same synthetic `occurrence#key#masterId` id whatever window it is seen
        // through, so UI diffing stays stable — i.e. the key is anchored to the occurrence, not its
        // index within the returned list.
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 5))

        suspend fun idsByStart(rangeStart: Instant): Map<LocalDateTime, String> = listOf(EventWithOverrides(master))
            .expandRecurrencesInWindow(rangeStart = rangeStart, rangeEnd = utc(2026, 1, 11), timeZone = TimeZone.UTC)
            .associate { it.timing.bounds.startWallClock to it.occurrenceId.value }

        val wide = idsByStart(utc(2026, 1, 1))   // Jan 1..5
        val narrow = idsByStart(utc(2026, 1, 3)) // Jan 3..5 — same occurrences, later window start

        assertTrue(narrow.isNotEmpty(), "the later window must still contain occurrences")
        narrow.forEach { (start, id) -> assertEquals(wide[start], id, "occurrence $start changed id across windows") }
    }

    @Test
    fun nonRecurringEventsPassThroughUnchanged() = runTest {
        val plain = dailyMaster(id = "event://plain", rule = RecurrenceRule(freq = Frequency.Daily))
            .let { it.copy(content = it.content.copy(timing = it.timing.copy(recurrenceRule = null))) }
        val recurring = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 2))

        val result = listOf(EventWithOverrides(plain), EventWithOverrides(recurring)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        // The plain event passes through as-is (same instance, no synthetic key) while the master is replaced by
        // its 2 occurrences → 3 events total.
        assertEquals(3, result.size)
        assertTrue(result.contains(plain), "a non-recurring event must pass through untouched")
        assertTrue(
            result.none { it.masterEventId == recurring.masterEventId && it.occurrenceId == recurring.occurrenceId },
            "the recurring master itself must not survive expansion",
        )
        assertEquals(2, result.count { it.occurrenceId.value.endsWith("#event://daily") })
    }

    @Test
    fun emptyInputYieldsEmptyResult() = runTest {
        val result = emptyList<EventWithOverrides<Event>>().expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertTrue(result.isEmpty(), "an empty input must not crash and must yield an empty result")
    }

    @Test
    fun occurrencePreservesMasterFieldsIncludingRecurrenceRule() = runTest {
        val rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 2)
        val master = dailyMaster(id = "event://daily", rule = rule)

        val occurrences = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertEquals(2, occurrences.size)
        occurrences.forEach { occurrence ->
            assertTrue(occurrence.occurrenceId.value.endsWith("#event://daily"), "each occurrence gets its synthetic id")
            assertEquals(master.title, occurrence.title, "title must be copied from the master")
            assertEquals(master.colors, occurrence.colors, "colors must be copied from the master")
            assertEquals(master.canEdit, occurrence.canEdit, "editability must be copied from the master")
            assertEquals(
                rule,
                occurrence.timing.recurrenceRule,
                "the RRULE stays on the occurrence so consumers can still tell it belongs to a series",
            )
        }
    }

    @Test
    fun recurrenceExpansion_includesRDateOutsideRrulePattern() = runTest {
        val master = dailyMaster(id = "event://rdate", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 2)).let {
            it.copy(
                content = it.content.copy(
                    timing = it.timing.copy(
                        rDates = listOf(IcalDateValue.Zoned(Instant.parse("2026-01-10T10:00:00Z"), TimeZone.UTC.id)),
                    ),
                ),
            )
        }

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertTrue(result.any { it.timing.bounds.startWallClock == LocalDateTime(2026, 1, 10, 10, 0) })
    }

    @Test
    fun recurrenceExpansion_dateRDateOnTimedMaster_isAnchoredAtMasterStartTime() = runTest {
        val master = dailyMaster(
            id = "event://rdate-date",
            rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 1),
        ).run {
            copy(
                content = content.copy(
                    timing = zonedTiming(
                        start = LocalDateTime(2026, 1, 1, 10, 0),
                        end = LocalDateTime(2026, 1, 1, 11, 0),
                        zone = TimeZone.of("Europe/Paris"),
                        recurrenceRule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 1),
                        rDates = listOf(IcalDateValue.AllDay(kotlinx.datetime.LocalDate(2026, 1, 10))),
                    ),
                ),
            )
        }

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 15),
            timeZone = TimeZone.UTC,
        )

        assertTrue(result.any { it.timing.bounds.startWallClock == LocalDateTime(2026, 1, 10, 10, 0) })
    }

    @Test
    fun recurrenceExpansion_excludesExDateFromGeneratedSet() = runTest {
        val master = dailyMaster(id = "event://exdate", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3)).let {
            it.copy(
                content = it.content.copy(
                    timing = it.timing.copy(
                        exDates = listOf(IcalDateValue.Zoned(Instant.parse("2026-01-02T10:00:00Z"), TimeZone.UTC.id)),
                    ),
                ),
            )
        }

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertFalse(result.any { it.timing.bounds.startWallClock == LocalDateTime(2026, 1, 2, 10, 0) })
        assertEquals(2, result.size)
    }

    @Test
    fun recurrenceExpansion_dateExDateOnTimedMaster_excludesAnchoredOccurrence() = runTest {
        val master = dailyMaster(
            id = "event://exdate-date",
            rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
        ).run {
            copy(
                content = content.copy(
                    timing = zonedTiming(
                        start = LocalDateTime(2026, 1, 1, 10, 0),
                        end = LocalDateTime(2026, 1, 1, 11, 0),
                        zone = TimeZone.of("Europe/Paris"),
                        recurrenceRule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
                        exDates = listOf(IcalDateValue.AllDay(kotlinx.datetime.LocalDate(2026, 1, 2))),
                    ),
                ),
            )
        }

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 6),
            timeZone = TimeZone.UTC,
        )

        assertFalse(result.any { it.timing.bounds.startWallClock == LocalDateTime(2026, 1, 2, 10, 0) })
        assertEquals(2, result.size)
    }

    @Test
    fun recurrenceExpansion_exdateWithDifferentTzidStillExcludesZonedMasterOccurrence() = runTest {
        val paris = TimeZone.of("Europe/Paris")
        val master = dailyMaster(
            id = "event://exdate-zoned",
            rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
        ).run {
            copy(
                content = content.copy(
                    timing = zonedTiming(
                        start = LocalDateTime(2026, 1, 1, 10, 0),
                        end = LocalDateTime(2026, 1, 1, 11, 0),
                        zone = paris,
                        recurrenceRule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
                        exDates = listOf(IcalDateValue.Zoned(Instant.parse("2026-01-02T09:00:00Z"), "America/New_York")),
                    ),
                ),
            )
        }

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertFalse(result.any { it.timing.bounds.startWallClock == LocalDateTime(2026, 1, 2, 10, 0) })
        assertEquals(2, result.size)
    }

    @Test
    fun recurrenceExpansion_exdateUtcExcludesUtcMasterOccurrence() = runTest {
        val base = dailyMaster(
            id = "event://exdate-utc",
            rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
        )
        val master = base.copy(
            content = base.content.copy(
                timing = base.timing.copy(
                    recurrenceRule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
                    exDates = listOf(IcalDateValue.Zoned(Instant.parse("2026-01-02T10:00:00Z"), "Europe/Zurich")),
                ),
            ),
        )

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertFalse(result.any { it.timing.bounds.startWallClock == LocalDateTime(2026, 1, 2, 10, 0) })
        assertEquals(2, result.size)
    }

    @Test
    fun recurrenceExpansion_exdateFloatingExcludesFloatingMasterOccurrence() = runTest {
        val master = dailyMaster(
            id = "event://exdate-floating",
            rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
        ).run {
            copy(
                content = content.copy(
                    timing = floatingTiming(
                        start = LocalDateTime(2026, 1, 1, 10, 0),
                        end = LocalDateTime(2026, 1, 1, 11, 0),
                        recurrenceRule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
                        exDates = listOf(IcalDateValue.Floating(LocalDateTime(2026, 1, 2, 10, 0))),
                    ),
                ),
            )
        }

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertFalse(result.any { it.timing.bounds.startWallClock == LocalDateTime(2026, 1, 2, 10, 0) })
        assertEquals(2, result.size)
    }

    @Test
    fun recurrenceExpansion_keepsOccurrencesAcrossDstSpringForward() = runTest {
        val paris = TimeZone.of("Europe/Paris")
        val master = Event(
            masterEventId = EventId("event://dst-spring"),
            occurrenceId = OccurrenceId.Master(EventId("event://dst-spring")),
            calendarId = CalendarId("calendar://test"),
            accountId = AccountId(1L),
            content = EventContentData(
                title = "DST spring",
                timing = zonedTiming(
                    start = LocalDateTime(2026, 3, 28, 10, 0),
                    end = LocalDateTime(2026, 3, 28, 11, 0),
                    zone = paris,
                    recurrenceRule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
                ),
            ),
            calendarSourceColor = CalendarSourceColor(0xFF2196F3.toInt()),
            kind = EventKind.Standard,
            canEdit = true,
        )

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 3, 27),
            rangeEnd = utc(2026, 4, 2),
            timeZone = TimeZone.UTC,
        )

        assertEquals(
            listOf(
                LocalDateTime(2026, 3, 28, 10, 0),
                LocalDateTime(2026, 3, 29, 10, 0),
                LocalDateTime(2026, 3, 30, 10, 0),
            ),
            result.map { it.timing.bounds.startWallClock },
            "daily zoned expansion must keep all occurrences across DST spring-forward",
        )
    }

    @Test
    fun recurrenceExpansion_exdateStillExcludesAcrossDstFallBack() = runTest {
        val paris = TimeZone.of("Europe/Paris")
        val master = Event(
            masterEventId = EventId("event://dst-fall"),
            occurrenceId = OccurrenceId.Master(EventId("event://dst-fall")),
            calendarId = CalendarId("calendar://test"),
            accountId = AccountId(1L),
            content = EventContentData(
                title = "DST fall",
                timing = zonedTiming(
                    start = LocalDateTime(2026, 10, 24, 10, 0),
                    end = LocalDateTime(2026, 10, 24, 11, 0),
                    zone = paris,
                    recurrenceRule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3),
                    exDates = listOf(IcalDateValue.Zoned(Instant.parse("2026-10-25T09:00:00Z"), "America/New_York")),
                ),
            ),
            calendarSourceColor = CalendarSourceColor(0xFF2196F3.toInt()),
            kind = EventKind.Standard,
            canEdit = true,
        )

        val result = listOf(EventWithOverrides(master)).expandRecurrencesInWindow(
            rangeStart = utc(2026, 10, 23),
            rangeEnd = utc(2026, 10, 28),
            timeZone = TimeZone.UTC,
        )

        assertEquals(
            listOf(
                LocalDateTime(2026, 10, 24, 10, 0),
                LocalDateTime(2026, 10, 26, 10, 0),
            ),
            result.map { it.timing.bounds.startWallClock },
            "EXDATE must still match and exclude the fallback-day occurrence across DST changes",
        )
    }

    @Test
    fun overrideReplacesTheOccurrenceOfItsSlot() = runTest {
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3))
        val override = master.overrideAt(originalStart = LocalDateTime(2026, 1, 2, 10, 0), movedTo = LocalDateTime(2026, 1, 2, 15, 0))

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertEquals(3, result.size, "the overridden slot is replaced, not added to")
        val overridden = result.single { it.occurrenceId == override.second.occurrenceId }
        assertEquals("Moved instance", overridden.title, "the server's content wins over the master's")
        assertEquals(
            zonedBounds(LocalDateTime(2026, 1, 2, 15, 0), LocalDateTime(2026, 1, 2, 16, 0), TimeZone.UTC),
            overridden.timing.bounds,
        )
    }

    @Test
    fun overrideMatchesOnItsTheoreticalSlot_notOnWhereItWasMovedTo() = runTest {
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3))
        // The 01-02 instance moved onto 01-03, the day of another instance: that one must stay untouched.
        val override = master.overrideAt(originalStart = LocalDateTime(2026, 1, 2, 10, 0), movedTo = LocalDateTime(2026, 1, 3, 9, 0))

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertEquals(
            listOf(LocalDateTime(2026, 1, 1, 10, 0), LocalDateTime(2026, 1, 3, 10, 0), LocalDateTime(2026, 1, 3, 9, 0)),
            result.map { it.timing.bounds.startWallClock },
            "01-02 is vacated, 01-03 keeps its own occurrence, and the moved one lands next to it",
        )
    }

    @Test
    fun overrideMovedOutOfTheWindowLeavesItsSlotEmpty() = runTest {
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3))
        val override = master.overrideAt(originalStart = LocalDateTime(2026, 1, 2, 10, 0), movedTo = LocalDateTime(2026, 2, 20, 10, 0))

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertEquals(
            listOf(LocalDateTime(2026, 1, 1, 10, 0), LocalDateTime(2026, 1, 3, 10, 0)),
            result.map { it.timing.bounds.startWallClock },
        )
    }

    @Test
    fun overrideMovedIntoTheWindowIsEmittedThoughTheRuleGeneratesNothingThere() = runTest {
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3))
        val override = master.overrideAt(originalStart = LocalDateTime(2026, 1, 2, 10, 0), movedTo = LocalDateTime(2026, 2, 20, 10, 0))

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 2, 20),
            rangeEnd = utc(2026, 2, 21),
            timeZone = TimeZone.UTC,
        )

        assertEquals(listOf(override.second.occurrenceId), result.map { it.occurrenceId })
    }

    @Test
    fun cancelledOverrideRemovesItsOccurrence() = runTest {
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3))
        val override = master.overrideAt(originalStart = LocalDateTime(2026, 1, 2, 10, 0), status = EventStatus.CANCELLED)

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertEquals(
            listOf(LocalDateTime(2026, 1, 1, 10, 0), LocalDateTime(2026, 1, 3, 10, 0)),
            result.map { it.timing.bounds.startWallClock },
            "STATUS:CANCELLED on an override deletes that single occurrence",
        )
    }

    @Test
    fun overrideBeyondUntilIsDroppedAndReported() = runTest {
        val master = boundedMaster(untilDay = 3)
        // The series was shortened to 01-03 without this now out-of-range override being cleaned up.
        val orphan = master.overrideAt(originalStart = LocalDateTime(2026, 1, 10, 10, 0))
        val orphans = mutableListOf<Pair<EventId, RecurrenceKey>>()

        val result = listOf(EventWithOverrides(master, mapOf(orphan))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 20),
            timeZone = TimeZone.UTC,
            onOrphanOverrideDropped = { masterId, slot -> orphans += masterId to slot },
        )

        assertEquals(
            listOf(LocalDateTime(2026, 1, 1, 10, 0), LocalDateTime(2026, 1, 2, 10, 0), LocalDateTime(2026, 1, 3, 10, 0)),
            result.map { it.timing.bounds.startWallClock },
            "a RECURRENCE-ID past UNTIL stands for an occurrence the rule no longer produces",
        )
        assertEquals(listOf(master.masterEventId to orphan.first), orphans, "the dropped orphan is reported")
    }

    @Test
    fun overrideBeyondUntilIsKeptWhenAnRDateReAddsItsSlot() = runTest {
        val slot = LocalDateTime(2026, 1, 10, 10, 0)
        val master = boundedMaster(untilDay = 3, rDates = listOf(IcalDateValue.Zoned(slot.toInstant(TimeZone.UTC), "UTC")))
        val override = master.overrideAt(originalStart = slot)
        val orphans = mutableListOf<Pair<EventId, RecurrenceKey>>()

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 20),
            timeZone = TimeZone.UTC,
            onOrphanOverrideDropped = { masterId, slot -> orphans += masterId to slot },
        )

        assertEquals(
            slot,
            result.last().timing.bounds.startWallClock,
            "an RDATE is not bounded by UNTIL, so its slot is no orphan",
        )
        assertTrue(orphans.isEmpty(), "a slot listed in RDATE is never reported as an orphan")
    }

    @Test
    fun overrideMovedPastUntilIsKeptWhenItsSlotIsWithinBounds() = runTest {
        val master = boundedMaster(untilDay = 3)
        // A legitimate move: the slot stays in range, only the position the user dragged it to is past UNTIL.
        val override = master.overrideAt(
            originalStart = LocalDateTime(2026, 1, 2, 10, 0),
            movedTo = LocalDateTime(2026, 3, 1, 10, 0),
        )

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 3, 1),
            rangeEnd = utc(2026, 3, 2),
            timeZone = TimeZone.UTC,
        )

        assertEquals(
            listOf(override.second.occurrenceId),
            result.map { it.occurrenceId },
            "filtering must test the RECURRENCE-ID, never the override's own DTSTART",
        )
    }

    @Test
    fun overrideOnAnExDatedSlotIsStillEmitted() = runTest {
        val slot = LocalDateTime(2026, 1, 2, 10, 0)
        val master = dailyMaster(id = "event://daily", rule = RecurrenceRule(freq = Frequency.Daily, occurrenceCount = 3))
            .let { it.copy(content = it.content.copy(timing = it.timing.copy(exDates = listOf(IcalDateValue.Zoned(slot.toInstant(TimeZone.UTC), "UTC"))))) }
        val override = master.overrideAt(originalStart = slot)

        val result = listOf(EventWithOverrides(master, mapOf(override))).expandRecurrencesInWindow(
            rangeStart = utc(2026, 1, 1),
            rangeEnd = utc(2026, 1, 11),
            timeZone = TimeZone.UTC,
        )

        assertEquals(
            listOf(LocalDateTime(2026, 1, 1, 10, 0), LocalDateTime(2026, 1, 3, 10, 0), slot),
            result.map { it.timing.bounds.startWallClock },
            "an override outlives the EXDATE on its slot: it is a redefinition, not a rule occurrence",
        )
    }

    /** Mirrors what the mapper builds from an `EventOverrideEntity`: a ready-to-emit occurrence. */
    private fun Event.overrideAt(
        originalStart: LocalDateTime,
        movedTo: LocalDateTime = originalStart,
        status: EventStatus? = null,
    ): Pair<RecurrenceKey, Event> {
        val key = RecurrenceKey.Utc(originalStart.toInstant(TimeZone.UTC))
        val event = copy(
            occurrenceId = OccurrenceId.Recurrence(masterEventId, key),
            content = content.copy(
                title = "Moved instance",
                status = status,
                timing = content.timing.copy(
                    bounds = content.timing.bounds.movedTo(
                        start = movedTo,
                        end = LocalDateTime(movedTo.date, LocalTime(movedTo.hour + 1, movedTo.minute)),
                    ),
                    recurrenceRule = null,
                ),
            ),
        )
        return key to event
    }

    /** A daily master ending on `2026-01-<untilDay>`, the shape a shortened series has. */
    private fun boundedMaster(untilDay: Int, rDates: List<IcalDateValue> = emptyList()): Event {
        val master = dailyMaster(
            id = "event://bounded",
            rule = RecurrenceRule(
                freq = Frequency.Daily,
                until = RecurrenceUntil.DateTimeUtc(LocalDateTime(2026, 1, untilDay, 23, 59, 59).toInstant(TimeZone.UTC)),
            ),
        )
        return master.copy(content = master.content.copy(timing = master.timing.copy(rDates = rDates)))
    }

    private fun dailyMaster(id: String, rule: RecurrenceRule): Event = Event(
        masterEventId = EventId(id),
        occurrenceId = OccurrenceId.Master(EventId(id)),
        calendarId = CalendarId("calendar://test"),
        accountId = AccountId(1L),
        content = EventContentData(
            title = "Test",
            timing = zonedTiming(
                start = LocalDateTime(2026, 1, 1, 10, 0),
                end = LocalDateTime(2026, 1, 1, 11, 0),
                zone = TimeZone.UTC,
                recurrenceRule = rule,
            ),
        ),
        calendarSourceColor = CalendarSourceColor(0xFF2196F3.toInt()),
        kind = EventKind.Standard,
        canEdit = true,
    )

    private fun utc(year: Int, month: Int, day: Int): Instant =
        LocalDateTime(year, month, day, 0, 0).toInstant(TimeZone.UTC)
}
