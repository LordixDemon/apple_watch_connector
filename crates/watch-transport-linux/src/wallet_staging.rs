//! Symlink-hardened, Windows-safe staged file manager for Phase A5 Wallet
//! `.pkpass` uploads under `<state_dir>/wallet-pass-staging/`.

use crate::{
    staging_fs::{
        create_private_new_file, ensure_private_subdir, hex_lower, remove_regular_file_safe,
        verified_private_subdir,
    },
    state::{lowercase_token, valid_sha256_hex},
};
use sha2::{Digest, Sha256};
use std::{
    collections::BTreeMap,
    fs::{File, OpenOptions},
    io::{Read, Write},
    path::{Path, PathBuf},
    time::{Duration, Instant},
};

pub(crate) const WALLET_PASS_STAGING_DIR: &str = "wallet-pass-staging";
pub(crate) const MAX_WALLET_PASS_BYTES: u64 = 8 * 1024 * 1024;
pub(crate) const MAX_WALLET_FAST_PATH_BYTES: u64 = 4 * 1024 * 1024;
pub(crate) const MAX_WALLET_CHUNK_BYTES: usize = 64 * 1024;
pub(crate) const MAX_WALLET_CHUNK_B64: usize = MAX_WALLET_CHUNK_BYTES.div_ceil(3) * 4;
pub(crate) const MAX_CONCURRENT_WALLET_UPLOADS: usize = 2;
pub(crate) const WALLET_UPLOAD_TTL: Duration = Duration::from_secs(30 * 60);
const STREAM_COPY_BUF_BYTES: usize = 64 * 1024;

pub(crate) struct PendingWalletUpload {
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
pub(crate) struct WalletPassStaging {
    uploads: BTreeMap<String, PendingWalletUpload>,
}

pub(crate) struct StagedWalletPass {
    pub(crate) token: String,
    pub(crate) sha256: String,
    pub(crate) total_bytes: u64,
    pub(crate) final_path: PathBuf,
}

pub(crate) enum WalletStagingError {
    Rejected(&'static str),
    Unavailable(&'static str),
}

impl WalletPassStaging {
    pub(crate) fn purge_expired(&mut self, state_dir: &Path) {
        self.purge_expired_with_ttl(state_dir, WALLET_UPLOAD_TTL);
    }

    pub(crate) fn purge_expired_with_ttl(&mut self, state_dir: &Path, ttl: Duration) {
        let expired_ids: Vec<String> = self
            .uploads
            .iter()
            .filter(|(_, u)| u.created_at.elapsed() >= ttl)
            .map(|(id, _)| id.clone())
            .collect();
        let verified_dir = verified_private_subdir(state_dir, WALLET_PASS_STAGING_DIR);
        for id in expired_ids {
            if let Some(upload) = self.uploads.remove(&id) {
                drop(upload.file);
                if verified_dir.is_some() {
                    remove_regular_file_safe(&upload.partial_path);
                }
            }
        }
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
            if let Some(id_prefix) = name_str.strip_suffix(".pkpass.partial") {
                if self.uploads.contains_key(id_prefix) {
                    continue;
                }
            } else if !name_str.ends_with(".pkpass") {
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
                remove_regular_file_safe(&path);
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
    ) -> Result<String, WalletStagingError> {
        self.purge_expired(state_dir);
        if total_bytes == 0 {
            return Err(WalletStagingError::Rejected("EMPTY_FILE"));
        }
        if total_bytes > MAX_WALLET_PASS_BYTES {
            return Err(WalletStagingError::Rejected("OVERSIZED"));
        }
        if !valid_sha256_hex(expected_sha256) || !lowercase_token(&upload_id) {
            return Err(WalletStagingError::Rejected("INVALID_ARGUMENT"));
        }
        let stale_ids: Vec<String> = self
            .uploads
            .iter()
            .filter(|(_, u)| u.pair_id != pair_id || u.epoch != epoch)
            .map(|(id, _)| id.clone())
            .collect();
        if !stale_ids.is_empty() {
            let staging_safe =
                verified_private_subdir(state_dir, WALLET_PASS_STAGING_DIR).is_some();
            for id in stale_ids {
                if let Some(upload) = self.uploads.remove(&id) {
                    drop(upload.file);
                    if staging_safe {
                        remove_regular_file_safe(&upload.partial_path);
                    }
                }
            }
        }
        if self.uploads.len() >= MAX_CONCURRENT_WALLET_UPLOADS {
            return Err(WalletStagingError::Rejected("TOO_MANY_UPLOADS"));
        }
        let staging_dir = ensure_private_subdir(state_dir, WALLET_PASS_STAGING_DIR)
            .ok_or(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"))?;
        let partial_path = staging_dir.join(format!("{upload_id}.pkpass.partial"));
        let final_path = staging_dir.join(format!("{upload_id}.pkpass"));
        let file = create_private_new_file(&partial_path)
            .ok()
            .ok_or(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"))?;
        self.uploads.insert(
            upload_id.clone(),
            PendingWalletUpload {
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
    ) -> Result<(u64, u64), WalletStagingError> {
        self.purge_expired(state_dir);
        if !lowercase_token(upload_id)
            || chunk.is_empty()
            || chunk.len() > MAX_WALLET_CHUNK_BYTES
        {
            return Err(WalletStagingError::Rejected("INVALID_ARGUMENT"));
        }
        let Some(upload) = self.uploads.get_mut(upload_id) else {
            return Err(WalletStagingError::Rejected("UPLOAD_NOT_FOUND"));
        };
        if upload.pair_id != pair_id || upload.epoch != epoch {
            return Err(WalletStagingError::Rejected("SESSION_MISMATCH"));
        }
        let Some(next_offset) = upload.bytes_written.checked_add(chunk.len() as u64) else {
            return Err(WalletStagingError::Rejected("OFFSET_MISMATCH"));
        };
        if byte_offset != upload.bytes_written || next_offset > upload.total_bytes {
            return Err(WalletStagingError::Rejected("OFFSET_MISMATCH"));
        }
        if upload.file.write_all(chunk).is_err() {
            if let Some(failed) = self.uploads.remove(upload_id) {
                drop(failed.file);
                remove_regular_file_safe(&failed.partial_path);
            }
            return Err(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"));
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
    ) -> Result<StagedWalletPass, WalletStagingError> {
        self.purge_expired(state_dir);
        if !lowercase_token(upload_id) || !valid_sha256_hex(sha256) {
            return Err(WalletStagingError::Rejected("INVALID_ARGUMENT"));
        }
        let Some(mut upload) = self.uploads.remove(upload_id) else {
            return Err(WalletStagingError::Rejected("UPLOAD_NOT_FOUND"));
        };
        if upload.pair_id != pair_id || upload.epoch != epoch {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(WalletStagingError::Rejected("SESSION_MISMATCH"));
        }
        if upload.bytes_written != upload.total_bytes {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(WalletStagingError::Rejected("OFFSET_MISMATCH"));
        }
        if upload.expected_sha256 != sha256 {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(WalletStagingError::Rejected("SHA256_MISMATCH"));
        }
        if upload.file.flush().is_err() || upload.file.sync_all().is_err() {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"));
        }
        drop(upload.file);
        let actual_sha256 = hex_lower(&upload.hasher.finalize());
        if actual_sha256 != sha256 {
            remove_regular_file_safe(&upload.partial_path);
            return Err(WalletStagingError::Rejected("SHA256_MISMATCH"));
        }
        let Some(staging_dir) = verified_private_subdir(state_dir, WALLET_PASS_STAGING_DIR) else {
            remove_regular_file_safe(&upload.partial_path);
            return Err(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"));
        };
        if !atomic_promote_staged_file(&staging_dir, &upload.partial_path, &upload.final_path) {
            remove_regular_file_safe(&upload.partial_path);
            return Err(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"));
        }
        Ok(StagedWalletPass {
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
        let verified_dir = verified_private_subdir(state_dir, WALLET_PASS_STAGING_DIR);
        let removed_active = if let Some(upload) = self.uploads.remove(upload_id) {
            drop(upload.file);
            if verified_dir.is_some() {
                remove_regular_file_safe(&upload.partial_path);
            }
            true
        } else {
            false
        };
        let Some(staging_dir) = verified_dir else {
            return removed_active;
        };
        let partial = staging_dir.join(format!("{upload_id}.pkpass.partial"));
        if let Ok(meta) = std::fs::symlink_metadata(&partial)
            && !meta.file_type().is_symlink()
            && meta.is_file()
        {
            remove_regular_file_safe(&partial);
            return true;
        }
        removed_active
    }

    pub(crate) fn stage_pass_from_path(
        &mut self,
        state_dir: &Path,
        file_path: &str,
        expected_sha256: &str,
        upload_id: String,
    ) -> Result<StagedWalletPass, WalletStagingError> {
        self.purge_expired(state_dir);
        if file_path.is_empty()
            || file_path.len() > 4096
            || file_path.chars().any(char::is_control)
            || !valid_sha256_hex(expected_sha256)
            || !lowercase_token(&upload_id)
        {
            return Err(WalletStagingError::Rejected("INVALID_ARGUMENT"));
        }
        let src_path = Path::new(file_path);
        let meta = std::fs::symlink_metadata(src_path)
            .map_err(|_| WalletStagingError::Rejected("INVALID_ARGUMENT"))?;
        if meta.file_type().is_symlink() {
            return Err(WalletStagingError::Rejected("SYMLINK_REJECTED"));
        }
        if !meta.is_file() {
            return Err(WalletStagingError::Rejected("INVALID_ARGUMENT"));
        }
        if meta.len() == 0 {
            return Err(WalletStagingError::Rejected("EMPTY_FILE"));
        }
        if meta.len() > MAX_WALLET_FAST_PATH_BYTES {
            return Err(WalletStagingError::Rejected("OVERSIZED"));
        }
        let mut src_opts = OpenOptions::new();
        src_opts.read(true);
        #[cfg(target_os = "linux")]
        {
            use std::os::unix::fs::OpenOptionsExt;
            src_opts.custom_flags(libc::O_NOFOLLOW);
        }
        let mut src_file = match src_opts.open(src_path) {
            Ok(file) => file,
            #[cfg(target_os = "linux")]
            Err(err) if err.raw_os_error() == Some(libc::ELOOP) => {
                return Err(WalletStagingError::Rejected("SYMLINK_REJECTED"));
            }
            Err(_) => return Err(WalletStagingError::Rejected("INVALID_ARGUMENT")),
        };
        let Ok(open_meta) = src_file.metadata() else {
            return Err(WalletStagingError::Rejected("INVALID_ARGUMENT"));
        };
        if !open_meta.file_type().is_file() {
            return Err(WalletStagingError::Rejected("INVALID_ARGUMENT"));
        }
        if open_meta.len() == 0 {
            return Err(WalletStagingError::Rejected("EMPTY_FILE"));
        }
        if open_meta.len() > MAX_WALLET_FAST_PATH_BYTES {
            return Err(WalletStagingError::Rejected("OVERSIZED"));
        }
        let staging_dir = ensure_private_subdir(state_dir, WALLET_PASS_STAGING_DIR)
            .ok_or(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"))?;
        let partial_path = staging_dir.join(format!("{upload_id}.pkpass.partial"));
        let final_path = staging_dir.join(format!("{upload_id}.pkpass"));
        let mut dst_file = create_private_new_file(&partial_path)
            .ok()
            .ok_or(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"))?;
        let mut hasher = Sha256::new();
        let mut buf = vec![0u8; STREAM_COPY_BUF_BYTES];
        let mut copied: u64 = 0;
        let copy_result = (|| -> Result<(), WalletStagingError> {
            loop {
                let n = src_file
                    .read(&mut buf)
                    .map_err(|_| WalletStagingError::Unavailable("STAGING_UNAVAILABLE"))?;
                if n == 0 {
                    break;
                }
                copied = copied.saturating_add(n as u64);
                if copied > MAX_WALLET_FAST_PATH_BYTES {
                    return Err(WalletStagingError::Rejected("OVERSIZED"));
                }
                dst_file
                    .write_all(&buf[..n])
                    .map_err(|_| WalletStagingError::Unavailable("STAGING_UNAVAILABLE"))?;
                hasher.update(&buf[..n]);
            }
            if copied == 0 {
                return Err(WalletStagingError::Rejected("EMPTY_FILE"));
            }
            dst_file
                .flush()
                .and_then(|()| dst_file.sync_all())
                .map_err(|_| WalletStagingError::Unavailable("STAGING_UNAVAILABLE"))
        })();
        buf.fill(0);
        drop(dst_file);
        if let Err(err) = copy_result {
            remove_regular_file_safe(&partial_path);
            return Err(err);
        }
        let actual_sha256 = hex_lower(&hasher.finalize());
        if actual_sha256 != expected_sha256 {
            remove_regular_file_safe(&partial_path);
            return Err(WalletStagingError::Rejected("SHA256_MISMATCH"));
        }
        if !atomic_promote_staged_file(&staging_dir, &partial_path, &final_path) {
            remove_regular_file_safe(&partial_path);
            return Err(WalletStagingError::Unavailable("STAGING_UNAVAILABLE"));
        }
        Ok(StagedWalletPass {
            token: upload_id,
            sha256: actual_sha256,
            total_bytes: copied,
            final_path,
        })
    }

    pub(crate) fn clear_active_uploads(&mut self) {
        let active = std::mem::take(&mut self.uploads);
        for (_, upload) in active {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
        }
    }

    pub(crate) fn clear_all(&mut self, state_dir: &Path) {
        self.clear_active_uploads();
        cleanup_wallet_staging_dir(state_dir);
    }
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

pub(crate) fn cleanup_wallet_staging_dir(state_dir: &Path) {
    let Some(staging_dir) = verified_private_subdir(state_dir, WALLET_PASS_STAGING_DIR) else {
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
        remove_regular_file_safe(&entry_path);
    }
}
