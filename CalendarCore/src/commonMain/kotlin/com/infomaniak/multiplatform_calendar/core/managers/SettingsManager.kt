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
import com.infomaniak.multiplatform_calendar.core.data.repository.AccountRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.CalendarRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.LocalSettingsRepository
import com.infomaniak.multiplatform_calendar.core.data.repository.MAX_DEFAULT_REMINDERS
import com.infomaniak.multiplatform_calendar.core.data.repository.SyncedSettingsRepository
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.CalendarId
import com.infomaniak.multiplatform_calendar.core.domain.model.calendar.toLog
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmTrigger
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.EventAlarm
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.TriggerRelation
import com.infomaniak.multiplatform_calendar.core.domain.model.exceptions.CalendarSdkException
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.CalendarNotificationSettings
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminder
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.NotificationTopic
import com.infomaniak.multiplatform_calendar.core.managers.utils.SdkCaller
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Settings of the accounts and their calendars, stored on the device only.
 * [CalendarManager.observeUpcomingAlarms] already leaves out the reminders turned off here.
 */
@SingleIn(AppScope::class)
@Inject
public class SettingsManager internal constructor(
    private val accountRepository: AccountRepository,
    private val calendarRepository: CalendarRepository,
    private val syncedSettingsRepository: SyncedSettingsRepository,
    private val localSettingsRepository: LocalSettingsRepository,
    private val sdkCaller: SdkCaller,
) {

    /** `true` by default, and while the account is unknown. */
    public fun observeAccountNotificationsEnabled(accountId: AccountId): Flow<Boolean> {
        return sdkCaller.flow(operation = "observe account notifications enabled", accountId.toLog()) {
            localSettingsRepository.observeAccountNotificationsEnabled(accountId)
        }
    }

    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun setAccountNotificationsEnabled(accountId: AccountId, enabled: Boolean): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "set account notifications enabled", accountId.toLog(), "enabled" to "$enabled") {
            localSettingsRepository.setAccountNotificationsEnabled(accountId, enabled)
        }
    }

    /** Every calendar of the current accounts, including those left to the defaults. */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun observeCalendarNotificationSettings(): Flow<Map<CalendarId, CalendarNotificationSettings>> {
        return sdkCaller.flow(operation = "observe calendar notification settings") {
            accountRepository.withoutHiddenAccounts(accountRepository.currentAccountIdsFlow).flatMapLatest { accountIds ->
                if (accountIds.isEmpty()) {
                    flowOf(emptyMap())
                } else {
                    localSettingsRepository.observeCalendarNotificationSettings(accountIds)
                }
            }
        }
    }

    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun setCalendarNotificationsEnabled(calendarId: CalendarId, enabled: Boolean): Unit = withContext(Dispatchers.Default) {
        sdkCaller(operation = "set calendar notifications enabled", calendarId.toLog(), "enabled" to "$enabled") {
            localSettingsRepository.setCalendarNotificationsEnabled(calendarId, enabled)
        }
    }

    @Throws(CancellationException::class, CalendarSdkException::class)
    public suspend fun setCalendarNotificationTopicEnabled(
        calendarId: CalendarId,
        topic: NotificationTopic,
        enabled: Boolean,
    ): Unit = withContext(Dispatchers.Default) {
        sdkCaller(
            operation = "set calendar notification topic enabled",
            calendarId.toLog(),
            "topic" to "$topic",
            "enabled" to "$enabled",
        ) {
            localSettingsRepository.setCalendarNotificationTopicEnabled(calendarId, topic, enabled)
        }
    }

    /** With [isAllDay], the reminders of all-day events, stored on the device only and without [DefaultReminder.id]. */
    public fun observeDefaultReminders(accountId: AccountId, isAllDay: Boolean): Flow<List<DefaultReminder>> {
        return sdkCaller.flow(operation = "observe default reminders", accountId.toLog(), "isAllDay" to "$isAllDay") {
            observeRemindersOf(accountId, isAllDay)
        }
    }

    /**
     * @throws IllegalArgumentException on an action other than display or email, an offset not whole minutes or beyond
     * `Int` minutes, or more than 5 reminders, counting those hidden from [observeDefaultReminders]. Also on a negative
     * offset or, with [isAllDay], on an offset of a day or more after the start or a [DefaultReminder.id].
     */
    @Throws(CancellationException::class, IllegalArgumentException::class, CalendarSdkException::class)
    public suspend fun setDefaultReminders(accountId: AccountId, reminders: List<DefaultReminder>, isAllDay: Boolean): Unit =
        withContext(Dispatchers.Default) {
            if (isAllDay) {
                localSettingsRepository.validateAllDayReminders(reminders)
                sdkCaller(operation = "set all-day default reminders", accountId.toLog()) {
                    localSettingsRepository.setAllDayDefaultReminders(accountId, reminders)
                }
            } else {
                syncedSettingsRepository.validateReminders(reminders)
                val isWithinLimit = sdkCaller(operation = "set default reminders", accountId.toLog()) {
                    syncedSettingsRepository.setDefaultReminders(accountId, reminders)
                }
                require(isWithinLimit) {
                    "At most $MAX_DEFAULT_REMINDERS default reminders, counting those hidden from observeDefaultReminders"
                }
            }
        }

    /** Without [EventAlarm.id]: they are not alarms of an event yet. */
    @OptIn(ExperimentalCoroutinesApi::class)
    public fun observeDefaultAlarms(calendarId: CalendarId, isAllDay: Boolean): Flow<List<EventAlarm>> {
        return sdkCaller.flow(operation = "observe default alarms", calendarId.toLog(), "isAllDay" to "$isAllDay") {
            calendarRepository.observeCalendar(calendarId)
                .map { it?.accountId }
                .distinctUntilChanged()
                .flatMapLatest { accountId ->
                    accountId
                        ?.let { observeRemindersOf(it, isAllDay) }
                        ?.map { reminders -> reminders.map(::toEventAlarm) }
                        ?: flowOf(emptyList())
                }
        }
    }

    private fun observeRemindersOf(accountId: AccountId, isAllDay: Boolean): Flow<List<DefaultReminder>> = if (isAllDay) {
        localSettingsRepository.observeAllDayDefaultReminders(accountId)
    } else {
        syncedSettingsRepository.observeDefaultReminders(accountId)
    }

    private fun toEventAlarm(reminder: DefaultReminder): EventAlarm = EventAlarm(
        action = reminder.action,
        trigger = AlarmTrigger.Relative(offset = -reminder.offset, relatedTo = TriggerRelation.Start),
    )
}
