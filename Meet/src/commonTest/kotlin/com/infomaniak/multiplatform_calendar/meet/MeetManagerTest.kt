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
package com.infomaniak.multiplatform_calendar.meet

import com.infomaniak.multiplatform_core.appenvironment.AppEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeetManagerTest {

    @Test
    fun roomUrlIsOnTheKMeetHostOfTheEnvironment() {
        val url = MeetManager(AppEnvironment.Preprod).generateRoomUrl(customBrand = null)

        assertTrue(url.startsWith("https://kmeet.preprod.dev.infomaniak.ch/"), url)
    }

    @Test
    fun roomNameIsFourGroupsOfFourLowercaseLetters() {
        val url = MeetManager(AppEnvironment.Prod).generateRoomUrl(customBrand = null)

        assertTrue(Regex("""https://kmeet\.infomaniak\.com/[a-z]{4}(-[a-z]{4}){3}""").matches(url), url)
    }

    @Test
    fun customBrandRoomIsPrefixedWithItsEncodedHost() {
        val url = MeetManager(AppEnvironment.Prod).generateRoomUrl(customBrand = "infomaniakgroup.com")

        val expectedPrefix = "https://kmeet.infomaniakgroup.com/a21lZXQuaW5mb21hbmlha2dyb3VwLmNvbQ%3D%3D-"
        assertTrue(url.startsWith(expectedPrefix), url)
        assertTrue(Regex("[a-z]{4}(-[a-z]{4}){3}").matches(url.removePrefix(expectedPrefix)), url)
    }

    @Test
    fun eachCallGivesANewRoom() {
        val manager = MeetManager(AppEnvironment.Prod)

        val urls = List(100) { manager.generateRoomUrl(customBrand = null) }

        assertEquals(urls.size, urls.toSet().size)
    }
}
