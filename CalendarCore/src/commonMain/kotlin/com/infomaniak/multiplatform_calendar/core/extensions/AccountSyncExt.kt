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
package com.infomaniak.multiplatform_calendar.core.extensions

import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.data.remote.caldav.model.DavAccount
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

internal enum class SyncResult { Completed, NeedsResync, }

private data class ActiveAccountSync(
    val accountId: AccountId,
    val job: Job,
)

/**
 * Synchronizes accounts from a snapshot without restarting when the account list changes.
 *
 * Detects newly added accounts to request a follow-up pass, while tracking removed or hidden accounts
 * to skip pending synchronizations or cancel the currently running one. Showing an account again requests nothing.
 *
 * @param syncAction The synchronization operation to execute for each account.
 * @return [SyncResult.NeedsResync] if new accounts were detected during the pass,
 * or [SyncResult.Completed] otherwise.
 */
internal suspend fun AccountRepository.syncCurrentAccounts(
    syncAction: suspend (AccountId, DavAccount) -> Unit,
): SyncResult = coroutineScope {
    val connectedAccountIds = currentAccountIdsSnapshot()
    val initialAccountIds = withoutHiddenAccounts(connectedAccountIds)
    if (initialAccountIds.isEmpty()) {
        return@coroutineScope if (currentAccountIdsSnapshot().any { it !in connectedAccountIds }) {
            SyncResult.NeedsResync
        } else {
            SyncResult.Completed
        }
    }

    val syncState = AccountSyncState()

    val observer = launchAccountIdsObserver(
        scope = this,
        connectedAccountIds = connectedAccountIds,
        initialAccountIds = initialAccountIds,
        syncState = syncState,
    )

    try {
        initialAccountIds.forEach { accountId ->
            syncAccountInCurrentPass(
                scope = this,
                accountId = accountId,
                syncState = syncState,
                syncAction = syncAction,
            )
        }
    } finally {
        observer.cancelAndJoin()
    }

    val hasLateAccountAdditions = currentAccountIdsSnapshot().any { it !in connectedAccountIds }
    if (syncState.needsResync() || hasLateAccountAdditions) SyncResult.NeedsResync else SyncResult.Completed
}

private suspend fun AccountRepository.syncAccountInCurrentPass(
    scope: CoroutineScope,
    accountId: AccountId,
    syncState: AccountSyncState,
    syncAction: suspend (AccountId, DavAccount) -> Unit,
) {
    val currentAccountJob = scope.launch(start = CoroutineStart.LAZY) {
        syncAccountIfConnected(accountId, syncAction)
    }

    if (!syncState.registerSync(accountId, currentAccountJob)) {
        currentAccountJob.cancel()
        return
    }

    try {
        if (currentAccountJob.start()) currentAccountJob.join()
    } finally {
        syncState.clearSync(currentAccountJob)
    }
}

/**
 * Synchronizes all visible accounts with the provided [syncAction] function.
 * If an account is added, removed or hidden during the synchronization, the process restarts with the new list of
 * accounts. An account shown again is left out until the next synchronization.
 *
 * @param syncAction The action to perform for each account. It takes an [AccountId] and a [DavAccount] as parameters.
 */
@OptIn(ExperimentalAtomicApi::class)
internal suspend fun AccountRepository.syncAccountsWithRestartingCollection(
    syncAction: suspend (AccountId, DavAccount) -> Unit,
) {
    val initialAccountIds = currentAccountIdsSnapshot()
    val plannedAccountIds = AtomicReference(withoutHiddenAccounts(initialAccountIds))
    if (plannedAccountIds.load().isEmpty()) return

    var knownAccountIds = initialAccountIds
    val currentAccountId = AtomicReference<AccountId?>(null)
    combine(currentAccountIdsFlow, observeHiddenAccountIds(), ::Pair).collectRestartingUntilComplete(
        initialValue = initialAccountIds to emptySet(),
        shouldRestart = { (accountIds, hiddenAccountIds) ->
            val connectedAccountIds = accountIds - knownAccountIds
            knownAccountIds = accountIds
            val previousPlan = plannedAccountIds.load()
            val newPlan = (previousPlan + connectedAccountIds).intersect(accountIds) - hiddenAccountIds
            plannedAccountIds.store(newPlan)
            shouldRestartCurrentSync(currentAccountId.load(), previousPlan, newPlan)
        },
        action = {
            try {
                plannedAccountIds.load().forEach { accountId ->
                    if (accountId !in plannedAccountIds.load()) return@forEach
                    currentAccountId.store(accountId)
                    syncAccountIfConnected(accountId, syncAction)
                }
            } finally {
                currentAccountId.store(null)
            }
        },
    )
}

private fun AccountRepository.currentAccountIdsSnapshot(): Set<AccountId> {
    return currentAccountIdsFlow.replayCache.lastOrNull().orEmpty()
}

private fun shouldRestartCurrentSync(
    currentAccountId: AccountId?,
    currentRunAccountIds: Set<AccountId>,
    newAccountIds: Set<AccountId>,
): Boolean {
    if (newAccountIds.isEmpty()) return true
    if (currentAccountId != null && currentAccountId !in newAccountIds) return true
    return newAccountIds.any { it !in currentRunAccountIds }
}

private fun AccountRepository.launchAccountIdsObserver(
    scope: CoroutineScope,
    connectedAccountIds: Set<AccountId>,
    initialAccountIds: Set<AccountId>,
    syncState: AccountSyncState,
): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
    launch(start = CoroutineStart.UNDISPATCHED) {
        var previousAccountIds = connectedAccountIds
        currentAccountIdsFlow.collect { newAccountIds ->
            syncState.updateAccounts(
                hasNewAccounts = newAccountIds.any { it !in previousAccountIds },
                removedAccountIds = initialAccountIds - newAccountIds,
            )
            previousAccountIds = newAccountIds
        }
    }

    observeHiddenAccountIds().collect { hiddenAccountIds ->
        syncState.updateAccounts(hasNewAccounts = false, removedAccountIds = initialAccountIds intersect hiddenAccountIds)
    }
}

private suspend fun AccountRepository.syncAccountIfConnected(
    accountId: AccountId,
    syncAction: suspend (AccountId, DavAccount) -> Unit,
) {
    if (accountId !in currentAccountIdsSnapshot() || !isVisible(accountId)) return
    val credentials = getCredentialsOrNull(accountId) ?: return
    syncAction(accountId, credentials)
}

private suspend fun AccountRepository.getCredentialsOrNull(accountId: AccountId): DavAccount? {
    return try {
        getCredentials(accountId)
    } catch (_: IllegalStateException) {
        null
    }
}

@OptIn(ExperimentalAtomicApi::class)
private class AccountSyncState {
    private val mutex = Mutex()
    private val removedAccounts = mutableSetOf<AccountId>()
    private val needsResync = AtomicBoolean(false)
    private var currentAccountSync: ActiveAccountSync? = null

    fun needsResync(): Boolean = needsResync.load()

    suspend fun updateAccounts(hasNewAccounts: Boolean, removedAccountIds: Set<AccountId>) {
        if (hasNewAccounts) needsResync.store(true)
        mutex.withLock {
            removedAccounts += removedAccountIds
            currentAccountSync?.let { active ->
                if (active.accountId in removedAccounts) active.job.cancel()
            }
        }
    }

    suspend fun registerSync(accountId: AccountId, job: Job): Boolean = mutex.withLock {
        if (accountId in removedAccounts) {
            false
        } else {
            currentAccountSync = ActiveAccountSync(accountId, job)
            true
        }
    }

    suspend fun clearSync(job: Job) {
        mutex.withLock {
            if (currentAccountSync?.job === job) currentAccountSync = null
        }
    }
}
