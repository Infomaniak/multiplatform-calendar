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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalAtomicApi::class)
class SyncCoordinatorConcurrencyTest {

    @Test
    fun runConflated_concurrentRequests_areConflated() =
        runTest(timeout = 30.seconds) {
            repeat(50) {
                coroutineScope {
                    val coordinator = SyncCoordinator()
                    val callerCount = 16

                    val firstPassEntered = CompletableDeferred<Unit>()
                    val releaseFirstPass = CompletableDeferred<Unit>()
                    val startCallers = CompletableDeferred<Unit>()
                    val allCallersQueued = CompletableDeferred<Unit>()

                    val queued = AtomicInt(0)
                    val calls = AtomicInt(0)
                    val active = AtomicInt(0)
                    val parallelExecution = AtomicBoolean(false)

                    val syncAction: suspend () -> SyncResult = {
                        if (active.incrementAndFetch() != 1) {
                            parallelExecution.store(true)
                        }

                        try {
                            if (calls.incrementAndFetch() == 1) {
                                firstPassEntered.complete(Unit)
                                releaseFirstPass.await()
                                SyncResult.NeedsResync
                            } else {
                                SyncResult.Completed
                            }
                        } finally {
                            active.decrementAndFetch()
                        }
                    }

                    val first = launch(Dispatchers.Default) {
                        coordinator.runConflated(syncAction)
                    }

                    firstPassEntered.await()

                    val callers = List(callerCount) {
                        launch(Dispatchers.Default) {
                            startCallers.await()

                            val request = launch(start = CoroutineStart.UNDISPATCHED) {
                                coordinator.runConflated(syncAction)
                            }

                            if (queued.incrementAndFetch() == callerCount) {
                                allCallersQueued.complete(Unit)
                            }

                            request.join()
                        }
                    }

                    try {
                        startCallers.complete(Unit)
                        allCallersQueued.await()
                    } finally {
                        releaseFirstPass.complete(Unit)
                    }

                    callers.joinAll()
                    first.join()

                    assertFalse(parallelExecution.load(), "Sync actions ran simultaneously")
                    assertEquals(2, calls.load(), "Requests must share one follow-up pass")
                }
            }
        }

    @Test
    fun runIfIdle_overlappingRegularSynchronization_skipsEveryOpportunisticRequest() =
        runTest(timeout = 30.seconds) {
            val coordinator = SyncCoordinator()
            val callerCount = 16
            val firstPassEntered = CompletableDeferred<Unit>()
            val releaseFirstPass = CompletableDeferred<Unit>()
            val attemptedRequests = AtomicInt(0)
            val skippedRequests = AtomicInt(0)
            val calls = AtomicInt(0)

            val regular = launch(Dispatchers.Default) {
                coordinator.runConflated {
                    calls.incrementAndFetch()
                    firstPassEntered.complete(Unit)
                    releaseFirstPass.await()
                    SyncResult.Completed
                }
            }

            firstPassEntered.await()

            val opportunistic = List(callerCount) {
                launch(Dispatchers.Default) {
                    val request = launch(start = CoroutineStart.UNDISPATCHED) {
                        val outcome = coordinator.runIfIdle {
                            error("A blocked coordinator must skip opportunistic synchronization")
                        }
                        if (outcome == SyncOutcome.SkippedAlreadyRunning) skippedRequests.incrementAndFetch()
                    }

                    attemptedRequests.incrementAndFetch()
                    request.join()
                }
            }

            opportunistic.joinAll()

            assertEquals(callerCount, attemptedRequests.load())
            assertEquals(callerCount, skippedRequests.load())
            assertEquals(1, calls.load())
            assertTrue(regular.isActive)

            releaseFirstPass.complete(Unit)
            regular.join()

            assertEquals(1, calls.load(), "Skipped requests must not schedule another pass")
        }

    @Test
    fun runIfIdle_concurrentOpportunisticRequests_executeOnlyOneAction() =
        runTest(timeout = 30.seconds) {
            repeat(50) {
                coroutineScope {
                    val coordinator = SyncCoordinator()
                    val callerCount = 16
                    val actionEntered = CompletableDeferred<Unit>()
                    val releaseAction = CompletableDeferred<Unit>()
                    val startCallers = CompletableDeferred<Unit>()
                    val allCallersStarted = CompletableDeferred<Unit>()
                    val started = AtomicInt(0)
                    val calls = AtomicInt(0)
                    val completed = AtomicInt(0)
                    val skipped = AtomicInt(0)

                    val callers = List(callerCount) {
                        launch(Dispatchers.Default) {
                            startCallers.await()

                            val request = launch(start = CoroutineStart.UNDISPATCHED) {
                                val outcome = coordinator.runIfIdle {
                                    calls.incrementAndFetch()
                                    actionEntered.complete(Unit)
                                    releaseAction.await()
                                    SyncResult.Completed
                                }

                                when (outcome) {
                                    SyncOutcome.Completed -> completed.incrementAndFetch()
                                    SyncOutcome.SkippedAlreadyRunning -> skipped.incrementAndFetch()
                                }
                            }

                            if (started.incrementAndFetch() == callerCount) {
                                allCallersStarted.complete(Unit)
                            }
                            request.join()
                        }
                    }

                    startCallers.complete(Unit)
                    actionEntered.await()
                    allCallersStarted.await()

                    assertEquals(1, calls.load())

                    releaseAction.complete(Unit)
                    callers.joinAll()

                    assertEquals(1, completed.load())
                    assertEquals(callerCount - 1, skipped.load())
                    assertEquals(1, calls.load())
                }
            }
        }

    @Test
    fun runIfIdle_regularAndOpportunisticActions_neverRunInParallel() =
        runTest(timeout = 30.seconds) {
            val coordinator = SyncCoordinator()
            val opportunisticStarted = CompletableDeferred<Unit>()
            val releaseOpportunistic = CompletableDeferred<Unit>()
            val active = AtomicInt(0)
            val parallelExecution = AtomicBoolean(false)
            val opportunisticCalls = AtomicInt(0)
            val regularCalls = AtomicInt(0)

            val opportunistic = launch(Dispatchers.Default) {
                val outcome = coordinator.runIfIdle {
                    if (active.incrementAndFetch() != 1) parallelExecution.store(true)

                    try {
                        opportunisticCalls.incrementAndFetch()
                        opportunisticStarted.complete(Unit)
                        releaseOpportunistic.await()
                        SyncResult.Completed
                    } finally {
                        active.decrementAndFetch()
                    }
                }
                assertEquals(SyncOutcome.Completed, outcome)
            }

            opportunisticStarted.await()

            val regular = launch(
                context = Dispatchers.Default,
                start = CoroutineStart.UNDISPATCHED,
            ) {
                coordinator.runConflated {
                    if (active.incrementAndFetch() != 1) parallelExecution.store(true)
                    try {
                        regularCalls.incrementAndFetch()
                        SyncResult.Completed
                    } finally {
                        active.decrementAndFetch()
                    }
                }
            }

            assertTrue(regular.isActive)

            releaseOpportunistic.complete(Unit)
            opportunistic.join()
            regular.join()

            assertEquals(2, opportunisticCalls.load())
            assertEquals(0, regularCalls.load())
            assertFalse(parallelExecution.load(), "Sync actions ran simultaneously")
        }

    @Test
    fun runIfIdle_cancelledDuringRequestedAdditionalPass_leavesPendingWorkForRegularCaller() =
        runTest(timeout = 30.seconds) {
            val coordinator = SyncCoordinator()
            val firstPassStarted = CompletableDeferred<Unit>()
            val releaseFirstPass = CompletableDeferred<Unit>()
            val additionalPassStarted = CompletableDeferred<Unit>()
            val regularCallerCompleted = CompletableDeferred<Unit>()
            val opportunisticCalls = AtomicInt(0)
            val regularCalls = AtomicInt(0)

            val opportunistic = launch(Dispatchers.Default) {
                coordinator.runIfIdle {
                    if (opportunisticCalls.incrementAndFetch() == 1) {
                        firstPassStarted.complete(Unit)
                        releaseFirstPass.await()
                    } else {
                        additionalPassStarted.complete(Unit)
                        awaitCancellation()
                    }
                    SyncResult.Completed
                }
            }

            firstPassStarted.await()

            val regular = launch(
                context = Dispatchers.Default,
                start = CoroutineStart.UNDISPATCHED,
            ) {
                coordinator.runConflated {
                    regularCalls.incrementAndFetch()
                    SyncResult.Completed
                }
                regularCallerCompleted.complete(Unit)
            }

            assertTrue(regular.isActive)

            releaseFirstPass.complete(Unit)
            additionalPassStarted.await()
            opportunistic.cancelAndJoin()
            regular.join()

            assertTrue(regularCallerCompleted.isCompleted)
            assertEquals(2, opportunisticCalls.load())
            assertEquals(1, regularCalls.load())
        }
}
