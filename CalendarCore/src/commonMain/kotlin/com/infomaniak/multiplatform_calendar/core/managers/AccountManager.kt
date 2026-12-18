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
package com.infomaniak.multiplatform_calendar.core.managers

import com.infomaniak.multiplatform_calendar.core.data.mapper.toLog
import com.infomaniak.multiplatform_calendar.core.data.mapper.toRemote
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.SyncedSettingsRepository
import com.infomaniak.multiplatform_calendar.core.domain.model.account.DavCredentials
import com.infomaniak.multiplatform_calendar.core.domain.model.exceptions.CalendarSdkException
import com.infomaniak.multiplatform_calendar.core.managers.utils.SdkCaller
import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.appenvironment.AppEnvironment
import com.infomaniak.multiplatform_core.contacts.ContactsManager
import com.infomaniak.multiplatform_core.contacts.HostManagedContactsApi
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

@OptIn(HostManagedContactsApi::class)
@SingleIn(AppScope::class)
@Inject
public class AccountManager internal constructor(
    private val accountRepository: AccountRepository,
    private val contactsManager: ContactsManager,
    private val calendarBookableResourcesManager: CalendarBookableResourcesManager,
    private val calendarOrganisationsManager: CalendarOrganisationsManager,
    private val syncedSettingsRepository: SyncedSettingsRepository,
    private val sdkCaller: SdkCaller,
    private val appEnvironment: AppEnvironment,
) {

    /** Makes each [initAccount] / [removeAccount] update the calendar, the contacts, the bookable resources and the organisations as a single step. */
    private val accountLifecycleMutex = Mutex()

    /** Registers [accountId] for the calendar, the contacts, the bookable resources and the organisations. Call it at startup and on login. */
    @Throws(CalendarSdkException::class, CancellationException::class)
    public suspend fun initAccount(
        accountId: AccountId,
        credentials: DavCredentials,
        accessToken: AccessToken,
    ): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "initAccount", accountId.toLog()) {
            accountLifecycleMutex.withLock {
                contactsManager.initAccount(accountId, accessToken)
                calendarBookableResourcesManager.bookableResourcesManager.initAccount(accountId, accessToken)
                calendarOrganisationsManager.organisationsManager.initAccount(accountId, accessToken)
                syncedSettingsRepository.initAccount(accountId, accessToken)
                accountRepository.storeCredentials(accountId, credentials.toRemote(appEnvironment))
            }
        }
    }

    @Throws(CalendarSdkException::class, CancellationException::class)
    public suspend fun removeAccount(accountId: AccountId): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "removeAccount", accountId.toLog()) {
            accountLifecycleMutex.withLock {
                accountRepository.removeCredentials(accountId)
                contactsManager.removeAccount(accountId)
                calendarBookableResourcesManager.bookableResourcesManager.removeAccount(accountId)
                calendarOrganisationsManager.organisationsManager.removeAccount(accountId)
                syncedSettingsRepository.removeAccount(accountId)
            }
        }
    }

    /**
     * A hidden account is left out of every calendar, event and notification list, and is no longer synced.
     * Throws if the account is unknown.
     */
    @Throws(CalendarSdkException::class, CancellationException::class)
    public suspend fun updateAccountVisibility(accountId: AccountId, visible: Boolean): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "update account visibility", accountId.toLog(), "visible" to "$visible") {
            accountRepository.updateVisibility(accountId, visible)
        }
    }

    public fun observeAccountVisibility(accountId: AccountId): Flow<Boolean> {
        return sdkCaller.flow(operation = "observe account visibility", accountId.toLog()) {
            accountRepository.observeVisibility(accountId)
        }
    }

    public fun observeAccountsVisibility(): Flow<Map<AccountId, Boolean>> {
        return sdkCaller.flow(operation = "observe accounts visibility") { accountRepository.observeVisibilities() }
    }

    @Throws(CalendarSdkException::class, CancellationException::class)
    public suspend fun retrieveDavCredential(authToken: AccessToken, login: String? = null): DavCredentials {
        return sdkCaller(operation = "retrieveDavCredential") {
            accountRepository.retrieveDavCredential(authToken, login)
        }
    }
}

