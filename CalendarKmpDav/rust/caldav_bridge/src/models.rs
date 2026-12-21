//! UniFFI records exposed to Kotlin as data classes.

/// CalDAV credentials passed across the FFI boundary.
#[derive(uniffi::Record)]
pub struct DavAccount {
    pub base_url: String,
    pub username: String,
    pub password: String,
}

/// Access level the current user holds on a calendar collection.
///
/// Derived solely from the CalDAV `current-user-privilege-set` (RFC 3744).
#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum CalendarAccessLevel {
    /// No privilege granted on the collection.
    None,
    /// Read-only access (`DAV:read`).
    Read,
    /// Read and write access (`DAV:write` / write-content / bind / unbind).
    ReadWrite,
    /// Full control: holds `DAV:all` or `DAV:write-acl`.
    Owner,
}

/// What discovery finds for an account: the user's own emails and their calendars.
#[derive(uniffi::Record)]
pub struct DiscoveryEntry {
    /// Emails of the user, from the `mailto:` entries of `calendar-user-address-set` (RFC 6638);
    /// `None` when they could not be read.
    pub user_emails: Option<Vec<String>>,
    pub calendars: Vec<CalendarEntry>,
}

/// Calendar collection record returned by discovery.
#[derive(uniffi::Record)]
pub struct CalendarEntry {
    pub url: String,
    pub display_name: String,
    pub color: Option<String>,
    pub description: Option<String>,
    pub ctag: Option<String>,
    pub access_level: CalendarAccessLevel,
    pub account_id: Option<i64>,
    pub calendar_type: String,
    pub default_calendar: bool,
}

/// An imported iCalendar file split into one event per resource to create.
#[derive(uniffi::Record)]
pub struct IcsSplit {
    pub events: Vec<EventEntry>,
    /// VEVENTs dropped because a master with the same `UID` came first.
    pub skipped_duplicate_count: u32,
    /// VEVENTs whose resource could not be read back.
    pub unreadable_count: u32,
}

/// The recurrence properties to drop from an imported event, each unreadable by the app.
#[derive(uniffi::Record)]
pub struct ImportCleanup {
    pub drops_rrule: bool,
    pub drops_rdates: bool,
    pub drops_exdates: bool,
}

/// Outcome of creating an imported event at the URL its `UID` gives it.
#[derive(uniffi::Enum)]
pub enum ImportedEvent {
    Created { href: String, etag: String, event: EventEntry },
    /// The calendar already holds a resource at that URL or with that `UID`.
    AlreadyExists,
}

/// Event resource with parsed iCalendar fields.
#[derive(uniffi::Record)]
pub struct EventEntry {
    pub url: String,
    pub etag: String,
    pub ics_data: String,
    pub uid: String,
    pub rrule: Option<String>,
    pub rdates: Vec<IcalDateValueEntry>,
    pub exdates: Vec<IcalDateValueEntry>,
    pub content: EventContentEntry,
    /// Sibling `VEVENT`s carrying a `RECURRENCE-ID` (RFC 5545 §3.8.4.4).
    pub overrides: Vec<EventOverrideEntry>,
    pub scheduled_absence: Option<ScheduledAbsenceEntry>,
}

/// An Infomaniak scheduled absence, read from the master `VEVENT`'s `X-INFOMANIAK-SCHEDULED-ABSENCE*` properties.
#[derive(uniffi::Record, Debug, PartialEq, Eq)]
pub struct ScheduledAbsenceEntry {
    /// The absence's own UUID, not the event's `UID`.
    pub id: String,
    pub status_emoji: Option<String>,
    pub status_text: Option<String>,
    pub auto_reply_content: Option<String>,
    pub auto_decline_invitation: bool,
}

/// The properties a `VEVENT` shares with the detached instances overriding it, i.e. everything but
/// the resource identity and the master-only recurrence rules.
#[derive(uniffi::Record)]
pub struct EventContentEntry {
    pub summary: Option<String>,
    pub description: Option<String>,
    pub location: Option<String>,
    pub dtstart: Option<String>,
    /// IANA TZID parameter of `DTSTART`, when present (RFC 5545 FORM #3). `None` if the value is a
    /// `DATE`, a UTC `DATE-TIME` (Z suffix) or floating (no `TZID`, no `Z`).
    pub dtstart_tzid: Option<String>,
    pub dtend: Option<String>,
    /// IANA TZID parameter of `DTEND`, when present. Same semantics as [`dtstart_tzid`].
    pub dtend_tzid: Option<String>,
    /// Raw RFC 5545 `DURATION` value (e.g. "PT1H"). Mutually exclusive with `dtend`.
    pub duration: Option<String>,
    pub created: Option<String>,
    pub last_modified: Option<String>,
    pub dtstamp: Option<String>,
    pub status: Option<String>,
    pub transp: Option<String>,
    pub classification: Option<String>,
    pub priority: Option<String>,
    pub sequence: Option<String>,
    pub categories: Option<String>,
    /// Raw `X-INFOMANIAK-MEET-ROOM-URL` value.
    pub meet_room_url: Option<String>,
    /// Raw `X-INFOMANIAK-BOOKABLE` UUID value.
    pub bookable_uuid: Option<String>,
    /// `X-INFOMANIAK-ATTACH` values with their relevant parameters.
    pub attachments: Vec<InfomaniakAttachEntry>,
    /// Raw `X-INFOMANIAK-COLOR` value (always hex, typically `#RRGGBB`).
    pub color_hex: Option<String>,
    /// Raw RFC 7986 §5.9 `COLOR` value (a case-insensitive CSS3 color name).
    pub color_ical_name: Option<String>,
    pub attendees: Vec<AttendeeEntry>,
    pub organizer: Option<OrganizerEntry>,
    pub alarms: Vec<AlarmEntry>,
}

#[derive(uniffi::Record)]
pub struct InfomaniakAttachEntry {
    pub url: String,
    pub filename: String,
    pub mime_type: Option<String>,
}

/// A `VEVENT` overriding a single instance of its series, identified by its `RECURRENCE-ID`.
#[derive(uniffi::Record)]
pub struct EventOverrideEntry {
    /// The *original* start of the overridden instance, never this override's own `DTSTART`.
    pub recurrence_id: String,
    pub recurrence_id_tzid: Option<String>,
    pub recurrence_id_value_type: IcalDateValueKind,
    /// Raw `RANGE` parameter, i.e. `THISANDFUTURE` when present.
    pub recurrence_id_range: Option<String>,
    pub content: EventContentEntry,
}

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum IcalDateValueKind {
    Date,
    DateTime,
    Period,
}

#[derive(uniffi::Record)]
pub struct IcalDateValueEntry {
    pub value: String,
    pub value_type: IcalDateValueKind,
    pub tzid: Option<String>,
}

#[derive(uniffi::Record)]
pub struct AlarmEntry {
    pub uid: Option<String>,
    pub action: String,
    pub trigger_duration: Option<String>,
    pub trigger_absolute: Option<String>,
    pub trigger_related_to: String,
    pub description: Option<String>,
    pub summary: Option<String>,
    pub attendees: Vec<String>,
    pub attach: Vec<String>,
    pub repetition: Option<AlarmRepetitionSpec>,
}

/// A VALARM's `REPEAT` and its `DURATION` (raw RFC 5545 duration), which RFC 5545 requires together.
#[derive(uniffi::Record)]
pub struct AlarmRepetitionSpec {
    pub count: u32,
    pub interval: String,
}

/// Lightweight reference returned by a calendar-query without calendar-data.
#[derive(uniffi::Record)]
pub struct EventResourceRef {
    pub href: String,
    pub etag: String,
}

/// A single item returned by `sync-collection`.
#[derive(uniffi::Record)]
pub struct EventChangeRef {
    pub href: String,
    pub is_deleted: bool,
}

/// Incremental sync response containing the next token and changed/deleted resources.
#[derive(uniffi::Record)]
pub struct EventSyncDelta {
    pub sync_token: Option<String>,
    pub items: Vec<EventChangeRef>,
}

/// A single ATTENDEE participant parsed from a VEVENT. Raw iCal parameter values
/// (PARTSTAT/ROLE/CUTYPE) are kept verbatim and mapped to domain enums Kotlin-side.
#[derive(uniffi::Record)]
pub struct AttendeeEntry {
    pub email: String,
    pub display_name: Option<String>,
    /// Raw `PARTSTAT` (e.g. "ACCEPTED", "NEEDS-ACTION").
    pub status: Option<String>,
    /// Raw `ROLE` (e.g. "REQ-PARTICIPANT", "OPT-PARTICIPANT").
    pub role: Option<String>,
    /// Raw `CUTYPE` (e.g. "INDIVIDUAL", "ROOM").
    pub user_type: Option<String>,
    /// `RSVP=TRUE`: a response is expected from this attendee.
    pub response_needed: bool,
}

/// The single ORGANIZER of a VEVENT (RFC 5545 §3.8.4.3), distinct from the ATTENDEE list.
/// Carries only the properties meaningful for an organizer; it is not a participant and thus
/// has no PARTSTAT/ROLE/RSVP.
#[derive(uniffi::Record)]
pub struct OrganizerEntry {
    pub email: String,
    pub display_name: Option<String>,
}

/// Edited calendar properties applied onto a CalDAV collection by `update_calendar` (PROPPATCH).
///
/// Each `Some` is set on the server; each `None` is left untouched. Colors are CalDAV hex strings
/// (`#RRGGBB` or `#RRGGBBAA`).
#[derive(uniffi::Record)]
pub struct CalendarEdit {
    pub display_name: Option<String>,
    pub color: Option<String>,
}

/// Minimal `VTIMEZONE` definition for a single IANA TZID referenced by an event.
///
/// We can't synthesize a full RFC 5545 `VTIMEZONE` (with every DST transition) in Rust without a
/// time-zone database, so the Kotlin side — which already has one (`kotlinx-datetime`) — provides the
/// UTC offset valid at the event's date. The Rust side emits a single static `STANDARD` sub-component
/// with `TZOFFSETFROM`/`TZOFFSETTO` set to this offset. This resolves the event's wall-clock correctly
/// in every client; it is only approximate for other dates of a DST zone, which is acceptable for a
/// per-event reference.
#[derive(uniffi::Record)]
pub struct VTimeZoneSpec {
    /// IANA TZID, e.g. "Europe/Paris".
    pub tzid: String,
    /// UTC offset in RFC 5545 `TZOFFSETTO` format, e.g. "+0200" or "-0500".
    pub offset: String,
}

/// Requested change to a VEVENT's color (`X-INFOMANIAK-COLOR` and/or RFC 7986 `COLOR`).
#[derive(uniffi::Enum)]
pub enum ColorChange {
    /// Leave both properties as-is (no color emitted on create).
    Unchanged,
    /// Write `X-INFOMANIAK-COLOR:<hex>` (always hex) and drop any existing `COLOR:<name>`.
    Set { hex: String },
    Cleared,
}

/// Requested change to a VEVENT's access classification (`CLASS`, RFC 5545 §3.8.1.3).
/// `Unchanged` leaves the property as-is so a value the edit does not model (`CONFIDENTIAL`, an
/// `X-` token) survives a partial edit of unrelated fields (mirrors [`ColorChange`]).
#[derive(uniffi::Enum)]
pub enum ClassificationChange {
    /// Leave `CLASS` as-is (none emitted on create).
    Unchanged,
    /// Write `CLASS:<value>`, replacing any existing one.
    Set { value: String },
    /// Drop `CLASS`, which then reads as its RFC default, `PUBLIC`.
    Cleared,
}

/// Requested change to a recurrence master's `RRULE` (RFC 5545 §3.8.5.3).
/// `Unchanged` leaves any existing `RRULE` untouched so an exotic/unmodelled rule survives a
/// partial edit of unrelated fields (mirrors [`ColorChange`] / [`AlarmsChange::Unchanged`]).
#[derive(uniffi::Enum)]
pub enum RecurrenceChange {
    /// Leave the existing `RRULE` as-is (no `RRULE` emitted on create).
    Unchanged,
    /// Write `RRULE:<value>` (the value is the raw rule text without the `RRULE:` prefix).
    Set { rrule: String },
    /// Drop any existing `RRULE`, turning the event into a single (non-recurring) occurrence.
    Cleared,
}

/// Requested change to a recurrence master's `EXDATE` or `RDATE` set (RFC 5545 §3.8.5.1/§3.8.5.2).
/// `Unchanged` leaves the existing lines untouched so unmodelled values survive a partial edit.
#[derive(uniffi::Enum)]
pub enum DateListChange {
    Unchanged,
    /// Replace every existing line with these ones (an empty `lines` is equivalent to `Cleared`).
    Set { lines: Vec<DateListLine> },
    Cleared,
}

/// One `EXDATE`/`RDATE` line. A line carries a single `TZID` and a single value type (RFC 5545
/// §3.2.19), so values of differing forms or zones must be split across several lines.
#[derive(uniffi::Record)]
pub struct DateListLine {
    /// IANA `TZID` for FORM #3 values; `None` for all-day, floating and UTC (`Z`-suffixed) values.
    pub tzid: Option<String>,
    /// Emit `VALUE=DATE`; `values` are then dates ("20260616") rather than date-times.
    pub is_date_only: bool,
    pub values: Vec<String>,
}

/// Where a VEVENT takes its content from: the resource [`ics`] it lives in, and the `RECURRENCE-ID`
/// designating it there — `None` for the master.
///
/// Splitting a series moves its future overrides onto a new tail, and the tail itself stands for the
/// pivot. Rebuilding either from the edit model alone would drop whatever it cannot represent —
/// organizer, attendees, `STATUS:CANCELLED` above all, which would bring a cancelled occurrence back
/// to life — so each is cloned from the VEVENT it already is.
#[derive(uniffi::Record)]
pub struct VeventSeed {
    pub ics: String,
    pub recurrence_id: Option<RecurrenceIdSpec>,
}

/// The `RECURRENCE-ID` of the instance an override stands for (RFC 5545 §3.8.4.4).
///
/// Its value type must match the master's `DTSTART`, so it is described exactly like one
/// [`DateListLine`] value: two overrides are the same instance only when both the value and the
/// `TZID` match.
#[derive(uniffi::Record)]
pub struct RecurrenceIdSpec {
    /// IANA `TZID` for FORM #3 values; `None` for all-day, floating and UTC (`Z`-suffixed) values.
    pub tzid: Option<String>,
    /// Emit `VALUE=DATE`; `value` is then a date ("20260616") rather than a date-time.
    pub is_date_only: bool,
    pub value: String,
}

/// The VEVENTs a reply to an invitation is written to.
#[derive(uniffi::Enum)]
pub enum ReplyScope {
    /// The master and every override listing the user.
    Series,
    /// The instance `recurrence_id` designates, detached on `slot` when no override stands for it yet.
    Occurrence { recurrence_id: RecurrenceIdSpec, slot: OccurrenceSlot },
}

/// The bounds an instance is shown on, in the forms [`EventEdit`] describes.
#[derive(uniffi::Record)]
pub struct OccurrenceSlot {
    pub dtstart: String,
    pub dtstart_tzid: Option<String>,
    pub dtend: Option<String>,
    pub dtend_tzid: Option<String>,
    pub all_day: bool,
}

/// Overrides to drop from the resource while its master is patched (RFC 5545 §3.8.4.4).
///
/// Deleting an instance that carries an override means dropping its VEVENT too, otherwise the
/// resource keeps an occurrence no rule generates any more. Which instances those are is decided by
/// the caller, who alone compares recurrence keys with their value types; here they are matched
/// exactly on value and `TZID`, as an upsert targets one.
#[derive(uniffi::Enum)]
pub enum OverrideRemoval {
    /// Leave every override in place.
    Unchanged,
    /// Drop the override of each of these instances. Instances with no override are ignored.
    Instances { recurrence_ids: Vec<RecurrenceIdSpec> },
}

/// Requested change to a VEVENT's VALARM sub-components.
/// `Unchanged` leaves source VALARM blocks untouched so `X-*` / exotic params survive partial edits.
/// `Set` replaces the DISPLAY/AUDIO/EMAIL ones only: a VALARM with any other `ACTION` is kept verbatim.
#[derive(uniffi::Enum)]
pub enum AlarmsChange {
    Unchanged,
    Set { alarms: Vec<AlarmEdit> },
}

/// Edited event fields applied onto an existing VEVENT by `patch_event_ics`.
///
/// Date/date-time values are raw RFC 5545 strings:
/// - `all_day = true`           → `dtstart`/`dtend` are dates ("20260616"), no TZID.
/// - `dtstart_tzid = Some(id)`  → `dtstart` is local wall-clock ("20260616T100000"), serialized with `TZID=<id>`.
/// - otherwise                  → `dtstart` is UTC ("20260616T100000Z"), no TZID.
///
/// `timezones` carries a `VTIMEZONE` definition for every `TZID` referenced above, so the emitted
/// iCalendar object is self-contained (RFC 5545 §3.6.5). Empty for all-day/UTC/floating events.
///
/// `stamp` is the UTC `DTSTAMP`/`LAST-MODIFIED` value (the caller owns the clock).
#[derive(uniffi::Record)]
pub struct EventEdit {
    pub summary: Option<String>,
    pub dtstart: String,
    pub dtstart_tzid: Option<String>,
    pub dtend: Option<String>,
    pub dtend_tzid: Option<String>,
    pub all_day: bool,
    pub location: Option<String>,
    pub description: Option<String>,
    pub transp: Option<String>,
    pub meet_room_url: Option<String>,
    pub bookable_uuid: Option<String>,
    pub timezones: Vec<VTimeZoneSpec>,
    pub color_change: ColorChange,
    pub classification_change: ClassificationChange,
    pub recurrence_change: RecurrenceChange,
    pub ex_date_change: DateListChange,
    pub r_date_change: DateListChange,
    pub override_removal: OverrideRemoval,
    pub alarms_change: AlarmsChange,
    pub attendees_change: AttendeesChange,
    pub organizer_change: OrganizerChange,
    pub stamp: String,
}

/// Requested change to a VEVENT's `ATTENDEE` list. `Set` makes it exactly `attendees`, matched on their email.
#[derive(uniffi::Enum)]
pub enum AttendeesChange {
    Unchanged,
    Set { attendees: Vec<AttendeeEdit> },
}

/// One attendee of [`AttendeesChange::Set`].
#[derive(uniffi::Enum)]
pub enum AttendeeEdit {
    /// Keep the stored line verbatim, every parameter included.
    Kept { email: String },
    /// Write the given parameters onto the stored line, or add a line awaiting a response. `None` leaves one as is.
    Written { email: String, display_name: NameChange, role: Option<String>, user_type: Option<String> },
}

/// Requested change to the `CN` of an [`AttendeeEdit::Written`].
#[derive(uniffi::Enum)]
pub enum NameChange {
    Unchanged,
    Set { name: String },
    Cleared,
}

/// Requested change to a VEVENT's `ORGANIZER`. `Set` on the stored email only rewrites its `CN`.
#[derive(uniffi::Enum)]
pub enum OrganizerChange {
    Unchanged,
    Set { email: String, display_name: Option<String> },
    Cleared,
}

/// Fresh VALARM fields emitted for [`AlarmsChange::Set`]; hand-emitted due to `icalendar::Alarm` limitations.
#[derive(uniffi::Record)]
pub struct AlarmEdit {
    pub uid: Option<String>,
    pub action: String,
    pub trigger_duration: Option<String>,
    pub trigger_absolute: Option<String>,
    pub trigger_related_to: String,
    pub description: Option<String>,
    pub summary: Option<String>,
    pub attendees: Vec<String>,
    pub attach: Vec<String>,
    pub repetition: Option<AlarmRepetitionSpec>,
}
