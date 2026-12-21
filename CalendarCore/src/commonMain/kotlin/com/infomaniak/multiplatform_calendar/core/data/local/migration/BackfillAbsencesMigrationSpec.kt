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

import androidx.room3.ProvidedAutoMigrationSpec
import androidx.room3.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteScheduledAbsence

@ProvidedAutoMigrationSpec
internal class BackfillAbsencesMigrationSpec(
    private val parseScheduledAbsence: (icsData: String) -> RemoteScheduledAbsence?,
) : AutoMigrationSpec {
    override suspend fun onPostMigrate(connection: SQLiteConnection) {
        connection.prepare(
            "SELECT eventId, rawIcs FROM event_raw_ics WHERE $UNFOLDED_RAW_ICS LIKE '%X-INFOMANIAK-SCHEDULED-ABSENCE%'",
        ).use { rows ->
            connection.prepare(
                "INSERT INTO event_absences (eventId, absenceId, statusEmoji, statusText, autoReplyContent, " +
                    "autoDeclineInvitation) VALUES (?, ?, ?, ?, ?, ?)",
            ).use { insert ->
                while (rows.step()) {
                    val absence = parseScheduledAbsence(rows.getText(1)) ?: continue
                    insert.bindText(1, rows.getText(0))
                    insert.bindText(2, absence.id)
                    insert.bindTextOrNull(3, absence.statusEmoji)
                    insert.bindTextOrNull(4, absence.statusText)
                    insert.bindTextOrNull(5, absence.autoReplyContent)
                    insert.bindBoolean(6, absence.autoDeclineInvitation)
                    insert.step()
                    insert.reset()
                }
            }
        }
    }
}

private const val UNFOLDED_RAW_ICS = "REPLACE(REPLACE(REPLACE(REPLACE(rawIcs, " +
    "char(13) || char(10) || ' ', ''), char(13) || char(10) || char(9), ''), char(10) || ' ', ''), char(10) || char(9), '')"

private fun SQLiteStatement.bindTextOrNull(index: Int, value: String?) {
    if (value == null) bindNull(index) else bindText(index, value)
}
