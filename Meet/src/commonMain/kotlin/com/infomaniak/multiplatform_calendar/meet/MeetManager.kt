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
import com.infomaniak.multiplatform_core.appenvironment.InfomaniakService
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.io.encoding.Base64
import kotlin.native.HiddenFromObjC
import kotlin.uuid.Uuid

public class MeetManager(private val appEnvironment: AppEnvironment) {

    /**
     * Each call gives a new room, named like the ones kMeet creates.
     * On a [customBrand] domain, the room is prefixed with its url-encoded base64 host, as kMeet expects.
     */
    @HostManagedMeetApi
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    public fun generateRoomUrl(customBrand: String?): String {
        val room = randomRoomName()
        return when (customBrand) {
            null -> "https://${appEnvironment.hostOf(InfomaniakService.KMeet)}/$room"
            else -> {
                val host = "${InfomaniakService.KMeet.subdomain}.$customBrand"
                "https://$host/${urlEncodedBase64(host)}-$room"
            }
        }
    }

    private fun urlEncodedBase64(text: String): String = Base64.encode(text.encodeToByteArray())
        .replace("+", "%2B")
        .replace("/", "%2F")
        .replace("=", "%3D")

    /** Unbiased random letters, taken from a UUID's random bytes. */
    private fun randomRoomName(): String = generateSequence {
        Uuid.random().toByteArray().filterIndexed { index, _ -> index != UUID_VERSION_BYTE_INDEX && index != UUID_VARIANT_BYTE_INDEX }
    }
        .flatten()
        .map { it.toInt() and 0xFF }
        .filter { it < UNBIASED_BYTE_LIMIT }
        .take(ROOM_NAME_LENGTH)
        .map { 'a' + it % ALPHABET_SIZE }
        .chunked(ROOM_NAME_GROUP_LENGTH) { it.joinToString("") }
        .joinToString("-")

    private companion object {
        const val ALPHABET_SIZE = 26
        const val UNBIASED_BYTE_LIMIT = 256 / ALPHABET_SIZE * ALPHABET_SIZE
        const val ROOM_NAME_LENGTH = 16
        const val ROOM_NAME_GROUP_LENGTH = 4
        const val UUID_VERSION_BYTE_INDEX = 6
        const val UUID_VARIANT_BYTE_INDEX = 8
    }
}
