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
package com.infomaniak.multiplatform_calendar.core.data.repository.utils

import com.infomaniak.multiplatform_calendar.core.data.local.projection.EventDotColorInRange
import com.infomaniak.multiplatform_calendar.core.data.local.projection.OverrideDotColorInRange
import com.infomaniak.multiplatform_calendar.core.data.mapper.eventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarColors
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.DotColor
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventStatus
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.expandRecurrenceOccurrencesInWindow
import com.infomaniak.multiplatform_calendar.core.domain.model.event.lastInclusiveDay
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.IcalDateValue
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.Occurrence
import com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrence.RecurrenceKey
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionLimits
import com.infomaniak.multiplatform_calendar.core.domain.recurrence.ExpansionOutcome
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.WeekDayNum
import com.infomaniak.multiplatform_core.timezones.timeZoneOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DotColorsByDayFoldTest {

    private val utc = TimeZone.UTC
    private val dayStart = LocalDateTime(2026, 6, 15, 0, 0)
    private val dayEnd = LocalDateTime(2026, 6, 16, 0, 0)

    private val red = 0xFFE53935.toInt()
    private val blue = 0xFF1E88E5.toInt()
    private val green = 0xFF43A047.toInt()

    @Test
    fun filteredPeriodsUseASharedBudgetAcrossDays() = runTest {
        val master = row(eventId = "event://filtered-periods", calendarColor = red, startHour = 8, endHour = 9)
            .copy(rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 24, byHour = listOf(23)))
        val reasons = mutableListOf<ExpansionOutcome>()
        val actual = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 25, 0, 0).toInstant(utc),
            timeZone = utc,
            limits = ExpansionLimits(maxScannedPeriods = 3),
            onExpansionTruncated = { _, reason -> reasons.add(reason) },
        )
        assertEquals(listOf(red), actual.sourceColorsOn(dayStart))
        assertEquals(listOf(ExpansionOutcome.StoppedBySharedPeriodBudget), reasons)
    }


    @Test
    fun sharedPeriodBudgetNotifiesOnceAcrossDailyWindows() = runTest {
        val master = row(eventId = "event://period-budget", calendarColor = red, startHour = 8, endHour = 9)
            .copy(rrule = RecurrenceRule(freq = Frequency.Secondly))
        val truncated = mutableListOf<ExpansionOutcome>()

        val actual = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 20, 0, 0).toInstant(utc),
            timeZone = utc,
            limits = ExpansionLimits(maxScannedPeriods = 1, maxScannedInstances = 1000),
            onExpansionTruncated = { _, outcome -> truncated.add(outcome) },
        )

        assertEquals(listOf(red), actual.sourceColorsOn(dayStart))
        assertEquals(listOf(ExpansionOutcome.StoppedBySharedPeriodBudget), truncated)
    }


    @Test
    fun sparseSubdailyIntervalsMatchOriginalAndAvoidDailyRestartBudget() = runTest {
        val from = dayStart.toInstant(utc)
        val until = LocalDateTime(2026, 6, 25, 0, 0).toInstant(utc)
        val rules = listOf(
            RecurrenceRule(freq = Frequency.Hourly, interval = 12),
            RecurrenceRule(freq = Frequency.Hourly, interval = 24),
            RecurrenceRule(freq = Frequency.Hourly, interval = 48),
            RecurrenceRule(freq = Frequency.Minutely, interval = 1440),
            RecurrenceRule(freq = Frequency.Secondly, interval = 86400),
        )
        for (rule in rules) {
            val master = row(eventId = "event://sparse-adaptive", calendarColor = red, startHour = 8, endHour = 9)
                .copy(rrule = rule)
            val outcomes = mutableListOf<ExpansionOutcome>()
            val actual = listOf(master).foldToDailyDotColors(
                rangeStart = from,
                rangeEnd = until,
                timeZone = utc,
                limits = ExpansionLimits(maxScannedPeriods = 3),
                onExpansionTruncated = { _, outcome -> outcomes.add(outcome) },
            )
            assertEquals(master.referenceDailyDots(from, until, utc), actual, "Mismatch for $rule")
            assertEquals(emptyList(), outcomes, "Unexpected truncation for $rule")
        }
    }

    @Test
    fun denseSubdailyRulesKeepEarlyExitWithTinyEmissionCap() = runTest {
        val end = LocalDateTime(2026, 6, 18, 0, 0).toInstant(utc)
        val rules = listOf(
            RecurrenceRule(freq = Frequency.Secondly, interval = 1),
            RecurrenceRule(freq = Frequency.Minutely, interval = 30),
            RecurrenceRule(freq = Frequency.Hourly, interval = 6),
        )
        for (rule in rules) {
            val master = row(eventId = "event://dense-adaptive", calendarColor = red, startHour = 8, endHour = 9)
                .copy(rrule = rule)
            val outcomes = mutableListOf<ExpansionOutcome>()
            val actual = listOf(master).foldToDailyDotColors(
                rangeStart = dayStart.toInstant(utc),
                rangeEnd = end,
                timeZone = utc,
                limits = ExpansionLimits(maxGeneratedOccurrences = 1),
                onExpansionTruncated = { _, reason -> outcomes.add(reason) },
            )
            assertEquals(3, actual.size, "Daily presence missing for $rule")
            assertEquals(emptyList(), outcomes, "Dense fast path truncated for $rule")
        }
    }

    @Test
    fun sparseSubdailyExceptionsRetainExdateRdateAndMovedOverride() = runTest {
        val excluded = LocalDateTime(2026, 6, 17, 8, 0)
        val movedSlot = LocalDateTime(2026, 6, 19, 8, 0)
        val movedTo = LocalDateTime(2026, 6, 20, 14, 0)
        val added = LocalDateTime(2026, 6, 16, 13, 0)
        val master = row(eventId = "event://sparse-exceptions", calendarColor = blue, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 48),
                exDates = listOf(IcalDateValue.Zoned(excluded.toInstant(utc), utc.id)),
                rDates = listOf(IcalDateValue.Zoned(added.toInstant(utc), utc.id)),
                overrides = listOf(
                    override(
                        recurrenceKey = RecurrenceKey.Utc(movedSlot.toInstant(utc)),
                        start = movedTo,
                        end = LocalDateTime(2026, 6, 20, 15, 0),
                        colorArgb = green,
                    ),
                ),
            )
        val actual = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 21, 0, 0).toInstant(utc),
            timeZone = utc,
        )
        assertEquals(listOf(blue), actual.sourceColorsOn(dayStart))
        assertEquals(listOf(blue), actual.sourceColorsOn(added))
        assertNull(actual[excluded.date])
        assertNull(actual[LocalDate(2026, 6, 18)])
        assertNull(actual[movedSlot.date])
        assertEquals(listOf(green), actual.sourceColorsOn(movedTo))
    }

    @Test
    fun sparseSubdailyTraversalMatchesRfcAcrossZurichDst() = runTest {
        val zone = TimeZone.of("Europe/Zurich")
        val starts = listOf(
            LocalDateTime(2026, 3, 27, 8, 0),
            LocalDateTime(2026, 10, 23, 8, 0),
        )
        for (start in starts) {
            val master = row(eventId = "event://sparse-dst", calendarColor = blue, startHour = 8, endHour = 9)
                .copy(
                    dtStart = start,
                    dtEndEffective = LocalDateTime(start.date, LocalTime(9, 0)),
                    startZoneId = zone.id,
                    endZoneId = zone.id,
                    rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 24),
                )
            val from = start.date.atStartOfDayIn(zone)
            val until = start.date.plus(7, DateTimeUnit.DAY).atStartOfDayIn(zone)
            assertEquals(
                master.referenceDailyDots(from, until, zone),
                listOf(master).foldToDailyDotColors(from, until, zone),
                "Mismatch across Zurich DST for $start",
            )
        }
    }

    @Test
    fun fallBackDayDotsEarliestDisplayedInstanceNotFirstChronologicalInstance() = runTest {
        val zone = TimeZone.of("Europe/Zurich")
        val master = row(eventId = "event://dst-series", calendarColor = blue, startHour = 0, endHour = 0)
            .copy(
                dtStart = LocalDateTime(2026, 10, 25, 0, 45),
                dtEndEffective = LocalDateTime(2026, 10, 25, 1, 15),
                startZoneId = "UTC",
                endZoneId = "UTC",
                rrule = RecurrenceRule(freq = Frequency.Minutely, interval = 30),
            )
        val plain = row(eventId = "event://dst-plain", calendarColor = red, startHour = 2, endHour = 3)
            .copy(
                dtStart = LocalDateTime(2026, 10, 25, 2, 30),
                dtEndEffective = LocalDateTime(2026, 10, 25, 3, 0),
                startZoneId = zone.id,
                endZoneId = zone.id,
            )
        val day = LocalDate(2026, 10, 25)
        val from = day.atStartOfDayIn(zone)
        val until = day.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone)
        val actual = listOf(master, plain).foldToDailyDotColors(from, until, zone)
        // A UTC series starting 00:45Z repeats every 30 minutes: 00:45Z displays 02:45 CEST,
        // while the later 01:15Z instance displays 02:15 CET on the repeated hour. The earliest
        // displayed start (02:15) must win the day's dot order over the plain 02:30 event.
        assertEquals(listOf(blue, red), actual.sourceColorsOn(LocalDateTime(2026, 10, 25, 2, 0)))
    }

    @Test
    fun zeroDurationInstancesDotTheirInternalMidnightDays() = runTest {
        val zone = TimeZone.of("Europe/Zurich")
        val rules = listOf(
            RecurrenceRule(freq = Frequency.Hourly, interval = 1),
            RecurrenceRule(freq = Frequency.Hourly, interval = 24, byHour = listOf(0)),
        )
        for (rule in rules) {
            val master = row(eventId = "event://zero-duration", calendarColor = red, startHour = 0, endHour = 0)
                .copy(startZoneId = zone.id, endZoneId = zone.id, rrule = rule)
            val from = LocalDateTime(2026, 6, 15, 0, 0).toInstant(zone)
            val until = LocalDateTime(2026, 6, 18, 0, 0).toInstant(zone)
            val actual = listOf(master).foldToDailyDotColors(from, until, zone)
            assertEquals(
                master.referenceDailyDots(from, until, zone),
                actual,
                "Midnight mismatch for $rule",
            )
            // Zero-duration instances landing exactly on internal midnights must still dot
            // those days; per-day windows otherwise reject both of their edges.
            assertEquals(listOf(red), actual.sourceColorsOn(LocalDateTime(2026, 6, 16, 0, 0)), "Jun 16 for $rule")
            assertEquals(listOf(red), actual.sourceColorsOn(LocalDateTime(2026, 6, 17, 0, 0)), "Jun 17 for $rule")
        }
    }

    @Test
    fun timeSelectorsKeepConservativeDailyPath() = runTest {
        val master = row(eventId = "event://filtered-adaptive", calendarColor = red, startHour = 8, endHour = 9)
            .copy(rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 24, byHour = listOf(23)))
        val outcomes = mutableListOf<ExpansionOutcome>()
        listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 25, 0, 0).toInstant(utc),
            timeZone = utc,
            limits = ExpansionLimits(maxScannedPeriods = 3),
            onExpansionTruncated = { _, outcome -> outcomes.add(outcome) },
        )
        assertEquals(listOf(ExpansionOutcome.StoppedBySharedPeriodBudget), outcomes)
    }

    @Test
    fun filteredMinuteScanStopsPastWindowInsteadOfDrainingTheSharedBudget() = runTest {
        val master = row(eventId = "event://filtered-minutes", calendarColor = red, startHour = 8, endHour = 9)
            .copy(
                dtEndEffective = LocalDateTime(2026, 6, 15, 8, 1),
                rrule = RecurrenceRule(freq = Frequency.Minutely, byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY))),
            )
        val end = LocalDateTime(2026, 7, 27, 0, 0).toInstant(utc)
        val outcomes = mutableListOf<ExpansionOutcome>()
        val actual = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = end,
            timeZone = utc,
            onExpansionTruncated = { _, outcome -> outcomes.add(outcome) },
        )
        assertEquals(master.referenceDailyDots(dayStart.toInstant(utc), end, utc), actual)
        assertEquals(emptyList(), outcomes)
        assertEquals(listOf(red), actual.sourceColorsOn(LocalDateTime(2026, 7, 20, 8, 0)))
    }

    @Test
    fun denseRulesMatchOriginalOccurrenceExpansion() = runTest {
        val cases = listOf(
            RecurrenceRule(freq = Frequency.Secondly, interval = 1800),
            RecurrenceRule(freq = Frequency.Minutely, interval = 17),
            RecurrenceRule(freq = Frequency.Minutely, occurrenceCount = 5_000),
            RecurrenceRule(freq = Frequency.Hourly, interval = 5),
            RecurrenceRule(freq = Frequency.Hourly, interval = 30),
            RecurrenceRule(freq = Frequency.Hourly, occurrenceCount = 15),
            RecurrenceRule(freq = Frequency.Daily, interval = 2),
        )
        val end = LocalDateTime(2026, 6, 20, 0, 0).toInstant(utc)
        for (rule in cases) {
            val master = row(eventId = "event://equivalence", calendarColor = red, startHour = 8, endHour = 9)
                .copy(rrule = rule)
            assertEquals(
                master.referenceDailyDots(dayStart.toInstant(utc), end, utc),
                listOf(master).foldToDailyDotColors(dayStart.toInstant(utc), end, utc),
                "Mismatch for $rule",
            )
        }
    }


    @Test
    fun spanningInstanceKeepsItsLaterDaysDottedWhenItsStartDayIsAlreadyDotted() = runTest {
        val master = row(eventId = "event://spanning", calendarColor = blue, startHour = 6, endHour = 19)
            .copy(rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 12))
        val plain = row(eventId = "event://plain-three", calendarColor = red, startHour = 3, endHour = 4)
            .copy(
                dtStart = LocalDateTime(2026, 6, 16, 3, 0),
                dtEndEffective = LocalDateTime(2026, 6, 16, 4, 0),
            )
        val actual = listOf(master, plain).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 17, 0, 0).toInstant(utc),
            timeZone = utc,
        )
        assertEquals(listOf(blue), actual.sourceColorsOn(dayStart))
        // The 18:00 instance loses its own day to the 06:00 instance but must still dot Jun 16,
        // where it is displayed at midnight — earlier than the plain 03:00 event.
        assertEquals(listOf(blue, red), actual.sourceColorsOn(LocalDateTime(2026, 6, 16, 0, 0)))
    }

    @Test
    fun explicitDatesAndExclusionsMatchOriginalExpansion() = runTest {
        val added = LocalDateTime(2026, 6, 16, 8, 0)
        val excluded = LocalDateTime(2026, 6, 18, 8, 0)
        val master = row(eventId = "event://extra-dates", calendarColor = blue, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(freq = Frequency.Daily, interval = 3),
                rDates = listOf(IcalDateValue.Zoned(added.toInstant(utc), utc.id)),
                exDates = listOf(IcalDateValue.Zoned(excluded.toInstant(utc), utc.id)),
            )
        val end = LocalDateTime(2026, 6, 20, 0, 0).toInstant(utc)
        val actual = listOf(master).foldToDailyDotColors(dayStart.toInstant(utc), end, utc)
        assertEquals(master.referenceDailyDots(dayStart.toInstant(utc), end, utc), actual)
        assertEquals(listOf(blue), actual.sourceColorsOn(added))
        assertNull(actual[excluded.date])
    }


    @Test
    fun longSubdailyInstanceMatchesOriginalExpansionAcrossMultipleDays() = runTest {
        val master = row(eventId = "event://long-occurrence", calendarColor = red, startHour = 8, endHour = 9)
            .copy(
                dtEndEffective = LocalDateTime(2026, 6, 17, 9, 0),
                rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 48),
            )
        val end = LocalDateTime(2026, 6, 19, 0, 0).toInstant(utc)
        val actual = listOf(master).foldToDailyDotColors(dayStart.toInstant(utc), end, utc)
        assertEquals(master.referenceDailyDots(dayStart.toInstant(utc), end, utc), actual)
        assertEquals(listOf(red), actual.sourceColorsOn(LocalDateTime(2026, 6, 16, 0, 0)))
        assertEquals(listOf(red), actual.sourceColorsOn(LocalDateTime(2026, 6, 17, 0, 0)))
    }


    @Test
    fun dailyScanPreservesOverlappingInstancesAcrossDstTransitions() = runTest {
        val zone = TimeZone.of("Europe/Zurich")
        val transitions = listOf(
            LocalDateTime(2026, 3, 28, 23, 30),
            LocalDateTime(2026, 10, 24, 23, 30),
        )
        for (start in transitions) {
            val end = start.date.plus(3, DateTimeUnit.DAY).atStartOfDayIn(zone).toLocalDateTime(zone)
            val master = row(eventId = "event://dst", calendarColor = green, startHour = 8, endHour = 9)
                .copy(
                    dtStart = start,
                    dtEndEffective = LocalDateTime(start.date.plus(1, DateTimeUnit.DAY), LocalTime(0, 30)),
                    startZoneId = zone.id,
                    endZoneId = zone.id,
                    rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 2),
                )
            val from = start.toInstant(zone)
            val to = end.toInstant(zone)
            assertEquals(
                master.referenceDailyDots(from, to, zone),
                listOf(master).foldToDailyDotColors(from, to, zone),
                "Mismatch over DST near $start",
            )
        }
    }


    @Test
    fun cancelledSubdailyOverrideRemovesOnlyItsOwnSlot() = runTest {
        val cancelled = LocalDateTime(2026, 6, 16, 8, 0)
        val master = row(eventId = "event://cancelled", calendarColor = blue, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 24),
                overrides = listOf(
                    override(
                        recurrenceKey = RecurrenceKey.Utc(cancelled.toInstant(utc)),
                        start = cancelled,
                        end = LocalDateTime(2026, 6, 16, 9, 0),
                        colorArgb = null,
                    ).copy(status = EventStatus.CANCELLED),
                ),
            )
        val actual = listOf(master).foldToDailyDotColors(
            dayStart.toInstant(utc), LocalDateTime(2026, 6, 18, 0, 0).toInstant(utc), utc,
        )
        assertEquals(listOf(blue), actual.sourceColorsOn(dayStart))
        assertNull(actual[cancelled.date])
        assertEquals(listOf(blue), actual.sourceColorsOn(LocalDateTime(2026, 6, 17, 8, 0)))
    }


    @Test
    fun subdailyOverrideDoesNotKeepDotAtMovedSlot() = runTest {
        val overridden = LocalDateTime(2026, 6, 16, 8, 0)
        val moved = LocalDateTime(2026, 6, 17, 14, 0)
        val master = row(eventId = "event://hourly-override", calendarColor = blue, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(freq = Frequency.Hourly, interval = 24),
                overrides = listOf(
                    override(
                        recurrenceKey = RecurrenceKey.Utc(overridden.toInstant(utc)),
                        start = moved,
                        end = LocalDateTime(2026, 6, 17, 15, 0),
                        colorArgb = green,
                    ),
                ),
            )
        val actual = listOf(master).foldToDailyDotColors(
            dayStart.toInstant(utc), LocalDateTime(2026, 6, 18, 0, 0).toInstant(utc), utc,
        )
        assertEquals(listOf(blue), actual.sourceColorsOn(dayStart))
        assertNull(actual[overridden.date])
        assertEquals(listOf(blue, green), actual.sourceColorsOn(moved))
    }


    @Test
    fun subdailyRuleRecordsEveryVisibleDayWithoutMaterializingAllOccurrences() = runTest {
        val master = row(eventId = "event://secondly", calendarColor = red, startHour = 8, endHour = 9)
            .copy(rrule = RecurrenceRule(freq = Frequency.Secondly))
        val truncated = mutableListOf<ExpansionOutcome>()

        val colors = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 18, 0, 0).toInstant(utc),
            timeZone = utc,
            limits = ExpansionLimits(maxGeneratedOccurrences = 1),
            onExpansionTruncated = { _, reason -> truncated += reason },
        )

        assertEquals(listOf(red), colors.sourceColorsOn(dayStart))
        assertEquals(listOf(red), colors.sourceColorsOn(LocalDateTime(2026, 6, 16, 0, 0)))
        assertEquals(listOf(red), colors.sourceColorsOn(LocalDateTime(2026, 6, 17, 0, 0)))
        assertEquals(emptyList(), truncated)
    }

    @Test
    fun subdailyRuleRespectsExcludedFirstCandidateWithinDay() = runTest {
        val first = LocalDateTime(2026, 6, 15, 8, 0)
        val master = row(eventId = "event://minute", calendarColor = blue, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(freq = Frequency.Minutely, occurrenceCount = 2),
                exDates = listOf(IcalDateValue.Zoned(first.toInstant(utc), utc.id)),
            )
        val result = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )
        assertEquals(listOf(blue), result.sourceColorsOn(dayStart))
    }

    @Test
    fun foldToDailyDotColors_ordersColorsByPerDayEventSort_notInputOrder() = runTest {
        val rows = listOf(
            row(eventId = "event://blue-09", calendarId = "calendar://blue", calendarColor = blue, startHour = 9, endHour = 10),
            row(eventId = "event://red-08", calendarId = "calendar://red", calendarColor = red, startHour = 8, endHour = 9),
        )

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(red, blue), result.sourceColorsOn(dayStart))
    }

    @Test
    fun foldToDailyDotColors_keepsEarliestKeyPerColor_beforeFinalColorSort() = runTest {
        val rows = listOf(
            row(eventId = "event://red-15", calendarId = "calendar://red", calendarColor = red, startHour = 15, endHour = 16),
            row(eventId = "event://blue-10", calendarId = "calendar://blue", calendarColor = blue, startHour = 10, endHour = 11),
            row(eventId = "event://red-08", calendarId = "calendar://red", calendarColor = red, startHour = 8, endHour = 9),
        )

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(red, blue), result.sourceColorsOn(dayStart))
    }

    @Test
    fun foldToDailyDotColors_dotsEventColor_whenItOverridesItsCalendarColor() = runTest {
        val rows = listOf(
            row(eventId = "event://inherited-08", calendarColor = blue, startHour = 8, endHour = 9),
            row(eventId = "event://recolored-10", calendarColor = blue, eventColor = red, startHour = 10, endHour = 11),
            row(eventId = "event://inherited-12", calendarColor = blue, startHour = 12, endHour = 13),
        )

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        // Two effective colors for one calendar: two dots, and the third event joins the first one's dot.
        assertEquals(listOf(blue, red), result.sourceColorsOn(dayStart))
    }

    @Test
    fun foldToDailyDotColors_keepsOneDotPerCalendar_whenTwoCalendarsShareSameColor() = runTest {
        val rows = listOf(
            row(eventId = "event://red1-08", calendarId = "calendar://red1", calendarColor = red, startHour = 8, endHour = 9),
            row(eventId = "event://red2-10", calendarId = "calendar://red2", calendarColor = red, startHour = 10, endHour = 11),
        )

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        assertEquals(
            listOf(red, red),
            result.sourceColorsOn(dayStart),
            "each calendar owns its dot, even when both dots end up the same color",
        )
    }

    @Test
    fun foldToDailyDotColors_collapsesToOneDot_whenOneCalendarRepeatsItsColor() = runTest {
        val rows = listOf(
            row(eventId = "event://red-08", calendarColor = red, startHour = 8, endHour = 9),
            row(eventId = "event://red-10", calendarColor = red, startHour = 10, endHour = 11),
        )

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(red), result.sourceColorsOn(dayStart))
    }

    @Test
    fun foldToDailyDotColors_usesDefaultColor_whenNeitherEventNorCalendarDeclaresOne() = runTest {
        val rows = listOf(row(eventId = "event://colorless", calendarColor = null, startHour = 8, endHour = 9))

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(CalendarColors.DEFAULT_SOURCE_COLOR), result.sourceColorsOn(dayStart))
    }

    @Test
    fun foldToDailyDotColors_ordersAllDayBeforeTimed() = runTest {
        val rows = listOf(
            row(eventId = "event://timed", calendarId = "calendar://blue", calendarColor = blue, startHour = 8, endHour = 9),
            allDayRow(eventId = "event://all-day", calendarId = "calendar://red", calendarColor = red),
        )

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(red, blue), result.sourceColorsOn(dayStart))
    }

    @Test
    fun foldToDailyDotColors_orphanOverrideMovedIntoRange_doesNotDotItsDay() = runTest {
        val orphanDay = LocalDateTime(2026, 6, 16, 10, 0)

        val master = row(eventId = "event://bounded", calendarColor = red, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(
                    freq = Frequency.Daily,
                    until = RecurrenceUntil.DateTimeUtc(LocalDateTime(2026, 6, 15, 23, 59, 59).toInstant(utc)),
                ),
                overrides = listOf(
                    OverrideDotColorInRange(
                        recurrenceKey = RecurrenceKey.Zoned(LocalDateTime(2026, 6, 20, 8, 0), utc.id),
                        dtStart = orphanDay,
                        dtEndEffective = orphanDay,
                        startTimeZone = utc.id,
                        endTimeZone = utc.id,
                        isAllDay = false,
                        colorArgb = null,
                        status = null,
                    ),
                ),
            )

        val result = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 17, 0, 0).toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(red), result.sourceColorsOn(dayStart))
        assertNull(result[orphanDay.date])
    }

    @Test
    fun foldToDailyDotColors_exDatedOccurrence_isNotDotted() = runTest {
        val excluded = LocalDateTime(2026, 6, 16, 8, 0)

        val master = row(eventId = "event://daily", calendarColor = red, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(freq = Frequency.Daily),
                exDates = listOf(IcalDateValue.Zoned(excluded.toInstant(utc), utc.id)),
            )

        val result = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 17, 0, 0).toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(red), result.sourceColorsOn(dayStart))
        assertNull(result[excluded.date])
    }

    @Test
    fun foldToDailyDotColors_rDatedOccurrence_isDotted() = runTest {
        val added = LocalDateTime(2026, 6, 16, 8, 0)

        val master = row(eventId = "event://rdated", calendarColor = red, startHour = 8, endHour = 9)
            .copy(rDates = listOf(IcalDateValue.Zoned(added.toInstant(utc), utc.id)))

        val result = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 17, 0, 0).toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(red), result.sourceColorsOn(dayStart))
        assertEquals(listOf(red), result.sourceColorsOn(added))
    }

    @Test
    fun foldToDailyDotColors_dotsOverrideOwnColor_onTheDayItLandsOn() = runTest {
        val overriddenSlot = LocalDateTime(2026, 6, 16, 8, 0)
        val movedTo = LocalDateTime(2026, 6, 17, 14, 0)

        val master = row(eventId = "event://daily", calendarColor = blue, startHour = 8, endHour = 9)
            .copy(
                rrule = RecurrenceRule(freq = Frequency.Daily),
                overrides = listOf(
                    override(
                        recurrenceKey = RecurrenceKey.Utc(overriddenSlot.toInstant(utc)),
                        start = movedTo,
                        end = LocalDateTime(2026, 6, 17, 15, 0),
                        colorArgb = green,
                    ),
                ),
            )

        val result = listOf(master).foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = LocalDateTime(2026, 6, 18, 0, 0).toInstant(utc),
            timeZone = utc,
        )

        assertEquals(listOf(blue), result.sourceColorsOn(dayStart))
        assertNull(result[overriddenSlot.date]) // The slot it left is undotted
        assertEquals(listOf(blue, green), result.sourceColorsOn(movedTo))
    }

    @Test
    fun foldToDailyDotColors_identifiesEachDotByItsCalendarAndColor() = runTest {
        val rows = listOf(
            row(eventId = "event://inherited-08", calendarId = "calendar://a", calendarColor = blue, startHour = 8, endHour = 9),
            row(
                eventId = "event://recolored-10",
                calendarId = "calendar://a",
                calendarColor = blue,
                eventColor = red,
                startHour = 10,
                endHour = 11,
            ),
            row(eventId = "event://other-12", calendarId = "calendar://b", calendarColor = blue, startHour = 12, endHour = 13),
        )

        val result = rows.foldToDailyDotColors(
            rangeStart = dayStart.toInstant(utc),
            rangeEnd = dayEnd.toInstant(utc),
            timeZone = utc,
        )

        // Two dots of the same color are told apart by their calendar, two colors of one calendar by their color.
        assertEquals(
            listOf("calendar://a#$blue", "calendar://a#$red", "calendar://b#$blue"),
            result.getValue(dayStart.date).map { it.id }.sorted(),
        )
    }

    /** Reference: materialize the original unoptimized RFC expansion and fold its covered days. */
    private suspend fun EventDotColorInRange.referenceDailyDots(
        rangeStart: kotlin.time.Instant,
        rangeEnd: kotlin.time.Instant,
        zone: TimeZone,
    ): Map<LocalDate, List<DotColor>> {
        val timing = EventTiming(
            bounds = eventBounds(
                start = dtStart,
                end = dtEndEffective,
                startZone = startZoneId?.let(::timeZoneOf),
                endZone = endZoneId?.let(::timeZoneOf),
                isAllDay = isAllDay,
            ),
            recurrenceRule = rrule,
            rDates = rDates,
            exDates = exDates,
        )
        val occurrences = ArrayList<Occurrence>()
        timing.expandRecurrenceOccurrencesInWindow(
            masterId = eventId,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            timeZone = zone,
            target = occurrences,
        )
        val visibleStart = rangeStart.toLocalDateTime(zone).date
        val visibleEnd = rangeEnd.toLocalDateTime(zone).lastInclusiveDay(notBefore = visibleStart)
        val dots = HashMap<LocalDate, List<DotColor>>()
        val color = DotColor.of(calendarId, eventColorArgb, calendarColorArgb)
        for (occurrence in occurrences) {
            val start = occurrence.bounds.startIn(zone)
            val end = occurrence.bounds.endIn(zone)
            var day = maxOf(start.date, visibleStart)
            val last = minOf(end.lastInclusiveDay(start.date), visibleEnd)
            while (day <= last) {
                dots[day] = listOf(color)
                day = day.plus(1, DateTimeUnit.DAY)
            }
        }
        return dots
    }

    private fun Map<LocalDate, List<DotColor>>.sourceColorsOn(dateTime: LocalDateTime): List<Int> {
        return getValue(dateTime.date).map { it.sourceColor }
    }

    private fun row(
        eventId: String,
        calendarId: String = "calendar://default",
        calendarColor: Int?,
        eventColor: Int? = null,
        startHour: Int,
        endHour: Int,
    ): EventDotColorInRange {
        return EventDotColorInRange(
            eventId = EventId(eventId),
            calendarId = CalendarId(calendarId),
            calendarColorArgb = calendarColor,
            eventColorArgb = eventColor,
            dtStart = LocalDateTime(2026, 6, 15, startHour, 0),
            dtEndEffective = LocalDateTime(2026, 6, 15, endHour, 0),
            startZoneId = utc.id,
            endZoneId = utc.id,
            isAllDay = false,
            rrule = null,
            rDates = emptyList(),
            exDates = emptyList(),
        )
    }

    private fun allDayRow(eventId: String, calendarId: String, calendarColor: Int?): EventDotColorInRange {
        return EventDotColorInRange(
            eventId = EventId(eventId),
            calendarId = CalendarId(calendarId),
            calendarColorArgb = calendarColor,
            eventColorArgb = null,
            dtStart = LocalDateTime(2026, 6, 15, 0, 0),
            dtEndEffective = LocalDateTime(2026, 6, 16, 0, 0),
            startZoneId = null,
            endZoneId = null,
            isAllDay = true,
            rrule = null,
            rDates = emptyList(),
            exDates = emptyList(),
        )
    }

    private fun override(
        recurrenceKey: RecurrenceKey,
        start: LocalDateTime,
        end: LocalDateTime,
        colorArgb: Int?,
    ): OverrideDotColorInRange {
        return OverrideDotColorInRange(
            recurrenceKey = recurrenceKey,
            dtStart = start,
            dtEndEffective = end,
            startTimeZone = utc.id,
            endTimeZone = utc.id,
            isAllDay = false,
            colorArgb = colorArgb,
            status = null,
        )
    }
}
