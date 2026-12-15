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
package com.infomaniak.multiplatform_calendar.core.data.local.migration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IcsUidTest {

    @Test
    fun readsTheUidOfTheEvent() {
        val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:event-1\r\nSUMMARY:Lunch\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"

        assertEquals("event-1", extractIcsUid(ics))
    }

    @Test
    fun unfoldsAFoldedUid() {
        val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:0123456789abcdef\r\n 0123456789\r\n\tend\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"

        assertEquals("0123456789abcdef0123456789end", extractIcsUid(ics))
    }

    @Test
    fun ignoresTheUidsOfOtherComponents() {
        val ics = """
            BEGIN:VCALENDAR
            BEGIN:VTODO
            UID:todo
            END:VTODO
            BEGIN:VEVENT
            BEGIN:VALARM
            UID:alarm
            END:VALARM
            UID;X-PARAM=1:event
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()

        assertEquals("event", extractIcsUid(ics))
    }

    @Test
    fun readsTheValueAfterQuotedParameters() {
        val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID;X-SOURCE=\"urn:test\":event-1\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"

        assertEquals("event-1", extractIcsUid(ics))
    }

    @Test
    fun keepsSurroundingSpaces() {
        val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:  spaced  \r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"

        assertEquals("  spaced  ", extractIcsUid(ics))
    }

    @Test
    fun decodesTextEscapes() {
        val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:a\\;b\\,c\\\\d\\ne\\Nf\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"

        assertEquals("a;b,c\\d\ne\nf", extractIcsUid(ics))
    }

    @Test
    fun returnsNullWithoutEventUid() {
        assertNull(extractIcsUid("BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:No uid\nEND:VEVENT\nEND:VCALENDAR"))
    }
}
