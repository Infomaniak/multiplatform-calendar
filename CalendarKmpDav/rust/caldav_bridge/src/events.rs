//! Event operations (fetch / create / update / delete) and iCalendar parsing.

use icalendar::{Calendar, CalendarComponent, Component, Property};
use icalendar::parser::{self, read_calendar, unfold};
use http::header::{self, HeaderMap, HeaderValue};
use http::{Method, Response, Uri};
use std::collections::HashSet;
use fast_dav_rs::caldav::{validate_icalendar, ICAL_CONTENT_TYPE};
use fast_dav_rs::webdav::normalize_etag;
use crate::alarms::{is_uneditable_valarm, parse_alarms, splice_alarms_into_vevent, strip_editable_valarms_in_vevent};
use crate::attendees::{apply_attendees_change, apply_organizer_change};
use crate::client::{client, ensure_success};
use crate::error::{bridge_error, map_fast_dav_error, CaldavError};
use crate::ical_components::{is_begin_marker, is_end_marker, VEVENT};
use crate::scheduled_absence::parse_scheduled_absence_component;
use crate::models::{
    AlarmsChange,
    AttendeeEntry,
    ClassificationChange,
    ColorChange,
    DateListChange,
    DateListLine,
    EventContentEntry,
    DavAccount,
    EventChangeRef,
    EventEdit,
    EventEntry,
    EventOverrideEntry,
    EventResourceRef,
    EventSyncDelta,
    IcalDateValueEntry,
    IcalDateValueKind,
    InfomaniakAttachEntry,
    OccurrenceSlot,
    OrganizerEntry,
    OverrideRemoval,
    RecurrenceChange,
    RecurrenceIdSpec,
    VTimeZoneSpec,
    VeventSeed,
};

/// Read a single iCalendar property value as an owned [`String`].
fn prop(event: &icalendar::Event, name: &str) -> Option<String> {
    event.property_value(name).map(|s| s.to_string())
}

/// Read a single iCalendar property as `(value, TZID parameter)`.
///
/// `icalendar::Event::property_value` returns only the value and silently drops parameters, so for
/// `DTSTART`/`DTEND` (the only properties that can carry a `TZID` per RFC 5545 FORM #3) we go
/// through `properties().get()` to also surface the time-zone reference. Returns `None` if the
/// property is absent.
fn prop_with_tzid(event: &icalendar::Event, name: &str) -> (Option<String>, Option<String>) {
    match event.properties().get(name) {
        Some(p) => {
            let tzid = p.params().get("TZID").map(|v| v.value().to_string());
            (Some(p.value().to_string()), tzid)
        }
        None => (None, None),
    }
}

fn prop_values_with_meta(event: &icalendar::Event, name: &str) -> Vec<IcalDateValueEntry> {
    let mut values = Vec::new();
    let Some(props) = event.multi_properties().get(name) else {
        return values;
    };

    for property in props {
        let tzid = property.params().get("TZID").map(|v| v.value().to_string());
        let value_kind = property
            .params()
            .get("VALUE")
            .map(|v| v.value().to_ascii_uppercase())
            .as_deref()
            .map(|value| match value {
                "DATE" => IcalDateValueKind::Date,
                "PERIOD" => IcalDateValueKind::Period,
                _ => IcalDateValueKind::DateTime,
            })
            .unwrap_or(IcalDateValueKind::DateTime);

        for raw in property.value().split(',') {
            let value = raw.trim();
            if value.is_empty() {
                continue;
            }
            values.push(IcalDateValueEntry {
                value: value.to_string(),
                value_type: value_kind,
                tzid: tzid.clone(),
            });
        }
    }
    values
}

/// Parse raw iCS data into an [`EventEntry`], extracting the recurrence master `VEVENT`.
///
/// A CalDAV resource can bundle the master and its detached overrides (same `UID`) in any order, so
/// we select the master (first `VEVENT` without a `RECURRENCE-ID`, else the first `VEVENT`) rather
/// than blindly taking the first component — otherwise an override preceding the master would shadow
/// it (RFC 5545 §3.8.4.4).
pub(crate) fn parse_ics(url: String, etag: String, ics_data: String) -> Option<EventEntry> {
    let unfolded = unfold(&ics_data);
    let raw_calendar = read_calendar(&unfolded).ok()?;
    let parsed = Calendar::from(raw_calendar.clone());

    // `parsed` is built directly from `raw_calendar`, so VEVENT order is shared between both
    // representations. Keep them paired instead of rediscovering the raw VEVENT from
    // RECURRENCE-ID/TZID later: that avoids case-sensitivity mismatches and O(n²) scans.
    let parsed_vevents: Vec<&icalendar::Event> = parsed.events().collect();
    let raw_vevents: Vec<&parser::Component<'_>> = raw_calendar
        .components
        .iter()
        .filter(|component| component.name.as_str().eq_ignore_ascii_case(VEVENT))
        .collect();

    // Both views come from the same parse tree. Never combine them if that invariant changes.
    if parsed_vevents.len() != raw_vevents.len() {
        return None;
    }
    let vevents: Vec<_> = parsed_vevents.into_iter().zip(raw_vevents).collect();

    // TODO: Support non-VEVENT components (e.g. VTODO / VJOURNAL) instead of skipping them.
    let master_index = vevents
        .iter()
        .position(|(_, raw_event)| raw_prop(raw_event, "RECURRENCE-ID").is_none())
        .unwrap_or(0);
    let (master, raw_master) = *vevents.get(master_index)?;

    Some(EventEntry {
        url,
        etag,
        uid: prop(master, "UID").unwrap_or_default(),
        rrule: prop(master, "RRULE"),
        rdates: prop_values_with_meta(master, "RDATE"),
        exdates: prop_values_with_meta(master, "EXDATE"),
        content: parse_content(master, Some(raw_master)),
        overrides: parse_overrides(&vevents),
        scheduled_absence: parse_scheduled_absence_component(raw_master),
        ics_data,
    })
}

/// Read the properties a master and its overrides define alike, so neither can drift from the other.
fn parse_content(
    ev: &icalendar::Event,
    raw_ev: Option<&parser::Component<'_>>,
) -> EventContentEntry {
    let (dtstart, dtstart_tzid) = prop_with_tzid(ev, "DTSTART");
    let (dtend, dtend_tzid) = prop_with_tzid(ev, "DTEND");

    EventContentEntry {
        summary: prop(ev, "SUMMARY"),
        description: prop(ev, "DESCRIPTION"),
        location: prop(ev, "LOCATION"),
        dtstart,
        dtstart_tzid,
        dtend,
        dtend_tzid,
        duration: prop(ev, "DURATION"),
        created: prop(ev, "CREATED"),
        last_modified: prop(ev, "LAST-MODIFIED"),
        dtstamp: prop(ev, "DTSTAMP"),
        status: prop(ev, "STATUS"),
        transp: prop(ev, "TRANSP"),
        classification: prop(ev, "CLASS"),
        priority: prop(ev, "PRIORITY"),
        sequence: prop(ev, "SEQUENCE"),
        categories: prop(ev, "CATEGORIES"),
        meet_room_url: raw_ev.and_then(|component| {
            raw_text_prop(component, "X-INFOMANIAK-MEET-ROOM-URL")
        }),
        bookable_uuid: raw_ev.and_then(|component| {
            raw_text_prop(component, "X-INFOMANIAK-BOOKABLE")
        }),
        attachments: match raw_ev {
            Some(component) => parse_infomaniak_attachments(component),
            None => Vec::new(),
        },
        color_hex: prop(ev, "X-INFOMANIAK-COLOR"),
        color_ical_name: prop(ev, "COLOR"),
        attendees: parse_attendees(ev),
        organizer: parse_organizer(ev),
        alarms: parse_alarms(ev),
    }
}

fn parsed_param(property: &parser::Property<'_>, name: &str) -> Option<String> {
    property
        .params
        .iter()
        .find(|param| param.key.as_str().eq_ignore_ascii_case(name))
        .and_then(|param| param.val.as_ref().map(|value| value.as_str().to_string()))
}

fn attachment_filename_from_url(url: &str) -> Option<String> {
    url.parse::<Uri>()
        .ok()?
        .path()
        .trim_end_matches('/')
        .rsplit('/')
        .next()
        .filter(|segment| !segment.is_empty())
        .map(str::to_string)
}

fn infomaniak_attach_from_prop(
    property: &parser::Property<'_>,
) -> InfomaniakAttachEntry {
    // VALUE=URI prevents `icalendar` from applying its normal TEXT unescaping, while Infomaniak
    // currently escapes URI punctuation. Reuse the crate's own unescaper instead of duplicating it.
    let url = property.val.clone().unescape_text().as_str().to_string();
    InfomaniakAttachEntry {
        filename: parsed_param(property, "FILENAME")
            .or_else(|| attachment_filename_from_url(&url))
            .unwrap_or_else(|| url.clone()),
        url,
        mime_type: parsed_param(property, "FMTTYPE"),
    }
}

fn parse_infomaniak_attachments(
    component: &parser::Component<'_>,
) -> Vec<InfomaniakAttachEntry> {
    component
        .properties
        .iter()
        .filter(|property| property.name.as_str().eq_ignore_ascii_case("X-INFOMANIAK-ATTACH"))
        .map(infomaniak_attach_from_prop)
        .collect()
}

pub(crate) fn raw_prop<'a>(
    component: &'a parser::Component<'a>,
    name: &str,
) -> Option<&'a parser::Property<'a>> {
    component
        .properties
        .iter()
        .find(|property| property.name.as_str().eq_ignore_ascii_case(name))
}

pub(crate) fn raw_text_prop(component: &parser::Component<'_>, name: &str) -> Option<String> {
    raw_prop(component, name)
        .map(|property| property.val.clone().unescape_text().as_str().to_string())
}

/// Collect every `VEVENT` carrying a `RECURRENCE-ID`, i.e. the detached overrides of the series.
///
/// A recurrence master has no `RECURRENCE-ID` and is dropped by [`parse_override`] itself, so a
/// resource made only of detached instances keeps every one of them.
fn parse_overrides(
    vevents: &[(&icalendar::Event, &parser::Component<'_>)],
) -> Vec<EventOverrideEntry> {
    vevents
        .iter()
        .filter_map(|(event, raw_event)| parse_override(event, raw_event))
        .collect()
}

/// Build an [`EventOverrideEntry`] from a `VEVENT`, or `None` when it has no `RECURRENCE-ID`.
fn parse_override(
    ev: &icalendar::Event,
    raw_ev: &parser::Component<'_>,
) -> Option<EventOverrideEntry> {
    let recurrence_id_property = raw_prop(raw_ev, "RECURRENCE-ID")?;
    let recurrence_id_tzid = parsed_param(recurrence_id_property, "TZID");
    let recurrence_id_value_type = parsed_param(recurrence_id_property, "VALUE");
    let recurrence_id_range = parsed_param(recurrence_id_property, "RANGE");

    Some(EventOverrideEntry {
        recurrence_id: recurrence_id_property.val.as_str().to_string(),
        recurrence_id_tzid,
        recurrence_id_value_type: match recurrence_id_value_type
            .as_deref()
            .map(str::to_ascii_uppercase)
            .as_deref()
        {
            Some("DATE") => IcalDateValueKind::Date,
            Some("PERIOD") => IcalDateValueKind::Period,
            _ => IcalDateValueKind::DateTime,
        },
        recurrence_id_range,
        content: parse_content(ev, Some(raw_ev)),
    })
}

/// Collect every ATTENDEE of a VEVENT into a participant list. The ORGANIZER is parsed
/// separately (see [`parse_organizer`]) and is intentionally not included here.
fn parse_attendees(ev: &icalendar::Event) -> Vec<AttendeeEntry> {
    use icalendar::Component;
    let mut attendees = Vec::new();
    if let Some(list) = ev.multi_properties().get("ATTENDEE") {
        attendees.extend(list.iter().map(attendee_from_prop));
    }
    attendees
}

/// Parse the single ORGANIZER property (RFC 5545 §3.8.4.3) of a VEVENT, if present.
fn parse_organizer(ev: &icalendar::Event) -> Option<OrganizerEntry> {
    use icalendar::Component;
    ev.properties().get("ORGANIZER").map(|p| OrganizerEntry {
        email: strip_mailto(p.value()),
        display_name: p.get_param_as("CN", |s| Some(s.to_string())),
    })
}

/// Build an [`AttendeeEntry`] from an ATTENDEE [`Property`], extracting CN/PARTSTAT/ROLE/CUTYPE/RSVP.
fn attendee_from_prop(p: &Property) -> AttendeeEntry {
    let param = |key: &str| p.get_param_as(key, |s| Some(s.to_string()));
    AttendeeEntry {
        email: strip_mailto(p.value()),
        display_name: param("CN"),
        status: param("PARTSTAT"),
        role: param("ROLE"),
        user_type: param("CUTYPE"),
        response_needed: param("RSVP").is_some_and(|v| v.eq_ignore_ascii_case("TRUE")),
    }
}

/// Strip a `mailto:` (case-insensitive) prefix to yield a bare email address.
pub(crate) fn strip_mailto(value: &str) -> String {
    let prefix = "mailto:";
    match value.get(..prefix.len()) {
        Some(scheme) if scheme.eq_ignore_ascii_case(prefix) => value[prefix.len()..].to_string(),
        _ => value.to_string(),
    }
}


/// Apply [`EventEdit`] onto an existing VEVENT, preserving every property we don't touch.
///
/// Replaces the edited content fields, then refreshes the revision metadata. Returns the patched
/// event **reparsed** from its final serialization, so callers persist exactly what was written to
/// the ICS (bumped `SEQUENCE`, refreshed `DTSTAMP`/`LAST-MODIFIED`, …) without re-deriving anything.
/// The returned [`EventEntry`] carries the serialized ICS in [`EventEntry::ics_data`]; its `url` and
/// `etag` are left empty for the caller to fill from the server response.
#[uniffi::export]
pub fn patch_event_ics(ics_data: &str, edit: EventEdit) -> Result<EventEntry, CaldavError> {
    // Locate the recurrence master up front so both the field mutation and the (textual) alarm
    // replacement target the *same* VEVENT even when a detached override precedes it in the resource.
    let probe: Calendar = ics_data.parse().map_err(|e| bridge_error("Patch", e))?;
    let master_ordinal = master_vevent_index(&probe)
        .map(|index| vevent_ordinal(&probe, index))
        .ok_or_else(|| bridge_error("Patch", "no VEVENT in ICS"))?;

    // Unchanged leaves source VALARMs untouched so `X-*` / exotic params survive partial edits.
    let (source, new_alarms) = match &edit.alarms_change {
        AlarmsChange::Unchanged => (ics_data.to_string(), None),
        AlarmsChange::Set { alarms } => {
            (strip_editable_valarms_in_vevent(ics_data, master_ordinal), Some(alarms.as_slice()))
        }
    };
    let mut calendar: Calendar = source.parse().map_err(|e| bridge_error("Patch", e))?;

    let master_index = master_vevent_index(&calendar).ok_or_else(|| bridge_error("Patch", "no VEVENT in ICS"))?;
    let event = match &mut calendar.components[master_index] {
        CalendarComponent::Event(event) => event,
        _ => unreachable!("master_vevent_index only returns VEVENT indices"),
    };

    apply_edited_fields(event, &edit);
    bump_revision(event, &edit.stamp);

    let serialised = inject_missing_vtimezones(calendar.to_string(), &edit.timezones);
    let spliced = match new_alarms {
        Some(alarms) => splice_alarms_into_vevent(&serialised, master_ordinal, alarms),
        None => serialised,
    };
    // Dropped last: removing a VEVENT shifts the ordinals the alarm helpers address, and `probe`
    // still describes the layout they were computed against.
    let final_ics = remove_override_vevents(&spliced, &probe, &edit.override_removal);
    reparse_edited(final_ics, "Patch")
}

/// Add — or replace — the VEVENT overriding the instance identified by `recurrence_id`.
///
/// A detached override lives in the *same* iCalendar object as its master and shares its `UID`
/// (RFC 5545 §3.8.4.4); only its `RECURRENCE-ID` tells them apart. An instance already overridden is
/// patched in place, so repeated edits of the same occurrence never pile up duplicate VEVENTs.
///
/// A first detachment is seeded from the master (see [`override_seeded_from`]) so the instance keeps
/// what the series said about it; the edit is then applied on top.
///
/// The returned [`EventEntry`] describes the whole resource — master, and every override including
/// this one — with `url`/`etag` left empty for the caller to fill from the server response.
#[uniffi::export]
pub fn upsert_override_vevent(
    ics_data: &str,
    recurrence_id: RecurrenceIdSpec,
    edit: EventEdit,
    seed: Option<VeventSeed>,
) -> Result<EventEntry, CaldavError> {
    // Resolve the target up front: the alarm helpers address a VEVENT textually, by ordinal, so they
    // must aim at the override — not at the master `patch_event_ics` targets.
    let probe: Calendar = ics_data.parse().map_err(|e| bridge_error("Override", e))?;
    // An override shares its master's UID, that being what ties the two into one series.
    let master_uid = master_vevent(&probe)
        .and_then(|master| prop(master, "UID"))
        .ok_or_else(|| bridge_error("Override", "no master VEVENT with a UID in ICS"))?;
    let existing = override_vevent_index(&probe, &recurrence_id);
    // A brand new override is pushed last, so it lands after every VEVENT currently in the object.
    let target_ordinal = match existing {
        Some(index) => vevent_ordinal(&probe, index),
        None => vevent_count(&probe),
    };

    // Unchanged leaves source VALARMs untouched so `X-*` / exotic params survive partial edits.
    // A VEVENT being detached has none yet: its seed drops the master's rather than stripping them.
    let (source, new_alarms) = match (&edit.alarms_change, existing) {
        (AlarmsChange::Unchanged, _) => (ics_data.to_string(), None),
        (AlarmsChange::Set { alarms }, Some(_)) => {
            (strip_editable_valarms_in_vevent(ics_data, target_ordinal), Some(alarms.as_slice()))
        }
        (AlarmsChange::Set { alarms }, None) => (ics_data.to_string(), Some(alarms.as_slice())),
    };
    let mut calendar: Calendar = source.parse().map_err(|e| bridge_error("Override", e))?;

    match override_vevent_index(&calendar, &recurrence_id) {
        Some(index) => {
            let event = match &mut calendar.components[index] {
                CalendarComponent::Event(event) => event,
                _ => unreachable!("override_vevent_index only returns VEVENT indices"),
            };
            apply_content_fields(event, &edit);
            bump_revision(event, &edit.stamp);
        }
        None => {
            let keep_alarms = matches!(edit.alarms_change, AlarmsChange::Unchanged);
            let mut event = match seed.as_ref().and_then(|seed| seeded_vevent(seed, keep_alarms)) {
                Some(mut carried) => {
                    carried.add_property("UID", &master_uid);
                    carried
                }
                None => {
                    let master = master_vevent(&calendar)
                        .ok_or_else(|| bridge_error("Override", "no master VEVENT in ICS"))?;
                    override_seeded_from(master, keep_alarms)
                }
            };
            event.append_property(recurrence_id_property(&recurrence_id));
            apply_content_fields(&mut event, &edit);
            bump_revision(&mut event, &edit.stamp);
            calendar.push(event);
        }
    }

    let serialised = inject_missing_vtimezones(calendar.to_string(), &edit.timezones);
    let final_ics = match new_alarms {
        Some(alarms) => splice_alarms_into_vevent(&serialised, target_ordinal, alarms),
        None => serialised,
    };
    reparse_edited(final_ics, "Override")
}

/// The VEVENT [`VeventSeed`] designates, cloned for a series of its own. `None` when the resource no
/// longer holds it, leaving the caller to fall back on its own seeding.
fn seeded_vevent(seed: &VeventSeed, keep_alarms: bool) -> Option<icalendar::Event> {
    let source: Calendar = seed.ics.parse().ok()?;
    let index = match &seed.recurrence_id {
        Some(recurrence_id) => override_vevent_index(&source, recurrence_id)?,
        None => master_vevent_index(&source)?,
    };
    match &source.components[index] {
        CalendarComponent::Event(event) => Some(reseeded_from(event, keep_alarms)),
        _ => None,
    }
}

/// Index of the VEVENT whose `RECURRENCE-ID` designates the same instance as `spec`.
///
/// Matched on the raw value **and** its `TZID`: RFC 5545 §3.8.4.4 ties the value type to `DTSTART` but
/// leaves the zone free, so the same instance can be written in several forms and no comparison here
/// could tell them apart without a time-zone database. The caller therefore owns that normalisation and
/// passes the verbatim `RECURRENCE-ID` of the override it targets, which Kotlin records alongside it.
pub(crate) fn override_vevent_index(calendar: &Calendar, spec: &RecurrenceIdSpec) -> Option<usize> {
    calendar.components.iter().position(|component| match component {
        CalendarComponent::Event(event) => {
            let (value, tzid) = prop_with_tzid(event, "RECURRENCE-ID");
            value.as_deref() == Some(spec.value.as_str()) && tzid == spec.tzid
        }
        _ => false,
    })
}

/// Drop the VEVENT of each designated override, textually: a VEVENT is removed whole, and the ones
/// left keep the bytes they were serialized with, including alarms spliced in beforehand.
///
/// `layout` describes the object the ordinals are read from, which must be the one `ics` was
/// serialized from. Designating an instance with no override is a no-op: the caller works from what
/// it knows of the series, which may be wider than what the resource actually holds.
fn remove_override_vevents(ics: &str, layout: &Calendar, removal: &OverrideRemoval) -> String {
    let recurrence_ids = match removal {
        OverrideRemoval::Unchanged => return ics.to_string(),
        OverrideRemoval::Instances { recurrence_ids } => recurrence_ids,
    };
    let targets: HashSet<usize> = recurrence_ids
        .iter()
        .filter_map(|spec| override_vevent_index(layout, spec))
        .map(|index| vevent_ordinal(layout, index))
        .collect();
    if targets.is_empty() {
        return ics.to_string();
    }

    let mut out = String::with_capacity(ics.len());
    let mut vevent_seen = 0usize;
    let mut dropping = false;
    for line in ics.split_inclusive('\n') {
        let marker = line.trim_end_matches(['\r', '\n']);
        if !dropping && is_begin_marker(marker, VEVENT) {
            let ordinal = vevent_seen;
            vevent_seen += 1;
            if targets.contains(&ordinal) {
                dropping = true;
                continue;
            }
        } else if dropping {
            // VALARMs end on END:VALARM, so the first END:VEVENT is this VEVENT's own.
            if is_end_marker(marker, VEVENT) {
                dropping = false;
            }
            continue;
        }
        out.push_str(line);
    }
    out
}

/// Number of VEVENTs in the object, i.e. the ordinal a VEVENT pushed now would get.
fn vevent_count(calendar: &Calendar) -> usize {
    calendar
        .components
        .iter()
        .filter(|component| matches!(component, CalendarComponent::Event(_)))
        .count()
}

/// Build the `RECURRENCE-ID` property, carrying `VALUE=DATE` or `TZID` like an EXDATE line would.
pub(crate) fn recurrence_id_property(spec: &RecurrenceIdSpec) -> Property {
    let mut prop = Property::new("RECURRENCE-ID", &spec.value);
    if spec.is_date_only {
        prop.add_parameter("VALUE", "DATE");
    } else if let Some(tzid) = &spec.tzid {
        prop.add_parameter("TZID", tzid);
    }
    prop.done()
}

/// Properties of a master that must not follow into one of its overrides.
///
/// `RRULE`/`EXDATE`/`RDATE` define the recurrence set, which belongs to the master alone (RFC 5545
/// §3.8.4.4). `RECURRENCE-ID` is the override's own identity, written by the caller. `SEQUENCE` and
/// `CREATED` describe a component's history, and the one being detached has none yet.
const MASTER_ONLY_PROPERTIES: [&str; 6] = ["RRULE", "EXDATE", "RDATE", "RECURRENCE-ID", "SEQUENCE", "CREATED"];

/// Seed a VEVENT being detached with what its master says about the instance: ORGANIZER, ATTENDEE,
/// STATUS, CLASS, CATEGORIES, `X-` properties — everything but [`MASTER_ONLY_PROPERTIES`].
///
/// RFC 5545 defines no inheritance between a master and its overrides: a detached instance is a
/// standalone component, and whatever it does not carry is simply absent from it. Starting from an
/// empty VEVENT would therefore strip the series' participants and metadata off the very first
/// per-occurrence edit, and the server would read that as the user removing them.
///
/// `keep_alarms` carries the master's VALARMs over, which is what an edit leaving alarms alone means.
/// It must be `false` when the edit replaces them: the new ones are spliced in textually afterwards,
/// and the seeded ones would survive beside them as duplicates. Uneditable VALARMs are carried either way.
pub(crate) fn override_seeded_from(master: &icalendar::Event, keep_alarms: bool) -> icalendar::Event {
    seeded_from(master, &MASTER_ONLY_PROPERTIES, keep_alarms)
}

/// Clone a VEVENT for a resource of its own: drops [`MASTER_ONLY_PROPERTIES`] and `UID`, which the
/// caller restates. Used for a series tail and for the overrides it takes over.
fn reseeded_from(source: &icalendar::Event, keep_alarms: bool) -> icalendar::Event {
    let excluded: Vec<&str> = MASTER_ONLY_PROPERTIES.iter().copied().chain(["UID"]).collect();
    seeded_from(source, &excluded, keep_alarms)
}

/// Clone every property of `source` but those in `excluded`, all VALARMs when `keep_alarms`, the
/// uneditable ones otherwise (see [`is_uneditable_valarm`]).
fn seeded_from(source: &icalendar::Event, excluded: &[&str], keep_alarms: bool) -> icalendar::Event {
    let is_excluded = |key: &String| excluded.contains(&key.as_str());

    let mut seed = icalendar::Event::new();
    for (_, property) in source.properties().iter().filter(|(key, _)| !is_excluded(key)) {
        seed.append_property(property.clone());
    }
    for (_, properties) in source.multi_properties().iter().filter(|(key, _)| !is_excluded(key)) {
        for property in properties {
            seed.append_multi_property(property.clone());
        }
    }
    for alarm in source.components().iter().filter(|alarm| keep_alarms || is_uneditable_valarm(*alarm)) {
        seed.append_component(alarm.clone());
    }
    seed
}

/// Replace the user-edited content fields, then the master-only recurrence properties.
fn apply_edited_fields(event: &mut icalendar::Event, edit: &EventEdit) {
    apply_content_fields(event, edit);
    apply_recurrence_change(event, &edit.recurrence_change);
    apply_date_list_change(event, "EXDATE", &edit.ex_date_change);
    apply_date_list_change(event, "RDATE", &edit.r_date_change);
}

/// Replace the fields a master and a detached override define alike (keeps DTEND/DURATION mutually
/// exclusive).
///
/// `RRULE`/`EXDATE`/`RDATE` are deliberately absent: they define the recurrence set, which belongs to
/// the master alone (RFC 5545 §3.8.4.4), so [`upsert_override_vevent`] must not write them.
fn apply_content_fields(event: &mut icalendar::Event, edit: &EventEdit) {
    set_or_clear(event, "SUMMARY", edit.summary.as_deref());
    set_or_clear(event, "LOCATION", edit.location.as_deref());
    set_or_clear(event, "DESCRIPTION", edit.description.as_deref());
    set_or_clear(event, "TRANSP", edit.transp.as_deref());
    set_or_clear(event, "X-INFOMANIAK-MEET-ROOM-URL", edit.meet_room_url.as_deref());
    set_or_clear(event, "X-INFOMANIAK-BOOKABLE", edit.bookable_uuid.as_deref());
    apply_color_change(event, &edit.color_change);
    apply_classification_change(event, &edit.classification_change);
    apply_organizer_change(event, &edit.organizer_change);
    apply_attendees_change(event, &edit.attendees_change);

    set_bounds(
        event,
        &OccurrenceSlot {
            dtstart: edit.dtstart.clone(),
            dtstart_tzid: edit.dtstart_tzid.clone(),
            dtend: edit.dtend.clone(),
            dtend_tzid: edit.dtend_tzid.clone(),
            all_day: edit.all_day,
        },
    );
}

/// Replace `DTSTART`/`DTEND`, dropping any `DURATION` since the two are mutually exclusive.
pub(crate) fn set_bounds(event: &mut icalendar::Event, slot: &OccurrenceSlot) {
    event.remove_property("DTSTART");
    event.remove_property("DTEND");
    event.remove_property("DURATION");
    if slot.all_day {
        event.append_property(Property::new("DTSTART", &slot.dtstart).add_parameter("VALUE", "DATE").done());
        if let Some(dtend) = slot.dtend.as_deref() {
            event.append_property(Property::new("DTEND", dtend).add_parameter("VALUE", "DATE").done());
        }
    } else {
        event.append_property(date_time_property("DTSTART", &slot.dtstart, slot.dtstart_tzid.as_deref()));
        if let Some(dtend) = slot.dtend.as_deref() {
            event.append_property(date_time_property("DTEND", dtend, slot.dtend_tzid.as_deref()));
        }
    }
}

/// Build a `DATE-TIME` property carrying a `TZID` parameter when present (RFC 5545 FORM #3),
/// otherwise emit the value as-is (FORM #2 UTC `Z` suffix is already embedded in `value`).
fn date_time_property(key: &str, value: &str, tzid: Option<&str>) -> Property {
    let mut prop = Property::new(key, value);
    if let Some(tzid) = tzid {
        prop.add_parameter("TZID", tzid);
    }
    prop.done()
}

/// Build an iCalendar object (one VEVENT) from [`EventEdit`], with a new UID and SEQUENCE 0.
///
/// `seed` makes the VEVENT start from an existing one rather than from an empty one, so a series tail
/// keeps the organizer, attendees, status and custom properties [`EventEdit`] cannot represent. It
/// designates the master of the series being split, or the override standing for the pivot when that
/// occurrence is already detached.
///
/// Returns the freshly built event **reparsed** from its final serialization (see
/// [`patch_event_ics`] for the rationale). `url`/`etag` are left empty for the caller to fill.
#[uniffi::export]
pub fn build_event_ics(edit: EventEdit, seed: Option<VeventSeed>) -> Result<EventEntry, CaldavError> {
    let keep_alarms = matches!(edit.alarms_change, AlarmsChange::Unchanged);
    let mut event = seed
        .as_ref()
        .and_then(|seed| seeded_vevent(seed, keep_alarms))
        .unwrap_or_else(icalendar::Event::new);
    event.add_property("UID", uuid::Uuid::new_v4().to_string());
    apply_edited_fields(&mut event, &edit);
    bump_revision(&mut event, &edit.stamp);

    let mut calendar = Calendar::new();
    calendar.push(event);
    let serialised = inject_missing_vtimezones(calendar.to_string(), &edit.timezones);
    let final_ics = match &edit.alarms_change {
        AlarmsChange::Unchanged => serialised,
        AlarmsChange::Set { alarms } => splice_alarms_into_vevent(&serialised, 0, alarms),
    };
    reparse_edited(final_ics, "Build")
}

/// Reparse a freshly built/patched ICS back into an [`EventEntry`] so callers persist exactly what
/// was serialized. `url`/`etag` are empty placeholders filled from the server response afterwards.
pub(crate) fn reparse_edited(final_ics: String, context: &str) -> Result<EventEntry, CaldavError> {
    parse_ics(String::new(), String::new(), final_ics)
        .ok_or_else(|| bridge_error(context, "reparse produced no VEVENT"))
}

/// Insert a `VTIMEZONE` component for every spec whose `TZID` isn't already declared in `ics`.
///
/// The `icalendar` builder doesn't model nested `VTIMEZONE`/`STANDARD` sub-components, so we splice
/// the blocks in textually, right before the first `BEGIN:VEVENT` (the conventional position, ahead
/// of any component that references them). Already-present TZIDs (e.g. carried by the source ICS on a
/// patch) are skipped to avoid duplicates. Uses CRLF line endings to match `icalendar`'s output.
fn inject_missing_vtimezones(ics: String, specs: &[VTimeZoneSpec]) -> String {
    if specs.is_empty() {
        return ics;
    }

    let existing = existing_vtimezone_tzids(&ics);
    let mut emitted: HashSet<&str> = HashSet::new();
    let mut blocks = String::new();
    for spec in specs {
        if existing.contains(&spec.tzid) || !emitted.insert(spec.tzid.as_str()) {
            continue;
        }
        blocks.push_str(&build_vtimezone(spec));
    }

    if blocks.is_empty() {
        return ics;
    }

    match ics.find("BEGIN:VEVENT") {
        Some(index) => {
            let mut out = String::with_capacity(ics.len() + blocks.len());
            out.push_str(&ics[..index]);
            out.push_str(&blocks);
            out.push_str(&ics[index..]);
            out
        }
        None => ics,
    }
}

/// Collect the `TZID`s already declared by `VTIMEZONE` components in `ics`.
fn existing_vtimezone_tzids(ics: &str) -> HashSet<String> {
    let mut tzids = HashSet::new();
    let mut in_vtimezone = false;
    for line in ics.lines() {
        let line = line.trim_end_matches(['\r', '\n']);
        match line {
            "BEGIN:VTIMEZONE" => in_vtimezone = true,
            "END:VTIMEZONE" => in_vtimezone = false,
            _ if in_vtimezone => {
                // Accept both `TZID:VALUE` (RFC bare form) and `TZID;PARAM=x:VALUE` (with
                // property parameters, e.g. `TZID;X-RICAL-TZSOURCE=zoneinfo:Europe/Paris`).
                if let Some(tzid) = line.strip_prefix("TZID:") {
                    tzids.insert(tzid.to_string());
                } else if let Some(rest) = line.strip_prefix("TZID;") {
                    if let Some((_, tzid)) = rest.split_once(':') {
                        tzids.insert(tzid.to_string());
                    }
                }
            }
            _ => {}
        }
    }
    tzids
}

/// Render a minimal single-offset `VTIMEZONE` block (one static `STANDARD` sub-component). CRLF-terminated.
fn build_vtimezone(spec: &VTimeZoneSpec) -> String {
    format!(
        "BEGIN:VTIMEZONE\r\n\
         TZID:{tzid}\r\n\
         BEGIN:STANDARD\r\n\
         DTSTART:19700101T000000\r\n\
         TZOFFSETFROM:{offset}\r\n\
         TZOFFSETTO:{offset}\r\n\
         END:STANDARD\r\n\
         END:VTIMEZONE\r\n",
        tzid = spec.tzid,
        offset = spec.offset,
    )
}

/// Refresh the revision metadata: set SEQUENCE (bump existing, else 0) and DTSTAMP/LAST-MODIFIED.
fn bump_revision(event: &mut icalendar::Event, stamp: &str) {
    let next_sequence = match event
        .property_value("SEQUENCE")
        .and_then(|value| value.trim().parse::<u32>().ok())
    {
        Some(current) => {
            event.remove_property("SEQUENCE");
            current + 1
        }
        None => 0,
    };
    event.add_property("SEQUENCE", next_sequence.to_string());
    refresh_stamp(event, stamp);
}

/// Set DTSTAMP/LAST-MODIFIED to `stamp`.
pub(crate) fn refresh_stamp(event: &mut icalendar::Event, stamp: &str) {
    event.remove_property("DTSTAMP");
    event.add_property("DTSTAMP", stamp);
    event.remove_property("LAST-MODIFIED");
    event.add_property("LAST-MODIFIED", stamp);
}

fn set_or_clear(event: &mut icalendar::Event, key: &str, value: Option<&str>) {
    event.remove_property(key);
    if let Some(value) = value {
        event.add_property(key, value);
    }
}

/// The first VEVENT without a `RECURRENCE-ID` (the recurrence master), else the first VEVENT.
///
/// `RRULE` and every edited field belong to the master, never to a detached override instance
/// (RFC 5545 §3.8.4.4). Returns an index (not a reference) so callers can take a fresh mutable
/// borrow of the chosen component.
fn master_vevent_index(calendar: &Calendar) -> Option<usize> {
    let mut first_vevent = None;
    for (index, component) in calendar.components.iter().enumerate() {
        if let CalendarComponent::Event(event) = component {
            if event.property_value("RECURRENCE-ID").is_none() {
                return Some(index);
            }
            first_vevent.get_or_insert(index);
        }
    }
    first_vevent
}

/// The recurrence master VEVENT (see [`master_vevent_index`]), or `None` when the calendar has none.
pub(crate) fn master_vevent(calendar: &Calendar) -> Option<&icalendar::Event> {
    match &calendar.components[master_vevent_index(calendar)?] {
        CalendarComponent::Event(event) => Some(event),
        _ => None,
    }
}

/// Zero-based position of the VEVENT at `index` among all VEVENTs (ignoring non-VEVENT components).
///
/// The textual alarm splicing/stripping helpers address a VEVENT by this ordinal, so field edits and
/// alarm edits stay aligned on the same VEVENT regardless of surrounding VTIMEZONE/override components.
fn vevent_ordinal(calendar: &Calendar, index: usize) -> usize {
    calendar.components[..index]
        .iter()
        .filter(|component| matches!(component, CalendarComponent::Event(_)))
        .count()
}

/// Apply an `RRULE` change to the recurrence master (mirrors [`apply_color_change`]).
fn apply_recurrence_change(event: &mut icalendar::Event, change: &RecurrenceChange) {
    match change {
        RecurrenceChange::Unchanged => {}
        RecurrenceChange::Set { rrule } => set_or_clear(event, "RRULE", Some(rrule)),
        RecurrenceChange::Cleared => set_or_clear(event, "RRULE", None),
    }
}

/// Apply an `EXDATE`/`RDATE` change to the recurrence master.
///
/// Both are multi-valued properties, so they live in `multi_properties` and need the `*_multi_*`
/// accessors — [`set_or_clear`] would silently miss them. Empty lines (and lines with no value) are
/// skipped so we never emit a valueless `EXDATE:`.
fn apply_date_list_change(event: &mut icalendar::Event, key: &str, change: &DateListChange) {
    let lines: &[DateListLine] = match change {
        DateListChange::Unchanged => return,
        DateListChange::Set { lines } => lines,
        DateListChange::Cleared => &[],
    };

    event.remove_multi_property(key);
    for line in lines.iter().filter(|line| !line.values.is_empty()) {
        event.append_multi_property(date_list_property(key, line));
    }
}

/// Build one `EXDATE`/`RDATE` line: comma-separated values, with `TZID` / `VALUE=DATE` as needed.
fn date_list_property(key: &str, line: &DateListLine) -> Property {
    let mut prop = Property::new(key, &line.values.join(","));
    if line.is_date_only {
        prop.add_parameter("VALUE", "DATE");
    } else if let Some(tzid) = &line.tzid {
        prop.add_parameter("TZID", tzid);
    }
    prop.done()
}

/// Apply a [`ColorChange`] onto the VEVENT (see [`ColorChange`] for the semantics of each variant).
fn apply_color_change(event: &mut icalendar::Event, change: &ColorChange) {
    match change {
        ColorChange::Unchanged => {}
        ColorChange::Set { hex } => {
            event.remove_property("COLOR");
            event.remove_property("X-INFOMANIAK-COLOR");
            event.add_property("X-INFOMANIAK-COLOR", hex);
        }
        ColorChange::Cleared => {
            event.remove_property("COLOR");
            event.remove_property("X-INFOMANIAK-COLOR");
        }
    }
}

/// Apply a [`ClassificationChange`] onto the VEVENT (see [`ClassificationChange`] for the semantics of each variant).
fn apply_classification_change(event: &mut icalendar::Event, change: &ClassificationChange) {
    match change {
        ClassificationChange::Unchanged => {}
        ClassificationChange::Set { value } => set_or_clear(event, "CLASS", Some(value)),
        ClassificationChange::Cleared => set_or_clear(event, "CLASS", None),
    }
}

/// Returns true if the given status code indicates that the item is a truncation marker.
fn is_truncation_marker(status: Option<&str>) -> bool {
    status.and_then(|status| {
        status.split_ascii_whitespace().find_map(|part| {
            part.parse::<u16>().ok().filter(|code| (100..=599).contains(code))
        })
    }) == Some(507)
}

/// Fetch all events (iCalendar resources) inside a calendar.
#[uniffi::export(async_runtime = "tokio")]
pub async fn fetch_events(account: DavAccount, calendar_url: &str) -> Result<Vec<EventEntry>, CaldavError> {
    let cli = client(&account)?;

    let objects = cli.calendar_query_timerange(calendar_url, "VEVENT", None, None, true, None)
        .await.map_err(|error| map_fast_dav_error("Query", error))?;

    Ok(objects
        .into_iter()
        .filter_map(|obj| {
            let etag = obj.etag.unwrap_or_default();
            obj.calendar_data
                .and_then(|data| parse_ics(obj.href, etag, data))
        })
        .collect())
}

/// Fetch events overlapping a specific UTC iCalendar time range.
#[uniffi::export(async_runtime = "tokio")]
pub async fn calendar_query_timerange(
    account: DavAccount,
    calendar_url: &str,
    start: &str,
    end: &str,
) -> Result<Vec<EventEntry>, CaldavError> {
    let cli = client(&account)?;

    let objects = cli
        .calendar_query_timerange(calendar_url, "VEVENT", Some(start), Some(end), true, None)
        .await
        .map_err(|e| map_fast_dav_error("CalendarQueryTimeRange", e))?;

    Ok(objects
        .into_iter()
        .filter_map(|obj| {
            let etag = obj.etag.unwrap_or_default();
            obj.calendar_data.and_then(|data| parse_ics(obj.href, etag, data))
        })
        .collect())
}

/// Fetch only hrefs and etags for events overlapping a UTC iCalendar time range.
#[uniffi::export(async_runtime = "tokio")]
pub async fn calendar_query_timerange_refs(
    account: DavAccount,
    calendar_url: &str,
    start: &str,
    end: &str,
) -> Result<Vec<EventResourceRef>, CaldavError> {
    let cli = client(&account)?;

    let objects = cli
        .calendar_query_timerange(calendar_url, "VEVENT", Some(start), Some(end), false, None)
        .await
        .map_err(|e| map_fast_dav_error("CalendarQueryTimeRangeRefs", e))?;

    Ok(objects
        .into_iter()
        .map(|obj| EventResourceRef {
            href: obj.href,
            etag: obj.etag.unwrap_or_default(),
        })
        .collect())
}

/// Incrementally synchronize a calendar collection using WebDAV `sync-collection`.
#[uniffi::export(async_runtime = "tokio")]
pub async fn sync_collection(
    account: DavAccount,
    calendar_url: &str,
    sync_token: Option<String>,
) -> Result<EventSyncDelta, CaldavError> {
    let cli = client(&account)?;

    let result = cli
        .sync_collection(calendar_url, sync_token.as_deref(), None, false, None)
        .await
        .map_err(|error| map_fast_dav_error("SyncCollection", error))?;

    let items = result
        .items
        .into_iter()
        .filter(|item| !is_truncation_marker(item.status.as_deref()))
        .map(|item| EventChangeRef {
            href: item.href,
            is_deleted: item.is_deleted,
        })
        .collect();

    Ok(EventSyncDelta {
        sync_token: result.sync_token,
        items
    })
}

/// Fetch a set of events by href using CalDAV `calendar-multiget`.
#[uniffi::export(async_runtime = "tokio")]
pub async fn calendar_multiget(
    account: DavAccount,
    calendar_url: &str,
    hrefs: Vec<String>,
) -> Result<Vec<EventEntry>, CaldavError> {
    if hrefs.is_empty() {
        return Ok(Vec::new());
    }

    let cli = client(&account)?;

    let objects = cli
        .calendar_multiget(calendar_url, hrefs.iter().map(String::as_str), true, None)
        .await
        .map_err(|e| map_fast_dav_error("CalendarMultiGet", e))?;

    Ok(objects
        .into_iter()
        .filter_map(|obj| {
            let etag = obj.etag.unwrap_or_default();
            obj.calendar_data
                .and_then(|data| parse_ics(obj.href, etag, data))
        })
        .collect())
}

/// `fast-dav-rs` conditional writes take no extra header, so the event writes carrying this one are rebuilt here:
/// once https://github.com/Goopil/fast-dav-rs/issues/288 lands, use them instead of [`event_put_headers`],
/// [`event_delete_headers`] and [`send_event_put`].
const NOTIFY_ATTENDEES_HEADER: &str = "X-Infomaniak-Notify-Attendees";

/// Precondition guarding an event `PUT` against overwriting a concurrent change.
pub(crate) enum PutPrecondition<'a> {
    Absent,
    Matches { etag: &'a str },
}

pub(crate) fn event_put_headers(
    context: &str,
    ics_data: &str,
    precondition: PutPrecondition,
    notify_attendees: bool,
) -> Result<HeaderMap, CaldavError> {
    validate_icalendar(ics_data.as_bytes()).map_err(|error| map_fast_dav_error(context, error))?;

    let mut headers = HeaderMap::new();
    let content_type = HeaderValue::from_str(&format!("{ICAL_CONTENT_TYPE}; version=2.0"))
        .map_err(|error| bridge_error(context, error))?;
    headers.insert(header::CONTENT_TYPE, content_type);
    let (name, value) = match precondition {
        PutPrecondition::Absent => (header::IF_NONE_MATCH, HeaderValue::from_static("*")),
        PutPrecondition::Matches { etag } => (header::IF_MATCH, strong_etag_value(context, etag)?),
    };
    headers.insert(name, value);
    insert_notify_attendees(&mut headers, notify_attendees);
    Ok(headers)
}

pub(crate) fn event_delete_headers(context: &str, etag: &str, notify_attendees: bool) -> Result<HeaderMap, CaldavError> {
    let mut headers = HeaderMap::new();
    headers.insert(header::IF_MATCH, strong_etag_value(context, etag)?);
    insert_notify_attendees(&mut headers, notify_attendees);
    Ok(headers)
}

fn insert_notify_attendees(headers: &mut HeaderMap, notify_attendees: bool) {
    headers.insert(NOTIFY_ATTENDEES_HEADER, HeaderValue::from_static(if notify_attendees { "true" } else { "false" }));
}

fn strong_etag_value(context: &str, etag: &str) -> Result<HeaderValue, CaldavError> {
    let etag = normalize_etag(etag);
    if etag.is_empty() || etag.starts_with("W/") || etag.contains('"') {
        return Err(bridge_error(context, format!("invalid etag for If-Match: {etag}")));
    }
    HeaderValue::from_str(&format!("\"{etag}\"")).map_err(|error| bridge_error(context, error))
}

pub(crate) async fn send_event_put(
    account: &DavAccount,
    context: &str,
    path: &str,
    headers: HeaderMap,
    ics_data: &str,
) -> Result<Response<bytes::Bytes>, CaldavError> {
    let cli = client(account)?;
    let body = bytes::Bytes::from(ics_data.as_bytes().to_vec());
    cli.send(Method::PUT, path, headers, Some(body), None)
        .await.map_err(|error| map_fast_dav_error(context, error))
}

async fn put_event(
    account: &DavAccount,
    context: &str,
    path: &str,
    ics_data: &str,
    precondition: PutPrecondition<'_>,
    notify_attendees: bool,
) -> Result<String, CaldavError> {
    let headers = event_put_headers(context, ics_data, precondition, notify_attendees)?;
    let resp = send_event_put(account, context, path, headers, ics_data).await?;
    ensure_success(context, &resp)?;
    let etag = resp.headers()
        .get("etag")
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default();
    Ok(normalize_etag(etag))
}

/// Create a new event. Returns the server-assigned URL + etag.
#[uniffi::export(async_runtime = "tokio")]
pub async fn create_event(
    account: DavAccount,
    calendar_url: &str,
    ics_data: &str,
    notify_attendees: bool,
) -> Result<EventResourceRef, CaldavError> {
    let uid = uuid::Uuid::new_v4();
    let path = format!("{}/{uid}.ics", calendar_url.trim_end_matches('/'));
    let etag = put_event(&account, "Create", &path, ics_data, PutPrecondition::Absent, notify_attendees).await?;
    Ok(EventResourceRef { href: path, etag })
}

/// Update an existing event (identified by its URL + etag for conflict detection).
#[uniffi::export(async_runtime = "tokio")]
pub async fn update_event(
    account: DavAccount,
    event_url: &str,
    etag: &str,
    ics_data: &str,
    notify_attendees: bool,
) -> Result<EventResourceRef, CaldavError> {
    let precondition = PutPrecondition::Matches { etag };
    let new_etag = put_event(&account, "Update", event_url, ics_data, precondition, notify_attendees).await?;
    Ok(EventResourceRef { href: event_url.to_string(), etag: new_etag })
}

/// Delete an event (identified by its URL + etag).
#[uniffi::export(async_runtime = "tokio")]
pub async fn delete_event(
    account: DavAccount,
    event_url: &str,
    etag: &str,
    notify_attendees: bool,
) -> Result<(), CaldavError> {
    let cli = client(&account)?;
    let headers = event_delete_headers("Delete", etag, notify_attendees)?;
    let resp = cli.send(Method::DELETE, event_url, headers, None, None).await
        .map_err(|error| map_fast_dav_error("Delete", error))?;
    ensure_success("Delete", &resp)
}
