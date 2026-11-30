use crate::import_write::prepare_import_ics;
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
