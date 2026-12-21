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
package com.infomaniak.multiplatform_calendar.core.utils

import com.infomaniak.multiplatform_calendar.core.domain.model.sync.SyncOutcome
import com.infomaniak.multiplatform_calendar.core.extensions.SyncResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * Coordinates synchronization requests to prevent concurrent executions.
 *
 * Supports two request strategies:
 * - [runConflated]: Conflates overlapping requests into a single additional pass.
 * - [runIfIdle]: Skips requests when a synchronization is already running.
 *
 * Regardless of the strategy, the caller holding the execution mutex
 * processes pending requests, including those registered during synchronization.
 *
 * Uses the caller's coroutine context without managing its own scope.
 * If the caller is cancelled, unfinished requests remain pending and can
 * be processed by the next active caller acquiring the mutex.
 */
@SingleIn(AppScope::class)
@Inject
internal class SyncCoordinator {

    private val executionMutex = Mutex()

    @OptIn(ExperimentalAtomicApi::class)
    private var latestRequestId = AtomicLong(0L)
    private var lastCompletedRequestId = 0L

    /**
     * Executes [syncAction] while ensuring only one execution runs at a time.
     *
     * Concurrent requests are conflated into a single additional pass.
     * If [syncAction] returns [SyncResult.NeedsResync], another pass is scheduled,
     * unless a concurrent request has already scheduled one.
     *
     * Execution runs in the caller's coroutine context and respects cancellation.
     * If the active execution fails or is canceled, the exception is propagated
     * and pending work may be picked up by a subsequent caller.
     *
     * @param syncAction The synchronization operation to execute.
     */
    @OptIn(ExperimentalAtomicApi::class)
    suspend fun runConflated(syncAction: suspend () -> SyncResult) {
        val _ = latestRequestId.incrementAndFetch()

        executionMutex.withLock {
            runPendingRequests(syncAction)
        }
    }

    /**
     * Runs synchronization only if no synchronization is currently running.
     *
     * If the execution mutex is already held, the request is skipped without
     * scheduling an additional synchronization pass.
     *
     * Once the mutex is acquired, the caller processes all pending requests,
     * including regular requests registered during synchronization.
     *
     * If the caller is cancelled, unfinished requests remain pending and
     * can be processed by the next active caller acquiring the mutex.
     */
    @OptIn(ExperimentalAtomicApi::class)
    suspend fun runIfIdle(syncAction: suspend () -> SyncResult): SyncOutcome {
        currentCoroutineContext().ensureActive()

        if (!executionMutex.tryLock()) {
            return SyncOutcome.SkippedAlreadyRunning
        }

        try {
            currentCoroutineContext().ensureActive()

            val _ = latestRequestId.incrementAndFetch()
            runPendingRequests(syncAction)

            return SyncOutcome.Completed
        } finally {
            executionMutex.unlock()
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private suspend fun runPendingRequests(syncAction: suspend () -> SyncResult) {
        while (true) {
            currentCoroutineContext().ensureActive()

            val batchId = latestRequestId.load().takeIf { it > lastCompletedRequestId } ?: break
            val result = syncAction()

            lastCompletedRequestId = batchId

            if (result == SyncResult.NeedsResync) {
                val _ = latestRequestId.compareAndSet(expectedValue = batchId, newValue = batchId + 1)
            }
        }
    }
}
