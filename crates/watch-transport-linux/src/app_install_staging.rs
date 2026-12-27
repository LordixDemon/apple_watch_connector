//! Symlink-hardened, Windows-safe staged file manager for M4 WatchKit `.ipa`
//! uploads and `.mobileprovision` profiles under `<state_dir>/app-install-staging/`.

pub(crate) use crate::staged_upload::StagedFile;
use crate::{
    staged_upload::{RawStagingError, StagedUploadConfig, StagedUploadStore},
    staging_fs::{atomic_promote_staged_file, create_private_new_file, ensure_private_subdir},
    state::{lowercase_token, valid_sha256_hex},
};
pub(crate) use crate::staging_fs::{remove_regular_file_safe as remove_staged_file, sha256_hex};
use std::{io::Write, path::Path, time::Duration};

pub(crate) const APP_INSTALL_STAGING_DIR: &str = "app-install-staging";
pub(crate) const MAX_WATCH_APP_BYTES: u64 = 128 * 1024 * 1024;
pub(crate) const MAX_WATCH_APP_CHUNK_BYTES: usize = 64 * 1024;
pub(crate) const MAX_WATCH_APP_CHUNK_B64: usize = MAX_WATCH_APP_CHUNK_BYTES.div_ceil(3) * 4;
pub(crate) const MAX_WATCH_PROFILE_BYTES: usize = 128 * 1024;
pub(crate) const MAX_WATCH_PROFILE_B64: usize = MAX_WATCH_PROFILE_BYTES.div_ceil(3) * 4;
pub(crate) const MAX_CONCURRENT_APP_UPLOADS: usize = 2;
pub(crate) const APP_UPLOAD_TTL: Duration = Duration::from_secs(30 * 60);

const APP_UPLOAD_CONFIG: StagedUploadConfig = StagedUploadConfig {
    subdir: APP_INSTALL_STAGING_DIR,
    partial_suffix: ".ipa.partial",
    final_suffix: ".ipa",
    extra_sweep_suffixes: &[".mobileprovision", ".mobileprovision.partial"],
    max_upload_bytes: MAX_WATCH_APP_BYTES,
    max_fast_path_bytes: MAX_WATCH_APP_BYTES,
    max_chunk_bytes: MAX_WATCH_APP_CHUNK_BYTES,
    max_concurrent_uploads: MAX_CONCURRENT_APP_UPLOADS,
    upload_ttl: APP_UPLOAD_TTL,
};

pub(crate) struct AppInstallStaging {
    store: StagedUploadStore,
}

impl Default for AppInstallStaging {
    fn default() -> Self {
        Self {
            store: StagedUploadStore::new(APP_UPLOAD_CONFIG),
        }
    }
}

pub(crate) enum StagingError {
    Rejected(&'static str, &'static str),
    Unavailable(&'static str),
}

fn map_app_error(err: RawStagingError, from_finish: bool, from_path: bool) -> StagingError {
    match err {
        RawStagingError::EmptyFile | RawStagingError::Oversized => StagingError::Rejected(
            "INVALID_SIZE",
            "Watch app package must be between 1 byte and 128 MiB",
        ),
        RawStagingError::CopyOversized => {
            StagingError::Rejected("INVALID_SIZE", "Watch app package exceeds 128 MiB")
        }
        RawStagingError::CopyEmpty => {
            StagingError::Rejected("INVALID_SIZE", "Watch app package is empty")
        }
        RawStagingError::InvalidArgument => StagingError::Rejected(
            "INVALID_ARGUMENT",
            if from_finish {
                "Invalid upload token or SHA-256"
            } else {
                "Invalid SHA-256 or upload token"
            },
        ),
        RawStagingError::InvalidPath => {
            StagingError::Rejected("INVALID_PATH", "Invalid local Watch app package path")
        }
        RawStagingError::FileNotFound => {
            StagingError::Rejected("FILE_NOT_FOUND", "Watch app package file not found")
        }
        RawStagingError::SymlinkRejected | RawStagingError::NotRegularFile => {
            StagingError::Rejected(
                "INVALID_FILE_TYPE",
                "Watch app package path must be a regular non-symlink file",
            )
        }
        RawStagingError::FileUnreadable => {
            StagingError::Rejected("FILE_UNREADABLE", "Could not open Watch app package file")
        }
        RawStagingError::OpenFileNotRegular => StagingError::Rejected(
            "INVALID_FILE_TYPE",
            "Watch app package must be a regular file within 128 MiB",
        ),
        RawStagingError::TooManyUploads => StagingError::Rejected(
            "TOO_MANY_UPLOADS",
            "Maximum concurrent Watch app uploads reached",
        ),
        RawStagingError::InvalidChunk => {
            StagingError::Rejected("INVALID_CHUNK", "Upload chunk is empty or exceeds 64 KiB")
        }
        RawStagingError::UnknownUpload => {
            StagingError::Rejected("UNKNOWN_UPLOAD", "Upload session not found or expired")
        }
        RawStagingError::SessionMismatch if from_finish => StagingError::Rejected(
            "INCOMPLETE_UPLOAD",
            "Uploaded bytes or session metadata did not match",
        ),
        RawStagingError::SessionMismatch => StagingError::Rejected(
            "SESSION_MISMATCH",
            "Upload session belongs to a different Watch epoch",
        ),
        RawStagingError::SizeOverflow => StagingError::Rejected(
            "SIZE_OVERFLOW",
            "Upload chunk overflows total package size",
        ),
        RawStagingError::OffsetMismatch => StagingError::Rejected(
            "OFFSET_MISMATCH",
            "Upload chunk offset does not match staged file",
        ),
        RawStagingError::IncompleteUpload | RawStagingError::ExpectedSha256Mismatch => {
            StagingError::Rejected(
                "INCOMPLETE_UPLOAD",
                "Uploaded bytes or session metadata did not match",
            )
        }
        RawStagingError::ChecksumMismatch => StagingError::Rejected(
            "CHECKSUM_MISMATCH",
            "Staged Watch app SHA-256 digest mismatch",
        ),
        RawStagingError::StagingDirUnavailable => {
            StagingError::Unavailable("Staging directory unavailable")
        }
        RawStagingError::CreateFailed => StagingError::Unavailable(if from_path {
            "Could not create staged file"
        } else {
            "Could not create staged upload"
        }),
        RawStagingError::ReadFailed => {
            StagingError::Unavailable("Error reading local Watch app package")
        }
        RawStagingError::WriteFailed => StagingError::Unavailable(if from_path {
            "Error writing staged Watch app package"
        } else {
            "Failed writing staged package chunk"
        }),
        RawStagingError::FlushFailed => StagingError::Unavailable(if from_path {
            "Error flushing staged Watch app package"
        } else {
            "Could not flush staged Watch app file"
        }),
        RawStagingError::FinalizeFailed => {
            StagingError::Unavailable("Could not finalize staged Watch app file")
        }
    }
}

impl AppInstallStaging {
    pub(crate) fn purge_expired(&mut self, state_dir: &Path) {
        self.purge_expired_with_ttl(state_dir, APP_UPLOAD_TTL);
    }

    pub(crate) fn purge_expired_with_ttl(&mut self, state_dir: &Path, ttl: Duration) {
        self.store.purge_expired_with_ttl(state_dir, ttl);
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
        self.store
            .begin_upload(
                state_dir,
                pair_id,
                epoch,
                total_bytes,
                expected_sha256,
                upload_id,
            )
            .map_err(|err| map_app_error(err, false, false))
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
        self.store
            .append_chunk(state_dir, pair_id, epoch, upload_id, byte_offset, chunk)
            .map_err(|err| map_app_error(err, false, false))
    }

    pub(crate) fn finish_upload(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        epoch: &str,
        upload_id: &str,
        sha256: &str,
    ) -> Result<StagedFile, StagingError> {
        self.store
            .finish_upload(state_dir, pair_id, epoch, upload_id, sha256)
            .map_err(|err| map_app_error(err, true, false))
    }

    pub(crate) fn cancel_upload(&mut self, state_dir: &Path, upload_id: &str) -> bool {
        self.store.cancel_upload(state_dir, upload_id)
    }

    pub(crate) fn stage_app_from_path(
        &mut self,
        state_dir: &Path,
        file_path: &str,
        upload_id: String,
    ) -> Result<StagedFile, StagingError> {
        self.store
            .stage_from_path(state_dir, file_path, None, upload_id)
            .map_err(|err| map_app_error(err, false, true))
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
        let staging_dir = ensure_private_subdir(state_dir, APP_INSTALL_STAGING_DIR)
            .ok_or(StagingError::Unavailable("Staging directory unavailable"))?;
        let partial_path = staging_dir.join(format!("{token_uuid}.mobileprovision.partial"));
        let final_path = staging_dir.join(format!("{token_uuid}.mobileprovision"));
        let mut file = create_private_new_file(&partial_path)
            .ok()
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

    pub(crate) fn clear_all(&mut self, state_dir: &Path) {
        self.store.clear_all(state_dir);
    }
}
