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

import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventWithRawIcs
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_calendar.core.utils.upsert
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.Frequency
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal class EventRepositoryImportTest : EventRepositoryTestBase() {

    @Test
    fun parseIcs_mapsEachEvent() = runTest {
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "ics", summary = "Standup", rrule = "FREQ=DAILY;COUNT=3").copy(uid = "standup"),
        )

        val event = repository.parseIcs("ics", TimeZone.UTC).events.single()

        assertEquals("standup", event.uid)
        assertEquals("Standup", event.title)
        assertEquals(Frequency.Daily, event.timing.recurrenceRule?.freq)
    }

    @Test
    fun parseIcs_flagsTheEventsAlreadyStored() = runTest {
        seedCalendar()
        val stored = dailyMasterEntity(EventId("https://cal/main/stored.ics"), CALENDAR_ID)
        eventDao().upsert(listOf(EventWithRawIcs(stored, rawIcs = "")))
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "stored").copy(uid = stored.uid),
            remoteDavEvent(icsData = "new").copy(uid = "new"),
        )

        val events = repository.parseIcs("ics", TimeZone.UTC).events

        assertEquals(mapOf(stored.uid to true, "new" to false), events.associate { it.uid to it.alreadyImported })
    }

    @Test
    fun parseIcs_sortsTheEventsByStart() = runTest {
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "late", dtstart = "20260616T100000Z", dtend = "20260616T110000Z").copy(uid = "late"),
            remoteDavEvent(icsData = "early", dtstart = "20260615T100000Z", dtend = "20260615T110000Z").copy(uid = "early"),
        )

        assertEquals(listOf("early", "late"), repository.parseIcs("ics", TimeZone.UTC).events.map { it.uid })
    }

    @Test
    fun parseIcs_leavesOutTheEventsItCannotRead() = runTest {
        fakeCaldav.splitEvents = listOf(
            remoteDavEvent(icsData = "broken", dtstart = "not a date").copy(uid = "broken"),
            remoteDavEvent(icsData = "valid").copy(uid = "valid"),
        )

        val parsed = repository.parseIcs("ics", TimeZone.UTC)

        assertEquals(listOf("valid"), parsed.events.map { it.uid })
        assertEquals(1, parsed.skippedCount)
    }

    @Test
    fun parseIcs_countsTheEventsLeftOutBySplitting() = runTest {
        fakeCaldav.splitEvents = listOf(remoteDavEvent(icsData = "valid").copy(uid = "valid"))
        fakeCaldav.splitDuplicateCount = 2
        fakeCaldav.splitUnreadableCount = 1

        assertEquals(3, repository.parseIcs("ics", TimeZone.UTC).skippedCount)
    }

    @Test
    fun parseIcs_withoutEvents_isEmpty() = runTest {
        assertTrue(repository.parseIcs("ics", TimeZone.UTC).events.isEmpty())
    }
}
