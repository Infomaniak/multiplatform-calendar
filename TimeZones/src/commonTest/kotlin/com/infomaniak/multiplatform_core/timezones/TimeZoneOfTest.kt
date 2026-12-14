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
package com.infomaniak.multiplatform_core.timezones

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.IllegalTimeZoneException
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class TimeZoneOfTest {

    @Test
    fun sameIdReturnsCachedTimeZone() {
        assertSame(timeZoneOf("Europe/Zurich"), timeZoneOf("Europe/Zurich"))
    }

    @Test
    fun unknownIdStillThrows() {
        assertFailsWith<IllegalTimeZoneException> { timeZoneOf("Romance Standard Time") }
        assertFailsWith<IllegalTimeZoneException> { timeZoneOf("Romance Standard Time") }
    }

    @Test
    fun concurrentLookupsOfSameIdReturnOneInstance() = runTest {
        val timeZones = withContext(Dispatchers.Default) {
            List(64) { async { timeZoneOf("Asia/Tokyo") } }.awaitAll()
        }

        timeZones.forEach { assertSame(timeZoneOf("Asia/Tokyo"), it) }
    }

    @Test
    fun concurrentLookupsOfDifferentIdsAreAllCached() = runTest {
        val ids = TimeZone.availableZoneIds.filter { it.startsWith("America/") }.sorted().take(64)

        val timeZones = withContext(Dispatchers.Default) {
            ids.map { id -> async { id to timeZoneOf(id) } }.awaitAll()
        }

        timeZones.forEach { (id, timeZone) -> assertSame(timeZone, timeZoneOf(id)) }
    }
}
