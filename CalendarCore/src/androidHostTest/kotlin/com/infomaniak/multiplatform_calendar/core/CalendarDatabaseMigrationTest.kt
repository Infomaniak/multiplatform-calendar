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
package com.infomaniak.multiplatform_calendar.core

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.infomaniak.multiplatform_calendar.core.data.local.CALENDAR_DATABASE_VERSION
import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.migration.BackfillAbsencesMigrationSpec
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteScheduledAbsence
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CalendarDatabaseMigrationTest : RobolectricTestsBase() {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun migrateEveryVersionToLatest() = runTest {
        for (fromVersion in 1 until CALENDAR_DATABASE_VERSION) {
            val databaseName = "migration-from-$fromVersion.db"
            context.deleteDatabase(databaseName)

            try {
                val helper = migrationTestHelper(databaseName)

                helper.createDatabase(fromVersion).close()
                helper.runMigrationsAndValidate(CALENDAR_DATABASE_VERSION).close()
            } finally {
                context.deleteDatabase(databaseName)
            }
        }
    }

    @Test
    fun forgetsTheContactEtagsButKeepsTheContactsFromVersion3() = runTest {
        val databaseName = "etags-from-3.db"
        context.deleteDatabase(databaseName)

        try {
            val helper = migrationTestHelper(databaseName)

            helper.createDatabase(3).use {
                it.execSQL("INSERT INTO contactAccounts (id, etag) VALUES (42, 'etag')")
                it.execSQL(
                    "INSERT INTO contacts (accountId, email, name, avatarUrl, contactedTimes, isInAddressBook, nameNormalized, emailNormalized) " +
                        "VALUES (42, 'john@x.com', 'John', NULL, 5, 1, 'john', 'john@x.com')",
                )
            }
            helper.runMigrationsAndValidate(4).use { connection ->
                connection.prepare("SELECT etag FROM contactAccounts").use { statement ->
                    assertTrue(statement.step())
                    assertTrue(statement.isNull(0))
                }
                connection.prepare("SELECT name, contactedTimes FROM contacts").use { statement ->
                    assertTrue(statement.step())
                    assertEquals("John", statement.getText(0))
                    assertEquals(5, statement.getInt(1))
                }
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun keepsTheAccountsVisibleFromVersion5() = runTest {
        val databaseName = "accounts-from-5.db"
        context.deleteDatabase(databaseName)

        try {
            val helper = migrationTestHelper(databaseName)

            helper.createDatabase(5).use { it.execSQL("INSERT INTO accounts (id, emails) VALUES (42, '[]')") }
            helper.runMigrationsAndValidate(6).use { connection ->
                connection.prepare("SELECT isVisible FROM accounts WHERE id = 42").use { statement ->
                    assertTrue(statement.step())
                    assertTrue(statement.getBoolean(0))
                }
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun fillsTheEventUidsFromTheirRawIcsAndForgetsTheSyncStateOfTheOthersFromVersion6() = runTest {
        val databaseName = "uids-from-6.db"
        context.deleteDatabase(databaseName)

        try {
            val helper = migrationTestHelper(databaseName)

            helper.createDatabase(6).use {
                it.execSQL("INSERT INTO accounts (id, emails) VALUES (1, '')")
                for (calendarId in listOf("with-uids", "without-uids")) {
                    it.execSQL(
                        "INSERT INTO calendars (id, accountId, displayName, isVisible, accessLevel, calendarType, " +
                            "isDefaultCalendar, syncToken) VALUES ('$calendarId', 1, 'Calendar', 1, 'Owner', 'Personal', 0, 'token')",
                    )
                }
                for ((eventId, calendarId) in listOf("with-ics" to "with-uids", "without-ics" to "without-uids")) {
                    it.execSQL(
                        "INSERT INTO events (id, calendarId, rDates, exDates, hasRecurrence, etag, isSynced, summary, " +
                            "classification, attendees, alarms, attachments, dtStart, dtEndEffective, isAllDay) " +
                            "VALUES ('$eventId', '$calendarId', '[]', '[]', 0, 'etag', 1, 'Summary', " +
                            "'Public', '[]', '[]', '[]', '2026-01-01T10:00', '2026-01-01T11:00', 0)",
                    )
                }
                it.execSQL(
                    "INSERT INTO event_raw_ics (eventId, rawIcs) " +
                        "VALUES ('with-ics', 'BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:event-uid\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n')",
                )
            }
            helper.runMigrationsAndValidate(7).use { connection ->
                connection.prepare("SELECT id, uid, etag FROM events ORDER BY id").use { statement ->
                    assertTrue(statement.step())
                    assertEquals("with-ics", statement.getText(0))
                    assertEquals("event-uid", statement.getText(1))
                    assertEquals("etag", statement.getText(2))
                    assertTrue(statement.step())
                    assertEquals("without-ics", statement.getText(0))
                    assertEquals("", statement.getText(1))
                    assertEquals("", statement.getText(2))
                }
                connection.prepare("SELECT id, syncToken FROM calendars ORDER BY id").use { statement ->
                    assertTrue(statement.step())
                    assertEquals("with-uids", statement.getText(0))
                    assertEquals("token", statement.getText(1))
                    assertTrue(statement.step())
                    assertEquals("without-uids", statement.getText(0))
                    assertTrue(statement.isNull(1))
                }
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun fillsTheAbsencesFromTheRawIcsOfTheirEventsFromVersion8() = runTest {
        val databaseName = "absences-from-8.db"
        context.deleteDatabase(databaseName)
        val absence = RemoteScheduledAbsence(
            id = "absence-id",
            statusEmoji = "palm_tree",
            statusText = null,
            autoReplyContent = "Back on Monday",
            autoDeclineInvitation = true,
        )
        val absenceIcs = "BEGIN:VEVENT\r\nX-INFOMANIAK-SCHEDULED-ABSENCE:absence-id\r\nEND:VEVENT\r\n"
        val foldedAbsenceIcs = "BEGIN:VEVENT\r\nX-INFOMANIAK-SCHEDULED-\r\n ABSENCE:absence-id\r\nEND:VEVENT\r\n"
        val parsedIcs = mutableListOf<String>()

        try {
            val helper = migrationTestHelper(databaseName) { icsData ->
                parsedIcs += icsData
                absence.takeIf { icsData == absenceIcs || icsData == foldedAbsenceIcs }
            }

            helper.createDatabase(8).use {
                it.execSQL("INSERT INTO accounts (id, emails, isVisible) VALUES (1, '', 1)")
                it.execSQL(
                    "INSERT INTO calendars (id, accountId, displayName, isVisible, accessLevel, calendarType, " +
                        "isDefaultCalendar) VALUES ('calendar', 1, 'Calendar', 1, 'Owner', 'Personal', 0)",
                )
                for (eventId in listOf("absence", "folded", "event")) {
                    it.execSQL(
                        "INSERT INTO events (id, calendarId, uid, rDates, exDates, hasRecurrence, etag, isSynced, " +
                            "summary, classification, attendees, alarms, attachments, dtStart, dtEndEffective, isAllDay) " +
                            "VALUES ('$eventId', 'calendar', '$eventId', '[]', '[]', 0, 'etag', 1, 'Summary', " +
                            "'Public', '[]', '[]', '[]', '2026-01-01T10:00', '2026-01-01T11:00', 0)",
                    )
                }
                it.execSQL("INSERT INTO event_raw_ics (eventId, rawIcs) VALUES ('absence', '$absenceIcs')")
                it.execSQL("INSERT INTO event_raw_ics (eventId, rawIcs) VALUES ('folded', '$foldedAbsenceIcs')")
                it.execSQL(
                    "INSERT INTO event_raw_ics (eventId, rawIcs) VALUES ('event', 'BEGIN:VEVENT\r\nEND:VEVENT\r\n')",
                )
            }
            helper.runMigrationsAndValidate(9).use { connection ->
                connection.prepare(
                    "SELECT eventId, absenceId, statusEmoji, statusText, autoReplyContent, autoDeclineInvitation " +
                        "FROM event_absences ORDER BY eventId",
                ).use { statement ->
                    for (eventId in listOf("absence", "folded")) {
                        assertTrue(statement.step())
                        assertEquals(eventId, statement.getText(0))
                        assertEquals("absence-id", statement.getText(1))
                        assertEquals("palm_tree", statement.getText(2))
                        assertTrue(statement.isNull(3))
                        assertEquals("Back on Monday", statement.getText(4))
                        assertTrue(statement.getBoolean(5))
                    }
                    assertFalse(statement.step())
                }
            }
            assertEquals(setOf(absenceIcs, foldedAbsenceIcs), parsedIcs.toSet())
            assertEquals(2, parsedIcs.size)
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    private fun migrationTestHelper(
        databaseName: String,
        parseScheduledAbsence: (icsData: String) -> RemoteScheduledAbsence? = { null },
    ) = MigrationTestHelper(
        instrumentation = instrumentation,
        file = context.getDatabasePath(databaseName),
        driver = AndroidSQLiteDriver(),
        databaseClass = CalendarDatabase::class,
        autoMigrationSpecs = listOf(BackfillAbsencesMigrationSpec(parseScheduledAbsence)),
    )
}
