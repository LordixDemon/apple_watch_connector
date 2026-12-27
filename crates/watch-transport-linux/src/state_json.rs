//! Shared bounded JSON object, integer/timestamp, upper-code, and pair/epoch
//! validators for Watch state domain parsers.

use super::token;
use crate::watch_settings::MAX_EPOCH_MS;
use serde_json::{Map, Value};

pub(super) const MAX_SAFE_JSON_INT: i64 = 9_007_199_254_740_992;

pub(super) fn only_allowed_keys(map: &Map<String, Value>, allowed: &[&str]) -> bool {
    map.keys().all(|k| allowed.contains(&k.as_str()))
}

pub(super) fn parse_safe_non_negative_int(value: Option<&Value>) -> Option<i64> {
    value
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_SAFE_JSON_INT).contains(&v))
}

pub(super) fn parse_optional_safe_signed_int(value: Option<&Value>) -> Result<Option<i64>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(v) => v
            .as_i64()
            .filter(|&n| (-MAX_SAFE_JSON_INT..=MAX_SAFE_JSON_INT).contains(&n))
            .map(Some)
            .ok_or(()),
    }
}

pub(super) fn parse_epoch_ms(value: Option<&Value>) -> Option<i64> {
    value
        .and_then(Value::as_i64)
        .filter(|&v| (0..=MAX_EPOCH_MS).contains(&v))
}

pub(super) fn valid_upper_code(value: &str, max_len: usize) -> bool {
    !value.is_empty()
        && value.len() <= max_len
        && value
            .bytes()
            .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit() || b == b'_')
}

pub(super) fn parse_optional_upper_code(
    value: Option<&Value>,
    max_len: usize,
) -> Result<Option<String>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if valid_upper_code(s, max_len) => Ok(Some(s.clone())),
        _ => Err(()),
    }
}

pub(super) fn parse_optional_bool(value: Option<&Value>) -> Result<Option<bool>, ()> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Bool(b)) => Ok(Some(*b)),
        _ => Err(()),
    }
}

pub(super) fn parse_bounded_json_object(
    raw: &str,
    max_bytes: usize,
    reject_control_chars: bool,
) -> Option<Map<String, Value>> {
    if raw.is_empty()
        || raw.len() > max_bytes
        || (reject_control_chars && raw.chars().any(char::is_control))
    {
        return None;
    }
    let Value::Object(map) = serde_json::from_str::<Value>(raw).ok()? else {
        return None;
    };
    Some(map)
}

pub(super) fn parse_expected_pair_epoch<'a>(
    map: &'a Map<String, Value>,
    expected_pair: &str,
    expected_epoch: Option<&str>,
) -> Option<(&'a str, &'a str)> {
    let pair = map
        .get("pair")
        .and_then(Value::as_str)
        .filter(|s| token(s) && *s == expected_pair)?;
    let epoch = map
        .get("epoch")
        .and_then(Value::as_str)
        .filter(|s| token(s) && expected_epoch.is_none_or(|exp| *s == exp))?;
    Some((pair, epoch))
}
