//! Bounded, mtime-cached, pair-scoped reader for desktop `health/health-latest.json`.
use serde_json::Value;
use std::{path::Path, time::SystemTime};

pub(crate) const MAX_HEALTH_SNAPSHOT_BYTES: u64 = 256 * 1024;

#[derive(Default)]
pub(crate) struct HealthSnapshotCache {
    cached_stamp: Option<(Option<SystemTime>, u64)>,
    cached_value: Option<Value>,
}

impl HealthSnapshotCache {
    /// Reads and caches `state_dir/health/health-latest.json` safely.
    ///
    /// - Rejects symlinks, directories, empty files, and files exceeding
    ///   [`MAX_HEALTH_SNAPSHOT_BYTES`] (256 KiB).
    /// - Re-parses JSON only when `(mtime, len)` changes.
    /// - When `require_pair_match` is true, returns `Some` only if both
    ///   `expected_pair_id` and the file's `pairId` are present and equal.
    pub(crate) fn read(
        &mut self,
        state_dir: &Path,
        expected_pair_id: Option<&str>,
        require_pair_match: bool,
    ) -> Option<Value> {
        let path = state_dir.join("health").join("health-latest.json");
        let meta = match std::fs::symlink_metadata(&path) {
            Ok(meta) => meta,
            Err(_) => {
                self.clear();
                return None;
            }
        };
        if !meta.is_file() || meta.len() == 0 || meta.len() > MAX_HEALTH_SNAPSHOT_BYTES {
            self.clear();
            return None;
        }
        let stamp = (meta.modified().ok(), meta.len());
        if self.cached_stamp.as_ref() != Some(&stamp) || self.cached_value.is_none() {
            let bytes = match std::fs::read(&path) {
                Ok(b) if !b.is_empty() && (b.len() as u64) <= MAX_HEALTH_SNAPSHOT_BYTES => b,
                _ => {
                    self.clear();
                    return None;
                }
            };
            let parsed = match serde_json::from_slice::<Value>(&bytes) {
                Ok(v) if v.is_object() => v,
                _ => {
                    self.clear();
                    return None;
                }
            };
            self.cached_stamp = Some(stamp);
            self.cached_value = Some(parsed);
        }

        let value = self.cached_value.as_ref()?;
        let file_pair_id = value.get("pairId").and_then(Value::as_str);
        if require_pair_match {
            match (expected_pair_id, file_pair_id) {
                (Some(expected), Some(actual)) if !expected.is_empty() && expected == actual => {
                    Some(value.clone())
                }
                _ => None,
            }
        } else {
            if let (Some(expected), Some(actual)) = (expected_pair_id, file_pair_id)
                && !expected.is_empty()
                && expected != actual
            {
                return None;
            }
            Some(value.clone())
        }
    }

    fn clear(&mut self) {
        self.cached_stamp = None;
        self.cached_value = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::time::UNIX_EPOCH;

    fn unique_temp_dir(label: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!(
            "watch-health-cache-{label}-{}-{nanos}",
            std::process::id()
        ));
        std::fs::create_dir_all(dir.join("health")).unwrap();
        dir
    }

    #[test]
    fn enforces_pair_scope_mtime_cache_and_size_limit() {
        let dir = unique_temp_dir("scope");
        let file = dir.join("health/health-latest.json");
        let mut cache = HealthSnapshotCache::default();

        std::fs::write(
            &file,
            json!({"schemaVersion": 2, "pairId": "pair-a", "live": true}).to_string(),
        )
        .unwrap();

        assert!(cache.read(&dir, None, true).is_none());
        assert!(cache.read(&dir, Some("pair-b"), true).is_none());
        let ok = cache.read(&dir, Some("pair-a"), true).expect("matching pair");
        assert_eq!(ok["schemaVersion"], 2);
        // Second read hits mtime/len cache cleanly.
        assert_eq!(cache.read(&dir, Some("pair-a"), true).unwrap()["pairId"], "pair-a");

        // Oversize file must be rejected cleanly.
        let huge = vec![b' '; (MAX_HEALTH_SNAPSHOT_BYTES + 16) as usize];
        std::fs::write(&file, huge).unwrap();
        assert!(cache.read(&dir, Some("pair-a"), true).is_none());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[cfg(unix)]
    #[test]
    fn rejects_symlinked_health_snapshot() {
        use std::os::unix::fs::symlink;
        let dir = unique_temp_dir("symlink");
        let real = dir.join("real.json");
        let link = dir.join("health/health-latest.json");
        std::fs::write(&real, json!({"pairId": "pair-a"}).to_string()).unwrap();
        symlink(&real, &link).unwrap();

        let mut cache = HealthSnapshotCache::default();
        assert!(cache.read(&dir, Some("pair-a"), true).is_none());
        assert!(cache.read(&dir, Some("pair-a"), false).is_none());

        let _ = std::fs::remove_dir_all(&dir);
    }
}
