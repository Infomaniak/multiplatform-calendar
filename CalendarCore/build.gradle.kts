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

import co.touchlab.skie.configuration.DefaultArgumentInterop
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFrameworkConfig

plugins {
    alias(kmpCalendar.plugins.android.kmp.library)
    alias(kmpCalendar.plugins.androidx.room)
    alias(kmpCalendar.plugins.compose.compiler)
    alias(kmpCalendar.plugins.compose.multiplatform)
    alias(kmpCalendar.plugins.kotlin.multiplatform)
    alias(kmpCalendar.plugins.kotlin.serialization)
    alias(kmpCalendar.plugins.ksp)
    alias(kmpCalendar.plugins.metro)
    alias(kmpCalendar.plugins.skie)
    alias(kmpCalendar.plugins.publish)
}

kotlin {
    android {
        namespace = "com.infomaniak.multiplatform_calendar.core"
        compileSdk = property("kmp.compileSdk").toString().toInt()
        minSdk = property("kmp.minSdk").toString().toInt()
        androidResources.enable = true

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }

        // Migration tests read the exported Room schemas as host test assets.
        withHostTest {
            isIncludeAndroidResources = true
        }
    }

    val xcFrameworkName = "MultiplatformCalendar"
    val xcf = project.XCFramework(xcFrameworkName)
    iosArm64 { configXCFramework(xcf, xcFrameworkName) }
    iosSimulatorArm64 { configXCFramework(xcf, xcFrameworkName) }
    macosArm64 { configXCFramework(xcf, xcFrameworkName) }

    sourceSets {
        commonMain.dependencies {
            api(project(":Account"))
            api(project(":AppEnvironment"))
            api(project(":CalendarKmpDav"))
            api(project(":Contacts"))
            api(project(":CrashReport"))
            api(project(":Meet"))
            api(project(":BookableResources"))
            api(project(":Network"))
            api(project(":Organisations"))
            api(project(":Recurrence"))
            implementation(project(":CalendarResources"))
            implementation(project(":TimeZones"))
            implementation(kmpCalendar.androidx.room.runtime)
            implementation(kmpCalendar.androidx.sqlite.bundled)
            implementation(kmpCalendar.kotlinx.serialization)
            api(kmpCalendar.kotlinx.datetime)
            implementation(kmpCalendar.bundles.ktor)

            implementation(kmpCalendar.material.kolor)
        }

        androidMain.dependencies {
            implementation(kmpCalendar.kotlinx.coroutines.android)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(kmpCalendar.kotlinx.coroutines.test)
            implementation(kmpCalendar.ktor.client.mock)
        }

        getByName("androidHostTest").dependencies {
            implementation(kmpCalendar.android.test)
            implementation(kmpCalendar.robolectric)
            implementation(kmpCalendar.androidx.room.testing)
        }

        listOf("iosArm64", "iosSimulatorArm64", "macosArm64").forEach { target ->
            getByName("${target}Main") {
                kotlin.srcDir(layout.buildDirectory.dir("generated/ksp/$target/${target}Main/kotlin"))
            }
        }
    }

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
        freeCompilerArgs.add("-Xreturn-value-checker=full")
    }

    explicitApi()
}

// CalendarCore produces the public XCFramework. Applying the Compose resources plugin here lets
// the final framework aggregate resources coming from the CalendarResources project dependency.
compose.resources {
    generateResClass = always
}

androidComponents {
    onVariants { variant ->
        variant.hostTests.values.forEach { it.sources.assets?.addStaticSourceDirectory("$projectDir/schemas") }
    }
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

skie {
    features {
        group {
            DefaultArgumentInterop.Enabled(true)
            DefaultArgumentInterop.MaximumDefaultArgumentCount(7)
        }
    }
    build {
        produceDistributableFramework()
    }
}

dependencies {
    add("kspAndroid", kmpCalendar.androidx.room.compiler)
    add("kspIosSimulatorArm64", kmpCalendar.androidx.room.compiler)
    add("kspIosArm64", kmpCalendar.androidx.room.compiler)
    add("kspMacosArm64", kmpCalendar.androidx.room.compiler)
}

listOf("IosArm64", "IosSimulatorArm64", "MacosArm64").forEach { target ->
    tasks.named("compileKotlin$target") {
        dependsOn("kspKotlin$target")
    }
}

fun KotlinNativeTarget.configXCFramework(xcf: XCFrameworkConfig, xcFrameworkName: String) {
    binaries.framework {
        baseName = xcFrameworkName
        binaryOption("bundleId", "com.infomaniak.multiplatform-calendar.${xcFrameworkName}")
        xcf.add(this)
        linkerOpts.add("-lsqlite3")
        // Date and time types cross the framework boundary, so Swift needs the declarations that
        // come with them, down to the NSDate conversions it builds its own values from.
        export(kmpCalendar.kotlinx.datetime)
        // ContactsManager and its types are part of the public Swift API (CalendarCoreGraph accessor).
        export(project(":Contacts"))
        export(project(":Meet"))
        // BookableResourcesManager and its types are part of the public Swift API (CalendarCoreGraph accessor).
        export(project(":BookableResources"))
        // OrganisationsManager and its types are part of the public Swift API (CalendarCoreGraph accessor).
        export(project(":Organisations"))
        // AccountId and AccessToken are shared by the calendar, contacts, meet and meeting rooms public APIs.
        export(project(":Account"))
        export(project(":CrashReport"))
        export(project(":AppEnvironment"))
        export(project(":Recurrence"))
    }
}
