use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::task::JoinHandle;
use crate::error::CaldavError;
use crate::events::{create_event, delete_event, update_event};
use crate::import_write::import_event;
use crate::models::{DavAccount, ImportedEvent};

const ICS: &str = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//tests//EN\r\nBEGIN:VEVENT\r\nUID:test\r\nDTSTAMP:20260916T120000Z\r\nDTSTART:20260916T120000Z\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";

struct Request {
    method: String,
    path: String,
    headers: Vec<(String, String)>,
    body: String,
}

impl Request {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers.iter().find(|(key, _)| key.eq_ignore_ascii_case(name)).map(|(_, value)| value.as_str())
    }
}

/// Answers the first request but `fast-dav-rs`'s request compression probe with `status`, an `ETag` of
/// `"server-etag"` and `body`, and hands it back.
async fn serve_once(status: &'static str, body: &'static str) -> (DavAccount, String, JoinHandle<Request>) {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let base_url = format!("http://{}/", listener.local_addr().unwrap());
    let server = tokio::spawn(async move {
        loop {
            let (mut stream, _) = listener.accept().await.unwrap();
            let request = read_request(&mut stream).await;
            let is_probe = request.method == "PROPFIND" && request.path == "/";
            let (status, body) = if is_probe { ("207 Multi-Status", "") } else { (status, body) };
            let response = format!(
                "HTTP/1.1 {status}\r\nETag: \"server-etag\"\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len(),
            );
            stream.write_all(response.as_bytes()).await.unwrap();
            stream.shutdown().await.unwrap();
            if !is_probe {
                return request;
            }
        }
    });
    let account = DavAccount { base_url: base_url.clone(), username: "user".to_string(), password: "password".to_string() };
    (account, base_url, server)
}

async fn read_request(stream: &mut TcpStream) -> Request {
    let mut received = Vec::new();
    let mut chunk = [0u8; 4096];
    let head_end = loop {
        let read = stream.read(&mut chunk).await.unwrap();
        received.extend_from_slice(&chunk[..read]);
        if let Some(index) = received.windows(4).position(|window| window == b"\r\n\r\n") {
            break index + 4;
        }
    };
    let head = String::from_utf8_lossy(&received[..head_end]).to_string();
    let mut lines = head.lines();
    let mut request_line = lines.next().unwrap().split(' ');
    let method = request_line.next().unwrap().to_string();
    let path = request_line.next().unwrap().to_string();
    let headers: Vec<(String, String)> = lines
        .filter_map(|line| line.split_once(':'))
        .map(|(key, value)| (key.trim().to_string(), value.trim().to_string()))
        .collect();
    let content_length = headers
        .iter()
        .find(|(key, _)| key.eq_ignore_ascii_case("content-length"))
        .map_or(0, |(_, value)| value.parse::<usize>().unwrap());
    while received.len() < head_end + content_length {
        let read = stream.read(&mut chunk).await.unwrap();
        received.extend_from_slice(&chunk[..read]);
    }
    let body = String::from_utf8_lossy(&received[head_end..head_end + content_length]).to_string();
    Request { method, path, headers, body }
}

fn assert_http_status<T>(expected: u16, result: Result<T, CaldavError>) {
    match result {
        Err(CaldavError::RustHttpException { status_code, .. }) => assert_eq!(expected, status_code),
        Err(error) => panic!("expected HTTP {expected}, got {error:?}"),
        Ok(_) => panic!("expected HTTP {expected}, got a success"),
    }
}

#[tokio::test]
async fn create_puts_a_new_resource_with_the_notify_choice() {
    let (account, base_url, server) = serve_once("201 Created", "").await;

    let created = create_event(account, &format!("{base_url}calendar/"), ICS, false).await.unwrap();

    let request = server.await.unwrap();
    assert_eq!("PUT", request.method);
    assert_eq!(created.href, format!("{base_url}{}", request.path.trim_start_matches('/')));
    assert_eq!(Some("*"), request.header("If-None-Match"));
    assert_eq!(Some("false"), request.header("X-Infomaniak-Notify-Attendees"));
    assert_eq!(ICS, request.body);
    assert_eq!("server-etag", created.etag);
}

#[tokio::test]
async fn update_matches_the_stored_etag_and_carries_the_notify_choice() {
    let (account, base_url, server) = serve_once("204 No Content", "").await;

    let updated = update_event(account, &format!("{base_url}calendar/event.ics"), "local-etag", ICS, false).await.unwrap();

    let request = server.await.unwrap();
    assert_eq!("PUT", request.method);
    assert_eq!(Some("\"local-etag\""), request.header("If-Match"));
    assert_eq!(Some("false"), request.header("X-Infomaniak-Notify-Attendees"));
    assert_eq!("server-etag", updated.etag);
}

#[tokio::test]
async fn update_reports_a_failed_precondition() {
    let (account, base_url, server) = serve_once("412 Precondition Failed", "").await;

    let result = update_event(account, &format!("{base_url}calendar/event.ics"), "stale", ICS, true).await;

    server.await.unwrap();
    assert_http_status(412, result);
}

#[tokio::test]
async fn delete_matches_the_stored_etag_and_carries_the_notify_choice() {
    let (account, base_url, server) = serve_once("204 No Content", "").await;

    delete_event(account, &format!("{base_url}calendar/event.ics"), "local-etag", false).await.unwrap();

    let request = server.await.unwrap();
    assert_eq!("DELETE", request.method);
    assert_eq!(Some("\"local-etag\""), request.header("If-Match"));
    assert_eq!(Some("false"), request.header("X-Infomaniak-Notify-Attendees"));
}

#[tokio::test]
async fn delete_reports_a_failed_precondition() {
    let (account, base_url, server) = serve_once("412 Precondition Failed", "").await;

    let result = delete_event(account, &format!("{base_url}calendar/event.ics"), "stale", true).await;

    server.await.unwrap();
    assert_http_status(412, result);
}

#[tokio::test]
async fn import_never_notifies_and_reports_a_resource_already_there() {
    let (account, base_url, server) = serve_once("412 Precondition Failed", "").await;

    let imported = import_event(account, &format!("{base_url}calendar/"), "test", ICS).await.unwrap();

    let request = server.await.unwrap();
    assert_eq!(Some("*"), request.header("If-None-Match"));
    assert_eq!(Some("false"), request.header("X-Infomaniak-Notify-Attendees"));
    assert!(matches!(imported, ImportedEvent::AlreadyExists));
}
