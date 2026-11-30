//! Writing an event split from an imported iCalendar file (see [`crate::import::split_ics`]).

use icalendar::parser::unfold;
use crate::error::CaldavError;
use crate::events::reparse_edited;
use crate::ical_components::VEVENT;
use crate::import::{property_name, push_folded_line};
use crate::models::{EventEntry, ImportCleanup};

/// Rewrite an imported event so the app reads all of it and the server sends no invitation: drops
/// the `RDATE`s of `VALUE=PERIOD` and the recurrence properties [`ImportCleanup`] designates, and
/// marks `ORGANIZER` and `ATTENDEE`s `SCHEDULE-AGENT=CLIENT` (RFC 6638 §7.1).
#[uniffi::export]
pub fn prepare_import_ics(ics_data: &str, cleanup: ImportCleanup) -> Result<EventEntry, CaldavError> {
    let mut out = String::new();
    let mut open_components: Vec<String> = Vec::new();
    for line in unfold(ics_data).lines().map(|line| line.trim_end_matches('\r')).filter(|line| !line.is_empty()) {
        let name = property_name(line);
        match name.as_str() {
            "BEGIN" => open_components.push(line.split_once(':').map_or("", |(_, value)| value.trim()).to_ascii_uppercase()),
            "END" => {
                open_components.pop();
            }
            _ if open_components.last().is_some_and(|component| component == VEVENT) => {
                let (params, _) = split_content_line(line);
                let is_dropped = match name.as_str() {
                    "RRULE" => cleanup.drops_rrule,
                    "RDATE" => cleanup.drops_rdates || has_param(&params, "VALUE", "PERIOD"),
                    "EXDATE" => cleanup.drops_exdates,
                    _ => false,
                };
                if is_dropped {
                    continue;
                }
                if name == "ORGANIZER" || name == "ATTENDEE" {
                    push_folded_line(&mut out, &with_client_scheduling(line));
                    continue;
                }
            }
            _ => {}
        }
        push_folded_line(&mut out, line);
    }
    reparse_edited(out, "PrepareImport")
}

fn with_client_scheduling(line: &str) -> String {
    let (params, value) = split_content_line(line);
    let mut rebuilt: Vec<&str> = params.into_iter().filter(|param| !param_key(param).eq_ignore_ascii_case("SCHEDULE-AGENT")).collect();
    rebuilt.push("SCHEDULE-AGENT=CLIENT");
    format!("{}:{value}", rebuilt.join(";"))
}

/// The name and parameters of a content line, then its value, ignoring separators within quotes.
fn split_content_line(line: &str) -> (Vec<&str>, &str) {
    let mut segments = Vec::new();
    let mut segment_start = 0;
    let mut is_quoted = false;
    for (index, character) in line.char_indices() {
        match character {
            '"' => is_quoted = !is_quoted,
            ';' if !is_quoted => {
                segments.push(&line[segment_start..index]);
                segment_start = index + 1;
            }
            ':' if !is_quoted => {
                segments.push(&line[segment_start..index]);
                return (segments, &line[index + 1..]);
            }
            _ => {}
        }
    }
    segments.push(&line[segment_start..]);
    (segments, "")
}

fn param_key(param: &str) -> &str {
    param.split_once('=').map_or(param, |(key, _)| key).trim()
}

fn has_param(params: &[&str], key: &str, value: &str) -> bool {
    params.iter().skip(1).any(|param| {
        param.split_once('=').is_some_and(|(name, val)| name.trim().eq_ignore_ascii_case(key) && val.trim().eq_ignore_ascii_case(value))
    })
}
