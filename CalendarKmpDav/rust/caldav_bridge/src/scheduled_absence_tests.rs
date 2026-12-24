use crate::events::parse_ics;
use crate::models::ScheduledAbsenceEntry;
use crate::scheduled_absence::parse_scheduled_absence;

const ABSENCE_ID: &str = "4f1c2b9e-0000-0000-0000-000000000001";

fn calendar_with(vevents: &str) -> String {
    format!("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//tests//EN\r\n{vevents}END:VCALENDAR\r\n")
}

fn absence_vevent(properties: &str) -> String {
    format!(
        "BEGIN:VEVENT\r\nUID:event\r\nDTSTART;VALUE=DATE:20261221\r\nDTEND;VALUE=DATE:20261222\r\nSUMMARY:Holidays\r\n\
         X-INFOMANIAK-SCHEDULED-ABSENCE:{ABSENCE_ID}\r\n{properties}END:VEVENT\r\n"
    )
}

fn absence_of(ics: &str) -> Option<ScheduledAbsenceEntry> {
    parse_ics(String::new(), String::new(), ics.to_string()).expect("event should parse").scheduled_absence
}

#[test]
fn event_without_marker_has_no_absence() {
    let ics = calendar_with("BEGIN:VEVENT\r\nUID:event\r\nDTSTART:20261221T100000Z\r\nEND:VEVENT\r\n");

    assert_eq!(None, absence_of(&ics));
}

#[test]
fn every_absence_property_is_read() {
    let ics = calendar_with(&absence_vevent(
        "X-INFOMANIAK-SCHEDULED-ABSENCE-STATUS-EMOJI:palm_tree\r\n\
         X-INFOMANIAK-SCHEDULED-ABSENCE-STATUS-TEXT:Holidays\r\n\
         X-INFOMANIAK-SCHEDULED-ABSENCE-AUTO-REPLY-CONTENT:Back on Monday\\, see you\r\n\
         X-INFOMANIAK-SCHEDULED-ABSENCE-AUTO-DECLINE-INVITATION:1\r\n",
    ));

    let expected = ScheduledAbsenceEntry {
        id: ABSENCE_ID.into(),
        status_emoji: Some("palm_tree".into()),
        status_text: Some("Holidays".into()),
        auto_reply_content: Some("Back on Monday, see you".into()),
        auto_decline_invitation: true,
    };
    assert_eq!(Some(expected), absence_of(&ics));
}

#[test]
fn marker_alone_is_an_absence_without_details() {
    let expected = ScheduledAbsenceEntry {
        id: ABSENCE_ID.into(),
        status_emoji: None,
        status_text: None,
        auto_reply_content: None,
        auto_decline_invitation: false,
    };
    assert_eq!(Some(expected), absence_of(&calendar_with(&absence_vevent(""))));
}

#[test]
fn auto_decline_is_false_unless_enabled() {
    let ics = calendar_with(&absence_vevent("X-INFOMANIAK-SCHEDULED-ABSENCE-AUTO-DECLINE-INVITATION:0\r\n"));

    assert!(!absence_of(&ics).unwrap().auto_decline_invitation);
}

#[test]
fn empty_marker_is_not_an_absence() {
    let ics = calendar_with(
        "BEGIN:VEVENT\r\nUID:event\r\nDTSTART:20261221T100000Z\r\nX-INFOMANIAK-SCHEDULED-ABSENCE:\r\nEND:VEVENT\r\n",
    );

    assert_eq!(None, absence_of(&ics));
}

#[test]
fn absence_is_read_on_the_master_only() {
    let ics = calendar_with(&format!(
        "BEGIN:VEVENT\r\nUID:event\r\nRECURRENCE-ID:20261222T100000Z\r\nDTSTART:20261222T110000Z\r\n\
         X-INFOMANIAK-SCHEDULED-ABSENCE:{ABSENCE_ID}\r\nEND:VEVENT\r\n\
         BEGIN:VEVENT\r\nUID:event\r\nDTSTART:20261221T100000Z\r\nRRULE:FREQ=DAILY;COUNT=3\r\nEND:VEVENT\r\n"
    ));

    assert_eq!(None, absence_of(&ics));
}

#[test]
fn stored_resource_is_parsed_without_fetching() {
    let ics = calendar_with(&absence_vevent("X-INFOMANIAK-SCHEDULED-ABSENCE-STATUS-EMOJI:palm_tree\r\n"));

    assert_eq!(absence_of(&ics), parse_scheduled_absence(&ics));
    assert_eq!(None, parse_scheduled_absence("not an ics"));
}
