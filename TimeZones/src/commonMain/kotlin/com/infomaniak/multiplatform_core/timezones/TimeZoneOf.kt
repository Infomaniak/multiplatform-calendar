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
@file:OptIn(ExperimentalAtomicApi::class)

package com.infomaniak.multiplatform_core.timezones

import kotlinx.datetime.TimeZone
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.updateAndFetch

private val timeZonesById = AtomicReference(emptyMap<String, TimeZone>())

/** [TimeZone.of], cached by id: on Apple, kotlinx-datetime re-reads the time-zone database on each call. */
public fun timeZoneOf(id: String): TimeZone {
    timeZonesById.load()[id]?.let { return it }
    val timeZone = TimeZone.of(id)
    return timeZonesById.updateAndFetch { cache -> if (id in cache) cache else cache + (id to timeZone) }.getValue(id)
}
