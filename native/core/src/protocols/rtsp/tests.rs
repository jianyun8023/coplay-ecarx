// SPDX-License-Identifier: GPL-3.0-only
// Tests extracted from native/src/protocols/rtsp/mod.rs at CoPlay revision
// b21705f04ec5eac64d48eed5ab7d2a858d084c15.

use super::*;

#[test]
fn merged_and_fragmented_requests_keep_the_exact_unfinished_remainder() {
    let first = b"POST /pair-verify RTSP/1.0\r\nCSeq: 3\r\nContent-Length: 4\r\n\r\nbody";
    let second = b"OPTIONS *\r\n\r\n";
    let wire = [first.as_slice(), second.as_slice(), b"GET /in"].concat();
    for split in 0..=first.len() {
        let partial = parse(&wire[..split]).unwrap();
        let next = [partial.rest, &wire[split..]].concat();
        let parsed = parse(&next).unwrap();
        assert_eq!(partial.messages.len() + parsed.messages.len(), 2);
        assert_eq!(parsed.rest, b"GET /in");
    }
    let parsed = parse(&wire).unwrap();
    assert_eq!(parsed.messages[0].body, b"body");
    assert_eq!(parsed.messages[0].headers["cseq"], "3");
    assert_eq!(parsed.messages[1].protocol, "RTSP/1.0");
}

#[test]
fn current_header_duplicates_ascii_replacement_and_content_length_rules_are_preserved() {
    let wire = b"GET  /info RTSP/1.0\r\nX : old\r\nx:\x1cnew\x1f\r\n\xff: \xff\r\nContent-Length: 12abc\r\n\r\n";
    let parsed = parse(wire).unwrap();
    let req = &parsed.messages[0];
    assert_eq!(req.path, "");
    assert_eq!(req.protocol, "/info RTSP/1.0");
    assert_eq!(req.headers["x"], "new");
    assert_eq!(req.headers["\u{fffd}"], "\u{fffd}");
    assert!(req.body.is_empty());
    for length in ["-2", "18446744073709551615", "0x10"] {
        assert_eq!(
            parse(format!("POST / RTSP/1.0\r\nContent-Length: {length}\r\n\r\n").as_bytes())
                .unwrap()
                .messages
                .len(),
            1
        );
    }
    assert_eq!(
        parse(b"POST / RTSP/1.0\r\nContent-Length: +2\r\n\r\nab")
            .unwrap()
            .messages[0]
            .body,
        b"ab"
    );
}

#[test]
fn peer_limits_are_checked_before_waiting_for_more_body_or_header_bytes() {
    assert!(parse(&vec![b'x'; MAX_HEADER_BYTES])
        .unwrap()
        .messages
        .is_empty());
    assert!(parse(&vec![b'x'; MAX_HEADER_BYTES + 1]).is_err());
    assert!(parse(b"POST / RTSP/1.0\r\nContent-Length: 1500000000\r\n\r\n").is_err());
    assert!(
        parse(b"POST / RTSP/1.0\r\nContent-Length: 1048576\r\n\r\npartial")
            .unwrap()
            .messages
            .is_empty()
    );
}

#[test]
fn responses_keep_order_replace_exact_header_names_and_match_the_standard_golden_wire() {
    let headers = vec![
        (
            "Content-Type".into(),
            "application/x-apple-binary-plist".into(),
        ),
        ("CSeq".into(), "0".into()),
    ];
    assert_eq!(response("RTSP/1.0", 200, None, Some("5"), headers, b"ab"),
        b"RTSP/1.0 200 OK\r\nContent-Type: application/x-apple-binary-plist\r\nCSeq: 5\r\nContent-Length: 2\r\n\r\nab");
    assert_eq!(
        response("RTSP/1.0", 500, None, Some("5"), Vec::new(), b""),
        b"RTSP/1.0 500 Internal Server Error\r\nCSeq: 5\r\nContent-Length: 0\r\n\r\n"
    );
    assert_eq!(
        response(
            "HTTP/1.1",
            470,
            Some("测试😀"),
            None,
            vec![("a".into(), "\0".into())],
            b"\xff"
        ),
        b"HTTP/1.1 470 ????\r\na: \0\r\nContent-Length: 1\r\n\r\n\xff"
    );
}
