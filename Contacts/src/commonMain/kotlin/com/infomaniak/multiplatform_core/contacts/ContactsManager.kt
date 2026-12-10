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
package com.infomaniak.multiplatform_core.contacts

import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.account.utils.InMemoryAccountTokens
import com.infomaniak.multiplatform_core.appenvironment.AppEnvironment
import com.infomaniak.multiplatform_core.appenvironment.InfomaniakService
import com.infomaniak.multiplatform_core.contacts.data.local.ContactsDatabase
import com.infomaniak.multiplatform_core.contacts.data.remote.ContactsRemoteDataSource
import com.infomaniak.multiplatform_core.contacts.data.remote.createContactsHttpClient
import com.infomaniak.multiplatform_core.contacts.data.repository.ContactsRepository
import com.infomaniak.multiplatform_core.contacts.domain.model.Contact
import com.infomaniak.multiplatform_core.contacts.domain.model.DeviceContactsProvider
import com.infomaniak.multiplatform_core.contacts.domain.model.exceptions.ContactsErrorCause
import com.infomaniak.multiplatform_core.contacts.domain.model.exceptions.ContactsException
import com.infomaniak.multiplatform_core.contacts.utils.ContactsCaller
import com.infomaniak.multiplatform_core.crashreport.CrashReport
import com.infomaniak.multiplatform_core.network.NetworkSettings
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** Entry point of the contacts module. */
public class ContactsManager internal constructor(
    internal val database: ContactsDatabase,
    httpClient: HttpClient,
    appEnvironment: AppEnvironment,
    deviceContactsProvider: DeviceContactsProvider,
    crashReport: CrashReport,
    deviceContactsScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {

    private val contactsCaller = ContactsCaller(crashReport)

    private val repository = ContactsRepository(
        database = database,
        remoteDataSource = ContactsRemoteDataSource(httpClient),
        deviceContactsProvider = deviceContactsProvider,
        tokenByAccount = InMemoryAccountTokens(),
        deviceContactsScope = deviceContactsScope,
        mailApiHost = appEnvironment.hostOf(InfomaniakService.Mail),
        contactsCaller = contactsCaller,
    )

    /**
     * @param database Host Room database declaring the contacts tables.
     * @param deviceContactsProvider Platform-specific reader of the device contacts.
     */
    public constructor(
        database: ContactsDatabase,
        deviceContactsProvider: DeviceContactsProvider,
        appEnvironment: AppEnvironment,
        userAgent: String,
        crashReport: CrashReport,
    ) : this(
        database = database,
        deviceContactsProvider = deviceContactsProvider,
        crashReport = crashReport,
        httpClient = createContactsHttpClient(appEnvironment, NetworkSettings(userAgent)),
        appEnvironment = appEnvironment,
    )

    /**
     * Registers [accountId] with its [accessToken], kept in memory only. Call it at startup and on login; it does not
     * sync, call [sync] for that.
     */
    @HostManagedContactsApi
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    @Throws(ContactsException::class, CancellationException::class)
    public suspend fun initAccount(accountId: AccountId, accessToken: AccessToken): Unit =
        contactsCaller { repository.initAccount(accountId, accessToken) }

    /** Forgets the token of [accountId] and deletes its local contacts. */
    @HostManagedContactsApi
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    @Throws(ContactsException::class, CancellationException::class)
    public suspend fun removeAccount(accountId: AccountId): Unit = contactsCaller { repository.removeAccount(accountId) }

    /**
     * Returns the contacts matching [query], merging the locally synced server contacts with the device contacts,
     * sorted by times contacted, then match quality (start of text, of a word, inside), then server before device,
     * then name. Contacts without a name or not in an address book come last. Never hits the network.
     *
     * @param accountIds Accounts to search, or every synced account when empty. A contact found in several of them is
     * returned once, with its contacted times added up.
     */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    @Throws(ContactsException::class, CancellationException::class)
    public suspend fun search(
        query: String,
        accountIds: Set<AccountId> = emptySet(),
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): List<Contact> = contactsCaller { repository.search(accountIds, query, limit) }

    /** Offline. Prefers the exact [email], then [name] exactly then without case or accents, then the [search] ranking. */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    @Throws(ContactsException::class, CancellationException::class)
    public suspend fun findContact(
        email: String,
        name: String? = null,
        accountIds: Set<AccountId> = emptySet(),
    ): Contact? = contactsCaller { repository.findContact(accountIds, email, name) }

    /**
     * The local contact of each of these [emails] that has one, updated on every sync or device contacts change.
     * Accounts are merged as in [search], [preferredAccountId] first; among contacts sharing an email, the best ranked
     * one wins.
     */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    public fun observeContacts(
        emails: Set<String>,
        preferredAccountId: AccountId? = null,
    ): Flow<Map<String, Contact>> = contactsCaller.flow(repository.observeContacts(emails, preferredAccountId))

    /** To call once the access to the device contacts is granted, so that [observeContacts] reads them. */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    public fun onDeviceContactsAccessGranted(): Unit = repository.onDeviceContactsAccessGranted()

    /**
     * Syncs the server address books into the local database, in parallel. When some accounts fail, the others still
     * complete, then the first failure is thrown.
     *
     * @param accountIds Accounts to sync, or every initialized account when empty.
     * @throws ContactsException [ContactsErrorCause.AccountNotInitialized] for a requested account without a token.
     */
    @OptIn(ExperimentalObjCRefinement::class)
    @HiddenFromObjC
    @Throws(ContactsException::class, CancellationException::class)
    public suspend fun sync(accountIds: Set<AccountId> = emptySet()): Unit = contactsCaller { repository.sync(accountIds) }

    internal companion object {
        const val DEFAULT_SEARCH_LIMIT: Int = 10
    }
}

@OptIn(ExperimentalObjCRefinement::class)
@HiddenFromObjC
public fun createContactsManager(
    database: ContactsDatabase,
    httpClient: HttpClient,
    deviceContactsProvider: DeviceContactsProvider,
    appEnvironment: AppEnvironment,
    crashReport: CrashReport,
): ContactsManager = ContactsManager(
    database = database,
    httpClient = httpClient,
    appEnvironment = appEnvironment,
    deviceContactsProvider = deviceContactsProvider,
    crashReport = crashReport,
)
