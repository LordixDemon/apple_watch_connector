//! Symlink-hardened, Windows-safe staged file manager for M4 WatchKit `.ipa`
//! uploads and `.mobileprovision` profiles under `<state_dir>/app-install-staging/`.

use crate::state::{lowercase_token, valid_sha256_hex};
use sha2::{Digest, Sha256};
use std::{
    collections::BTreeMap,
    fs::{File, OpenOptions},
    io::{Read, Write},
    path::{Path, PathBuf},
    time::{Duration, Instant},
};

pub(crate) const APP_INSTALL_STAGING_DIR: &str = "app-install-staging";
pub(crate) const MAX_WATCH_APP_BYTES: u64 = 128 * 1024 * 1024;
pub(crate) const MAX_WATCH_APP_CHUNK_BYTES: usize = 64 * 1024;
pub(crate) const MAX_WATCH_APP_CHUNK_B64: usize = MAX_WATCH_APP_CHUNK_BYTES.div_ceil(3) * 4;
pub(crate) const MAX_WATCH_PROFILE_BYTES: usize = 128 * 1024;
pub(crate) const MAX_WATCH_PROFILE_B64: usize = MAX_WATCH_PROFILE_BYTES.div_ceil(3) * 4;
pub(crate) const MAX_CONCURRENT_APP_UPLOADS: usize = 2;
pub(crate) const APP_UPLOAD_TTL: Duration = Duration::from_secs(30 * 60);
const STREAM_COPY_BUF_BYTES: usize = 64 * 1024;

pub(crate) struct PendingAppUpload {
    pub(crate) pair_id: String,
    pub(crate) epoch: String,
    pub(crate) total_bytes: u64,
    pub(crate) expected_sha256: String,
    pub(crate) bytes_written: u64,
    pub(crate) partial_path: PathBuf,
    pub(crate) final_path: PathBuf,
    file: File,
    hasher: Sha256,
    created_at: Instant,
}

#[derive(Default)]
pub(crate) struct AppInstallStaging {
    uploads: BTreeMap<String, PendingAppUpload>,
}

pub(crate) struct StagedFile {
    pub(crate) token: String,
    pub(crate) sha256: String,
    pub(crate) total_bytes: u64,
    pub(crate) final_path: PathBuf,
}

pub(crate) enum StagingError {
    Rejected(&'static str, &'static str),
    Unavailable(&'static str),
}

impl AppInstallStaging {
    pub(crate) fn purge_expired(&mut self, state_dir: &Path) {
        self.purge_expired_with_ttl(state_dir, APP_UPLOAD_TTL);
    }

    pub(crate) fn purge_expired_with_ttl(&mut self, state_dir: &Path, ttl: Duration) {
        let expired_ids: Vec<String> = self
            .uploads
            .iter()
            .filter(|(_, u)| u.created_at.elapsed() >= ttl)
            .map(|(id, _)| id.clone())
            .collect();
        let verified_dir = verified_existing_staging_dir(state_dir);
        for id in expired_ids {
            if let Some(upload) = self.uploads.remove(&id) {
                drop(upload.file);
                if verified_dir.is_some() {
                    remove_staged_file(&upload.partial_path);
                }
            }
        }
        // Sweep expired staged files (.ipa.partial, .ipa, .mobileprovision, .mobileprovision.partial)
        // without following symlinks.
        let Some(staging_dir) = verified_dir else {
            return;
        };
        let Ok(entries) = std::fs::read_dir(&staging_dir) else {
            return;
        };
        for entry in entries.flatten() {
            let name = entry.file_name();
            let Some(name_str) = name.to_str() else {
                continue;
            };
            if let Some(id_prefix) = name_str.strip_suffix(".ipa.partial") {
                if self.uploads.contains_key(id_prefix) {
                    continue;
                }
            } else if !name_str.ends_with(".ipa")
                && !name_str.ends_with(".mobileprovision")
                && !name_str.ends_with(".mobileprovision.partial")
            {
                continue;
            }
            let path = entry.path();
            let Ok(meta) = std::fs::symlink_metadata(&path) else {
                continue;
            };
            if meta.file_type().is_symlink() || !meta.is_file() {
                continue;
            }
            if meta
                .modified()
                .ok()
                .and_then(|m| m.elapsed().ok())
                .is_some_and(|age| age >= ttl)
            {
                remove_staged_file(&path);
            }
        }
    }

    pub(crate) fn begin_upload(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        epoch: &str,
        total_bytes: u64,
        expected_sha256: &str,
        upload_id: String,
    ) -> Result<String, StagingError> {
        self.purge_expired(state_dir);
        if total_bytes == 0 || total_bytes > MAX_WATCH_APP_BYTES {
            return Err(StagingError::Rejected(
                "INVALID_SIZE",
                "Watch app package must be between 1 byte and 128 MiB",
            ));
        }
        if !valid_sha256_hex(expected_sha256) || !lowercase_token(&upload_id) {
            return Err(StagingError::Rejected(
                "INVALID_ARGUMENT",
                "Invalid SHA-256 or upload token",
            ));
        }
        let stale_ids: Vec<String> = self
            .uploads
            .iter()
            .filter(|(_, u)| u.pair_id != pair_id || u.epoch != epoch)
            .map(|(id, _)| id.clone())
            .collect();
        if !stale_ids.is_empty() {
            let staging_safe = verified_existing_staging_dir(state_dir).is_some();
            for id in stale_ids {
                if let Some(upload) = self.uploads.remove(&id) {
                    drop(upload.file);
                    if staging_safe {
                        remove_staged_file(&upload.partial_path);
                    }
                }
            }
        }
        if self.uploads.len() >= MAX_CONCURRENT_APP_UPLOADS {
            return Err(StagingError::Rejected(
                "TOO_MANY_UPLOADS",
                "Maximum concurrent Watch app uploads reached",
            ));
        }
        let staging_dir = ensure_staging_dir(state_dir)
            .ok_or(StagingError::Unavailable("Staging directory unavailable"))?;
        let partial_path = staging_dir.join(format!("{upload_id}.ipa.partial"));
        let final_path = staging_dir.join(format!("{upload_id}.ipa"));
        let file = create_private_file(&partial_path)
            .ok_or(StagingError::Unavailable("Could not create staged upload"))?;
        self.uploads.insert(
            upload_id.clone(),
            PendingAppUpload {
                pair_id: pair_id.to_owned(),
                epoch: epoch.to_owned(),
                total_bytes,
                expected_sha256: expected_sha256.to_owned(),
                bytes_written: 0,
                partial_path,
                final_path,
                file,
                hasher: Sha256::new(),
                created_at: Instant::now(),
            },
        );
        Ok(upload_id)
    }

    pub(crate) fn append_chunk(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        epoch: &str,
        upload_id: &str,
        byte_offset: u64,
        chunk: &[u8],
    ) -> Result<(u64, u64), StagingError> {
        self.purge_expired(state_dir);
        if !lowercase_token(upload_id)
            || chunk.is_empty()
            || chunk.len() > MAX_WATCH_APP_CHUNK_BYTES
        {
            return Err(StagingError::Rejected(
                "INVALID_CHUNK",
                "Upload chunk is empty or exceeds 64 KiB",
            ));
        }
        let Some(upload) = self.uploads.get_mut(upload_id) else {
            return Err(StagingError::Rejected(
                "UNKNOWN_UPLOAD",
                "Upload session not found or expired",
            ));
        };
        if upload.pair_id != pair_id || upload.epoch != epoch {
            return Err(StagingError::Rejected(
                "SESSION_MISMATCH",
                "Upload session belongs to a different Watch epoch",
            ));
        }
        let Some(next_offset) = upload.bytes_written.checked_add(chunk.len() as u64) else {
            return Err(StagingError::Rejected(
                "SIZE_OVERFLOW",
                "Upload chunk overflows total package size",
            ));
        };
        if byte_offset != upload.bytes_written || next_offset > upload.total_bytes {
            return Err(StagingError::Rejected(
                "OFFSET_MISMATCH",
                "Upload chunk offset does not match staged file",
            ));
        }
        if upload.file.write_all(chunk).is_err() {
            if let Some(failed) = self.uploads.remove(upload_id) {
                drop(failed.file);
                remove_staged_file(&failed.partial_path);
            }
            return Err(StagingError::Unavailable(
                "Failed writing staged package chunk",
            ));
        }
        upload.hasher.update(chunk);
        upload.bytes_written = next_offset;
        Ok((upload.bytes_written, upload.total_bytes))
    }

    pub(crate) fn finish_upload(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        epoch: &str,
        upload_id: &str,
        sha256: &str,
    ) -> Result<StagedFile, StagingError> {
        self.purge_expired(state_dir);
        if !lowercase_token(upload_id) || !valid_sha256_hex(sha256) {
            return Err(StagingError::Rejected(
                "INVALID_ARGUMENT",
                "Invalid upload token or SHA-256",
            ));
        }
        let Some(mut upload) = self.uploads.remove(upload_id) else {
            return Err(StagingError::Rejected(
                "UNKNOWN_UPLOAD",
                "Upload session not found or expired",
            ));
        };
        if upload.pair_id != pair_id
            || upload.epoch != epoch
            || upload.expected_sha256 != sha256
            || upload.bytes_written != upload.total_bytes
        {
            drop(upload.file);
            remove_staged_file(&upload.partial_path);
            return Err(StagingError::Rejected(
                "INCOMPLETE_UPLOAD",
                "Uploaded bytes or session metadata did not match",
            ));
        }
        if upload.file.flush().is_err() || upload.file.sync_all().is_err() {
            drop(upload.file);
            remove_staged_file(&upload.partial_path);
            return Err(StagingError::Unavailable(
                "Could not flush staged Watch app file",
            ));
        }
        drop(upload.file);
        let actual_sha256 = hex_lower(&upload.hasher.finalize());
        if actual_sha256 != sha256 {
            remove_staged_file(&upload.partial_path);
            return Err(StagingError::Rejected(
                "CHECKSUM_MISMATCH",
                "Staged Watch app SHA-256 digest mismatch",
            ));
        }
        let Some(staging_dir) = verified_existing_staging_dir(state_dir) else {
            return Err(StagingError::Unavailable(
                "Staging directory unavailable",
            ));
        };
        if !atomic_promote_staged_file(&staging_dir, &upload.partial_path, &upload.final_path) {
            remove_staged_file(&upload.partial_path);
            return Err(StagingError::Unavailable(
                "Could not finalize staged Watch app file",
            ));
        }
        Ok(StagedFile {
            token: upload_id.to_owned(),
            sha256: actual_sha256,
            total_bytes: upload.total_bytes,
            final_path: upload.final_path,
        })
    }

    pub(crate) fn cancel_upload(&mut self, state_dir: &Path, upload_id: &str) -> bool {
        if !lowercase_token(upload_id) {
            return false;
        }
        let verified_dir = verified_existing_staging_dir(state_dir);
        let removed_active = if let Some(upload) = self.uploads.remove(upload_id) {
            drop(upload.file);
            if verified_dir.is_some() {
                remove_staged_file(&upload.partial_path);
            }
            true
        } else {
            false
        };
        let Some(staging_dir) = verified_dir else {
            return removed_active;
        };
        let partial = staging_dir.join(format!("{upload_id}.ipa.partial"));
        if let Ok(meta) = std::fs::symlink_metadata(&partial)
            && !meta.file_type().is_symlink()
            && meta.is_file()
        {
            remove_staged_file(&partial);
            return true;
        }
        removed_active
    }

    pub(crate) fn stage_app_from_path(
        &mut self,
        state_dir: &Path,
        file_path: &str,
        upload_id: String,
    ) -> Result<StagedFile, StagingError> {
        self.purge_expired(state_dir);
        if file_path.is_empty()
            || file_path.len() > 4096
            || file_path.chars().any(char::is_control)
            || !lowercase_token(&upload_id)
        {
            return Err(StagingError::Rejected(
                "INVALID_PATH",
                "Invalid local Watch app package path",
            ));
        }
        let src_path = Path::new(file_path);
        let meta = std::fs::symlink_metadata(src_path).map_err(|_| {
            StagingError::Rejected("FILE_NOT_FOUND", "Watch app package file not found")
        })?;
        if meta.file_type().is_symlink() || !meta.is_file() {
            return Err(StagingError::Rejected(
                "INVALID_FILE_TYPE",
                "Watch app package path must be a regular non-symlink file",
            ));
        }
        if meta.len() == 0 || meta.len() > MAX_WATCH_APP_BYTES {
            return Err(StagingError::Rejected(
                "INVALID_SIZE",
                "Watch app package must be between 1 byte and 128 MiB",
            ));
        }
        let mut src_opts = OpenOptions::new();
        src_opts.read(true);
        #[cfg(target_os = "linux")]
        {
            use std::os::unix::fs::OpenOptionsExt;
            src_opts.custom_flags(libc::O_NOFOLLOW);
        }
        let mut src_file = src_opts.open(src_path).map_err(|_| {
            StagingError::Rejected("FILE_UNREADABLE", "Could not open Watch app package file")
        })?;
        if !src_file
            .metadata()
            .is_ok_and(|m| m.file_type().is_file() && m.len() <= MAX_WATCH_APP_BYTES)
        {
            return Err(StagingError::Rejected(
                "INVALID_FILE_TYPE",
                "Watch app package must be a regular file within 128 MiB",
            ));
        }
        let staging_dir = ensure_staging_dir(state_dir)
            .ok_or(StagingError::Unavailable("Staging directory unavailable"))?;
        let partial_path = staging_dir.join(format!("{upload_id}.ipa.partial"));
        let final_path = staging_dir.join(format!("{upload_id}.ipa"));
        let mut dst_file = create_private_file(&partial_path)
            .ok_or(StagingError::Unavailable("Could not create staged file"))?;
        let mut hasher = Sha256::new();
        let mut buf = vec![0u8; STREAM_COPY_BUF_BYTES];
        let mut copied: u64 = 0;
        let copy_result = (|| -> Result<(), StagingError> {
            loop {
                let n = src_file.read(&mut buf).map_err(|_| {
                    StagingError::Unavailable("Error reading local Watch app package")
                })?;
                if n == 0 {
                    break;
                }
                copied = copied.saturating_add(n as u64);
                if copied > MAX_WATCH_APP_BYTES {
                    return Err(StagingError::Rejected(
                        "INVALID_SIZE",
                        "Watch app package exceeds 128 MiB",
                    ));
                }
                dst_file.write_all(&buf[..n]).map_err(|_| {
                    StagingError::Unavailable("Error writing staged Watch app package")
                })?;
                hasher.update(&buf[..n]);
            }
            if copied == 0 {
                return Err(StagingError::Rejected(
                    "INVALID_SIZE",
                    "Watch app package is empty",
                ));
            }
            dst_file
                .flush()
                .and_then(|()| dst_file.sync_all())
                .map_err(|_| StagingError::Unavailable("Error flushing staged Watch app package"))
        })();
        buf.fill(0);
        drop(dst_file);
        if let Err(err) = copy_result {
            remove_staged_file(&partial_path);
            return Err(err);
        }
        let actual_sha256 = hex_lower(&hasher.finalize());
        if !atomic_promote_staged_file(&staging_dir, &partial_path, &final_path) {
            remove_staged_file(&partial_path);
            return Err(StagingError::Unavailable(
                "Could not finalize staged Watch app file",
            ));
        }
        Ok(StagedFile {
            token: upload_id,
            sha256: actual_sha256,
            total_bytes: copied,
            final_path,
        })
    }

    pub(crate) fn stage_profile_bytes(
        &mut self,
        state_dir: &Path,
        bytes: &[u8],
        expected_sha256: &str,
        token_uuid: String,
    ) -> Result<StagedFile, StagingError> {
        self.purge_expired(state_dir);
        if bytes.is_empty() || bytes.len() > MAX_WATCH_PROFILE_BYTES {
            return Err(StagingError::Rejected(
                "INVALID_SIZE",
                "Provisioning profile must be between 1 byte and 128 KiB",
            ));
        }
        if !valid_sha256_hex(expected_sha256) || !lowercase_token(&token_uuid) {
            return Err(StagingError::Rejected(
                "INVALID_ARGUMENT",
                "Invalid provisioning profile digest or token",
            ));
        }
        let actual_sha256 = sha256_hex(bytes);
        if actual_sha256 != expected_sha256 {
            return Err(StagingError::Rejected(
                "CHECKSUM_MISMATCH",
                "Provisioning profile SHA-256 mismatch",
            ));
        }
        let staging_dir = ensure_staging_dir(state_dir)
            .ok_or(StagingError::Unavailable("Staging directory unavailable"))?;
        let partial_path = staging_dir.join(format!("{token_uuid}.mobileprovision.partial"));
        let final_path = staging_dir.join(format!("{token_uuid}.mobileprovision"));
        let mut file = create_private_file(&partial_path)
            .ok_or(StagingError::Unavailable("Could not stage provisioning profile"))?;
        if file
            .write_all(bytes)
            .and_then(|()| file.flush())
            .and_then(|()| file.sync_all())
            .is_err()
        {
            drop(file);
            remove_staged_file(&partial_path);
            return Err(StagingError::Unavailable(
                "Could not write provisioning profile",
            ));
        }
        drop(file);
        if !atomic_promote_staged_file(&staging_dir, &partial_path, &final_path) {
            remove_staged_file(&partial_path);
            return Err(StagingError::Unavailable(
                "Could not finalize staged provisioning profile",
            ));
        }
        Ok(StagedFile {
            token: token_uuid,
            sha256: actual_sha256,
            total_bytes: bytes.len() as u64,
            final_path,
        })
    }

    pub(crate) fn clear_active_uploads(&mut self) {
        let active = std::mem::take(&mut self.uploads);
        for (_, upload) in active {
            drop(upload.file);
            remove_staged_file(&upload.partial_path);
        }
    }

    pub(crate) fn clear_all(&mut self, state_dir: &Path) {
        self.clear_active_uploads();
        cleanup_staging_dir(state_dir);
    }
}

pub(crate) fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex_lower(&hasher.finalize())
}

fn hex_lower(digest: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(digest.len() * 2);
    for &b in digest {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

fn verified_existing_staging_dir(state_dir: &Path) -> Option<PathBuf> {
    if state_dir.as_os_str().is_empty() {
        return None;
    }
    let root_meta = std::fs::symlink_metadata(state_dir).ok()?;
    if root_meta.file_type().is_symlink() || !root_meta.is_dir() {
        return None;
    }
    let dir = state_dir.join(APP_INSTALL_STAGING_DIR);
    let dir_meta = std::fs::symlink_metadata(&dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
        return None;
    }
    let canon_root = std::fs::canonicalize(state_dir).ok()?;
    let canon_dir = std::fs::canonicalize(&dir).ok()?;
    if canon_dir.parent() != Some(canon_root.as_path())
        || canon_dir.file_name() != Some(std::ffi::OsStr::new(APP_INSTALL_STAGING_DIR))
    {
        return None;
    }
    Some(dir)
}

fn ensure_staging_dir(state_dir: &Path) -> Option<PathBuf> {
    if state_dir.as_os_str().is_empty() {
        return None;
    }
    if let Ok(root_meta) = std::fs::symlink_metadata(state_dir)
        && (root_meta.file_type().is_symlink() || !root_meta.is_dir())
    {
        return None;
    }
    let dir = state_dir.join(APP_INSTALL_STAGING_DIR);
    if let Ok(meta) = std::fs::symlink_metadata(&dir)
        && (meta.file_type().is_symlink() || !meta.is_dir())
    {
        return None;
    }
    let mut builder = std::fs::DirBuilder::new();
    builder.recursive(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::DirBuilderExt;
        builder.mode(0o700);
    }
    builder.create(&dir).ok()?;
    let verified = verified_existing_staging_dir(state_dir)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&verified, std::fs::Permissions::from_mode(0o700));
    }
    Some(verified)
}

fn create_private_file(path: &Path) -> Option<File> {
    if let Ok(meta) = std::fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() {
            return None;
        }
        return None;
    }
    let mut opts = OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = opts.open(path).ok()?;
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        drop(file);
        remove_staged_file(path);
        return None;
    }
    Some(file)
}

fn atomic_promote_staged_file(staging_dir: &Path, partial_path: &Path, final_path: &Path) -> bool {
    if let Ok(dir_meta) = std::fs::symlink_metadata(staging_dir) {
        if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
            return false;
        }
    } else {
        return false;
    }
    if let Ok(meta) = std::fs::symlink_metadata(final_path)
        && meta.file_type().is_symlink()
    {
        return false;
    }
    if std::fs::rename(partial_path, final_path).is_err() {
        return false;
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(final_path, std::fs::Permissions::from_mode(0o600));
        if let Ok(dir_file) = File::open(staging_dir) {
            let _ = dir_file.sync_all();
        }
    }
    true
}

pub(crate) fn remove_staged_file(path: &Path) {
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return;
    };
    if meta.file_type().is_symlink() || !meta.is_file() {
        return;
    }
    let mut perms = meta.permissions();
    if perms.readonly() {
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            perms.set_mode(0o600);
        }
        #[cfg(not(unix))]
        {
            #[allow(clippy::permissions_set_readonly_false)]
            perms.set_readonly(false);
        }
        let _ = std::fs::set_permissions(path, perms);
    }
    let _ = std::fs::remove_file(path);
}

pub(crate) fn cleanup_staging_dir(state_dir: &Path) {
    let Some(staging_dir) = verified_existing_staging_dir(state_dir) else {
        return;
    };
    let Ok(entries) = std::fs::read_dir(&staging_dir) else {
        return;
    };
    for entry in entries.flatten() {
        let entry_path = entry.path();
        let Ok(entry_meta) = std::fs::symlink_metadata(&entry_path) else {
            continue;
        };
        if entry_meta.file_type().is_symlink() || !entry_meta.is_file() {
            continue;
        }
        remove_staged_file(&entry_path);
    }
}
