pub fn parse_done(response: &str) -> Option<(usize, bool)> {
    parse_length(response.strip_prefix("DONE ")?)
}

pub fn parse_chunk(response: &str) -> Option<(usize, bool)> {
    parse_length(response.strip_prefix("CHUNK ")?)
}

fn parse_length(rest: &str) -> Option<(usize, bool)> {
    let mut parts = rest.split_whitespace();
    let length = parts.next()?.parse().ok()?;
    Some((length, parts.next() == Some("FILE")))
}
