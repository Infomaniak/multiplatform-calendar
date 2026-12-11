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
import kotlin.test.assertFalse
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

    @Test
    fun generatedRoomUrlsAreValid() {
        val manager = MeetManager(AppEnvironment.Prod)
        val brands = listOf(BRAND)

        assertTrue(manager.isValidRoomUrl(manager.generateRoomUrl(customBrand = null), brands))
        assertTrue(manager.isValidRoomUrl(manager.generateRoomUrl(customBrand = BRAND), brands))
    }

    @Test
    fun anyRoomNameOfLettersDigitsAndDashesIsValid() {
        val manager = MeetManager(AppEnvironment.Prod)

        assertTrue(manager.isValidRoomUrl("https://kmeet.infomaniak.com/My-Room-42", emptyList()))
        assertTrue(manager.isValidRoomUrl("https://kmeet.$BRAND/$BRAND_PREFIX-My-Room-42", listOf(BRAND)))
    }

    @Test
    fun surroundingSpacesAndHostCaseAreIgnored() {
        val manager = MeetManager(AppEnvironment.Prod)

        assertTrue(manager.isValidRoomUrl("  HTTPS://KMeet.Infomaniak.com/room \n", emptyList()))
        assertTrue(manager.isValidRoomUrl("https://KMEET.InfomaniakGroup.com/$BRAND_PREFIX-room", listOf(BRAND)))
    }

    @Test
    fun roomUrlsOfAMixedCaseCustomBrandAreValid() {
        val manager = MeetManager(AppEnvironment.Prod)
        val brands = listOf("InfomaniakGroup.com")

        assertTrue(manager.isValidRoomUrl(manager.generateRoomUrl(customBrand = "InfomaniakGroup.com"), brands))
    }

    @Test
    fun roomUrlsOfAMixedCaseEnvironmentHostAreValid() {
        val manager = MeetManager(AppEnvironment.Custom(domain = "Example.com"))

        assertTrue(manager.isValidRoomUrl(manager.generateRoomUrl(customBrand = null), emptyList()))
        assertTrue(manager.isValidRoomUrl("https://kmeet.example.com/room", emptyList()))
    }

    @Test
    fun preprodRoomUrlsAreValid() {
        val manager = MeetManager(AppEnvironment.Preprod)

        assertTrue(manager.isValidRoomUrl("https://kmeet.preprod.dev.infomaniak.ch/room", emptyList()))
        assertTrue(manager.isValidRoomUrl(manager.generateRoomUrl(customBrand = BRAND), listOf(BRAND)))
        assertFalse(manager.isValidRoomUrl("https://kmeet.infomaniak.com/room", emptyList()))
    }

    @Test
    fun percentEscapesOfThePrefixIgnoreCase() {
        val manager = MeetManager(AppEnvironment.Prod)
        val lowercaseEscapes = BRAND_PREFIX.replace("%3D", "%3d")

        assertTrue(manager.isValidRoomUrl("https://kmeet.$BRAND/$lowercaseEscapes-room", listOf(BRAND)))
        assertFalse(manager.isValidRoomUrl("https://kmeet.$BRAND/${BRAND_PREFIX.replace("%3D", "=")}-room", listOf(BRAND)))
    }

    @Test
    fun customBrandRoomWithAnotherPrefixIsInvalid() {
        val manager = MeetManager(AppEnvironment.Prod)
        val otherPrefix = "a21lZXQub3RoZXIuY2g%3D"

        assertFalse(manager.isValidRoomUrl("https://kmeet.$BRAND/$otherPrefix-room", listOf(BRAND, "other.ch")))
        assertFalse(manager.isValidRoomUrl("https://kmeet.$BRAND/${BRAND_PREFIX.lowercase()}-room", listOf(BRAND)))
    }

    @Test
    fun customBrandRoomWithoutItsPrefixIsInvalid() {
        val manager = MeetManager(AppEnvironment.Prod)

        assertFalse(manager.isValidRoomUrl("https://kmeet.$BRAND/room", listOf(BRAND)))
        assertFalse(manager.isValidRoomUrl("https://kmeet.$BRAND/$BRAND_PREFIX-", listOf(BRAND)))
    }

    @Test
    fun hostsOutsideTheEnvironmentAndBrandsAreInvalid() {
        val manager = MeetManager(AppEnvironment.Prod)

        assertFalse(manager.isValidRoomUrl("https://kmeet.$BRAND/$BRAND_PREFIX-room", emptyList()))
        assertFalse(manager.isValidRoomUrl("https://kmeet.preprod.dev.infomaniak.ch/room", emptyList()))
        assertFalse(manager.isValidRoomUrl("https://meet.infomaniak.com/room", emptyList()))
        assertFalse(manager.isValidRoomUrl("https://kmeet.infomaniak.com:443/room", emptyList()))
        assertFalse(manager.isValidRoomUrl("https://user@kmeet.infomaniak.com/room", emptyList()))
    }

    @Test
    fun anythingButAnHttpsRoomPathIsInvalid() {
        val manager = MeetManager(AppEnvironment.Prod)

        listOf(
            "",
            "kmeet.infomaniak.com/room",
            "http://kmeet.infomaniak.com/room",
            "https://kmeet.infomaniak.com",
            "https://kmeet.infomaniak.com/",
            "https://kmeet.infomaniak.com/room/",
            "https://kmeet.infomaniak.com/room?lang=fr",
            "https://kmeet.infomaniak.com/room#top",
            "https://kmeet.infomaniak.com/my room",
            "https://kmeet.infomaniak.com/a/b",
        ).forEach { assertFalse(manager.isValidRoomUrl(it, emptyList()), it) }
    }

    private companion object {
        const val BRAND = "infomaniakgroup.com"
        const val BRAND_PREFIX = "a21lZXQuaW5mb21hbmlha2dyb3VwLmNvbQ%3D%3D"
    }
}
