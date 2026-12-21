// caldav_bridge – Thin UniFFI wrapper around fast-dav-rs for KMP.
//
// Crate layout (flat — one module per file):
// - error      → CaldavError + err helper
// - client     → internal CalDAV client builder (auth, response checks)
// - models     → UniFFI records (Kotlin data classes)
// - props      → calendar collection privileges via PROPFIND
// - calendars  → calendar discovery
// - events     → event fetch/create/update/delete + iCalendar parsing
// - import     → splitting an imported iCalendar file into one resource per event
// - import_write → preparing and creating an imported event
// - scheduled_absence → Infomaniak scheduled absences carried by an event
//
// Async & cancellation
// --------------------
// All network exports are `async fn` annotated with
// `#[uniffi::export(async_runtime = "tokio")]`. UniFFI generates Kotlin
// `suspend fun` bindings and drives the async work on its own Tokio runtime;
// cancelling the calling coroutine drops the Rust future, which drops the
// underlying reqwest request. Reads (discover/fetch/query/sync) are fully
// cancellable. Writes (update-calendar/create-event/import-event/update-event/delete-event)
// are best-effort: cancellation after the request is dispatched leaves the
// server-side outcome undefined, and callers must re-sync to reconcile.
//
// Pure-CPU exports (`patch_event_ics`, `build_event_ics`, `set_participation_status`, `split_ics`, `prepare_import_ics`,
// `parse_scheduled_absence`) stay synchronous.

uniffi::setup_scaffolding!();

mod alarms;
mod attendees;
mod client;
mod config;
mod error;
mod ical_components;
mod models;
mod participation;
mod principal;
mod props;
mod scheduled_absence;

mod calendars;
mod events;
mod import;
mod import_write;

#[cfg(test)]
mod alarms_tests;
#[cfg(test)]
mod attendees_tests;
#[cfg(test)]
mod bookable_tests;
#[cfg(test)]
mod classification_tests;
#[cfg(test)]
mod event_requests_tests;
#[cfg(test)]
mod events_tests;
#[cfg(test)]
mod import_tests;
#[cfg(test)]
mod import_write_tests;
#[cfg(test)]
mod meet_room_tests;
#[cfg(test)]
mod notify_attendees_tests;
#[cfg(test)]
mod participation_tests;
#[cfg(test)]
mod principal_tests;
#[cfg(test)]
mod scheduled_absence_tests;
#[cfg(test)]
mod calendars_tests;
#[cfg(test)]
mod uid_tests;

