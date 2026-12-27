//! Symlink-hardened, Windows-safe staged file manager for Phase A5 Wallet
//! `.pkpass` uploads under `<state_dir>/wallet-pass-staging/`.

pub(crate) use crate::staged_upload::StagedFile as StagedWalletPass;
use crate::staged_upload::{RawStagingError, StagedUploadConfig, StagedUploadStore};
use std::{path::Path, time::Duration};

pub(crate) const WALLET_PASS_STAGING_DIR: &str = "wallet-pass-staging";
pub(crate) const MAX_WALLET_PASS_BYTES: u64 = 8 * 1024 * 1024;
pub(crate) const MAX_WALLET_FAST_PATH_BYTES: u64 = 4 * 1024 * 1024;
pub(crate) const MAX_WALLET_CHUNK_BYTES: usize = 64 * 1024;
pub(crate) const MAX_WALLET_CHUNK_B64: usize = MAX_WALLET_CHUNK_BYTES.div_ceil(3) * 4;
pub(crate) const MAX_CONCURRENT_WALLET_UPLOADS: usize = 2;
pub(crate) const WALLET_UPLOAD_TTL: Duration = Duration::from_secs(30 * 60);

const WALLET_UPLOAD_CONFIG: StagedUploadConfig = StagedUploadConfig {
    subdir: WALLET_PASS_STAGING_DIR,
    partial_suffix: ".pkpass.partial",
    final_suffix: ".pkpass",
    extra_sweep_suffixes: &[],
    max_upload_bytes: MAX_WALLET_PASS_BYTES,
    max_fast_path_bytes: MAX_WALLET_FAST_PATH_BYTES,
    max_chunk_bytes: MAX_WALLET_CHUNK_BYTES,
    max_concurrent_uploads: MAX_CONCURRENT_WALLET_UPLOADS,
    upload_ttl: WALLET_UPLOAD_TTL,
};

pub(crate) struct WalletPassStaging {
    store: StagedUploadStore,
}

impl Default for WalletPassStaging {
    fn default() -> Self {
        Self {
            store: StagedUploadStore::new(WALLET_UPLOAD_CONFIG),
        }
    }
}

pub(crate) enum WalletStagingError {
    Rejected(&'static str),
    Unavailable(&'static str),
}

fn map_wallet_error(err: RawStagingError) -> WalletStagingError {
    match err {
        RawStagingError::EmptyFile | RawStagingError::CopyEmpty => {
            WalletStagingError::Rejected("EMPTY_FILE")
        }
        RawStagingError::Oversized | RawStagingError::CopyOversized => {
            WalletStagingError::Rejected("OVERSIZED")
        }
        RawStagingError::SymlinkRejected => WalletStagingError::Rejected("SYMLINK_REJECTED"),
        RawStagingError::InvalidArgument
        | RawStagingError::InvalidPath
        | RawStagingError::FileNotFound
        | RawStagingError::NotRegularFile
        | RawStagingError::FileUnreadable
        | RawStagingError::OpenFileNotRegular
        | RawStagingError::InvalidChunk => WalletStagingError::Rejected("INVALID_ARGUMENT"),
        RawStagingError::TooManyUploads => WalletStagingError::Rejected("TOO_MANY_UPLOADS"),
        RawStagingError::UnknownUpload => WalletStagingError::Rejected("UPLOAD_NOT_FOUND"),
        RawStagingError::SessionMismatch => WalletStagingError::Rejected("SESSION_MISMATCH"),
        RawStagingError::SizeOverflow
        | RawStagingError::OffsetMismatch
        | RawStagingError::IncompleteUpload => WalletStagingError::Rejected("OFFSET_MISMATCH"),
        RawStagingError::ExpectedSha256Mismatch | RawStagingError::ChecksumMismatch => {
            WalletStagingError::Rejected("SHA256_MISMATCH")
        }
        RawStagingError::StagingDirUnavailable
        | RawStagingError::CreateFailed
        | RawStagingError::ReadFailed
        | RawStagingError::WriteFailed
        | RawStagingError::FlushFailed
        | RawStagingError::FinalizeFailed => {
            WalletStagingError::Unavailable("STAGING_UNAVAILABLE")
        }
    }
}

impl WalletPassStaging {
    pub(crate) fn begin_upload(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        epoch: &str,
        total_bytes: u64,
        expected_sha256: &str,
        upload_id: String,
    ) -> Result<String, WalletStagingError> {
        self.store
            .begin_upload(
                state_dir,
                pair_id,
                epoch,
                total_bytes,
                expected_sha256,
                upload_id,
            )
            .map_err(map_wallet_error)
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
        self.store
            .append_chunk(state_dir, pair_id, epoch, upload_id, byte_offset, chunk)
            .map_err(map_wallet_error)
    }

    pub(crate) fn finish_upload(
        &mut self,
        state_dir: &Path,
        pair_id: &str,
        epoch: &str,
        upload_id: &str,
        sha256: &str,
    ) -> Result<StagedWalletPass, WalletStagingError> {
        self.store
            .finish_upload(state_dir, pair_id, epoch, upload_id, sha256)
            .map_err(map_wallet_error)
    }

    pub(crate) fn cancel_upload(&mut self, state_dir: &Path, upload_id: &str) -> bool {
        self.store.cancel_upload(state_dir, upload_id)
    }

    pub(crate) fn stage_pass_from_path(
        &mut self,
        state_dir: &Path,
        file_path: &str,
        expected_sha256: &str,
        upload_id: String,
    ) -> Result<StagedWalletPass, WalletStagingError> {
        self.store
            .stage_from_path(state_dir, file_path, Some(expected_sha256), upload_id)
            .map_err(map_wallet_error)
    }

    pub(crate) fn clear_all(&mut self, state_dir: &Path) {
        self.store.clear_all(state_dir);
    }
}
