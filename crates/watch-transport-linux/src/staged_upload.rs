//! Shared symlink-hardened, Windows-safe staged upload store backing both
//! M4 WatchKit `.ipa` uploads and Phase A5 Wallet `.pkpass` uploads.

use crate::{
    staging_fs::{
        atomic_promote_staged_file, cleanup_private_subdir_files, create_private_new_file,
        ensure_private_subdir, hex_lower, remove_regular_file_safe, verified_private_subdir,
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

const STREAM_COPY_BUF_BYTES: usize = 64 * 1024;

#[derive(Clone, Copy)]
pub(crate) struct StagedUploadConfig {
    pub(crate) subdir: &'static str,
    pub(crate) partial_suffix: &'static str,
    pub(crate) final_suffix: &'static str,
    pub(crate) extra_sweep_suffixes: &'static [&'static str],
    pub(crate) max_upload_bytes: u64,
    pub(crate) max_fast_path_bytes: u64,
    pub(crate) max_chunk_bytes: usize,
    pub(crate) max_concurrent_uploads: usize,
    pub(crate) upload_ttl: Duration,
}

struct PendingUpload {
    pair_id: String,
    epoch: String,
    total_bytes: u64,
    expected_sha256: String,
    bytes_written: u64,
    partial_path: PathBuf,
    final_path: PathBuf,
    file: File,
    hasher: Sha256,
    created_at: Instant,
}

pub(crate) struct StagedFile {
    pub(crate) token: String,
    pub(crate) sha256: String,
    pub(crate) total_bytes: u64,
    pub(crate) final_path: PathBuf,
}

pub(crate) enum RawStagingError {
    EmptyFile,
    Oversized,
    CopyEmpty,
    CopyOversized,
    InvalidArgument,
    InvalidPath,
    FileNotFound,
    SymlinkRejected,
    NotRegularFile,
    FileUnreadable,
    OpenFileNotRegular,
    TooManyUploads,
    InvalidChunk,
    UnknownUpload,
    SessionMismatch,
    SizeOverflow,
    OffsetMismatch,
    IncompleteUpload,
    ExpectedSha256Mismatch,
    ChecksumMismatch,
    StagingDirUnavailable,
    CreateFailed,
    ReadFailed,
    WriteFailed,
    FlushFailed,
    FinalizeFailed,
}

pub(crate) struct StagedUploadStore {
    config: StagedUploadConfig,
    uploads: BTreeMap<String, PendingUpload>,
}

impl StagedUploadStore {
    pub(crate) fn new(config: StagedUploadConfig) -> Self {
        Self {
            config,
            uploads: BTreeMap::new(),
        }
    }

    pub(crate) fn purge_expired(&mut self, state_dir: &Path) {
        self.purge_expired_with_ttl(state_dir, self.config.upload_ttl);
    }

    pub(crate) fn purge_expired_with_ttl(&mut self, state_dir: &Path, ttl: Duration) {
        let expired_ids: Vec<String> = self
            .uploads
            .iter()
            .filter(|(_, u)| u.created_at.elapsed() >= ttl)
            .map(|(id, _)| id.clone())
            .collect();
        let verified_dir = verified_private_subdir(state_dir, self.config.subdir);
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
            if let Some(id_prefix) = name_str.strip_suffix(self.config.partial_suffix) {
                if self.uploads.contains_key(id_prefix) {
                    continue;
                }
            } else if !name_str.ends_with(self.config.final_suffix)
                && !self
                    .config
                    .extra_sweep_suffixes
                    .iter()
                    .any(|suffix| name_str.ends_with(suffix))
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
    ) -> Result<String, RawStagingError> {
        self.purge_expired(state_dir);
        if total_bytes == 0 {
            return Err(RawStagingError::EmptyFile);
        }
        if total_bytes > self.config.max_upload_bytes {
            return Err(RawStagingError::Oversized);
        }
        if !valid_sha256_hex(expected_sha256) || !lowercase_token(&upload_id) {
            return Err(RawStagingError::InvalidArgument);
        }
        let stale_ids: Vec<String> = self
            .uploads
            .iter()
            .filter(|(_, u)| u.pair_id != pair_id || u.epoch != epoch)
            .map(|(id, _)| id.clone())
            .collect();
        if !stale_ids.is_empty() {
            let staging_safe = verified_private_subdir(state_dir, self.config.subdir).is_some();
            for id in stale_ids {
                if let Some(upload) = self.uploads.remove(&id) {
                    drop(upload.file);
                    if staging_safe {
                        remove_regular_file_safe(&upload.partial_path);
                    }
                }
            }
        }
        if self.uploads.len() >= self.config.max_concurrent_uploads {
            return Err(RawStagingError::TooManyUploads);
        }
        let staging_dir = ensure_private_subdir(state_dir, self.config.subdir)
            .ok_or(RawStagingError::StagingDirUnavailable)?;
        let partial_path = staging_dir.join(format!("{upload_id}{}", self.config.partial_suffix));
        let final_path = staging_dir.join(format!("{upload_id}{}", self.config.final_suffix));
        let file = create_private_new_file(&partial_path)
            .ok()
            .ok_or(RawStagingError::CreateFailed)?;
        self.uploads.insert(
            upload_id.clone(),
            PendingUpload {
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
    ) -> Result<(u64, u64), RawStagingError> {
        self.purge_expired(state_dir);
        if !lowercase_token(upload_id)
            || chunk.is_empty()
            || chunk.len() > self.config.max_chunk_bytes
        {
            return Err(RawStagingError::InvalidChunk);
        }
        let Some(upload) = self.uploads.get_mut(upload_id) else {
            return Err(RawStagingError::UnknownUpload);
        };
        if upload.pair_id != pair_id || upload.epoch != epoch {
            return Err(RawStagingError::SessionMismatch);
        }
        let Some(next_offset) = upload.bytes_written.checked_add(chunk.len() as u64) else {
            return Err(RawStagingError::SizeOverflow);
        };
        if byte_offset != upload.bytes_written || next_offset > upload.total_bytes {
            return Err(RawStagingError::OffsetMismatch);
        }
        if upload.file.write_all(chunk).is_err() {
            if let Some(failed) = self.uploads.remove(upload_id) {
                drop(failed.file);
                remove_regular_file_safe(&failed.partial_path);
            }
            return Err(RawStagingError::WriteFailed);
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
    ) -> Result<StagedFile, RawStagingError> {
        self.purge_expired(state_dir);
        if !lowercase_token(upload_id) || !valid_sha256_hex(sha256) {
            return Err(RawStagingError::InvalidArgument);
        }
        let Some(mut upload) = self.uploads.remove(upload_id) else {
            return Err(RawStagingError::UnknownUpload);
        };
        if upload.pair_id != pair_id || upload.epoch != epoch {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(RawStagingError::SessionMismatch);
        }
        if upload.bytes_written != upload.total_bytes {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(RawStagingError::IncompleteUpload);
        }
        if upload.expected_sha256 != sha256 {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(RawStagingError::ExpectedSha256Mismatch);
        }
        if upload.file.flush().is_err() || upload.file.sync_all().is_err() {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
            return Err(RawStagingError::FlushFailed);
        }
        drop(upload.file);
        let actual_sha256 = hex_lower(&upload.hasher.finalize());
        if actual_sha256 != sha256 {
            remove_regular_file_safe(&upload.partial_path);
            return Err(RawStagingError::ChecksumMismatch);
        }
        // If the staging dir was replaced with a symlink, do NOT unlink `upload.partial_path`.
        let Some(staging_dir) = verified_private_subdir(state_dir, self.config.subdir) else {
            return Err(RawStagingError::StagingDirUnavailable);
        };
        if !atomic_promote_staged_file(&staging_dir, &upload.partial_path, &upload.final_path) {
            remove_regular_file_safe(&upload.partial_path);
            return Err(RawStagingError::FinalizeFailed);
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
        let verified_dir = verified_private_subdir(state_dir, self.config.subdir);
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
        let partial = staging_dir.join(format!("{upload_id}{}", self.config.partial_suffix));
        if let Ok(meta) = std::fs::symlink_metadata(&partial)
            && !meta.file_type().is_symlink()
            && meta.is_file()
        {
            remove_regular_file_safe(&partial);
            return true;
        }
        removed_active
    }

    pub(crate) fn stage_from_path(
        &mut self,
        state_dir: &Path,
        file_path: &str,
        expected_sha256: Option<&str>,
        upload_id: String,
    ) -> Result<StagedFile, RawStagingError> {
        self.purge_expired(state_dir);
        if file_path.is_empty()
            || file_path.len() > 4096
            || file_path.chars().any(char::is_control)
            || !lowercase_token(&upload_id)
        {
            return Err(RawStagingError::InvalidPath);
        }
        if expected_sha256.is_some_and(|sha| !valid_sha256_hex(sha)) {
            return Err(RawStagingError::InvalidArgument);
        }
        let src_path = Path::new(file_path);
        let meta = std::fs::symlink_metadata(src_path).map_err(|_| RawStagingError::FileNotFound)?;
        if meta.file_type().is_symlink() {
            return Err(RawStagingError::SymlinkRejected);
        }
        if !meta.is_file() {
            return Err(RawStagingError::NotRegularFile);
        }
        if meta.len() == 0 {
            return Err(RawStagingError::EmptyFile);
        }
        if meta.len() > self.config.max_fast_path_bytes {
            return Err(RawStagingError::Oversized);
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
                return Err(RawStagingError::SymlinkRejected);
            }
            Err(_) => return Err(RawStagingError::FileUnreadable),
        };
        let Ok(open_meta) = src_file.metadata() else {
            return Err(RawStagingError::OpenFileNotRegular);
        };
        if !open_meta.file_type().is_file() {
            return Err(RawStagingError::OpenFileNotRegular);
        }
        if open_meta.len() == 0 {
            return Err(RawStagingError::EmptyFile);
        }
        if open_meta.len() > self.config.max_fast_path_bytes {
            return Err(RawStagingError::Oversized);
        }
        let staging_dir = ensure_private_subdir(state_dir, self.config.subdir)
            .ok_or(RawStagingError::StagingDirUnavailable)?;
        let partial_path = staging_dir.join(format!("{upload_id}{}", self.config.partial_suffix));
        let final_path = staging_dir.join(format!("{upload_id}{}", self.config.final_suffix));
        let mut dst_file = create_private_new_file(&partial_path)
            .ok()
            .ok_or(RawStagingError::CreateFailed)?;
        let mut hasher = Sha256::new();
        let mut buf = vec![0u8; STREAM_COPY_BUF_BYTES];
        let mut copied: u64 = 0;
        let copy_result = (|| -> Result<(), RawStagingError> {
            loop {
                let n = src_file
                    .read(&mut buf)
                    .map_err(|_| RawStagingError::ReadFailed)?;
                if n == 0 {
                    break;
                }
                copied = copied.saturating_add(n as u64);
                if copied > self.config.max_fast_path_bytes {
                    return Err(RawStagingError::CopyOversized);
                }
                dst_file
                    .write_all(&buf[..n])
                    .map_err(|_| RawStagingError::WriteFailed)?;
                hasher.update(&buf[..n]);
            }
            if copied == 0 {
                return Err(RawStagingError::CopyEmpty);
            }
            dst_file
                .flush()
                .and_then(|()| dst_file.sync_all())
                .map_err(|_| RawStagingError::FlushFailed)
        })();
        buf.fill(0);
        drop(dst_file);
        if let Err(err) = copy_result {
            remove_regular_file_safe(&partial_path);
            return Err(err);
        }
        let actual_sha256 = hex_lower(&hasher.finalize());
        if expected_sha256.is_some_and(|exp| actual_sha256 != exp) {
            remove_regular_file_safe(&partial_path);
            return Err(RawStagingError::ChecksumMismatch);
        }
        if !atomic_promote_staged_file(&staging_dir, &partial_path, &final_path) {
            remove_regular_file_safe(&partial_path);
            return Err(RawStagingError::FinalizeFailed);
        }
        Ok(StagedFile {
            token: upload_id,
            sha256: actual_sha256,
            total_bytes: copied,
            final_path,
        })
    }

    pub(crate) fn clear_all(&mut self, state_dir: &Path) {
        let active = std::mem::take(&mut self.uploads);
        for (_, upload) in active {
            drop(upload.file);
            remove_regular_file_safe(&upload.partial_path);
        }
        cleanup_private_subdir_files(state_dir, self.config.subdir);
    }
}
