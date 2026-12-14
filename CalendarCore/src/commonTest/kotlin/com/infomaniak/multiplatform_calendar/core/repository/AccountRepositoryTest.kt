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
package com.infomaniak.multiplatform_calendar.core.repository

import com.infomaniak.multiplatform_calendar.core.RobolectricTestsBase
import com.infomaniak.multiplatform_calendar.core.data.local.CalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.dao.AccountDao
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.remote.AuthDataSource
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.domain.model.account.DavCredentials
import com.infomaniak.multiplatform_calendar.core.extensions.SyncResult
import com.infomaniak.multiplatform_calendar.core.extensions.syncAccountsWithRestartingCollection
import com.infomaniak.multiplatform_calendar.core.extensions.syncCurrentAccounts
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_calendar.core.utils.SyncCoordinator
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class AccountRepositoryTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase
    private lateinit var accountDao: AccountDao

    @BeforeTest
    fun setUp() {
        val databaseConfig = DatabaseProviderFactory.createTestDatabaseConfig()
        database = databaseConfig.getCalendarDatabase(driver = DatabaseProviderFactory.driver(), inMemory = true)
        accountDao = database.accountDao()
    }

    @AfterTest
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun storeCredentials_savesCredentials_persistsAccount_andEmitsCurrentIds() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountId = AccountId(10)
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "john", password = "secret")

        repository.storeCredentials(accountId, credentials)

        assertEquals(credentials, repository.getCredentials(accountId))
        assertEquals(setOf(accountId), repository.currentAccountIdsFlow.first())
    }

    @Test
    fun getCredentials_throwsForUnknownAccount() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountId = AccountId(999)
        val exception = assertFailsWith<IllegalStateException> {
            repository.getCredentials(accountId)
        }
        assertEquals("Credentials for account $accountId not found", exception.message)
    }

    @Test
    fun getCredentials_returnsStoredCredentialsForExistingAccount() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountId = AccountId(13)
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "existing", password = "secret")

        repository.storeCredentials(accountId, credentials)

        assertEquals(credentials, repository.getCredentials(accountId))
    }

    @Test
    fun removeCredentials_removesCredentials_thenGetCredentialsThrows_andEmitsUpdatedIds() = runTest {
        val droppedAccounts = mutableListOf<DavAccount>()
        val repository = createRepositoryWithLocalAuthCalls(droppedAccounts = droppedAccounts)
        val accountId = AccountId(11)
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "john", password = "secret")

        repository.storeCredentials(accountId, credentials)
        repository.removeCredentials(accountId)

        assertEquals(listOf(credentials), droppedAccounts)

        val exception = assertFailsWith<IllegalStateException> {
            repository.getCredentials(accountId)
        }
        assertEquals("Credentials for account $accountId not found", exception.message)
        assertEquals(emptySet(), repository.currentAccountIdsFlow.first())
    }

    @Test
    fun storeCredentials_rotatedPassword_dropsTheConnectionsOpenedWithTheOldOne() = runTest {
        val droppedAccounts = mutableListOf<DavAccount>()
        val repository = createRepositoryWithLocalAuthCalls(droppedAccounts = droppedAccounts)
        val accountId = AccountId(14)
        val oldCredentials = DavAccount(baseUrl = "https://dav.example", username = "john", password = "old")
        val newCredentials = oldCredentials.copy(password = "new")

        repository.storeCredentials(accountId, oldCredentials)
        assertEquals(emptyList(), droppedAccounts)

        repository.storeCredentials(accountId, newCredentials)

        assertEquals(listOf(oldCredentials), droppedAccounts)
        assertEquals(newCredentials, repository.getCredentials(accountId))
    }

    @Test
    fun storeCredentials_sameAccountAndCredentials_isNoOp() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountId = AccountId(12)
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "john", password = "secret")

        repository.storeCredentials(accountId, credentials)
        repository.storeCredentials(accountId, credentials)

        assertEquals(setOf(accountId), repository.currentAccountIdsFlow.first())
    }

    @Test
    fun observeVisibility_isVisibleByDefault_andFollowsUpdates() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountId = AccountId(15)
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "john", password = "secret")

        repository.storeCredentials(accountId, credentials)
        val visibilities = Channel<Boolean>(Channel.UNLIMITED)
        backgroundScope.launch { repository.observeVisibility(accountId).collect(visibilities::send) }
        assertTrue(visibilities.receive())

        repository.updateVisibility(accountId, isVisible = false)
        assertFalse(visibilities.receive())

        repository.updateVisibility(accountId, isVisible = true)
        assertTrue(visibilities.receive())
    }

    @Test
    fun updateVisibility_unknownAccount_throws() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()

        assertFailsWith<IllegalStateException> { repository.updateVisibility(AccountId(19), isVisible = false) }
    }

    @Test
    fun observeVisibilities_followsEveryAccount() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "john", password = "secret")
        repository.storeCredentials(AccountId(17), credentials)
        repository.storeCredentials(AccountId(18), credentials)

        repository.updateVisibility(AccountId(18), isVisible = false)

        assertEquals(mapOf(AccountId(17) to true, AccountId(18) to false), repository.observeVisibilities().first())
    }

    @Test
    fun storeCredentials_existingHiddenAccount_staysHidden() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountId = AccountId(16)
        val credentials = DavAccount(baseUrl = "https://dav.example", username = "john", password = "old")

        repository.storeCredentials(accountId, credentials)
        repository.updateVisibility(accountId, isVisible = false)
        repository.storeCredentials(accountId, credentials.copy(password = "new"))

        assertFalse(repository.observeVisibility(accountId).first())
    }

    @Test
    fun retrieveDavCredential_withExplicitLogin_usesLocalPasswordCallOnly() = runTest {
        val calledPaths = mutableListOf<String>()
        val repository = createRepositoryWithLocalAuthCalls(calledPaths = calledPaths)

        val credentials = repository.retrieveDavCredential(
            authToken = AccessToken("token-1"),
            login = "provided_login",
        )

        assertEquals(DavCredentials(username = "provided_login", password = "generated-password"), credentials)
        assertEquals(listOf("profile/applications/passwords"), calledPaths)
    }

    @Test
    fun retrieveDavCredential_withoutLogin_fetchesProfileAndPasswordLocally() = runTest {
        val calledPaths = mutableListOf<String>()
        val repository = createRepositoryWithLocalAuthCalls(calledPaths = calledPaths)

        val credentials = repository.retrieveDavCredential(authToken = AccessToken("token-2"))

        assertEquals(DavCredentials(username = "api_login", password = "generated-password"), credentials)
        assertEquals(listOf("profile", "profile/applications/passwords"), calledPaths)
    }

    @Test
    fun retrieveDavCredential_rethrowsNonCancellationExceptions() = runTest {
        val repository = createRepositoryWithLocalAuthCalls { _, _ ->
            throw IllegalStateException("boom")
        }

        val exception = assertFailsWith<IllegalStateException> {
            repository.retrieveDavCredential(authToken = AccessToken("token-3"))
        }

        assertEquals("boom", exception.message)
    }

    @Test
    fun retrieveDavCredential_rethrowsCancellationException() = runTest {
        val repository = createRepositoryWithLocalAuthCalls { _, _ ->
            throw CancellationException("cancelled")
        }

        assertFailsWith<CancellationException> {
            repository.retrieveDavCredential(authToken = AccessToken("token-4"))
        }
    }

    @Test
    fun storeCredentials_concurrentCalls_keepUserCredentialsThreadSafe() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accounts = (1L..40L).map { index ->
            AccountId(index) to DavAccount(
                baseUrl = "https://dav-$index.example",
                username = "user-$index",
                password = "password-$index",
            )
        }

        coroutineScope {
            accounts.map { (accountId, credentials) ->
                async {
                    repository.storeCredentials(accountId, credentials)
                }
            }.awaitAll()
        }

        val currentIds = repository.currentAccountIdsFlow.first()
        assertEquals(accounts.map { it.first }.toSet(), currentIds)
        accounts.forEach { (accountId, credentials) ->
            assertEquals(credentials, repository.getCredentials(accountId))
        }
    }

    @Test
    fun syncCurrentAccounts_withNoAccount_doesNothing() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val syncedAccounts = mutableListOf<AccountId>()

        repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
        }

        assertEquals(emptyList(), syncedAccounts)
    }

    @Test
    fun syncCurrentAccounts_syncsSnapshotOnly_once() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(101)
        val accountB = AccountId(102)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        val callsByAccount = mutableMapOf<AccountId, Int>()

        repository.syncCurrentAccounts { accountId, _ ->
            callsByAccount[accountId] = (callsByAccount[accountId] ?: 0) + 1
        }

        assertEquals(1, callsByAccount[accountA])
        assertEquals(1, callsByAccount[accountB])
    }

    @Test
    fun syncCurrentAccounts_doesNotIncludeAccountsAddedDuringPass() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(201)
        val accountB = AccountId(202)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        val syncedAccounts = mutableListOf<AccountId>()
        var accountBAdded = false

        val result = repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
            if (!accountBAdded && accountId == accountA) {
                accountBAdded = true
                repository.storeCredentials(
                    accountB,
                    DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"),
                )
            }
        }

        assertEquals(listOf(accountA), syncedAccounts)
        assertEquals(SyncResult.NeedsResync, result)
        assertTrue(accountB in repository.currentAccountIdsFlow.first())
    }

    @Test
    fun syncCurrentAccounts_multipleAdditionsDuringOnePass_requestSingleResync() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(211)
        val accountB = AccountId(212)
        val accountC = AccountId(213)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        val syncedAccounts = mutableListOf<AccountId>()
        var newAccountsAdded = false

        val result = repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
            if (!newAccountsAdded && accountId == accountA) {
                newAccountsAdded = true
                repository.storeCredentials(
                    accountB,
                    DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"),
                )
                repository.storeCredentials(
                    accountC,
                    DavAccount(baseUrl = "https://dav-c.example", username = "c", password = "p"),
                )
            }
        }

        assertEquals(SyncResult.NeedsResync, result)
        assertEquals(listOf(accountA), syncedAccounts)
        assertTrue(setOf(accountA, accountB, accountC) == repository.currentAccountIdsFlow.first())
    }

    @Test
    fun syncCurrentAccounts_skipsAccountsRemovedBeforeTheirTurn() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(301)
        val accountB = AccountId(302)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        val syncedAccounts = mutableListOf<AccountId>()

        val result = repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
            if (accountId == accountA) repository.removeCredentials(accountB)
        }

        assertEquals(SyncResult.Completed, result)
        assertEquals(listOf(accountA), syncedAccounts)
    }

    @Test
    fun syncCurrentAccounts_cancelsCurrentSyncWhenAccountIsRemoved() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(401)
        val accountB = AccountId(402)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        val syncedAccounts = mutableListOf<AccountId>()
        var accountACancelled = false

        val result = repository.syncCurrentAccounts { accountId, _ ->
            try {
                syncedAccounts += accountId
                if (accountId == accountA) {
                    repository.removeCredentials(accountA)
                    delay(1.milliseconds)
                }
            } catch (cancellation: CancellationException) {
                if (accountId == accountA) accountACancelled = true
                throw cancellation
            }
        }

        assertEquals(SyncResult.Completed, result)
        assertTrue(accountACancelled)
        assertEquals(listOf(accountA, accountB), syncedAccounts)
    }

    @Test
    fun syncCurrentAccounts_accountRemovedThenReaddedDuringPass_isSkippedUntilNextPass() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(411)
        val accountB = AccountId(412)
        val accountBCredentials = DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p")
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, accountBCredentials)
        val syncedAccounts = mutableListOf<AccountId>()

        val result = repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
            if (accountId == accountA) {
                repository.removeCredentials(accountB)
                repository.storeCredentials(accountB, accountBCredentials)
            }
        }

        assertEquals(SyncResult.NeedsResync, result)
        assertEquals(listOf(accountA), syncedAccounts)
        assertTrue(accountB in repository.currentAccountIdsFlow.first())
    }

    @Test
    fun syncCurrentAccounts_withConflation_multipleAdditionsAreHandledBySingleFollowUpPass() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val coordinator = SyncCoordinator()
        val accountA = AccountId(421)
        val accountB = AccountId(422)
        val accountC = AccountId(423)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        var addedDuringFirstPass = false
        var coordinatorPasses = 0
        val syncCalls = mutableListOf<AccountId>()

        coordinator.runConflated {
            coordinatorPasses += 1
            repository.syncCurrentAccounts { accountId, _ ->
                syncCalls += accountId
                if (!addedDuringFirstPass && accountId == accountA) {
                    addedDuringFirstPass = true
                    repository.storeCredentials(
                        accountB,
                        DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"),
                    )
                    repository.storeCredentials(
                        accountC,
                        DavAccount(baseUrl = "https://dav-c.example", username = "c", password = "p"),
                    )
                }
            }
        }

        assertEquals(2, coordinatorPasses)
        assertEquals(2, syncCalls.count { it == accountA })
        assertEquals(1, syncCalls.count { it == accountB })
        assertEquals(1, syncCalls.count { it == accountC })
    }

    @Test
    fun syncCurrentAccounts_failurePropagates_andObserverIsCleanedForNextRun() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(431)
        val accountB = AccountId(432)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))

        val thrown = assertFailsWith<IllegalStateException> {
            repository.syncCurrentAccounts { accountId, _ ->
                if (accountId == accountA) {
                    repository.storeCredentials(
                        accountB,
                        DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"),
                    )
                    throw IllegalStateException("boom")
                }
            }
        }
        assertEquals("boom", thrown.message)

        val calls = mutableListOf<AccountId>()
        val result = repository.syncCurrentAccounts { accountId, _ ->
            calls += accountId
        }

        assertEquals(SyncResult.Completed, result)
        assertEquals(setOf(accountA, accountB), calls.toSet())
    }

    @Test
    fun syncAccountsWithRestartingCollection_retriesWhenAccountListChangesDuringSync() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(1)
        val accountB = AccountId(2)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        val callsByAccount = mutableMapOf<AccountId, Int>()
        var accountBAdded = false

        repository.syncAccountsWithRestartingCollection { accountId, _ ->
            callsByAccount[accountId] = (callsByAccount[accountId] ?: 0) + 1
            if (!accountBAdded && accountId == accountA) {
                accountBAdded = true
                repository.storeCredentials(
                    accountB,
                    DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"),
                )
                // Keep the current pass running so restart can happen before completion.
                delay(1.milliseconds)
            }
        }

        assertEquals(2, callsByAccount[accountA])
        assertEquals(1, callsByAccount[accountB])
        assertTrue(accountB in repository.currentAccountIdsFlow.first())
    }

    @Test
    fun syncCurrentAccounts_cancelsCurrentSyncWhenAccountIsHidden() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(441)
        val accountB = AccountId(442)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        val syncedAccounts = mutableListOf<AccountId>()
        var accountACancelled = false

        val result = repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
            if (accountId == accountA) {
                try {
                    repository.updateVisibility(accountA, isVisible = false)
                    awaitCancellation()
                } catch (cancellation: CancellationException) {
                    accountACancelled = true
                    throw cancellation
                }
            }
        }

        assertEquals(SyncResult.Completed, result)
        assertTrue(accountACancelled)
        assertEquals(listOf(accountA, accountB), syncedAccounts)
    }

    @Test
    fun syncCurrentAccounts_skipsAccountsHiddenBeforeTheirTurn() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(451)
        val accountB = AccountId(452)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        val syncedAccounts = mutableListOf<AccountId>()

        val result = repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
            if (accountId == accountA) repository.updateVisibility(accountB, isVisible = false)
        }

        assertEquals(SyncResult.Completed, result)
        assertEquals(listOf(accountA), syncedAccounts)
    }

    @Test
    fun syncCurrentAccounts_accountShownDuringPass_isLeftOutWithoutResync() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(461)
        val accountB = AccountId(462)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        repository.updateVisibility(accountB, isVisible = false)
        val syncedAccounts = mutableListOf<AccountId>()

        val result = repository.syncCurrentAccounts { accountId, _ ->
            syncedAccounts += accountId
            if (accountId == accountA) repository.updateVisibility(accountB, isVisible = true)
        }

        assertEquals(SyncResult.Completed, result)
        assertEquals(listOf(accountA), syncedAccounts)
    }

    @Test
    fun syncAccountsWithRestartingCollection_restartsWithoutAccountHiddenDuringItsSync() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(471)
        val accountB = AccountId(472)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        val syncedAccounts = mutableListOf<AccountId>()

        repository.syncAccountsWithRestartingCollection { accountId, _ ->
            syncedAccounts += accountId
            if (accountId == accountA) {
                repository.updateVisibility(accountA, isVisible = false)
                awaitCancellation()
            }
        }

        assertEquals(listOf(accountA, accountB), syncedAccounts)
    }

    @Test
    fun syncAccountsWithRestartingCollection_leavesOutAccountShownDuringSync() = runTest {
        val repository = createRepositoryWithLocalAuthCalls()
        val accountA = AccountId(481)
        val accountB = AccountId(482)
        repository.storeCredentials(accountA, DavAccount(baseUrl = "https://dav-a.example", username = "a", password = "p"))
        repository.storeCredentials(accountB, DavAccount(baseUrl = "https://dav-b.example", username = "b", password = "p"))
        repository.updateVisibility(accountB, isVisible = false)
        val syncedAccounts = mutableListOf<AccountId>()

        repository.syncAccountsWithRestartingCollection { accountId, _ ->
            syncedAccounts += accountId
            if (accountId == accountA) {
                repository.updateVisibility(accountB, isVisible = true)
                repository.observeVisibility(accountB).first { it }
            }
        }

        assertEquals(listOf(accountA), syncedAccounts)
    }

    private fun createRepositoryWithLocalAuthCalls(
        calledPaths: MutableList<String>? = null,
        droppedAccounts: MutableList<DavAccount>? = null,
        responder: ((path: String, request: HttpRequestData) -> HttpResponseData)? = null,
    ): AccountRepository {
        val authDataSource = AuthDataSource(createMockHttpClient(calledPaths, responder))
        // The real implementation reaches into the native library, which JVM unit tests cannot load.
        return AccountRepository(
            accountDao = accountDao,
            authDataSource = authDataSource,
            dropCaldavConnections = { droppedAccounts?.add(it) },
        )
    }

    private fun createMockHttpClient(
        calledPaths: MutableList<String>? = null,
        responder: ((path: String, request: HttpRequestData) -> HttpResponseData)? = null,
    ): HttpClient {
        val engine = MockEngine { request ->
            val path = request.url.encodedPath.trimStart('/')
            calledPaths?.add(path)
            responder?.invoke(path, request) ?: defaultSuccessResponse(path)
        }

        return HttpClient(engine) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
    }

    private fun MockRequestHandleScope.defaultSuccessResponse(path: String): HttpResponseData {
        val responseBody = when (path) {
            "profile" -> """
                {"result":"success","data":{"login":"api_login","email":"api@example.com","displayName":"Api User"},"error":null}
            """.trimIndent()

            "profile/applications/passwords" -> """
                {"result":"success","data":{"id":1,"name":"calendar token","password":"generated-password"},"error":null}
            """.trimIndent()

            else -> error("Unexpected local API path: $path")
        }

        return respond(
            content = responseBody,
            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
        )
    }
}
