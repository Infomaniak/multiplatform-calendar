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
package com.infomaniak.multiplatform_core.appenvironment

public sealed class InfomaniakService(public val subdomain: String) {
    public data object Api : InfomaniakService("api")
    public data object Calendar : InfomaniakService("calendar")
    public data object KMeet : InfomaniakService("kmeet")
    public data object Mail : InfomaniakService("mail")
    public data object Sync : InfomaniakService("sync")
}
