use crate::events::parse_ics;

fn uid_of(vevent_lines: &str) -> String {
    let ics = format!("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n{vevent_lines}DTSTART:20260916T120000Z\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n");
    parse_ics(String::new(), String::new(), ics).expect("event should parse").uid
}

#[test]
fn reads_the_uid_of_the_event() {
    assert_eq!("event-1", uid_of("UID:event-1\r\nSUMMARY:Lunch\r\n"));
}

#[test]
fn unfolds_a_folded_uid() {
    assert_eq!("0123456789abcdef0123456789end", uid_of("UID:0123456789abcdef\r\n 0123456789\r\n\tend\r\n"));
}

#[test]
fn ignores_the_uids_of_other_components() {
    let ics = "BEGIN:VCALENDAR\r\nBEGIN:VTODO\r\nUID:todo\r\nEND:VTODO\r\nBEGIN:VEVENT\r\nBEGIN:VALARM\r\nUID:alarm\r\nEND:VALARM\r\nUID;X-PARAM=1:event\r\nDTSTART:20260916T120000Z\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";

    assert_eq!("event", parse_ics(String::new(), String::new(), ics.to_string()).expect("event should parse").uid);
}

#[test]
fn reads_the_value_after_quoted_parameters() {
    assert_eq!("event-1", uid_of("UID;X-SOURCE=\"urn:test\":event-1\r\n"));
}

#[test]
fn keeps_surrounding_spaces() {
    assert_eq!("  spaced  ", uid_of("UID:  spaced  \r\n"));
}

#[test]
fn decodes_text_escapes() {
    assert_eq!("a;b,c\\d\ne\nf", uid_of("UID:a\\;b\\,c\\\\d\\ne\\Nf\r\n"));
}

#[test]
fn is_empty_without_uid() {
    assert_eq!("", uid_of("SUMMARY:No uid\r\n"));
}
