use http::{Response, StatusCode};
use crate::import_write::{import_put_headers, is_already_held, prepare_import_ics, resource_name};
use crate::models::ImportCleanup;

const KEEP_ALL: ImportCleanup = ImportCleanup { drops_rrule: false, drops_rdates: false, drops_exdates: false };

fn event_with(properties: &str) -> String {
    format!(
        "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//tests//EN\r\nBEGIN:VEVENT\r\nUID:event-1\r\nDTSTART:20260916T120000Z\r\n{properties}END:VEVENT\r\nEND:VCALENDAR\r\n"
    )
}

#[test]
fn drops_the_period_rdates_only() {
    let ics = event_with("RDATE;VALUE=PERIOD:20260917T120000Z/PT1H\r\nRDATE:20260918T120000Z\r\n");

    let event = prepare_import_ics(&ics, KEEP_ALL).unwrap();

    assert!(!event.ics_data.contains("PERIOD"));
    assert_eq!(event.rdates.iter().map(|date| date.value.as_str()).collect::<Vec<_>>(), ["20260918T120000Z"]);
}

#[test]
fn drops_the_recurrence_properties_it_is_told_to() {
    let ics = event_with("RRULE:FREQ=SECONDLY;BYEASTER=1\r\nRDATE:20260918T120000Z\r\nEXDATE:20260923T120000Z\r\n");

    let event = prepare_import_ics(&ics, ImportCleanup { drops_rrule: true, drops_rdates: false, drops_exdates: true }).unwrap();

    assert!(event.rrule.is_none());
    assert_eq!(event.rdates.len(), 1);
    assert!(event.exdates.is_empty());
}

#[test]
fn marks_the_organizer_and_attendees_scheduled_by_the_client() {
    let ics = event_with(concat!(
        "ORGANIZER;CN=\"Doe; John\":mailto:john@example.com\r\n",
        "ATTENDEE;SCHEDULE-AGENT=SERVER;PARTSTAT=ACCEPTED:mailto:jane@example.com\r\n",
        "BEGIN:VALARM\r\nACTION:EMAIL\r\nATTENDEE:mailto:john@example.com\r\nTRIGGER:-PT15M\r\nSUMMARY:Alarm\r\nDESCRIPTION:Alarm\r\nEND:VALARM\r\n",
    ));

    let ics_data = prepare_import_ics(&ics, KEEP_ALL).unwrap().ics_data.replace("\r\n ", "");

    assert!(ics_data.contains("ORGANIZER;CN=\"Doe; John\";SCHEDULE-AGENT=CLIENT:mailto:john@example.com\r\n"));
    assert!(ics_data.contains("ATTENDEE;PARTSTAT=ACCEPTED;SCHEDULE-AGENT=CLIENT:mailto:jane@example.com\r\n"));
    assert!(ics_data.contains("ATTENDEE:mailto:john@example.com\r\n"));
}

#[test]
fn applies_to_the_overrides_too() {
    let ics = event_with(concat!(
        "RRULE:FREQ=DAILY\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\nUID:event-1\r\nRECURRENCE-ID:20260917T120000Z\r\n",
        "DTSTART:20260917T130000Z\r\nATTENDEE:mailto:jane@example.com\r\n",
    ));

    let event = prepare_import_ics(&ics, KEEP_ALL).unwrap();

    assert_eq!(event.overrides.len(), 1);
    assert!(event.ics_data.contains("ATTENDEE;SCHEDULE-AGENT=CLIENT:mailto:jane@example.com"));
}

#[test]
fn percent_encodes_the_uid_into_a_resource_name() {
    assert_eq!(resource_name("a.b-c_d~1"), "a.b-c_d~1");
    assert_eq!(resource_name("040000008200E0/x@y z"), "040000008200E0%2Fx%40y%20z");
    assert_eq!(resource_name("é"), "%C3%A9");
}

#[test]
fn reads_an_existing_resource_or_uid_as_already_held() {
    let response = |status: StatusCode, body: &str| Response::builder().status(status).body(bytes::Bytes::from(body.to_string())).unwrap();
    let uid_conflict = "<D:error xmlns:D=\"DAV:\" xmlns:C=\"urn:ietf:params:xml:ns:caldav\"><C:no-uid-conflict/></D:error>";

    assert!(is_already_held(&response(StatusCode::PRECONDITION_FAILED, "")));
    assert!(is_already_held(&response(StatusCode::FORBIDDEN, uid_conflict)));
    assert!(is_already_held(&response(StatusCode::CONFLICT, uid_conflict)));
    assert!(!is_already_held(&response(StatusCode::FORBIDDEN, "")));
    assert!(!is_already_held(&response(StatusCode::CREATED, "")));
}

#[test]
fn import_creates_the_event_without_notifying_the_attendees() {
    let headers = import_put_headers(&event_with("")).unwrap();

    assert_eq!(headers.get("X-Infomaniak-Notify-Attendees").unwrap(), "false");
    assert_eq!(headers.get("If-None-Match").unwrap(), "*");
}
