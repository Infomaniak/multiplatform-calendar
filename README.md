# multiplatform-calendar

## Table of Contents

- [Architecture](#architecture)
- [Prerequisites](#prerequisites)
- [Build Commands](#build-commands)
- [Contributing](#contributing)
- [License](#license)

## Architecture

```
multiplatform-calendar/
├── Account/                         # Shared identity types (AccountId, AccessToken)
│   └── build.gradle.kts             # Account module build (publish)
├── CalendarCore/                    # Public KMP library (domain, Room DB, repositories, managers, Apple SDK)
│   ├── src/commonMain/              # Cross-platform: domain, Room DB, repositories, DI graph contracts/mappers
│   ├── src/androidMain/             # Android Room database provider (via Metro DI)
│   ├── src/appleMain/               # CalendarSDK + CalendarSDKProvider (Apple public DI graph)
│   ├── src/commonTest/              # Shared unit tests
│   └── build.gradle.kts             # Public library build (SKIE, Metro, XCFramework)
├── CalendarKmpDav/                  # Internal KMP bridge module (Rust/UniFFI + remote CalDAV layer)
│   ├── src/commonMain/              # RustCaldavBridge, CaldavClientModule, remote models, remote client interface
│   ├── rust/caldav_bridge/          # Rust crate: CalDAV operations via fast-dav-rs + icalendar
│   └── build.gradle.kts             # Bridge module build (UniFFI/Cargo, Metro)
├── CalendarResources/               # Compose Multiplatform strings and translations used by CalendarCore
│   └── src/commonMain/composeResources/  # values/ and values-<lang>/strings.xml
├── CrashReport/                     # CrashReport interface implemented by the host app
│   └── build.gradle.kts             # CrashReport module build (publish)
├── Contacts/                        # Standalone KMP contacts module (server address book + device contacts)
│   ├── src/commonMain/              # ContactsManager, merge/search/sync logic, Room tables and database, Ktor remote source
│   ├── src/androidMain/             # AndroidDeviceContactsProvider (ContactsContract)
│   ├── src/appleMain/               # AppleDeviceContactsProvider (Contacts framework), standalone database opener
│   ├── src/appleTargetMain/         # Added to each Apple target, reaches the Room-generated contacts DAO
│   └── build.gradle.kts             # Contacts module build (Room, Ktor, publish)
├── Meet/                            # Standalone KMP module generating kMeet video-conference room URLs
│   ├── src/commonMain/              # MeetManager
│   └── build.gradle.kts             # Meet module build (publish)
├── BookableResources/               # Standalone KMP module for the Infomaniak bookable meeting rooms
│   ├── src/commonMain/              # BookableResourcesManager, sync, availability, busy periods, Room tables, Ktor remote source
│   └── build.gradle.kts             # BookableResources module build (Room, Ktor, publish)
├── Organisations/                   # Standalone KMP module for the Infomaniak organisations of the account
│   ├── src/commonMain/              # OrganisationsManager, sync, Room table, Ktor remote source
│   └── build.gradle.kts             # Organisations module build (Room, Ktor, publish)
├── Recurrence/                      # Standalone KMP module for RFC 5545 recurrence model/parser/serializer/localization
│   ├── src/commonMain/              # RecurrenceRule model, parser, serializer, formatter and its Compose resources
│   ├── src/commonTest/              # Isolated recurrence parser/formatter tests
│   ├── src/webMain/                 # Shared @JsExport formatting API for JS and Wasm
│   ├── README.md                    # Web API and local JS/Wasm npm packaging instructions
│   └── build.gradle.kts             # Android, Apple, JS and Wasm library targets (publish)
├── AppEnvironment/                  # AppEnvironment: the Infomaniak servers the modules reach
│   └── build.gradle.kts             # AppEnvironment module build (publish)
├── Network/                         # Shared Infomaniak API client (HttpClient factory, ApiResponse)
│   └── build.gradle.kts             # Network module build (publish)
├── TimeZones/                       # timeZoneOf: TimeZone.of cached by id
│   └── build.gradle.kts             # TimeZones module build (publish)
├── build.gradle.kts                 # Root aggregator (no sources)
├── buildRelease                     # Script to build & zip MultiplatformCalendar.xcframework for iOS/macOS release
└── buildRust                        # Script for standalone Rust compilation (optional, Gradle handles it)
```

### Modules

| Module               | Purpose                                                                                       |
|----------------------|-----------------------------------------------------------------------------------------------|
| **Account**          | Shared identity types (`AccountId`, `AccessToken`) and `InMemoryAccountTokens`, used by CalendarCore, Contacts, BookableResources and Organisations |
| **CalendarCore**     | Public API: domain models, Room database, DAOs, repositories, managers, Apple `CalendarSDK`   |
| **CalendarKmpDav**   | Internal bridge: Rust/UniFFI CalDAV bridge, remote CalDAV models/client, `CaldavClientModule` |
| **CalendarResources** | Compose Multiplatform strings and plurals used by CalendarCore localization (color names, kMeet block) |
| **CrashReport**      | `CrashReport` interface the host app provides to report errors, with a Sentry-backed `AndroidCrashReport` |
| **Contacts**         | Standalone contacts module: server address book merged with device contacts, ETag sync        |
| **Meet**             | kMeet room URL generation for events (`X-INFOMANIAK-MEET-ROOM-URL`)                           |
| **BookableResources** | Meeting rooms the account can book (`X-INFOMANIAK-BOOKABLE` uuid): details, availability, bookings |
| **Organisations**    | Infomaniak organisations the account belongs to: id and name                                  |
| **Recurrence**       | Standalone RFC 5545 recurrence model, RRULE parser/serializer, and localized rule formatting for **Android, iOS, macOS, JS and Wasm** |
| **AppEnvironment**   | `AppEnvironment` (`Prod`, `Preprod`, `Custom(domain, hostOverrides)`) and `InfomaniakService`: the Infomaniak servers the modules reach |
| **Network**          | Shared Infomaniak API client: `createHttpClient` (one engine for all clients), `NetworkSettings` (user agent of every client, CalDAV included), `ApiResponse`, `ApiErrorException` |
| **TimeZones**        | `timeZoneOf(id)`: `TimeZone.of` cached by id, as kotlinx-datetime re-reads the time-zone database on each call on Apple |

### Recurrence localization

The standalone `:Recurrence` module owns the recurrence model, parser/serializer and localized RRULE formatting.
It also owns its Compose Multiplatform resources and translations, independently of `CalendarResources`.
It supports **Android, iOS, macOS, JavaScript and WebAssembly (Wasm/JS)**. Both web targets export `formatRRule`
from the shared `webMain` source set and generate ES-module libraries with TypeScript declarations.
See the [Recurrence README](Recurrence/README.md) for the web API and separate local JS/Wasm npm packaging commands.
These web targets belong to `Recurrence`; the full `CalendarCore` SDK remains available for Android and Apple platforms.

`CalendarCore` consumes it and still exposes two suspend extensions for RRULE descriptions:

```kotlin
import com.infomaniak.multiplatform_calendar.core.domain.model.event.toLocalizedRecurrenceString
import com.infomaniak.multiplatform_calendar.recurrence.domain.model.event.recurrenceRule.toLocalizedString

val description: String? = event.toLocalizedRecurrenceString()
val ruleDescription: String = rule.toLocalizedString(start = dtStart, timeZone = startTimeZone)
```

`Event.toLocalizedRecurrenceString()` automatically supplies the DTSTART context required to
describe the event's RRULE. Master events use their own `timing.bounds`, while materialized
occurrences use `recurrenceMasterBounds` so implicit RRULE selectors are always resolved against
the original master's DTSTART rather than the occurrence's start.

Overrides are enriched in the domain model with the master's RRULE and original bounds, so the same
API can describe the recurrence of both generated occurrences and overridden occurrences.

The function returns `null` when there is no RRULE, including RDATE-only events. It describes the
RRULE itself and does not include RDATE/EXDATE exceptions.

`RecurrenceRule.toLocalizedString()` requires DTSTART because omitted weekday, day, or month
selectors may inherit values from it. Its optional time zone converts a UTC UNTIL to the event's
start time zone for display; without one, UTC is used. DATE and floating UNTIL values keep their
own calendar date.

### Color choices

`CalendarManager.getColorChoices(calendarId)` lists the colors to choose from within that calendar, as
`NamedColor(sourceColor, name)` with localized names: first the calendar's own color as the default one, then the
preset colors.

Put strings and translations in `CalendarResources/src/commonMain/composeResources/values*/strings.xml`.
`CalendarCore` depends on this module and aggregates its resources into its Apple framework.
This is distinct from the Android app's `CalendarComponents:Resources` module in the consuming repository.
The submodule's `.github/workflows/translations-validation.yml` checks the Compose resource translations.

### XCFramework

The `MultiplatformCalendar.xcframework` is produced by the **CalendarCore module**. `:CalendarKmpDav` is a plain `implementation` dependency
(not exported): the public Apple API only exposes Core-owned types — e.g. credentials are passed as the Core
`DavCredentials` (mapped to the internal `:CalendarKmpDav` `DavAccount` at the repository boundary). The only `:CalendarKmpDav` symbol
left in the generated header is an **empty** `CaldavClientModule` marker protocol that `CalendarSDK` must conform to for
DI (see the DI note below); no `:CalendarKmpDav` data type is exposed.

`:Account` and `:Contacts` are `api` dependencies of CalendarCore and **are exported**: `AccountId`, `AccessToken`,
`ContactsManager` and its types (`Contact`, …) are part of the public Swift API. `:Account` and `:Contacts` use the
generic `com.infomaniak.multiplatform_core.*` package root, as they are meant to move to a shared KMP core.
`:Meet` and `:BookableResources` are exported the same way (`MeetManager`, `BookableResourcesManager` and their types) but, being
specific to the calendar, use the `com.infomaniak.multiplatform_calendar.meet` and `…bookable_resources` packages.
`:Organisations` is exported too (`OrganisationsManager` and its types), under `com.infomaniak.multiplatform_core.organisations`.
Consumers do not reach the bookable resources and organisations managers, though: CalendarCore exposes calendar-level facades
instead (`CalendarBookableResourcesManager`, `CalendarOrganisationsManager`), which take calendar types (`CalendarId`,
`EventTiming`) and derive the account and the raw values (RRULE, …) themselves.
`:CrashReport` is exported too (`CrashReport`, `CrashReportLevel`, `BreadcrumbType`), under `com.infomaniak.multiplatform_core.crashreport`.

`:Network` is an `implementation` dependency of Contacts, BookableResources and Organisations, an `api` one of CalendarCore and `:CalendarKmpDav` (the Android
app provides `NetworkSettings` to its graph), and is **not** exported. Like `:Account`, it uses the
`com.infomaniak.multiplatform_core.*` package root and has no DI, so it can move to a shared KMP core. Apple consumers pass the
user agent through the Core-owned `NetworkClientSettings` of `CalendarSettings`; the managers' public constructors take a plain `userAgent`.

`:TimeZones` is an `implementation` dependency of CalendarCore and is **not** exported. Resolve time zones by id with
`timeZoneOf` rather than `TimeZone.of`, which re-reads the time-zone database on each call on Apple.

`:AppEnvironment` is an `api` dependency of CalendarCore, Contacts, Meet, BookableResources and Organisations, and is exported
(`AppEnvironment`, `InfomaniakService`). Like `:Account`, it uses the `com.infomaniak.multiplatform_core.*` package root and has no DI.

### App environment

`AppEnvironment` (`Prod`, `Preprod` or `Custom(domain, hostOverrides)`) selects the Infomaniak servers. It is required:
the host app provides it to the graph, which passes it to every manager. Each module reaches its `InfomaniakService` at
`AppEnvironment.hostOf(service)`, by default a subdomain of `AppEnvironment.domain`: `api.` (CalendarCore, Organisations),
`calendar.` (BookableResources), `kmeet.` (Meet), `mail.` (Contacts and their avatars) and `sync.` (CalDAV). `Custom` defaults to the
preprod domain, and its `hostOverrides` send some services elsewhere, e.g. CalDAV to a backend merge request deployment.

CalendarCore's `CalendarDatabase` hosts the tables of every module. Contacts, BookableResources and Organisations only declare their entities and
DAO, public but `@HiddenFromObjC`, behind an interface (`ContactsDatabase`, `BookableResourcesDatabase`, `OrganisationsDatabase`) that `CalendarDatabase` implements.
On Apple, the contacts live in their own database instead (`StandaloneContactsDatabase`, opened at `ContactsSettings.databasePath`).
Room generates `ContactDao_Impl` in Contacts only: `CalendarDatabase` gets it through `hostedContactDao` instead of
declaring `contactDao()` abstract, which would generate a duplicate class and break the Android app's dex merge.

Apple consumers import `MultiplatformCalendar` and access the SDK through:

```swift
import MultiplatformCalendar

let sdk = CalendarSDKProvider.shared.sdk
sdk.accountManager.initAccount(...)
sdk.calendarManager.observeCalendars(...)
```

### Date and time types

`kotlinx-datetime` is an `api` dependency **exported** into the XCFramework, because its types (`LocalDate`,
`LocalDateTime`, `TimeZone`, `YearMonth`, …) cross the public API — `calendarManager.observeDaySlices(start:end:timeZone:multiDayGrouping:)` takes
instants and keys its result by `LocalDate`. Exporting it gives Swift those types under their plain names
(`LocalDate` instead of an opaque `Kotlinx_datetimeLocalDate`), lets SKIE generate its Swift refinements for them,
and above all ships the Foundation converters Apple callers need to build their own values.

Kotlin → Foundation, as instance methods:

```swift
let date: Date = instant.toNSDate()
let comps: DateComponents = localDate.toNSDateComponents()     // also on LocalDateTime and YearMonth
let tz: Foundation.TimeZone = kotlinTimeZone.toNSTimeZone()
```

Foundation → Kotlin, through `ConvertersKt`:

```swift
let kotlinTz: MultiplatformCalendar.TimeZone = ConvertersKt.toKotlinTimeZone(timeZone)
```

Two rough edges are worth knowing about, both coming from upstream rather than from this build:

- **`TimeZone` is ambiguous.** The exported `kotlinx.datetime.TimeZone` collides with `Foundation.TimeZone`, so Swift
  asks for a qualified name on either side (`Foundation.TimeZone`, `MultiplatformCalendar.TimeZone`) wherever both are
  in scope.
- **`Date` → `Instant` has no usable converter.** `ConvertersKt.toKotlinInstant(_:youShallNotPass:)` takes an
  `OverloadMarker`, a marker `kotlinx-datetime` 0.8 carries while `Instant` moves from `kotlinx.datetime` to
  `kotlin.time`, and that type exposes no initialiser to Objective-C. Go through the epoch instead:

  ```swift
  let instant = KotlinInstant.companion.fromEpochMilliseconds(
      epochMilliseconds: Int64(date.timeIntervalSince1970 * 1000))
  ```

### DI (Metro)

- **Android**: `AppGraph` (in the Android app) is the `@DependencyGraph`. Core contributes shared graph accessors
  (`CalendarCoreGraph`) plus `AndroidDatabaseModule` and `DatabaseModule`. The `:CalendarKmpDav` module contributes `CaldavClientModule`.
  The `:Contacts` module is wired by Core (`ContactsModule` + platform `DeviceContactsProvider` bindings); its tables live in
  `CalendarDatabase`. `AppGraph` provides the `AppEnvironment` and the `NetworkSettings`, and calls `configureCaldavClient(networkSettings, …)` at startup. `AccountManager.initAccount` / `removeAccount` also init / remove
  the account in `ContactsManager`, whose own `initAccount` / `removeAccount` are therefore `@HostManagedContactsApi` (an opt-in
  only the embedding module makes) and hidden from Swift. `BookableResourcesManager` and `OrganisationsManager` are not graph bindings: each is created
  and owned by its CalendarCore facade (`CalendarBookableResourcesManager`, `CalendarOrganisationsManager`), so the app cannot
  inject them. Their tables live in `CalendarDatabase`; `AccountManager` initializes / removes the account in them too, and
  `CalendarManager.syncEvents` also syncs the organisations and the bookable resources. `:Meet` is
  wired by Core (`MeetModule`) and has no table nor account.
  `MeetManager.generateRoomUrl` is `@HostManagedMeetApi` and hidden from Swift: consumers go through `CalendarManager.generateMeetRoom`.
- **HTTP clients**: Core's `HttpClientsModule` provides one `HttpClient` per API, each behind the `@HttpClientFor(Api.X)`
  qualifier (`Api` lists the APIs, hidden from Swift), all sending the user agent of the graph's `NetworkSettings`. Each module keeps its client configuration in its public
  `create*HttpClient` factory, hidden from Swift, which `HttpClientsModule` calls. Core builds each module's manager with its client through the module's `create*Manager`
  factory, hidden from Swift; the managers' public constructors still create their own client for standalone use.
- **Apple**: `CalendarSDK` (in `CalendarCore/appleMain`) is the public `@DependencyGraph`. It provides the Apple Room database,
  inherits `CalendarCoreGraph` explicitly to export `accountManager` / `calendarManager` / `contactsManager` / `calendarBookableResourcesManager` / `calendarOrganisationsManager` / `settingsManager`, and inherits
  `:CalendarKmpDav`'s `CaldavClientModule` explicitly to obtain the CalDAV bridge binding. It is accessed via
  `CalendarSDKProvider.shared.sdk(calendar:crashReport:contacts:)`, `calendar` giving the `AppEnvironment`, the `NetworkClientSettings` and `contacts` the
  path of the dedicated contacts database.

### Settings

`SettingsManager` stores the settings of the accounts and their calendars on the device only, in `account_settings` and
`calendar_settings` (one column per setting), apart from the synced `accounts` and `calendars`; an account or a calendar without
a row has the defaults. A calendar can disable each `NotificationTopic` on its own (`calendar_disabled_notification_topics`), so
that a new topic notifies everywhere. On Apple, `observeCalendarNotificationSettingsByIdValue` keys the calendars by URL.

### Default reminders

`SettingsManager.observeDefaultReminders(accountId)` gives the reminders the web settings store for new events
(`GET user?with=default_reminders` on `calendar.<domain>`), cached in `default_reminder` and refreshed on each events sync.
Their id reads as `idValue` on Apple.
`setDefaultReminders` replaces them all on the server (`PUT user/preference`, a full replacement: hidden reminders go
back unchanged, existing ones keep their `extra`) and refreshes the cache, best effort: the next sync catches up. It rejects an action other than display or email, a negative offset, one that is not
whole minutes or beyond `Int` minutes, and more than 5 reminders counting the hidden ones the server has just returned. Reminders the apps cannot use (webhook, audio, negative minutes) are hidden from
the flows but preserved on the server. `observeDefaultAlarms(calendarId)` turns them into the `EventAlarm`s a new event gets
by default, relative to its start and without `id`; the server applies none itself, the app writes the VALARMs.

### Account visibility

`AccountManager.updateAccountVisibility` hides an account on the device (`accounts.isVisible`): its calendars, events, upcoming
alarms and notification settings leave every list, and it is no longer synced. APIs taking an id still read it. Showing it again
does not sync it: the app triggers the sync. `observeAccountsVisibility` follows every account at once
(`observeAccountsVisibilityByIdValue` on Apple).

### Bookable resources

`BookableResourcesManager` reads the bookable resources API on `calendar.<domain>` and keeps only the `meeting_room`
ones. `sync` replaces the local resources of each account (the API sends no ETag); `observeResource(accountId, uuid)` resolves the
`X-INFOMANIAK-BOOKABLE` uuid of an event from the local resources only, staying `null` until `sync` stores it.
`availability` and `isAvailable` always hit the network, and `busyPeriods` does unless it is given no uuid. Booking itself is not an API call: it is the
`X-INFOMANIAK-BOOKABLE` property of the CalDAV event.
`CalendarBookableResourcesManager` exposes them for a `CalendarId`, and checks availability for an `EventTiming`: it serializes
the recurrence rule itself and repeats it in the zone of the event start (the device zone for whole-day and floating events).
RDATE and EXDATE are not checked, the API taking none. Its flows follow the calendar: they emit no resource while it is
missing, for instance once its account is removed.

An event's `location` is a `Location`: a `Place` (the `LOCATION` text) or a `BookableRoom` (that uuid, preferred when both
are set). `observeOccurrence` resolves its `BookableResource` through `observeResource`, emitting it once stored; `getEditData`
reads it once, leaving `resource` `null` when it is not stored.
Editing a room keeps the `LOCATION` text; editing a place drops the room.

### Scheduled absences

An event carrying `X-INFOMANIAK-SCHEDULED-ABSENCE` is an absence: Rust reads it and its `-STATUS-EMOJI`, `-STATUS-TEXT`,
`-AUTO-REPLY-CONTENT` and `-AUTO-DECLINE-INVITATION` properties, stored in `event_absences`, one row per event, deleted
with it. Each kind of special event gets its own table this way, leaving `events` to CalDAV.
`Event.kind` is `EventKind.Absence` with them, `EventSummary.kind` `EventSummaryKind.Absence` with the emoji only, the text
being the title; the emoji is the raw shortcode. Overrides take the kind of their master. Every other event is `Standard`.
An absence cannot be edited through CalDAV, so its `canEdit` is `false`, and the repository refuses to edit, move or split
it with a `CalendarSdkException`, also when a write retried after a 412 finds the event became one. Deleting it is allowed.

### Organisations

`OrganisationsManager` reads `GET /1/accounts?with=custom_brand` on `api.<domain>` and keeps every organisation, whatever its access,
with its `customBrand` domain if it has one (a blank or malformed one is dropped).
`sync` replaces the local organisations of each account; `getOrganisation(accountId, id)` reads them locally only.
`CalendarOrganisationsManager.getOrganisation(calendarId)` gives the organisation of a calendar.

### kMeet

`CalendarManager.generateMeetRoom(calendarId)` gives a new kMeet room on each call, without any network call:
`MeetManager` builds `https://kmeet.<domain>/<room>`, the room named like kMeet's own (`abcd-efgh-ijkl-mnop`, random).
When the calendar's organisation has a `customBrand`, the room is on `kmeet.<customBrand>`, prefixed like kMeet does with
that host, base64 then url encoded (`kmeet.<customBrand>/<prefix>-<room>`). The returned `MeetRoom` goes in `EventEditData.meetRoom`: saving the edit writes the `X-INFOMANIAK-MEET-ROOM-URL` property
of the CalDAV event, and `null` removes it. Like the web, the room also gets a localized block (`CalendarResources`) in
`DESCRIPTION`, between the `/*---…---*/` markers the edit already hides: saving a new room appends its block in place of
the previous room's, and removing the room removes it.
`CalendarManager.meetRoomOf(url)` makes a `MeetRoom` of a URL the user edited, with the same block, without validating it.
`CalendarManager.isValidMeetRoomUrl(calendarId, url)` checks a room URL the user edited, locally: `https` on the main
kMeet host or on `kmeet.<customBrand>` of any organisation of the calendar's account (then with its prefix), a room of
letters, digits and `-`, no query, fragment or trailing slash. Surrounding spaces, the host's case and that of the prefix's `%XX` escapes are ignored.

### Attendee notifications

Creating or editing an event sends `X-Infomaniak-Notify-Attendees` with the `notifyAttendees` parameter of
`CalendarManager.createEvent` / `updateEvent`, telling the server whether to email the attendees about it. Moving an
event to another calendar sends it on the deletion of the original too. Imported events never notify; deletions and
invitation replies always do.

### Invitation replies

`CalendarManager.updateParticipationStatus(target, reply)` answers an invitation with a `ParticipationReply` (`Accepted`,
`Declined`, `Tentative`). Only the user's `PARTSTAT` changes and `SEQUENCE` is left untouched (RFC 6638 §3.2.2.1); the server
then sends the iTIP `REPLY` to the organizer. `AllOccurrences` updates the master and every override listing the user,
`ThisOccurrence` updates the occurrence's override and creates it if needed, and `ThisAndFollowing` is rejected.

### ICS import

`EventContent` is what an iCalendar event says, whether stored or not: `Event` and `ImportableEvent` both implement it.
`CalendarManager.parseIcs(ics, timeZone)` reads an iCalendar file into a `ParsedIcs`: its `ImportableEvent`s, one per
`UID` (a recurring event and its overrides make one), sorted by start, each `alreadyImported` when an event with that
`UID` is stored in any calendar. Each `VCALENDAR` is read on its own, with its properties and `VTIMEZONE`s. Only the
first master of a `UID` is kept; it and the events that can't be read are counted in `skippedCount`, the unreadable ones
also reported to Sentry. An unreadable file throws `CalendarSdkException`; a VEVENT without `UID`, or with an empty one,
gets one. Each event is shown as it will be created: the recurrence properties the app can't read (an unreadable `RRULE`,
`RDATE` or `EXDATE`, and every `RDATE` of `VALUE=PERIOD`) are dropped, the readable ones kept, and its `ORGANIZER` and
`ATTENDEE`s are marked `SCHEDULE-AGENT=CLIENT` so the server sends no invitation. A `TZID` that is neither an IANA,
Mozilla nor Windows name falls back to UTC, reported to Sentry, even when the file defines it in a `VTIMEZONE`.

`CalendarManager.importEvents(events, calendarId)` creates them on the server (`UID` and `VTIMEZONE`s kept, `METHOD`
dropped) at `<calendar>/<percent-encoded UID>.ics` with `If-None-Match: *`, and returns an `ImportResult` per event:
`Imported`, `AlreadyImported` or `Failed`, one failure not stopping the others. An event is `AlreadyImported` when its
`UID` is stored locally or the target calendar already holds it (`412`, or `403`/`409` with `no-uid-conflict`); a copy in
another calendar not synced yet isn't detected. Once created on the server, an event is `Imported` even if storing it
locally fails (reported to Sentry): the next sync brings it. Cancelling `importEvents` loses the results of the events
already created; they come back with the next sync. The `UID` of every event is stored in the indexed `events.uid` column.

### Contacts permissions

`:Contacts` reads the device contacts but never requests the permission itself: until access is granted, only the
server address book is searched.

- **Android**: `READ_CONTACTS` is declared by the module and merged into the app manifest; the app requests it at runtime.
- **Apple**: the app must add `NSContactsUsageDescription` to its `Info.plist` and request access
  (`CNContactStore.requestAccess(for: .contacts)`).

Request it where the suggestions are first needed, e.g. when the user starts typing an attendee. Nothing else is needed
once it is granted: the next search reads the device contacts.

### Database migrations

Each Room database has a migration test in its module's `androidHostTest` (e.g. `CalendarDatabaseMigrationTest`). It
creates the database at every version below the current one, then migrates it to the current version with
`MigrationTestHelper.runMigrationsAndValidate`, which checks the result against the exported schema. The test reads the version constant the `@Database` declares (e.g.
`CALENDAR_DATABASE_VERSION`), so bumping it is enough to cover the new version. The exported `schemas/` are added to the
host test assets, so these tests run in CI.
A migration that needs Rust, like `BackfillAbsencesMigrationSpec` reading `event_raw_ics`, is a `@ProvidedAutoMigrationSpec`
given its function by `getCalendarDatabase`: Rust does not load in the host tests, which give it a fake one.

## Prerequisites

Before you begin, ensure you have met the following requirements:

- You are using a Linux, macOS, or Windows machine.
- You have installed Java Development Kit (JDK) 21 or later.
- You have Android Studio installed.
- **NDK 30.0.14904198 or newer**: required for the 16 KB page size alignment Android 15+ mandates. Nothing to do manually:
  the `ensure-ndk-version` convention plugin reuses any newer installed NDK and otherwise downloads this one through
  `sdkmanager`. See [NDK handling](#ndk-handling).
- You have [Rust](https://rustup.rs/) installed with cross-compilation targets:
  ```bash
  rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android \
                     aarch64-apple-ios aarch64-apple-ios-sim aarch64-apple-darwin
  ```
- You have an active internet connection to download project dependencies.

## Rust CalDAV Bridge

The `CalendarKmpDav/rust/caldav_bridge` crate provides CalDAV operations (discover calendars, CRUD events)
via [fast-dav-rs](https://github.com/Goopil/fast-dav-rs).
iCalendar data is parsed into typed fields using the [icalendar](https://docs.rs/icalendar) crate (see also
*Extra CalDAV properties* below).

The Rust → Kotlin/Swift bridge is handled automatically
by [uniffi-kotlin-multiplatform-bindings](https://github.com/UbiqueInnovation/uniffi-kotlin-multiplatform-bindings)
+ [UniFFI](https://mozilla.github.io/uniffi-rs/) — no manual JNI, cinterop, or JSON serialization needed.

```
Kotlin/Swift  ←──UniFFI bindings──→  Rust lib.rs  →  fast-dav-rs (CalDAV)  →  icalendar (parsing)
```

Rust compilation and binding generation are integrated into the Gradle build via the single `ch.ubique.uniffi.plugin`
plugin. No separate build step is required — just run `./gradlew assembleAndroidMain`.

> ℹ️ The Android ABIs shipped are `arm64-v8a`, `armeabi-v7a` and `x86_64`. The 32-bit `x86` ABI is **not** supported by the
> plugin; it only concerns long-obsolete 32-bit emulators.

### NDK handling

Android 15+ requires shared libraries to be aligned on 16 KB pages, which needs NDK r28 (30.x) or newer.

`com.android.kotlin.multiplatform.library` exposes no `ndkVersion` of its own — AGP 9 removed it from `CommonExtension` —
so the NDK used to cross-compile Rust is the one given to `cargo { ndkVersion = ... }`. That plugin does **not** fail when
the requested version is missing: it silently falls back to the newest installed NDK, so a machine without a 30.x NDK
would build unaligned libraries and still report a successful build.

The `ensure-ndk-version` convention plugin (`build-logic/plugins/.../ndk`) closes that hole:

```kotlin
ensureNdkVersion {
    minimumVersion = "30.0.14904198"
}

cargo {
    ndkVersion = ensureNdkVersion.resolvedVersion
}
```

`minimumVersion` is a **minimum**, not a pin: a newer installed NDK satisfies it and is reused, and only when none
qualifies is the declared version downloaded via `sdkmanager`. Wiring `resolvedVersion` into `cargo` is what makes the
check effective — repeating the version as a literal there would reintroduce the silent fallback.

Run `./gradlew :CalendarKmpDav:ensureNdkVersion` to check or provision the NDK on its own. Automatic installation needs
the *Android SDK Command-line Tools* (*Settings > Android SDK > SDK Tools*); without them the build explains how to
install the NDK manually.

### Async & cancellation

All network exports are `async fn` on the Rust side, exported with
`#[uniffi::export(async_runtime = "tokio")]`. UniFFI generates Kotlin `suspend fun`
bindings that carry `@Throws(CaldavException, CancellationException)`, so cancelling
the calling coroutine drops the Rust future, which drops the underlying reqwest
request.

- **Reads** (`discover`, `getEvents`, `getEventsInRange`, `syncCollection`,
  `getEventsByUrls`) are fully cancellable and safe to cancel at any time.
- **Writes** (`updateCalendar`, `createEvent`, `importEvent`, `updateEvent`, `deleteEvent`) are best-effort cancellable:
  cancelling after the request has been dispatched to the server leaves the outcome
  **undefined** (the server may or may not have applied the change). Callers must
  re-sync to reconcile.
- **Pure-CPU exports** (`patchEventIcs`, `buildEventIcs`, `setParticipationStatus`, `splitIcs`, `prepareImportIcs`) stay synchronous and are
  wrapped in `withContext(Dispatchers.Default)` inside `RustCaldavBridge` so they
  never block the caller's thread.

### Extra CalDAV properties

Calendar discovery issues its own `Depth: 1` PROPFIND on the home-set (`rust/caldav_bridge/src/calendars.rs`) and maps
the `current-user-privilege-set` (RFC 3744) to a `CalendarAccessLevel` (`rust/caldav_bridge/src/props.rs`). When the
server omits that property, the calendar defaults to read-only.

Discovery also reads the principal's `calendar-user-address-set` (RFC 6638) through fast-dav's
`discover_schedule_endpoints` (`rust/caldav_bridge/src/principal.rs`). Only its `mailto:` entries are kept, without their
scheme: they are the user's emails, matched against the attendees of an event. This request is best-effort: when it fails,
discovery goes on without the emails.

### Rust build profiles & binary size

The Rust artifacts are **huge in debug and small in release** — always compare like-for-like:

| Artifact                         | Debug     | Release        |
|----------------------------------|-----------|----------------|
| Android `.so` (per ABI, shipped) | ~66–77 MB | **~3.4–4.9 MB** |
| Apple `.a` (per slice)           | ~140 MB   | **~14 MB**     |

The `.a` static archive is **never shipped**: only the linked, stripped `.so` (Android) or the framework binary (Apple) goes
into the app. The release profile (`lto`, `opt-level = "s"`, `strip`) is configured in
`CalendarKmpDav/rust/caldav_bridge/Cargo.toml`.

> ⚠️ Do **not** set `panic = "abort"`: UniFFI relies on catching Rust panics to convert them into FFI errors; aborting would
> crash the app instead.

**Profile selection:**

The Cargo profile is chosen by a single Gradle property, `releaseBuild`, which applies to every target (Android and
Apple alike). It defaults to `true` in `gradle.properties`, because a debug build weighs ~77 MB per Android ABI and
~140 MB for the Apple static lib, against ~4 MB / ~14 MB in release. When iterating on the crate itself, pass
`-PreleaseBuild=false` for much faster Rust rebuilds and native debug symbols.

```bash
# Fast local Rust rebuilds
./gradlew :CalendarCore:assembleMultiplatformCalendarDebugXCFramework -PreleaseBuild=false
```

#### Stripping

`strip = true` in the Cargo release profile only pays off on **Android**, where the shipped artifact is the `cdylib`
itself: it drops the `.so` symbol table while keeping the dynamic export table, so UniFFI's symbol lookups still resolve
(AAR: 8.0 MB → 6.5 MB). On **Apple** it changes nothing, because the shipped artifact is not the crate's own output —
the `.a` must keep its symbols to be linked into the framework. This is safe for binding generation too: the Ubique
plugin builds a *separate host library* (`buildLibraryForBindings`) that uniffi-bindgen reads, so the per-target
artifacts never need to be introspected.

The Apple framework is **dynamic** (`isStatic` not set), and the Rust `.a` is linked *into* it. Once that link is done
the ~34k local symbols coming from the static archive are dead weight — they inflate `__LINKEDIT` to ~5 MB. `buildRelease`
therefore runs `strip -x` on each XCFramework slice before zipping, which drops the local symbols while preserving the
global ones needed for linking and for dyld at runtime:

| Per slice (iosArm64) | Before      | After      |
|----------------------|-------------|------------|
| Binary               | 19.3 MB     | **15.0 MB** |
| `__LINKEDIT`         | 5.0 MB      | **737 KB**  |
| Symbols              | 58,713      | **6,115**   |

> ℹ️ `strip -S` (drop DWARF) is deliberately **not** used: Kotlin/Native already sequesters the debug info into the
> companion `.dSYM`, so it is a no-op here. The `.dSYM` bundles are kept in the zip and their UUIDs still match the
> stripped binaries, so crashes remain symbolicable.

#### Packaging

`buildRelease` archives with `zip -r --symlinks`. The flag is **required**: a macOS framework bundle exposes its binary
as `Versions/A/<name>` plus two symlinks (`Versions/Current` and the top-level one), and without `--symlinks` `zip`
dereferences them and stores the 14 MB binary three times (zip: 45 MB → 32 MB).

> ⚠️ The zip published by CI is **not** produced by `buildRelease` but by the reusable workflow
> `Infomaniak/.github/.github/workflows/kmp-build-xcframework.yml`, so any packaging change must be mirrored there.

## Build Commands

```bash
# Build the MultiplatformCalendar XCFramework (iOS/macOS) — release Rust (see "Rust build profiles")
./gradlew :CalendarCore:assembleMultiplatformCalendarReleaseXCFramework -PreleaseBuild=true

# Build & zip for iOS release (updates `Package.swift` checksums when the file exists)
./buildRelease <version>

# Build the Android library (single variant AAR)
./gradlew assembleAndroidMain

# Run unit tests
./gradlew :CalendarCore:allTests

# Targeted recurrence tests: Android host (Robolectric), macOS (including real Compose resources), iOS Simulator
./gradlew :CalendarCore:testAndroidHostTest :CalendarCore:macosArm64Test :CalendarCore:iosSimulatorArm64Test

# Clean
./gradlew clean
```

## Contributing

If you see a bug or an enhancement point, feel free to create an issue, so that we can discuss it. Once approved, we or you (
depending on the priority of the bug/improvement) will take care of the issue and apply a merge request. Please, don't do a merge
request before creating an issue.

## License

This project is under GPLv3 license. See the LICENSE file for more details.
