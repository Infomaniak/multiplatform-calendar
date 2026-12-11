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

/**
 * Reads the UID of the first VEVENT of an iCalendar text, ignoring the UIDs of its nested components (VALARM).
 *
 * Reads it as the CalDAV bridge does, so it matches the UIDs stored on sync.
 */
internal fun extractIcsUid(ics: String): String? {
    var componentDepthInEvent = -1
    for (line in ics.replace(FOLDED_LINE, "").lineSequence()) {
        val valueStart = line.valueDelimiterIndex()
        val name = line.take(valueStart ?: line.length).substringBefore(';').trim().uppercase()
        val value = valueStart?.let { line.substring(it + 1) }.orEmpty()
        when {
            name == "BEGIN" && componentDepthInEvent >= 0 -> componentDepthInEvent++
            name == "BEGIN" && value.trim().equals("VEVENT", ignoreCase = true) -> componentDepthInEvent = 0
            name == "END" && componentDepthInEvent > 0 -> componentDepthInEvent--
            name == "END" && componentDepthInEvent == 0 -> componentDepthInEvent = -1
            name == "UID" && componentDepthInEvent == 0 && value.isNotEmpty() -> return value.unescapeText()
        }
    }
    return null
}

private fun String.valueDelimiterIndex(): Int? {
    var isQuoted = false
    forEachIndexed { index, char ->
        when {
            char == '"' -> isQuoted = !isQuoted
            char == ':' && !isQuoted -> return index
        }
    }
    return null
}

private val FOLDED_LINE = Regex("\r?\n[ \t]")

private val TEXT_ESCAPE = Regex("""\\([\\;,nN])""")

private fun String.unescapeText(): String = TEXT_ESCAPE.replace(this) { match ->
    when (val escaped = match.groupValues[1]) {
        "n", "N" -> "\n"
        else -> escaped
    }
}
