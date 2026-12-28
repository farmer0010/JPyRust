#![no_main]

#[path = "../../src/reply.rs"]
mod reply;

use libfuzzer_sys::fuzz_target;
use reply::{parse_chunk, parse_done};

type Parse = fn(&str) -> Option<(usize, bool)>;

fuzz_target!(|data: &[u8]| {
    for line in data.split(|&b| b == b'\n') {
        let line = String::from_utf8_lossy(line);
        let line = line.trim();
        for (prefix, parse) in [("DONE", parse_done as Parse), ("CHUNK", parse_chunk as Parse)] {
            if let Some((length, via_file)) = parse(line) {
                let again = format!("{} {}{}", prefix, length, if via_file { " FILE" } else { "" });
                assert_eq!(parse(&again), Some((length, via_file)));
            }
        }
    }
});
