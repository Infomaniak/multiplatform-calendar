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
import com.infomaniak.multiplatform_calendar.core.data.local.getCalendarDatabase
import com.infomaniak.multiplatform_calendar.core.data.local.entity.AccountEntity
import com.infomaniak.multiplatform_calendar.core.data.remote.SyncedSettingsRemoteDataSource
import com.infomaniak.multiplatform_calendar.core.data.remote.model.ApiDefaultReminder
import com.infomaniak.multiplatform_calendar.core.data.remote.model.ApiUserPreferences
import com.infomaniak.multiplatform_calendar.core.data.repository.SyncedSettingsRepository
import com.infomaniak.multiplatform_calendar.core.di.userPreferencesJson
import com.infomaniak.multiplatform_calendar.core.domain.model.event.alarm.AlarmAction
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminder
import com.infomaniak.multiplatform_calendar.core.domain.model.settings.DefaultReminderId
import com.infomaniak.multiplatform_calendar.core.utils.DatabaseProviderFactory
import com.infomaniak.multiplatform_core.account.domain.model.AccessToken
import com.infomaniak.multiplatform_core.account.domain.model.AccountId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SyncedSettingsRepositoryTest : RobolectricTestsBase() {

    private lateinit var database: CalendarDatabase
    private lateinit var repository: SyncedSettingsRepository
    private val requests = mutableListOf<HttpRequestData>()

    @BeforeTest
    fun setUp() {
        database = DatabaseProviderFactory.createTestDatabaseConfig()
            .getCalendarDatabase(driver = DatabaseProviderFactory.driver(), inMemory = true) { null }
    }

    @AfterTest
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun refresh_storesEveryReminderInTheServerOrder() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith {
            respondUser(remindersJson(DISPLAY_15, EMAIL_60, WEBHOOK_120, NEGATIVE_5))
        }

        repository.refresh(ACCOUNT_ID)

        assertEquals(
            listOf(
                Triple("u1", "DISPLAY", 0),
                Triple("u2", "EMAIL", 1),
                Triple("hook", "WEBHOOK", 2),
                Triple("u4", "DISPLAY", 3),
            ),
            database.settingsDao().getDefaultReminders(ACCOUNT_ID).map { Triple(it.uuid, it.type, it.position) },
        )
    }

    @Test
    fun observeDefaultReminders_hidesWebhookAudioAndNegativeReminders() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith {
            respondUser(remindersJson(DISPLAY_15, EMAIL_60, WEBHOOK_120, AUDIO_10, NEGATIVE_5))
        }
        repository.refresh(ACCOUNT_ID)

        assertEquals(
            listOf(
                DefaultReminder(id = DefaultReminderId("u1"), action = AlarmAction.Display, offset = 15.minutes),
                DefaultReminder(id = DefaultReminderId("u2"), action = AlarmAction.Email, offset = 60.minutes),
            ),
            repository.observeDefaultReminders(ACCOUNT_ID).first(),
        )
    }

    @Test
    fun setDefaultReminders_sendsHiddenRemindersBackAndRefreshesTheCache() = runTest {
        seedAccount(ACCOUNT_ID)
        var callCount = 0
        repository = repositoryWith { request ->
            when (request.url.encodedPath) {
                USER_PATH -> respondUser(
                    if (callCount++ == 0) remindersJson(DISPLAY_15, WEBHOOK_120, AUDIO_10)
                    else remindersJson(WEBHOOK_120, AUDIO_10, reminderJson(uuid = "u9", minutes = 30, type = "DISPLAY")),
                )
                else -> respondJson("""{ "result": "success", "data": true }""")
            }
        }
        repository.refresh(ACCOUNT_ID)

        repository.setDefaultReminders(ACCOUNT_ID, listOf(DefaultReminder(id = null, action = AlarmAction.Display, offset = 30.minutes)))

        val putBody = userPreferencesJson.decodeFromString<ApiUserPreferences>(
            (requests.single { it.url.encodedPath == PREFERENCE_PATH }.body as TextContent).text,
        )
        assertEquals(
            listOf(
                ApiDefaultReminder(uuid = "hook", minutesBefore = 120, type = "WEBHOOK", extra = "hook-extra"),
                ApiDefaultReminder(uuid = "audio", minutesBefore = 10, type = "AUDIO", extra = null),
                ApiDefaultReminder(uuid = null, minutesBefore = 30, type = "DISPLAY", extra = null),
            ),
            putBody.defaultReminders,
        )
        assertEquals(
            listOf("hook", "audio", "u9"),
            database.settingsDao().getDefaultReminders(ACCOUNT_ID).map { it.uuid },
        )
    }

    @Test
    fun refresh_keepsTheCacheWhenTheFieldIsMissing() = runTest {
        seedAccount(ACCOUNT_ID)
        var callCount = 0
        repository = repositoryWith {
            respondUser(if (callCount++ == 0) remindersJson(DISPLAY_15) else """{ "result": "success", "data": {} }""")
        }
        repository.refresh(ACCOUNT_ID)

        assertFails { repository.refresh(ACCOUNT_ID) }

        assertEquals(listOf("u1"), cachedUuids())
    }

    @Test
    fun refresh_keepsTheCacheWhenAReminderHasNoUuid() = runTest {
        seedAccount(ACCOUNT_ID)
        var callCount = 0
        repository = repositoryWith {
            respondUser(
                if (callCount++ == 0) remindersJson(DISPLAY_15)
                else remindersJson(EMAIL_60, reminderJson(uuid = null, minutes = 30, type = "DISPLAY")),
            )
        }
        repository.refresh(ACCOUNT_ID)

        assertFailsWith<IllegalStateException> { repository.refresh(ACCOUNT_ID) }

        assertEquals(listOf("u1"), cachedUuids())
    }

    @Test
    fun setDefaultReminders_sendsNothingWhenAReminderHasNoUuid() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { respondUser(remindersJson(reminderJson(uuid = null, minutes = 30, type = "WEBHOOK"))) }

        assertFailsWith<IllegalStateException> { repository.setDefaultReminders(ACCOUNT_ID, emptyList()) }

        assertTrue(requests.none { it.url.encodedPath == PREFERENCE_PATH })
    }

    @Test
    fun setDefaultReminders_keepsTheExtraOfExistingReminders() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { request ->
            when (request.url.encodedPath) {
                USER_PATH -> respondUser(remindersJson(reminderJson(uuid = "u2", minutes = 60, type = "EMAIL", extra = "mail-extra")))
                else -> respondJson("""{ "result": "success", "data": true }""")
            }
        }

        repository.setDefaultReminders(
            ACCOUNT_ID,
            listOf(
                DefaultReminder(id = DefaultReminderId("u2"), action = AlarmAction.Email, offset = 30.minutes),
                DefaultReminder(id = null, action = AlarmAction.Display, offset = 10.minutes),
            ),
        )

        assertEquals(
            listOf(
                ApiDefaultReminder(uuid = "u2", minutesBefore = 30, type = "EMAIL", extra = "mail-extra"),
                ApiDefaultReminder(uuid = null, minutesBefore = 10, type = "DISPLAY", extra = null),
            ),
            sentReminders(),
        )
    }

    @Test
    fun setDefaultReminders_withNoReminderKeepsTheHiddenOnes() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { request ->
            when (request.url.encodedPath) {
                USER_PATH -> respondUser(remindersJson(DISPLAY_15, WEBHOOK_120))
                else -> respondJson("""{ "result": "success", "data": true }""")
            }
        }

        assertTrue(repository.setDefaultReminders(ACCOUNT_ID, emptyList()))

        assertEquals(listOf("hook"), sentReminders().map { it.uuid })
    }

    @Test
    fun setDefaultReminders_succeedsWhenTheRefreshAfterTheUpdateFails() = runTest {
        seedAccount(ACCOUNT_ID)
        var callCount = 0
        repository = repositoryWith { request ->
            when (request.url.encodedPath) {
                USER_PATH -> when (callCount++) {
                    0, 1 -> respondUser(remindersJson(DISPLAY_15))
                    else -> respondJson("""{ "result": "error", "data": null }""", HttpStatusCode.InternalServerError)
                }
                else -> respondJson("""{ "result": "success", "data": true }""")
            }
        }
        repository.refresh(ACCOUNT_ID)

        assertTrue(repository.setDefaultReminders(ACCOUNT_ID, emptyList()))

        assertEquals(listOf("u1"), cachedUuids())
    }

    @Test
    fun setDefaultReminders_keepsTheCacheWhenTheUpdateFails() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { request ->
            when (request.url.encodedPath) {
                USER_PATH -> respondUser(remindersJson(DISPLAY_15))
                else -> respondJson("""{ "result": "error", "data": null }""", HttpStatusCode.UnprocessableEntity)
            }
        }
        repository.refresh(ACCOUNT_ID)

        assertFails { repository.setDefaultReminders(ACCOUNT_ID, emptyList()) }

        assertEquals(listOf("u1"), cachedUuids())
    }

    @Test
    fun validateReminders_rejectsMoreThanFiveReminders() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { respondUser(emptyRemindersJson()) }
        val six = (1..6).map { DefaultReminder(id = null, action = AlarmAction.Display, offset = it.minutes) }

        assertFailsWith<IllegalArgumentException> { repository.validateReminders(six) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun validateReminders_rejectsNegativeOffsets() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { respondUser(emptyRemindersJson()) }

        assertFailsWith<IllegalArgumentException> {
            repository.validateReminders(listOf(DefaultReminder(id = null, action = AlarmAction.Display, offset = -(15.minutes))))
        }
    }

    @Test
    fun validateReminders_rejectsActionsOtherThanDisplayAndEmail() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { respondUser(emptyRemindersJson()) }

        listOf(AlarmAction.Audio, AlarmAction.Unknown("WEBHOOK")).forEach { action ->
            assertFailsWith<IllegalArgumentException> {
                repository.validateReminders(listOf(DefaultReminder(id = null, action = action, offset = 15.minutes)))
            }
        }
    }

    @Test
    fun validateReminders_rejectsOffsetsThatAreNotWholeMinutes() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { respondUser(emptyRemindersJson()) }

        listOf(90.seconds, 60.seconds + 500.milliseconds).forEach { offset ->
            assertFailsWith<IllegalArgumentException> {
                repository.validateReminders(listOf(DefaultReminder(id = null, action = AlarmAction.Display, offset = offset)))
            }
        }
    }

    @Test
    fun validateReminders_rejectsOffsetsBeyondIntMinutes() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { respondUser(emptyRemindersJson()) }

        assertFailsWith<IllegalArgumentException> {
            repository.validateReminders(listOf(DefaultReminder(id = null, action = AlarmAction.Display, offset = Duration.INFINITE)))
        }
    }

    @Test
    fun setDefaultReminders_refusesMoreThanFiveCountingHiddenOnesFromTheServer() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { request ->
            when (request.url.encodedPath) {
                USER_PATH -> respondUser(remindersJson(WEBHOOK_120))
                else -> respondJson("""{ "result": "success", "data": true }""")
            }
        }
        val five = (1..5).map { DefaultReminder(id = null, action = AlarmAction.Display, offset = it.minutes) }

        assertFalse(repository.setDefaultReminders(ACCOUNT_ID, five))
        assertTrue(requests.none { it.url.encodedPath == PREFERENCE_PATH })

        assertTrue(repository.setDefaultReminders(ACCOUNT_ID, five.dropLast(1)))
        assertEquals(1, requests.count { it.url.encodedPath == PREFERENCE_PATH })
    }

    @Test
    fun removeAccount_deletesTheRowsAndTheToken() = runTest {
        seedAccount(ACCOUNT_ID)
        repository = repositoryWith { respondUser(remindersJson(DISPLAY_15)) }
        repository.initAccount(ACCOUNT_ID, AccessToken("token"))
        repository.refresh(ACCOUNT_ID)

        repository.removeAccount(ACCOUNT_ID)

        assertEquals(emptyList(), database.settingsDao().getDefaultReminders(ACCOUNT_ID))
        assertFailsWith<IllegalStateException> { repository.refresh(ACCOUNT_ID) }
    }

    private suspend fun cachedUuids() = database.settingsDao().getDefaultReminders(ACCOUNT_ID).map { it.uuid }

    private fun sentReminders() = userPreferencesJson.decodeFromString<ApiUserPreferences>(
        (requests.single { it.url.encodedPath == PREFERENCE_PATH }.body as TextContent).text,
    ).defaultReminders

    private suspend fun seedAccount(accountId: AccountId) = database.accountDao().insert(AccountEntity(accountId))

    private suspend fun repositoryWith(
        response: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): SyncedSettingsRepository = SyncedSettingsRepository(
        settingsDao = database.settingsDao(),
        remoteDataSource = SyncedSettingsRemoteDataSource(testClient { requests.add(it); response(it) }),
    ).apply { initAccount(ACCOUNT_ID, AccessToken("token")) }

    private fun testClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): HttpClient = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(userPreferencesJson) }
        engine { addHandler(handler) }
    }

    private suspend fun MockRequestHandleScope.respondUser(body: String): HttpResponseData = respondJson(body)

    private suspend fun MockRequestHandleScope.respondJson(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ): HttpResponseData = respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private companion object {
        val ACCOUNT_ID = AccountId(1)
        const val USER_PATH = "/user"
        const val PREFERENCE_PATH = "/user/preference"

        const val DISPLAY_15 = """{ "uuid": "u1", "minutesBefore": 15, "type": "DISPLAY", "extra": null }"""
        const val EMAIL_60 = """{ "uuid": "u2", "minutesBefore": 60, "type": "EMAIL", "extra": null }"""
        const val WEBHOOK_120 = """{ "uuid": "hook", "minutesBefore": 120, "type": "WEBHOOK", "extra": "hook-extra" }"""
        const val AUDIO_10 = """{ "uuid": "audio", "minutesBefore": 10, "type": "AUDIO", "extra": null }"""
        const val NEGATIVE_5 = """{ "uuid": "u4", "minutesBefore": -5, "type": "DISPLAY", "extra": null }"""

        fun reminderJson(uuid: String?, minutes: Int, type: String, extra: String? = null) =
            """{ "uuid": ${uuid.json()}, "minutesBefore": $minutes, "type": "$type", "extra": ${extra.json()} }"""

        private fun String?.json() = this?.let { "\"$it\"" } ?: "null"

        fun remindersJson(vararg reminders: String) =
            """{ "result": "success", "data": { "default_reminders": [${reminders.joinToString()}] } }"""

        fun emptyRemindersJson() = """{ "result": "success", "data": { "default_reminders": [] } }"""
    }
}
