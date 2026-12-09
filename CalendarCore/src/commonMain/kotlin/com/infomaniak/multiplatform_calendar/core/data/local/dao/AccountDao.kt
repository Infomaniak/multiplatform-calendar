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
package com.infomaniak.multiplatform_calendar.core.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.MapColumn
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.domain.model.event.EventId
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.coroutines.flow.Flow

@Dao
internal interface AccountDao {

    @Query("SELECT * FROM calendars WHERE accountId = :accountId ORDER BY displayName ASC")
    fun getByAccountId(accountId: Long): Flow<List<CalendarEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(account: AccountEntity)

    @Query("SELECT * FROM accounts WHERE id = :accountId")
    suspend fun getAccount(accountId: AccountId): AccountEntity?

    @Query("UPDATE accounts SET emails = :emails WHERE id = :accountId")
    suspend fun updateEmails(accountId: AccountId, emails: List<String>)

    @Query(
        """
        SELECT calendars.accountId FROM events
        INNER JOIN calendars ON events.calendarId = calendars.id
        WHERE events.id = :eventId LIMIT 1
        """,
    )
    suspend fun getAccountIdByEventId(eventId: EventId): AccountId?

    @Query("UPDATE accounts SET isVisible = :isVisible WHERE id = :accountId")
    suspend fun updateVisibility(accountId: AccountId, isVisible: Boolean): Int

    @Query("SELECT isVisible FROM accounts WHERE id = :accountId")
    suspend fun getVisibility(accountId: AccountId): Boolean?

    @Query("SELECT isVisible FROM accounts WHERE id = :accountId")
    fun observeVisibility(accountId: AccountId): Flow<Boolean?>

    @Query("SELECT id, isVisible FROM accounts")
    fun observeVisibilities(): Flow<Map<@MapColumn("id") AccountId, @MapColumn("isVisible") Boolean>>

    @Query("SELECT id FROM accounts WHERE isVisible = 0")
    suspend fun getHiddenAccountIds(): List<AccountId>

    @Query("SELECT id FROM accounts WHERE isVisible = 0")
    fun observeHiddenAccountIds(): Flow<List<AccountId>>

    @Query("DELETE FROM accounts WHERE id = :accountId")
    suspend fun delete(accountId: AccountId)
}
