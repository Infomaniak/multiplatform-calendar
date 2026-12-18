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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SyncCoordinatorTest {

    @Test
    fun runConflated_singleCompletedRequest_runsExactlyOnce() = runTest {
        val coordinator = SyncCoordinator()
        var calls = 0

        coordinator.runConflated {
            calls += 1
            SyncResult.Completed
        }

        assertEquals(1, calls)
    }

    @Test
    fun runConflated_needsResyncWithoutConcurrentRequest_runsOneExtraPass() = runTest {
        val coordinator = SyncCoordinator()
        var calls = 0

        coordinator.runConflated {
            calls += 1
            if (calls == 1) SyncResult.NeedsResync else SyncResult.Completed
        }

        assertEquals(2, calls)
    }

    @Test
    fun runConflated_manyOverlappingRequests_areConflatedIntoSingleAdditionalPass() = runTest {
        val coordinator = SyncCoordinator()
        val totalRequests = 16
        val allCoroutinesStarted = CompletableDeferred<Unit>()
        val firstPassEntered = CompletableDeferred<Unit>()
        var started = 0
        var calls = 0

        val jobs = List(totalRequests) {
            launch {
                started += 1
                if (started == totalRequests) allCoroutinesStarted.complete(Unit)
                coordinator.runConflated {
                    calls += 1
                    if (calls == 1) {
                        firstPassEntered.complete(Unit)
                        allCoroutinesStarted.await()
                        repeat(3) { yield() }
                    }
                    SyncResult.Completed
                }
            }
        }

        firstPassEntered.await()
        jobs.joinAll()

        assertEquals(2, calls)
    }

    @Test
    fun runConflated_overlappingCallers_neverExecuteSyncActionInParallel() = runTest {
        val coordinator = SyncCoordinator()
        val lock = Mutex()
        var active = 0
        var maxActive = 0

        val jobs = List(10) {
            launch {
                coordinator.runConflated {
                    lock.withLock {
                        active += 1
                        if (active > maxActive) maxActive = active
                    }
                    repeat(5) { yield() }
                    lock.withLock {
                        active -= 1
                    }
                    SyncResult.Completed
                }
            }
        }

        jobs.joinAll()

        assertEquals(1, maxActive)
    }

    @Test
    fun runConflated_concurrentRequestAlreadyQueued_needsResyncDoesNotScheduleThirdPass() = runTest {
        val coordinator = SyncCoordinator()
        val firstPassEntered = CompletableDeferred<Unit>()
        val releaseFirstPass = CompletableDeferred<Unit>()
        var calls = 0

        val first = launch {
            coordinator.runConflated {
                calls += 1
                if (calls == 1) {
                    firstPassEntered.complete(Unit)
                    releaseFirstPass.await()
                    SyncResult.NeedsResync
                } else {
                    SyncResult.Completed
                }
            }
        }

        firstPassEntered.await()
        val second = launch {
            coordinator.runConflated { SyncResult.Completed }
        }
        repeat(3) { yield() }
        releaseFirstPass.complete(Unit)

        first.join()
        second.join()

        assertEquals(2, calls)
    }

    @Test
    fun runConflated_failurePropagatesAndPendingWorkIsProcessedByNextCaller() = runTest {
        val coordinator = SyncCoordinator()
        val firstPassEntered = CompletableDeferred<Unit>()
        val releaseFailure = CompletableDeferred<Unit>()
        var firstActionCalls = 0
        var secondActionCalls = 0

        val first = launch {
            assertFailsWith<IllegalStateException> {
                coordinator.runConflated {
                    firstActionCalls += 1
                    if (firstActionCalls == 1) {
                        firstPassEntered.complete(Unit)
                        releaseFailure.await()
                        throw IllegalStateException("boom")
                    }
                    SyncResult.Completed
                }
            }
        }

        firstPassEntered.await()
        val second = launch {
            coordinator.runConflated {
                secondActionCalls += 1
                SyncResult.Completed
            }
        }
        repeat(3) { yield() }
        releaseFailure.complete(Unit)

        first.join()
        second.join()

        assertEquals(1, firstActionCalls)
        assertEquals(1, secondActionCalls)
    }

    @Test
    fun runConflated_cancellationStopsCurrentPassAndNextCallerCanProceed() = runTest {
        val coordinator = SyncCoordinator()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var nextCallCount = 0

        val job = launch {
            coordinator.runConflated {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
                SyncResult.Completed
            }
        }

        started.await()
        job.cancelAndJoin()
        assertTrue(cancelled.isCompleted)

        coordinator.runConflated {
            nextCallCount += 1
            SyncResult.Completed
        }

        assertEquals(1, nextCallCount)
    }

    @Test
    fun runIfIdle_idleCoordinator_runsExactlyOnce() = runTest {
        val coordinator = SyncCoordinator()
        var calls = 0

        val outcome = coordinator.runIfIdle {
            calls += 1
            SyncResult.Completed
        }

        assertEquals(SyncOutcome.Completed, outcome)
        assertEquals(1, calls)
    }

    @Test
    fun runIfIdle_runningSynchronization_skipsImmediately() = runTest {
        val coordinator = SyncCoordinator()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var regularCalls = 0
        var opportunisticCalls = 0

        val regular = launch {
            coordinator.runConflated {
                regularCalls += 1
                started.complete(Unit)
                release.await()
                SyncResult.Completed
            }
        }

        started.await()

        try {
            val outcome = coordinator.runIfIdle {
                opportunisticCalls += 1
                SyncResult.Completed
            }

            assertEquals(SyncOutcome.SkippedAlreadyRunning, outcome)
            assertEquals(0, opportunisticCalls)
            assertEquals(1, regularCalls)
            assertTrue(regular.isActive)
        } finally {
            release.complete(Unit)
        }

        regular.join()

        assertEquals(1, regularCalls)
    }

    @Test
    fun runIfIdle_multipleSkippedRequests_doNotScheduleAdditionalPass() = runTest {
        val coordinator = SyncCoordinator()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0

        val regular = launch {
            coordinator.runConflated {
                calls += 1
                started.complete(Unit)
                release.await()
                SyncResult.Completed
            }
        }

        started.await()

        try {
            repeat(10) {
                val outcome = coordinator.runIfIdle {
                    error("Skipped synchronization must not execute")
                }

                assertEquals(SyncOutcome.SkippedAlreadyRunning, outcome)
            }
        } finally {
            release.complete(Unit)
        }

        regular.join()

        assertEquals(1, calls)
    }

    @Test
    fun runIfIdle_overlappingOpportunisticRequests_areSkipped() = runTest {
        val coordinator = SyncCoordinator()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0

        val first = launch {
            val outcome = coordinator.runIfIdle {
                calls += 1
                started.complete(Unit)
                release.await()
                SyncResult.Completed
            }

            assertEquals(SyncOutcome.Completed, outcome)
        }

        started.await()

        try {
            val outcome = coordinator.runIfIdle {
                error("Concurrent opportunistic request must not execute")
            }

            assertEquals(SyncOutcome.SkippedAlreadyRunning, outcome)
        } finally {
            release.complete(Unit)
        }

        first.join()

        assertEquals(1, calls)
    }

    @Test
    fun runIfIdle_needsResync_runsAdditionalPass() = runTest {
        val coordinator = SyncCoordinator()
        var calls = 0

        val outcome = coordinator.runIfIdle {
            calls += 1

            if (calls == 1) {
                SyncResult.NeedsResync
            } else {
                SyncResult.Completed
            }
        }

        assertEquals(SyncOutcome.Completed, outcome)
        assertEquals(2, calls)
    }

    @Test
    fun runIfIdle_concurrentRegularRequest_runsAdditionalPass() = runTest {
        val coordinator = SyncCoordinator()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var opportunisticCalls = 0
        var regularCalls = 0

        val opportunistic = launch {
            val outcome = coordinator.runIfIdle {
                opportunisticCalls += 1

                if (opportunisticCalls == 1) {
                    started.complete(Unit)
                    release.await()
                }

                SyncResult.Completed
            }

            assertEquals(SyncOutcome.Completed, outcome)
        }

        started.await()

        val regular = launch {
            coordinator.runConflated {
                regularCalls += 1
                SyncResult.Completed
            }
        }

        testScheduler.runCurrent()

        assertTrue(regular.isActive)

        release.complete(Unit)

        opportunistic.join()
        regular.join()

        assertEquals(2, opportunisticCalls)
        assertEquals(0, regularCalls)
    }

    @Test
    fun runIfIdle_failurePropagatesAndReleasesMutex() = runTest {
        val coordinator = SyncCoordinator()

        assertFailsWith<IllegalStateException> {
            coordinator.runIfIdle {
                error("Synchronization failed")
            }
        }

        var calls = 0

        val outcome = coordinator.runIfIdle {
            calls += 1
            SyncResult.Completed
        }

        assertEquals(SyncOutcome.Completed, outcome)
        assertEquals(1, calls)
    }

    @Test
    fun runIfIdle_cancellationReleasesMutex() = runTest {
        val coordinator = SyncCoordinator()
        val started = CompletableDeferred<Unit>()

        val job = launch {
            coordinator.runIfIdle {
                started.complete(Unit)
                awaitCancellation()
            }
        }

        started.await()
        job.cancelAndJoin()

        var calls = 0

        val outcome = coordinator.runIfIdle {
            calls += 1
            SyncResult.Completed
        }

        assertEquals(SyncOutcome.Completed, outcome)
        assertEquals(1, calls)
    }

    @Test
    fun runIfIdle_idleCoordinator_alreadyCancelledCallerDoesNotExecuteOrRegisterRequest() = runTest {
        val coordinator = SyncCoordinator()
        val cancellation = CompletableDeferred<Throwable>()
        var calls = 0

        val cancelled = launch {
            currentCoroutineContext().cancel()
            try {
                coordinator.runIfIdle {
                    calls += 1
                    SyncResult.Completed
                }
            } catch (exception: CancellationException) {
                cancellation.complete(exception)
            }
        }

        cancelled.join()

        assertIs<CancellationException>(cancellation.await())
        assertEquals(0, calls)

        assertEquals(
            SyncOutcome.Completed,
            coordinator.runIfIdle { SyncResult.Completed },
        )
    }

    @Test
    fun runIfIdle_busyCoordinator_alreadyCancelledCallerPropagatesCancellationWithoutRegisteringRequest() = runTest {
        val coordinator = SyncCoordinator()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancellation = CompletableDeferred<Throwable>()
        var calls = 0

        val regular = launch {
            coordinator.runConflated {
                calls += 1
                started.complete(Unit)
                release.await()
                SyncResult.Completed
            }
        }

        started.await()

        val cancelled = launch {
            currentCoroutineContext().cancel()
            try {
                coordinator.runIfIdle {
                    error("Cancelled synchronization must not execute")
                }
            } catch (exception: CancellationException) {
                cancellation.complete(exception)
            }
        }

        cancelled.join()

        assertIs<CancellationException>(cancellation.await())

        release.complete(Unit)
        regular.join()

        assertEquals(1, calls)
    }
}
