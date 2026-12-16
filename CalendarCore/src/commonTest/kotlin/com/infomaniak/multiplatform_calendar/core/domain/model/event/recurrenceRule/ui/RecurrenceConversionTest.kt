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
package com.infomaniak.multiplatform_calendar.core.domain.model.event.recurrenceRule.ui

import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventBounds
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventTiming
import com.infomaniak.multiplatform_calendar.core.domain.model.event.ZonedWallClock
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceRule
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.RecurrenceUntil
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.WeekDayNum
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
class RecurrenceConversionTest {
    private fun allDay(date: LocalDate = LocalDate(2026, 12, 21)): EventTiming =
        EventTiming(EventBounds.AllDay(date, date.plus(1, DateTimeUnit.DAY)))

    private fun floating() = EventTiming(
        EventBounds.Floating(
            LocalDateTime(2026, 12, 21, 17, 15), LocalDateTime(2026, 12, 21, 18, 15),
        ),
    )

    private fun zoned(zone: String = "Europe/Zurich") = EventTiming(
        EventBounds.Zoned(
            ZonedWallClock(LocalDateTime(2026, 12, 21, 17, 15), TimeZone.of(zone)),
            ZonedWallClock(LocalDateTime(2026, 12, 21, 18, 15), TimeZone.of(zone)),
        ),
    )

    @Test
    fun noRecurrenceIsNullInBothDirections() {
        val timing = allDay()

        assertEquals(UiRecurrence.None, timing.uiRecurrence)
        assertNull(UiRecurrence.None.toRecurrenceRule(timing))
    }

    @Test
    fun simplePresetsUseTheEventDtstart() {
        val timing = allDay()
        assertEquals(RecurrenceRule(Frequency.Daily), RecurrencePreset.Daily.toRecurrenceRule(timing))
        assertEquals(
            RecurrenceRule(Frequency.Weekly, byDay = listOf(WeekDayNum(dayOfWeek = DayOfWeek.MONDAY))),
            RecurrencePreset.Weekly.toRecurrenceRule(timing),
        )
        assertEquals(
            RecurrenceRule(Frequency.Monthly, byMonthDay = listOf(21)),
            RecurrencePreset.Monthly.toRecurrenceRule(timing),
        )
        assertEquals(
            RecurrenceRule(Frequency.Yearly, byMonth = listOf(12), byMonthDay = listOf(21)),
            RecurrencePreset.Yearly.toRecurrenceRule(timing),
        )
    }

    @Test
    fun simplePresetsRoundTripAsPresets() {
        for (type in listOf(RecurrencePreset.Daily, RecurrencePreset.Weekly, RecurrencePreset.Monthly, RecurrencePreset.Yearly)) {
            assertEquals(UiRecurrence.Preset(type), type.toRecurrenceRule(allDay()).toUiRecurrence(allDay()))
        }
    }

    @Test
    fun weeklyMultipleWeekdaysAreSortedAndRoundTrip() {
        val simple = SimpleRecurrence(
            2,
            RecurrencePattern.Weekly(setOf(DayOfWeek.FRIDAY, DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY)),
            RecurrenceEnd.After(12),
        )
        val rule = simple.toRecurrenceRule(allDay())
        assertEquals(2, rule.interval)
        assertEquals(12, rule.occurrenceCount)
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY), rule.byDay.map { it.dayOfWeek })
        assertEquals(UiRecurrence.Custom(simple), rule.toUiRecurrence(allDay()))
    }

    @Test
    fun monthlyModesEmitFirstLastAndFixedDayRules() {
        val modes = listOf(
            MonthlyMode.DayOfMonth(21) to RecurrenceRule(Frequency.Monthly, byMonthDay = listOf(21)),
            MonthlyMode.FirstWeekday(DayOfWeek.MONDAY) to RecurrenceRule(
                Frequency.Monthly,
                byDay = listOf(
                    WeekDayNum(
                        1,
                        DayOfWeek.MONDAY,
                    ),
                ),
            ),
            MonthlyMode.LastWeekday(DayOfWeek.MONDAY) to RecurrenceRule(
                Frequency.Monthly,
                byDay = listOf(WeekDayNum(-1, DayOfWeek.MONDAY)),
            ),
        )
        for ((mode, expected) in modes) {
            val actual = SimpleRecurrence(pattern = RecurrencePattern.Monthly(mode)).toRecurrenceRule(allDay())
            assertEquals(expected, actual)
            assertTrue(actual.toUiRecurrence(allDay()) !is UiRecurrence.Unsupported)
        }
    }

    @Test
    fun yearlyModesEmitFirstLastAndFixedDayRules() {
        val modes = listOf(
            YearlyMode.FixedDate(Month.DECEMBER, 21) to RecurrenceRule(
                Frequency.Yearly,
                byMonth = listOf(12),
                byMonthDay = listOf(21),
            ),
            YearlyMode.FirstWeekday(Month.DECEMBER, DayOfWeek.MONDAY) to RecurrenceRule(
                Frequency.Yearly,
                byMonth = listOf(12),
                byDay = listOf(WeekDayNum(1, DayOfWeek.MONDAY)),
            ),
            YearlyMode.LastWeekday(Month.DECEMBER, DayOfWeek.MONDAY) to RecurrenceRule(
                Frequency.Yearly,
                byMonth = listOf(12),
                byDay = listOf(WeekDayNum(-1, DayOfWeek.MONDAY)),
            ),
        )
        for ((mode, expected) in modes) {
            val actual = SimpleRecurrence(pattern = RecurrencePattern.Yearly(mode)).toRecurrenceRule(allDay())
            assertEquals(expected, actual)
            assertTrue(actual.toUiRecurrence(allDay()) !is UiRecurrence.Unsupported)
        }
    }

    @Test
    fun firstAndLastChoicesDoNotRequireDtstartToBeFirstOrLast() {
        val start = allDay(LocalDate(2026, 12, 21)) // Third Monday
        for (mode in listOf(MonthlyMode.FirstWeekday(DayOfWeek.MONDAY), MonthlyMode.LastWeekday(DayOfWeek.MONDAY))) {
            val rule = SimpleRecurrence(pattern = RecurrencePattern.Monthly(mode)).toRecurrenceRule(start)
            assertEquals(
                UiRecurrence.Custom(SimpleRecurrence(pattern = RecurrencePattern.Monthly(mode))),
                rule.toUiRecurrence(start),
            )
        }
    }

    @Test
    fun endCountAndNoEndRemainDistinct() {
        val timing = floating()
        val withCount = SimpleRecurrence(3, RecurrencePattern.Daily, RecurrenceEnd.After(5))
        assertEquals(UiRecurrence.Custom(withCount), withCount.toRecurrenceRule(timing).toUiRecurrence(timing))
        assertNull(SimpleRecurrence(pattern = RecurrencePattern.Daily).toRecurrenceRule(timing).occurrenceCount)
    }

    @Test
    fun allDayUntilUsesDateOnly() {
        val simple = SimpleRecurrence(pattern = RecurrencePattern.Daily, end = RecurrenceEnd.OnDate(LocalDate(2027, 1, 10)))
        val rule = simple.toRecurrenceRule(allDay())
        assertEquals(RecurrenceUntil.DateOnly(LocalDate(2027, 1, 10)), rule.until)
        assertEquals(UiRecurrence.Custom(simple), rule.toUiRecurrence(allDay()))
    }

    @Test
    fun floatingUntilUsesEndOfChosenDate() {
        val simple = SimpleRecurrence(pattern = RecurrencePattern.Daily, end = RecurrenceEnd.OnDate(LocalDate(2027, 1, 10)))
        val rule = simple.toRecurrenceRule(floating())
        assertEquals(RecurrenceUntil.Floating(LocalDateTime(2027, 1, 10, 23, 59, 59)), rule.until)
        assertEquals(UiRecurrence.Custom(simple), rule.toUiRecurrence(floating()))
    }

    @Test
    fun zonedUntilUsesUtcEndOfLocalDateIncludingDst() {
        val timing = zoned()
        val simple = SimpleRecurrence(pattern = RecurrencePattern.Daily, end = RecurrenceEnd.OnDate(LocalDate(2027, 4, 1)))
        val rule = simple.toRecurrenceRule(timing)
        assertEquals(
            RecurrenceUntil.DateTimeUtc(LocalDateTime(2027, 4, 1, 23, 59, 59).toInstant(TimeZone.of("Europe/Zurich"))),
            rule.until,
        )
        assertEquals(UiRecurrence.Custom(simple), rule.toUiRecurrence(timing))
    }

    @Test
    fun zonedUntilOnDstGapDateExcludesNextDayAndRoundTrips() {
        val zone = TimeZone.of("America/Nuuk")
        val timing = EventTiming(
            EventBounds.Zoned(
                ZonedWallClock(LocalDateTime(2027, 3, 20, 0, 30), zone),
                ZonedWallClock(LocalDateTime(2027, 3, 20, 1, 30), zone),
            ),
        )
        val simple = SimpleRecurrence(pattern = RecurrencePattern.Daily, end = RecurrenceEnd.OnDate(LocalDate(2027, 3, 27)))
        val rule = simple.toRecurrenceRule(timing)
        val until = (rule.until as RecurrenceUntil.DateTimeUtc).instant
        assertTrue(until < LocalDateTime(2027, 3, 28, 0, 30).toInstant(zone))
        assertEquals(UiRecurrence.Custom(simple), rule.toUiRecurrence(timing))
    }

    @Test
    fun validatesAllUserInputs() {
        val timing = allDay()
        assertFailsWith<IllegalArgumentException> { SimpleRecurrence(0, RecurrencePattern.Daily).toRecurrenceRule(timing) }
        assertFailsWith<IllegalArgumentException> {
            SimpleRecurrence(pattern = RecurrencePattern.Weekly(emptySet())).toRecurrenceRule(
                timing,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SimpleRecurrence(pattern = RecurrencePattern.Monthly(MonthlyMode.DayOfMonth(0))).toRecurrenceRule(
                timing,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SimpleRecurrence(pattern = RecurrencePattern.Monthly(MonthlyMode.DayOfMonth(32))).toRecurrenceRule(
                timing,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            SimpleRecurrence(
                pattern = RecurrencePattern.Yearly(
                    YearlyMode.FixedDate(
                        Month.APRIL,
                        31,
                    ),
                ),
            ).toRecurrenceRule(timing)
        }
        assertFailsWith<IllegalArgumentException> {
            SimpleRecurrence(
                pattern = RecurrencePattern.Daily,
                end = RecurrenceEnd.After(0),
            ).toRecurrenceRule(timing)
        }
        assertFailsWith<IllegalArgumentException> {
            SimpleRecurrence(
                pattern = RecurrencePattern.Daily,
                end = RecurrenceEnd.OnDate(LocalDate(2026, 12, 20)),
            ).toRecurrenceRule(timing)
        }
    }

    @Test
    fun leapYearAnniversaryIsAllowed() {
        val leapStart = allDay(LocalDate(2028, 2, 29))
        val value = SimpleRecurrence(pattern = RecurrencePattern.Yearly(YearlyMode.FixedDate(Month.FEBRUARY, 29)))
        assertEquals(
            RecurrenceRule(Frequency.Yearly, byMonth = listOf(2), byMonthDay = listOf(29)),
            value.toRecurrenceRule(leapStart),
        )
    }
}
