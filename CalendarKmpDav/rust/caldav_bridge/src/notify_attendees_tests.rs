use crate::events::{event_delete_headers, event_put_headers, PutPrecondition};

const ICS: &str = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//tests//EN\r\nBEGIN:VEVENT\r\nUID:test\r\nDTSTAMP:20260916T120000Z\r\nDTSTART:20260916T120000Z\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";

fn header(headers: &http::HeaderMap, name: &str) -> Option<String> {
    headers.get(name).map(|value| value.to_str().unwrap().to_string())
}

#[test]
fn notify_attendees_header_reflects_the_choice() {
    let notified = event_put_headers("Create", ICS, PutPrecondition::Absent, true).unwrap();
    let silent = event_put_headers("Create", ICS, PutPrecondition::Absent, false).unwrap();

    assert_eq!(Some("true".to_string()), header(&notified, "X-Infomaniak-Notify-Attendees"));
    assert_eq!(Some("false".to_string()), header(&silent, "X-Infomaniak-Notify-Attendees"));
}

#[test]
fn create_only_succeeds_when_the_resource_is_absent() {
    let headers = event_put_headers("Create", ICS, PutPrecondition::Absent, true).unwrap();

    assert_eq!(Some("*".to_string()), header(&headers, "If-None-Match"));
    assert_eq!(None, header(&headers, "If-Match"));
    assert_eq!(Some("text/calendar; charset=utf-8; version=2.0".to_string()), header(&headers, "Content-Type"));
}

#[test]
fn update_quotes_the_stored_etag() {
    let bare = event_put_headers("Update", ICS, PutPrecondition::Matches { etag: "abc" }, true).unwrap();
    let quoted = event_put_headers("Update", ICS, PutPrecondition::Matches { etag: "\"abc\"" }, true).unwrap();

    assert_eq!(Some("\"abc\"".to_string()), header(&bare, "If-Match"));
    assert_eq!(Some("\"abc\"".to_string()), header(&quoted, "If-Match"));
    assert_eq!(None, header(&bare, "If-None-Match"));
}

#[test]
fn update_rejects_an_etag_that_can_never_match() {
    assert!(event_put_headers("Update", ICS, PutPrecondition::Matches { etag: "" }, true).is_err());
    assert!(event_put_headers("Update", ICS, PutPrecondition::Matches { etag: "W/\"abc\"" }, true).is_err());
}

#[test]
fn invalid_icalendar_is_rejected_before_sending() {
    assert!(event_put_headers("Create", "not a calendar", PutPrecondition::Absent, true).is_err());
}

#[test]
fn delete_quotes_the_stored_etag_and_carries_the_notify_choice() {
    let headers = event_delete_headers("Delete", "abc", false).unwrap();

    assert_eq!(Some("\"abc\"".to_string()), header(&headers, "If-Match"));
    assert_eq!(Some("false".to_string()), header(&headers, "X-Infomaniak-Notify-Attendees"));
}

#[test]
fn delete_rejects_an_etag_that_can_never_match() {
    assert!(event_delete_headers("Delete", "", true).is_err());
    assert!(event_delete_headers("Delete", "W/\"abc\"", true).is_err());
}
