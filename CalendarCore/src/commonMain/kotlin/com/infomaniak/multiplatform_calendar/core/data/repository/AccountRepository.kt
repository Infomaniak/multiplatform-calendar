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
package com.infomaniak.multiplatform_calendar.core.data.repository

import com.infomaniak.multiplatform_calendar.core.data.local.dao.AccountDao
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.remote.AuthDataSource
import com.infomaniak.multiplatform_calendar.core.domain.model.account.DavCredentials
import com.infomaniak.multiplatform_calendar.core.domain.model.exceptions.CalendarSdkException
import com.infomaniak.multiplatform_calendar.data.remote.caldav.evictCaldavClient
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

@SingleIn(AppScope::class)
@Inject
internal class AccountRepository(
    private val accountDao: AccountDao,
    private val authDataSource: AuthDataSource,
    private val dropCaldavConnections: (DavAccount) -> Unit = ::evictCaldavClient,
) {
    private val mutex = Mutex()
    private val _currentAccountIds = MutableSharedFlow<Set<AccountId>>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val currentAccountIdsFlow = _currentAccountIds.asSharedFlow()

    private val userCredentials: HashMap<AccountId, DavAccount> = HashMap()

    suspend fun getCredentials(accountId: AccountId): DavAccount = mutex.withLock {
        return userCredentials[accountId] ?: error("Credentials for account $accountId not found")
    }

    suspend fun storeCredentials(accountId: AccountId, credentials: DavAccount) = mutex.withLock {
        val currentIds = getCurrentAccountIds()
        val accountAlreadyExists = accountId in currentIds
        if (accountAlreadyExists && userCredentials[accountId] == credentials) return@withLock

        // Reaching here with an existing account means the credentials changed, so drop the client
        // built with the previous ones.
        userCredentials.put(accountId, credentials)?.let(dropCaldavConnections)
        accountDao.insert(AccountEntity(id = accountId))

        if (!accountAlreadyExists) {
            _currentAccountIds.emit(currentIds + accountId)
        }
    }

    suspend fun removeCredentials(accountId: AccountId) = mutex.withLock {
        val currentIds = getCurrentAccountIds()

        if (accountId in currentIds) {
            userCredentials.remove(accountId)?.let(dropCaldavConnections)
            accountDao.delete(accountId)
            _currentAccountIds.emit(currentIds - accountId)
        }
    }

    suspend fun updateVisibility(accountId: AccountId, isVisible: Boolean) {
        check(accountDao.updateVisibility(accountId, isVisible) > 0) { "Account $accountId not found" }
    }

    fun observeVisibility(accountId: AccountId): Flow<Boolean> = accountDao.observeVisibility(accountId).map { it ?: true }

    fun observeVisibilities(): Flow<Map<AccountId, Boolean>> {
        return accountDao.observeVisibilities().distinctUntilChanged()
    }

    fun observeHiddenAccountIds(): Flow<Set<AccountId>> {
        return accountDao.observeHiddenAccountIds().map { it.toSet() }.distinctUntilChanged()
    }

    fun withoutHiddenAccounts(accountIdsFlow: Flow<Set<AccountId>>): Flow<Set<AccountId>> {
        return combine(accountIdsFlow, observeHiddenAccountIds()) { accountIds, hiddenIds -> accountIds - hiddenIds }
            .distinctUntilChanged()
    }

    suspend fun withoutHiddenAccounts(accountIds: Set<AccountId>): Set<AccountId> = accountIds - accountDao.getHiddenAccountIds().toSet()

    suspend fun currentVisibleAccountIds(): Set<AccountId> = withoutHiddenAccounts(getCurrentAccountIds())

    suspend fun isVisible(accountId: AccountId): Boolean = accountDao.getVisibility(accountId) ?: true

    @Throws(CalendarSdkException::class, CancellationException::class)
    suspend fun retrieveDavCredential(authToken: AccessToken, login: String? = null): DavCredentials {
        return DavCredentials(
            username = login ?: authDataSource.retrieveUserProfile(authToken).login,
            password = authDataSource.exchangeTokenToPassword(authToken).password,
        )
    }

    private fun getCurrentAccountIds(): Set<AccountId> {
        return _currentAccountIds.replayCache.lastOrNull().orEmpty()
    }
}
