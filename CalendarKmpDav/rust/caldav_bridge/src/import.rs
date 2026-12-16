//! Splitting an imported iCalendar file into one CalDAV resource per event (RFC 4791 §4.1).

use std::collections::{HashMap, HashSet};
use icalendar::parser::{self, read_calendar, unfold};
use crate::error::{bridge_error, CaldavError};
use crate::events::{parse_ics, raw_prop, raw_text_prop};
use crate::ical_components::{push_begin, push_end, VEVENT};
use crate::models::IcsSplit;

const VCALENDAR: &str = "VCALENDAR";
const VTIMEZONE: &str = "VTIMEZONE";
const UID: &str = "UID";
const MAX_LINE_OCTETS: usize = 75;

/// Split `ics_data` into one entry per `UID`, each carrying the resource to create: its VEVENTs, the
/// VTIMEZONEs they reference and the calendar properties but `METHOD`. Each VCALENDAR is split on its
/// own. A VEVENT without `UID` gets one. Only the first master of a `UID` is kept.
#[uniffi::export]
pub fn split_ics(ics_data: &str) -> Result<IcsSplit, CaldavError> {
    let unfolded = unfold(ics_data);
    let calendars = read_calendars(&unfolded);
    if calendars.is_empty() {
        read_calendar(&unfolded).map_err(|error| bridge_error("SplitIcs", error))?;
    }

    let mut split = IcsSplit { events: Vec::new(), skipped_duplicate_count: 0, unreadable_count: 0 };
    let mut previous_uids = HashSet::new();
    let mut first_error = None;
    let mut is_any_read = false;
    for calendar in calendars {
        match read_calendar(&calendar.text) {
            Ok(parsed) => {
                is_any_read = true;
                split_calendar(&calendar, &parsed.components, &mut previous_uids, &mut split);
            }
            Err(error) => {
                split.unreadable_count += calendar.events.len() as u32;
                first_error.get_or_insert(error);
            }
        }
    }
    match first_error {
        Some(error) if !is_any_read => Err(bridge_error("SplitIcs", error)),
        _ => Ok(split),
    }
}

struct RawCalendar {
    text: String,
    properties: Vec<String>,
    timezones: Vec<Vec<String>>,
    events: Vec<Vec<String>>,
}

#[derive(Default)]
struct EventGroup {
    uid: String,
    events: Vec<Vec<String>>,
    tzids: Vec<String>,
    has_master: bool,
}

fn split_calendar(raw: &RawCalendar, components: &[parser::Component<'_>], previous_uids: &mut HashSet<String>, split: &mut IcsSplit) {
    let parsed_events: Vec<_> = components.iter().filter(|component| is_named(component, VEVENT)).collect();
    let parsed_timezones: Vec<_> = components.iter().filter(|component| is_named(component, VTIMEZONE)).collect();
    if parsed_events.len() != raw.events.len() || parsed_timezones.len() != raw.timezones.len() {
        split.unreadable_count += raw.events.len() as u32;
        return;
    }
    let timezones_by_tzid: HashMap<String, &Vec<String>> = parsed_timezones
        .iter()
        .zip(&raw.timezones)
        .filter_map(|(timezone, lines)| Some((raw_text_prop(timezone, "TZID")?, lines)))
        .collect();

    let mut groups: Vec<EventGroup> = Vec::new();
    let mut group_index_by_uid: HashMap<String, usize> = HashMap::new();
    for (lines, event) in raw.events.iter().zip(parsed_events) {
        let mut lines = lines.clone();
        let uid = match raw_text_prop(event, UID).filter(|uid| !uid.is_empty()) {
            Some(uid) => uid,
            None => give_uid(&mut lines),
        };
        if previous_uids.contains(&uid) {
            split.skipped_duplicate_count += 1;
            continue;
        }
        let index = *group_index_by_uid.entry(uid.clone()).or_insert_with(|| {
            groups.push(EventGroup { uid, ..EventGroup::default() });
            groups.len() - 1
        });
        let group = &mut groups[index];
        let is_master = raw_prop(event, "RECURRENCE-ID").is_none();
        if is_master && group.has_master {
            split.skipped_duplicate_count += 1;
            continue;
        }
        group.has_master |= is_master;
        let tzids = event.properties.iter().flat_map(|property| &property.params).filter_map(|param| {
            param.key.as_str().eq_ignore_ascii_case("TZID").then(|| param.val.as_ref().map(|tzid| tzid.as_str().to_string())).flatten()
        });
        for tzid in tzids {
            if !group.tzids.contains(&tzid) {
                group.tzids.push(tzid);
            }
        }
        group.events.push(lines);
    }

    for group in groups {
        let timezones = group.tzids.iter().filter_map(|tzid| timezones_by_tzid.get(tzid).copied());
        let resource = build_resource(&raw.properties, timezones, &group.events);
        match parse_ics(String::new(), String::new(), resource) {
            Some(event) => {
                previous_uids.insert(group.uid);
                split.events.push(event);
            }
            None => split.unreadable_count += group.events.len() as u32,
        }
    }
}

/// Generate a `UID` for a VEVENT, replacing its empty one if any.
fn give_uid(lines: &mut Vec<String>) -> String {
    let uid = uuid::Uuid::new_v4().to_string();
    let uid_line = format!("{UID}:{uid}");
    let mut depth = 0;
    let existing = lines.iter().position(|line| match property_name(line).as_str() {
        "BEGIN" => {
            depth += 1;
            false
        }
        "END" => {
            depth -= 1;
            false
        }
        name => depth == 1 && name == UID,
    });
    match existing {
        Some(index) => lines[index] = uid_line,
        None => lines.insert(1, uid_line),
    }
    uid
}

/// The VCALENDARs of `unfolded`, keeping the original content lines of their components.
fn read_calendars(unfolded: &str) -> Vec<RawCalendar> {
    let mut calendars = Vec::new();
    let mut open_components: Vec<String> = Vec::new();
    let mut component: Vec<String> = Vec::new();

    for line in unfolded.lines().map(|line| line.trim_end_matches('\r')).filter(|line| !line.is_empty()) {
        let name = property_name(line);
        if name == "BEGIN" {
            let opened = line.split_once(':').map_or("", |(_, value)| value.trim()).to_ascii_uppercase();
            if open_components.is_empty() && opened == VCALENDAR {
                calendars.push(RawCalendar { text: String::new(), properties: Vec::new(), timezones: Vec::new(), events: Vec::new() });
            }
            open_components.push(opened);
        }
        let in_calendar = open_components.first().is_some_and(|root| root == VCALENDAR);
        if in_calendar {
            if let Some(calendar) = calendars.last_mut() {
                calendar.text.push_str(line);
                calendar.text.push_str("\r\n");
            }
        }
        if open_components.len() >= 2 {
            component.push(line.to_string());
        } else if open_components.len() == 1 && in_calendar && name != "BEGIN" && name != "END" && name != "METHOD" {
            if let Some(calendar) = calendars.last_mut() {
                calendar.properties.push(line.to_string());
            }
        }
        if name == "END" {
            let closed = open_components.pop();
            if open_components.len() == 1 {
                let lines = std::mem::take(&mut component);
                match (in_calendar, closed.as_deref(), calendars.last_mut()) {
                    (true, Some(VEVENT), Some(calendar)) => calendar.events.push(lines),
                    (true, Some(VTIMEZONE), Some(calendar)) => calendar.timezones.push(lines),
                    _ => {}
                }
            }
        }
    }
    calendars
}

fn build_resource<'a>(
    calendar_properties: &'a [String],
    timezones: impl Iterator<Item = &'a Vec<String>>,
    events: &'a [Vec<String>],
) -> String {
    let mut out = String::new();
    push_begin(&mut out, VCALENDAR);
    for line in calendar_properties.iter().chain(timezones.flatten()).chain(events.iter().flatten()) {
        push_folded_line(&mut out, line);
    }
    push_end(&mut out, VCALENDAR);
    out
}

fn is_named(component: &parser::Component<'_>, name: &str) -> bool {
    component.name.as_str().eq_ignore_ascii_case(name)
}

pub(crate) fn property_name(line: &str) -> String {
    line.split([';', ':']).next().unwrap_or_default().trim().to_ascii_uppercase()
}

pub(crate) fn push_folded_line(out: &mut String, line: &str) {
    let mut line_octets = 0;
    for character in line.chars() {
        if line_octets + character.len_utf8() > MAX_LINE_OCTETS {
            out.push_str("\r\n ");
            line_octets = 1;
        }
        out.push(character);
        line_octets += character.len_utf8();
    }
    out.push_str("\r\n");
}
