//! Infomaniak scheduled absences, carried by `X-INFOMANIAK-SCHEDULED-ABSENCE*` properties.

use icalendar::parser;
use crate::events::{parse_ics, raw_text_prop};
use crate::models::ScheduledAbsenceEntry;

pub(crate) fn parse_scheduled_absence_component(component: &parser::Component<'_>) -> Option<ScheduledAbsenceEntry> {
    let id = raw_text_prop(component, "X-INFOMANIAK-SCHEDULED-ABSENCE").filter(|id| !id.is_empty())?;
    let property = |name: &str| raw_text_prop(component, name).filter(|value| !value.is_empty());

    Some(ScheduledAbsenceEntry {
        id,
        status_emoji: property("X-INFOMANIAK-SCHEDULED-ABSENCE-STATUS-EMOJI"),
        status_text: property("X-INFOMANIAK-SCHEDULED-ABSENCE-STATUS-TEXT"),
        auto_reply_content: property("X-INFOMANIAK-SCHEDULED-ABSENCE-AUTO-REPLY-CONTENT"),
        auto_decline_invitation: property("X-INFOMANIAK-SCHEDULED-ABSENCE-AUTO-DECLINE-INVITATION")
            .is_some_and(|value| value == "1" || value.eq_ignore_ascii_case("TRUE")),
    })
}

#[uniffi::export]
pub fn parse_scheduled_absence(ics_data: &str) -> Option<ScheduledAbsenceEntry> {
    parse_ics(String::new(), String::new(), ics_data.to_string())?.scheduled_absence
}
