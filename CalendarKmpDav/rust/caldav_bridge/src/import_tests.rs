use crate::import::split_ics;

fn calendar_with(components: &str) -> String {
    format!("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//tests//EN\r\nMETHOD:PUBLISH\r\n{components}END:VCALENDAR\r\n")
}

fn vevent(uid: &str, summary: &str) -> String {
    format!("BEGIN:VEVENT\r\nUID:{uid}\r\nDTSTART:20260916T120000Z\r\nSUMMARY:{summary}\r\nEND:VEVENT\r\n")
}

#[test]
fn keeps_the_uid_and_drops_the_method() {
    let entries = split_ics(&calendar_with(&vevent("event-1", "Lunch"))).unwrap().events;

    assert_eq!(entries.len(), 1);
    assert_eq!(entries[0].uid, "event-1");
    assert_eq!(entries[0].content.summary.as_deref(), Some("Lunch"));
    assert!(entries[0].ics_data.contains("PRODID:-//tests//EN\r\n"));
    assert!(!entries[0].ics_data.contains("METHOD"));
}

#[test]
fn splits_the_events_by_uid_in_file_order() {
    let ics = calendar_with(&format!("{}{}", vevent("b", "Second"), vevent("a", "First")));

    let entries = split_ics(&ics).unwrap().events;

    assert_eq!(entries.iter().map(|entry| entry.uid.as_str()).collect::<Vec<_>>(), ["b", "a"]);
    assert!(!entries[0].ics_data.contains("UID:a"));
    assert!(!entries[1].ics_data.contains("UID:b"));
}

#[test]
fn keeps_the_overrides_with_their_master() {
    let override_vevent = "BEGIN:VEVENT\r\nUID:series\r\nRECURRENCE-ID:20260917T120000Z\r\nDTSTART:20260917T140000Z\r\nSUMMARY:Moved\r\nEND:VEVENT\r\n";
    let master = "BEGIN:VEVENT\r\nUID:series\r\nDTSTART:20260916T120000Z\r\nRRULE:FREQ=DAILY;COUNT=3\r\nSUMMARY:Daily\r\nEND:VEVENT\r\n";

    let entries = split_ics(&calendar_with(&format!("{override_vevent}{master}"))).unwrap().events;

    assert_eq!(entries.len(), 1);
    assert_eq!(entries[0].content.summary.as_deref(), Some("Daily"));
    assert_eq!(entries[0].overrides.len(), 1);
}

#[test]
fn keeps_only_the_referenced_timezones() {
    let timezone = |tzid: &str| {
        format!("BEGIN:VTIMEZONE\r\nTZID:{tzid}\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\n")
    };
    let zoned = "BEGIN:VEVENT\r\nUID:zoned\r\nDTSTART;TZID=\"Europe/Zurich\":20260916T120000\r\nEND:VEVENT\r\n";
    let ics = calendar_with(&format!("{}{}{zoned}{}", timezone("Europe/Zurich"), timezone("Asia/Tokyo"), vevent("utc", "Utc")));

    let entries = split_ics(&ics).unwrap().events;

    assert!(entries[0].ics_data.contains("TZID:Europe/Zurich"));
    assert!(!entries[0].ics_data.contains("Asia/Tokyo"));
    assert!(!entries[1].ics_data.contains("VTIMEZONE"));
    assert_eq!(entries[0].content.dtstart_tzid.as_deref(), Some("Europe/Zurich"));
}

#[test]
fn keeps_a_timezone_whose_tzid_is_escaped() {
    let timezone = "BEGIN:VTIMEZONE\r\nTZID:Custom\\,Zone\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\n";
    let zoned = "BEGIN:VEVENT\r\nUID:zoned\r\nDTSTART;TZID=\"Custom,Zone\":20260916T120000\r\nEND:VEVENT\r\n";

    let entries = split_ics(&calendar_with(&format!("{timezone}{zoned}"))).unwrap().events;

    assert!(entries[0].ics_data.contains("TZID:Custom\\,Zone"));
}

#[test]
fn reads_the_tzid_after_a_quoted_parameter_holding_a_semicolon() {
    let timezone = "BEGIN:VTIMEZONE\r\nTZID:Europe/Zurich\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\n";
    let zoned = "BEGIN:VEVENT\r\nUID:zoned\r\nDTSTART;X-LABEL=\"name;TZID=other\";TZID=Europe/Zurich:20260916T120000\r\nEND:VEVENT\r\n";

    let entries = split_ics(&calendar_with(&format!("{timezone}{zoned}"))).unwrap().events;

    assert!(entries[0].ics_data.contains("TZID:Europe/Zurich"));
}

#[test]
fn keeps_apart_the_uids_differing_by_whitespace() {
    let ics = calendar_with(&format!("{}{}", vevent("event", "First"), vevent("event ", "Second")));

    let entries = split_ics(&ics).unwrap().events;

    assert_eq!(entries.iter().map(|entry| entry.uid.as_str()).collect::<Vec<_>>(), ["event", "event "]);
}

#[test]
fn reads_an_escaped_uid_as_text() {
    let ics = calendar_with(&format!("{}{}", vevent("a\\,b", "First"), vevent("a,b", "Second")));

    let split = split_ics(&ics).unwrap();

    assert_eq!(split.events.iter().map(|entry| entry.uid.as_str()).collect::<Vec<_>>(), ["a,b"]);
    assert_eq!(split.skipped_duplicate_count, 1);
}

#[test]
fn gives_a_uid_to_each_event_without_one() {
    let anonymous = "BEGIN:VEVENT\r\nDTSTART:20260916T120000Z\r\nBEGIN:VALARM\r\nUID:alarm\r\nACTION:DISPLAY\r\nTRIGGER:-PT15M\r\nEND:VALARM\r\nEND:VEVENT\r\n";

    let entries = split_ics(&calendar_with(&format!("{anonymous}{anonymous}"))).unwrap().events;

    assert_eq!(entries.len(), 2);
    assert!(!entries[0].uid.is_empty());
    assert_ne!(entries[0].uid, "alarm");
    assert_ne!(entries[0].uid, entries[1].uid);
    assert!(entries[0].ics_data.contains(&format!("UID:{}", entries[0].uid)));
}

#[test]
fn replaces_an_empty_uid() {
    let entries = split_ics(&calendar_with(&vevent("", "Anonymous"))).unwrap().events;

    assert!(!entries[0].uid.is_empty());
    assert_eq!(entries[0].ics_data.matches("UID:").count(), 1);
}

#[test]
fn keeps_only_the_first_master_of_a_uid() {
    let ics = calendar_with(&format!("{}{}", vevent("event", "First"), vevent("event", "Second")));

    let split = split_ics(&ics).unwrap();

    assert_eq!(split.events.len(), 1);
    assert_eq!(split.events[0].content.summary.as_deref(), Some("First"));
    assert_eq!(split.skipped_duplicate_count, 1);
    assert_eq!(split.unreadable_count, 0);
}

#[test]
fn splits_each_calendar_with_its_own_properties_and_timezones() {
    let timezone = "BEGIN:VTIMEZONE\r\nTZID:Europe/Zurich\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0100\r\nTZOFFSETTO:+0100\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\n";
    let zoned = "BEGIN:VEVENT\r\nUID:zoned\r\nDTSTART;TZID=Europe/Zurich:20260916T120000\r\nEND:VEVENT\r\n";
    let first = calendar_with(&format!("{timezone}{}", vevent("first", "First")));
    let second = format!("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//other//EN\r\n{zoned}{}END:VCALENDAR\r\n", vevent("first", "Again"));

    let split = split_ics(&format!("{first}{second}")).unwrap();

    assert_eq!(split.events.iter().map(|entry| entry.uid.as_str()).collect::<Vec<_>>(), ["first", "zoned"]);
    assert!(split.events[0].ics_data.contains("PRODID:-//tests//EN"));
    assert!(!split.events[0].ics_data.contains("VTIMEZONE"));
    assert!(split.events[1].ics_data.contains("PRODID:-//other//EN"));
    assert!(!split.events[1].ics_data.contains("TZID:Europe/Zurich"));
    assert_eq!(split.skipped_duplicate_count, 1);
}

#[test]
fn counts_the_events_of_an_unreadable_calendar() {
    let broken = calendar_with("BEGIN:VEVENT\r\nUID:broken\r\nNOT A PROPERTY\r\nEND:VEVENT\r\n");

    let split = split_ics(&format!("{}{broken}", calendar_with(&vevent("event", "Kept")))).unwrap();

    assert_eq!(split.events.len(), 1);
    assert_eq!(split.unreadable_count, 1);
}

#[test]
fn unfolds_the_input_and_folds_the_resources() {
    let description = "x".repeat(200);
    let folded = format!("BEGIN:VEVENT\r\nUID:long\r\nDTSTART:20260916T120000Z\r\nDESCRIPTION:{}\r\n {}\r\nEND:VEVENT\r\n", &description[..100], &description[100..]);

    let entries = split_ics(&calendar_with(&folded)).unwrap().events;

    assert_eq!(entries[0].content.description.as_deref(), Some(description.as_str()));
    assert!(entries[0].ics_data.split("\r\n").all(|line| line.len() <= 75));
}

#[test]
fn ignores_the_other_components() {
    let todo = "BEGIN:VTODO\r\nUID:todo\r\nSUMMARY:Task\r\nEND:VTODO\r\n";

    assert!(split_ics(&calendar_with(todo)).unwrap().events.is_empty());
}

#[test]
fn rejects_a_text_that_is_not_icalendar() {
    assert!(split_ics("this is not a calendar").is_err());
}
