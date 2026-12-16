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

import com.infomaniak.multiplatform_calendar.core.data.local.dao.SettingsDao
import com.infomaniak.multiplatform_calendar.core.data.local.entity.DefaultReminderEntity
import com.infomaniak.multiplatform_calendar.core.data.remote.SyncedSettingsRemoteDataSource
import com.infomaniak.multiplatform_calendar.core.data.remote.model.ApiDefaultReminder
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminder
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminderId
import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import com.infomaniak.multiplatform_core.account.utils.InMemoryAccountTokens
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

internal const val MAX_DEFAULT_REMINDERS = 5

@SingleIn(AppScope::class)
@Inject
internal class SyncedSettingsRepository(
    private val settingsDao: SettingsDao,
    private val remoteDataSource: SyncedSettingsRemoteDataSource,
) {

    private val tokenByAccount = InMemoryAccountTokens()
    private val syncMutexes = mutableMapOf<AccountId, Mutex>()
    private val syncMutexesLock = Mutex()

    suspend fun initAccount(accountId: AccountId, accessToken: AccessToken) = tokenByAccount.put(accountId, accessToken)

    suspend fun removeAccount(accountId: AccountId) {
        syncMutex(accountId).withLock {
            tokenByAccount.remove(accountId)
            settingsDao.deleteDefaultReminders(accountId)
        }
    }

    fun observeDefaultReminders(accountId: AccountId): Flow<List<DefaultReminder>> =
        settingsDao.observeDefaultReminders(accountId).map { rows -> rows.mapNotNull(DefaultReminderEntity::toDefaultReminderOrNull) }

    fun validateReminders(reminders: List<DefaultReminder>) {
        require(reminders.size <= MAX_DEFAULT_REMINDERS) { "At most $MAX_DEFAULT_REMINDERS default reminders: ${reminders.size}" }
        reminders.forEach { reminder ->
            require(reminder.action.isSupported()) { "The default reminder action must be display or email: ${reminder.action}" }
            require(reminder.offset >= Duration.ZERO) { "The default reminder offset must not be negative: ${reminder.offset}" }
            require(reminder.offset == reminder.offset.inWholeMinutes.minutes) {
                "The default reminder offset must be whole minutes: ${reminder.offset}"
            }
            require(reminder.offset.inWholeMinutes <= Int.MAX_VALUE) { "The default reminder offset does not fit in Int minutes: ${reminder.offset}" }
        }
    }

    /**
     * False, sending nothing, when [reminders] and the hidden ones exceed [MAX_DEFAULT_REMINDERS]. The cache refresh
     * after the update is best effort: the next sync catches up.
     */
    suspend fun setDefaultReminders(accountId: AccountId, reminders: List<DefaultReminder>): Boolean = syncMutex(accountId).withLock {
        val current = fetchRemindersOf(accountId)
        val hidden = current.filter { !it.isUsable() }
        if (hidden.size + reminders.size > MAX_DEFAULT_REMINDERS) return@withLock false
        val extraByUuid = current.associate { it.uuid to it.extra }
        val updated = reminders.map { it.toApi(extra = it.id?.let { id -> extraByUuid[id.value] }) }
        remoteDataSource.putDefaultReminders(getToken(accountId), hidden.map { it.toApi() } + updated)
        catchFailure { replaceRemindersOf(accountId) }
        true
    }

    suspend fun refresh(accountId: AccountId): Unit = syncMutex(accountId).withLock { replaceRemindersOf(accountId) }

    suspend fun sync(accountIds: Set<AccountId>) {
        val failures = coroutineScope {
            accountIds.ifEmpty { tokenByAccount.getAccountIds() }
                .map { accountId -> async { catchFailure { refresh(accountId) } } }
                .awaitAll()
                .filterNotNull()
        }
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    private suspend fun catchFailure(block: suspend () -> Unit): Exception? = try {
        block()
        null
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        exception
    }

    private suspend fun replaceRemindersOf(accountId: AccountId) {
        settingsDao.replaceDefaultReminders(accountId, fetchRemindersOf(accountId))
    }

    private suspend fun fetchRemindersOf(accountId: AccountId): List<DefaultReminderEntity> {
        return remoteDataSource.getDefaultReminders(getToken(accountId)).mapIndexed { position, api ->
            val uuid = checkNotNull(api.uuid) { "A default reminder from the server has no uuid" }
            DefaultReminderEntity(accountId, uuid, api.minutesBefore, api.type, api.extra, position)
        }
    }

    private suspend fun getToken(accountId: AccountId): AccessToken =
        tokenByAccount.getToken(accountId) ?: error("Token for account $accountId not found, initAccount was not called")

    private suspend fun syncMutex(accountId: AccountId): Mutex = syncMutexesLock.withLock {
        syncMutexes.getOrPut(accountId) { Mutex() }
    }
}

private fun DefaultReminderEntity.isUsable(): Boolean = minutesBefore >= 0 && AlarmAction.fromIcalString(type).isSupported()

private fun AlarmAction.isSupported(): Boolean = this == AlarmAction.Display || this == AlarmAction.Email

private fun DefaultReminderEntity.toApi(): ApiDefaultReminder =
    ApiDefaultReminder(uuid = uuid, minutesBefore = minutesBefore, type = type, extra = extra)

private fun DefaultReminderEntity.toDefaultReminderOrNull(): DefaultReminder? {
    if (!isUsable()) return null
    return DefaultReminder(id = DefaultReminderId(uuid), action = AlarmAction.fromIcalString(type), offset = minutesBefore.minutes)
}

private fun DefaultReminder.toApi(extra: String?): ApiDefaultReminder =
    ApiDefaultReminder(uuid = id?.value, minutesBefore = offset.inWholeMinutes.toInt(), type = action.toIcalString(), extra = extra)
