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
package com.infomaniak.multiplatform_calendar.core.data.local

import androidx.room3.AutoMigration
import androidx.room3.ColumnTypeConverters
import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.infomaniak.multiplatform_calendar.bookable_resources.data.local.BookableResourcesDatabase
import com.infomaniak.multiplatform_calendar.bookable_resources.data.local.dao.BookableResourceDao
import com.infomaniak.multiplatform_calendar.bookable_resources.data.local.entity.BookableResourceEntity
import com.infomaniak.multiplatform_calendar.core.data.local.dao.AccountDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.CalendarDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.EventDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.SettingsDao
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AbsenceEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountSettingsEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarDisabledNotificationTopicEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarSettingsEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.DefaultReminderEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventOverrideEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.EventRawIcsEntity
import com.infomaniak.multiplatform_calendar.core.data.local.migration.BackfillAbsencesMigrationSpec
import com.infomaniak.multiplatform_calendar.core.data.local.migration.BackfillEventUidsMigrationSpec
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.RemoteScheduledAbsence
import com.infomaniak.multiplatform_core.contacts.data.local.ContactsDatabase
import com.infomaniak.multiplatform_core.contacts.data.local.ResyncContactsMigrationSpec
import com.infomaniak.multiplatform_core.contacts.data.local.dao.ContactDao
import com.infomaniak.multiplatform_core.contacts.data.local.entity.ContactAccountEntity
import com.infomaniak.multiplatform_core.contacts.data.local.entity.ContactEntity
import com.infomaniak.multiplatform_core.contacts.data.local.hostedContactDao
import com.infomaniak.multiplatform_core.organisations.data.local.OrganisationsDatabase
import com.infomaniak.multiplatform_core.organisations.data.local.dao.OrganisationDao
import com.infomaniak.multiplatform_core.organisations.data.local.entity.OrganisationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

internal const val CALENDAR_DATABASE_VERSION = 9

internal expect class DatabaseProvider {
    fun getRoomDatabaseBuilder(inMemory: Boolean): RoomDatabase.Builder<CalendarDatabase>
}

internal fun DatabaseProvider.getCalendarDatabase(
    driver: SQLiteDriver = BundledSQLiteDriver(),
    inMemory: Boolean = false,
    parseScheduledAbsence: (icsData: String) -> RemoteScheduledAbsence?,
): CalendarDatabase {
    return getRoomDatabaseBuilder(inMemory)
        .setDriver(driver)
        .setQueryCoroutineContext(Dispatchers.IO)
        .addAutoMigrationSpec(BackfillAbsencesMigrationSpec(parseScheduledAbsence))
        .fallbackToDestructiveMigrationOnDowngrade(true)
        .build()
}

@Database(
    entities = [
        AccountEntity::class,
        AccountSettingsEntity::class,
        CalendarEntity::class,
        CalendarSettingsEntity::class,
        CalendarDisabledNotificationTopicEntity::class,
        DefaultReminderEntity::class,
        EventEntity::class,
        EventOverrideEntity::class,
        EventRawIcsEntity::class,
        AbsenceEntity::class,
        ContactAccountEntity::class,
        ContactEntity::class,
        BookableResourceEntity::class,
        OrganisationEntity::class,
    ],
    version = CALENDAR_DATABASE_VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4, spec = ResyncContactsMigrationSpec::class),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7, spec = BackfillEventUidsMigrationSpec::class),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9, spec = BackfillAbsencesMigrationSpec::class),
    ],
)
@ColumnTypeConverters(CalendarTypeConverters::class)
@ConstructedBy(CalendarDatabaseConstructor::class)
internal abstract class CalendarDatabase : RoomDatabase(), ContactsDatabase, BookableResourcesDatabase, OrganisationsDatabase {
    abstract fun accountDao(): AccountDao
    abstract fun calendarDao(): CalendarDao
    abstract fun eventDao(): EventDao
    abstract fun settingsDao(): SettingsDao
    abstract override fun bookableResourceDao(): BookableResourceDao
    abstract override fun organisationDao(): OrganisationDao

    private val contactDao by lazy { hostedContactDao(this) }
    override fun contactDao(): ContactDao = contactDao
}

@Suppress("KotlinNoActualForExpect")
internal expect object CalendarDatabaseConstructor : RoomDatabaseConstructor<CalendarDatabase> {
    override fun initialize(): CalendarDatabase
}
