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
package com.infomaniak.multiplatform_calendar.core.dao

import com.infomaniak.multiplatform_calendar.core.RobolectricTestsBase
import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.dao.AccountDao
import com.infomaniak.multiplatform_calendar.core.data.local.dao.CalendarDao
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.local.entity.CalendarEntity
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CalendarDaoTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase
    private lateinit var accountDao: AccountDao
    private lateinit var calendarDao: CalendarDao

    @BeforeTest
    fun setUp() {
        val databaseConfig = DatabaseProviderFactory.createTestDatabaseConfig()
        database = databaseConfig.getCalendarDatabase(driver = DatabaseProviderFactory.driver(), inMemory = true) { null }
        accountDao = database.accountDao()
        calendarDao = database.calendarDao()
    }

    @AfterTest
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun getByAccountId_returnsOnlyRequestedAccountCalendarsSortedByDisplayName() = runTest {
        val accountId = AccountId(1)
        val otherAccountId = AccountId(2)
        accountDao.insert(AccountEntity(id = accountId))
        accountDao.insert(AccountEntity(id = otherAccountId))
        val zulu = calendar(id = "calendar://zulu", accountId = accountId, displayName = "Zulu")
        val alpha = calendar(id = "calendar://alpha", accountId = accountId, displayName = "Alpha")
        val mike = calendar(id = "calendar://mike", accountId = accountId, displayName = "Mike")
        val other = calendar(id = "calendar://other", accountId = otherAccountId, displayName = "Aardvark")
        calendarDao.upsert(listOf(zulu, other, alpha, mike))

        assertEquals(listOf(alpha, mike, zulu), calendarDao.getByAccountId(accountId))
    }

    @Test
    fun getByAccountId_returnsEmptyListWhenAccountHasNoCalendar() = runTest {
        assertEquals(emptyList(), calendarDao.getByAccountId(AccountId(1)))
    }

    @Test
    fun hasAccount_reflectsAccountExistence() = runTest {
        val existingAccount = AccountId(1)
        val missingAccount = AccountId(2)
        accountDao.insert(AccountEntity(id = existingAccount))

        assertEquals(true, calendarDao.hasAccount(existingAccount))
        assertEquals(false, calendarDao.hasAccount(missingAccount))
    }

    @Test
    fun getVisibleCalendarsByAccountId_returnsOnlyVisibleCalendarsForAccountSortedByDisplayName() = runTest {
        val accountId = AccountId(1)
        val otherAccountId = AccountId(2)
        accountDao.insert(AccountEntity(id = accountId))
        accountDao.insert(AccountEntity(id = otherAccountId))
        val zuluVisible = calendar(id = "calendar://zulu", accountId = accountId, displayName = "Zulu", isVisible = true)
        val alphaVisible =
            calendar(id = "calendar://alpha", accountId = accountId, displayName = "Alpha", isVisible = true)
        val mikeHidden = calendar(id = "calendar://mike", accountId = accountId, displayName = "Mike", isVisible = false)
        val otherVisible =
            calendar(id = "calendar://other", accountId = otherAccountId, displayName = "Aardvark", isVisible = true)
        calendarDao.upsert(listOf(zuluVisible, alphaVisible, mikeHidden, otherVisible))

        assertEquals(listOf(alphaVisible, zuluVisible), calendarDao.getVisibleCalendarsByAccountId(accountId))
    }

    @Test
    fun getVisibleCalendarsByAccountId_returnsEmptyListWhenNoVisibleCalendarExists() = runTest {
        val accountId = AccountId(1)
        accountDao.insert(AccountEntity(id = accountId))
        calendarDao.upsert(
            listOf(
                calendar(id = "calendar://hidden-1", accountId = accountId, isVisible = false),
                calendar(id = "calendar://hidden-2", accountId = accountId, isVisible = false),
            ),
        )

        assertEquals(emptyList(), calendarDao.getVisibleCalendarsByAccountId(accountId))
    }

    @Test
    fun observeByAccountIds_returnsRequestedAccountsCalendarsSortedByDisplayName() = runTest {
        val firstAccountId = AccountId(1)
        val secondAccountId = AccountId(2)
        val otherAccountId = AccountId(3)
        listOf(firstAccountId, secondAccountId, otherAccountId).forEach { accountDao.insert(AccountEntity(id = it)) }
        val zulu = calendar(id = "calendar://zulu", accountId = firstAccountId, displayName = "Zulu")
        val alpha = calendar(id = "calendar://alpha", accountId = secondAccountId, displayName = "Alpha")
        val mike = calendar(id = "calendar://mike", accountId = firstAccountId, displayName = "Mike")
        val other = calendar(id = "calendar://other", accountId = otherAccountId, displayName = "Aardvark")
        calendarDao.upsert(listOf(zulu, other, alpha, mike))

        val calendars = calendarDao.observeByAccountIds(setOf(firstAccountId, secondAccountId)).first()

        assertEquals(listOf(alpha, mike, zulu), calendars)
    }

    @Test
    fun observeByAccountIds_returnsEmptyListForEmptyAccountIds() = runTest {
        assertEquals(emptyList(), calendarDao.observeByAccountIds(emptySet()).first())
    }

    @Test
    fun observeByAccountIds_emitsUpdatedCalendarsSortedByDisplayName() = runTest {
        val accountId = AccountId(1)
        accountDao.insert(AccountEntity(id = accountId))
        val zulu = calendar(id = "calendar://zulu", accountId = accountId, displayName = "Zulu")
        val alpha = calendar(id = "calendar://alpha", accountId = accountId, displayName = "Alpha")
        calendarDao.insert(zulu)

        val firstEmissionReceived = CompletableDeferred<Unit>()
        val emissions = async {
            calendarDao.observeByAccountIds(setOf(accountId))
                .onEach { firstEmissionReceived.complete(Unit) }
                .take(2)
                .toList()
        }
        firstEmissionReceived.await()
        calendarDao.insert(alpha)

        assertEquals(listOf(listOf(zulu), listOf(alpha, zulu)), emissions.await())
    }

    @Test
    fun syncCalendars_passesExistingByIdToUpdaterAndUpsertsResult() = runTest {
        val accountId = AccountId(1)
        accountDao.insert(AccountEntity(id = accountId))
        val existing = calendar(id = "calendar://a", accountId = accountId, isVisible = false)
        calendarDao.upsert(listOf(existing))

        var seenByUpdater: Map<CalendarId, CalendarEntity>? = null
        calendarDao.syncCalendars(accountId) { current ->
            seenByUpdater = current
            listOf(
                current.getValue(existing.id).copy(displayName = "renamed"),
                calendar(id = "calendar://b", accountId = accountId, isVisible = true),
            )
        }

        assertEquals(mapOf(existing.id to existing), seenByUpdater)
        assertEquals(
            listOf("calendar://a" to "renamed", "calendar://b" to "Calendar calendar://b"),
            calendarDao.getByAccountId(accountId).sortedBy { it.id.url }.map { it.id.url to it.displayName },
        )
    }

    @Test
    fun syncCalendars_deletesCalendarsAbsentFromUpdaterResult() = runTest {
        val accountId = AccountId(1)
        accountDao.insert(AccountEntity(id = accountId))
        val kept = calendar(id = "calendar://kept", accountId = accountId, isVisible = true)
        val removed = calendar(id = "calendar://removed", accountId = accountId, isVisible = true)
        calendarDao.upsert(listOf(kept, removed))

        calendarDao.syncCalendars(accountId) { _ -> listOf(kept) }

        assertEquals(listOf(kept), calendarDao.getByAccountId(accountId))
    }

    @Test
    fun syncCalendars_scopesReadsAndDeletesToRequestedAccount() = runTest {
        val accountId = AccountId(1)
        val otherAccountId = AccountId(2)
        accountDao.insert(AccountEntity(id = accountId))
        accountDao.insert(AccountEntity(id = otherAccountId))
        val mine = calendar(id = "calendar://mine", accountId = accountId, isVisible = true)
        val other = calendar(id = "calendar://other", accountId = otherAccountId, isVisible = true)
        calendarDao.upsert(listOf(mine, other))

        var seenIds: Set<CalendarId> = emptySet()
        calendarDao.syncCalendars(accountId) { current ->
            seenIds = current.keys
            emptyList()
        }

        assertEquals(setOf(mine.id), seenIds)
        // Other account's row was neither read, upserted, nor deleted.
        assertEquals(listOf(other), calendarDao.getByAccountId(otherAccountId))
        assertEquals(emptyList(), calendarDao.getByAccountId(accountId))
    }

    @Test
    fun updateVisibility_updatesOnlyRequestedCalendar() = runTest {
        val accountId = AccountId(1)
        val otherAccountId = AccountId(2)
        accountDao.insert(AccountEntity(id = accountId))
        accountDao.insert(AccountEntity(id = otherAccountId))
        val mine = calendar(id = "calendar://mine", accountId = accountId, isVisible = true)
        val otherSameAccount = calendar(id = "calendar://same-account", accountId = accountId, isVisible = true)
        val otherAccountCalendar = calendar(id = "calendar://other-account", accountId = otherAccountId, isVisible = true)
        calendarDao.upsert(listOf(mine, otherSameAccount, otherAccountCalendar))

        calendarDao.updateVisibility(mine.id, isVisible = false)

        assertEquals(false, calendarDao.findById(mine.id)!!.isVisible)
        assertEquals(true, calendarDao.findById(otherSameAccount.id)!!.isVisible)
        assertEquals(true, calendarDao.findById(otherAccountCalendar.id)!!.isVisible)
    }

    @Test
    fun updateVisibility_isNoOpForUnknownCalendarId() = runTest {
        val accountId = AccountId(1)
        accountDao.insert(AccountEntity(id = accountId))
        val existing = calendar(id = "calendar://existing", accountId = accountId, isVisible = true)
        calendarDao.upsert(listOf(existing))

        calendarDao.updateVisibility(CalendarId("calendar://unknown"), isVisible = false)

        assertEquals(existing, calendarDao.findById(existing.id))
    }

    @Test
    fun ensureCalendarVisible_updatesOnlyHiddenTargetCalendar() = runTest {
        val accountId = AccountId(1)
        val otherAccountId = AccountId(2)
        accountDao.insert(AccountEntity(id = accountId))
        accountDao.insert(AccountEntity(id = otherAccountId))
        val hidden = calendar(id = "calendar://hidden", accountId = accountId, isVisible = false)
        val visibleSameAccount = calendar(id = "calendar://visible-same-account", accountId = accountId, isVisible = true)
        val hiddenOtherAccount = calendar(id = "calendar://hidden-other-account", accountId = otherAccountId, isVisible = false)
        calendarDao.upsert(listOf(hidden, visibleSameAccount, hiddenOtherAccount))

        calendarDao.ensureCalendarVisible(hidden.id)

        assertEquals(true, calendarDao.findById(hidden.id)!!.isVisible)
        assertEquals(true, calendarDao.findById(visibleSameAccount.id)!!.isVisible)
        assertEquals(false, calendarDao.findById(hiddenOtherAccount.id)!!.isVisible)
    }

    @Test
    fun ensureCalendarVisible_isNoOpForVisibleOrUnknownCalendar() = runTest {
        val accountId = AccountId(1)
        accountDao.insert(AccountEntity(id = accountId))
        val visible = calendar(id = "calendar://visible", accountId = accountId, isVisible = true)
        calendarDao.upsert(listOf(visible))

        calendarDao.ensureCalendarVisible(visible.id)
        calendarDao.ensureCalendarVisible(CalendarId("calendar://unknown"))

        assertEquals(visible, calendarDao.findById(visible.id))
    }

    private fun calendar(
        id: String,
        accountId: AccountId,
        isVisible: Boolean = true,
        displayName: String = "Calendar $id",
    ) = CalendarEntity(
        id = CalendarId(id),
        accountId = accountId,
        displayName = displayName,
        color = null,
        isVisible = isVisible,
    )
}
