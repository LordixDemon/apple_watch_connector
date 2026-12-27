//! Shared symlink-hardened private staging, hashing, and bounded JSON file helpers
//! used across desktop app install staging, WatchConnectivity, and offline caches.

use sha2::{Digest, Sha256};
use std::{
    fs::{File, OpenOptions},
    io::{self, Read},
    path::{Path, PathBuf},
    time::{SystemTime, UNIX_EPOCH},
};
use zeroize::Zeroize;

pub(crate) fn sha256_digest(bytes: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    let mut out = [0u8; 32];
    out.copy_from_slice(&hasher.finalize());
    out
}

pub(crate) fn sha256_hex(bytes: &[u8]) -> String {
    let mut digest = sha256_digest(bytes);
    let hex = hex_lower(&digest);
    digest.zeroize();
    hex
}

pub(crate) fn hex_lower(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

pub(crate) fn verified_private_subdir(state_dir: &Path, subdir: &str) -> Option<PathBuf> {
    if state_dir.as_os_str().is_empty() {
        return None;
    }
    let root_meta = std::fs::symlink_metadata(state_dir).ok()?;
    if root_meta.file_type().is_symlink() || !root_meta.is_dir() {
        return None;
    }
    let dir = state_dir.join(subdir);
    let dir_meta = std::fs::symlink_metadata(&dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
        return None;
    }
    let canon_root = std::fs::canonicalize(state_dir).ok()?;
    let canon_dir = std::fs::canonicalize(&dir).ok()?;
    if canon_dir.parent() != Some(canon_root.as_path())
        || canon_dir.file_name() != Some(std::ffi::OsStr::new(subdir))
    {
        return None;
    }
    Some(dir)
}

pub(crate) fn ensure_private_subdir(state_dir: &Path, subdir: &str) -> Option<PathBuf> {
    if state_dir.as_os_str().is_empty() {
        return None;
    }
    if let Ok(root_meta) = std::fs::symlink_metadata(state_dir)
        && (root_meta.file_type().is_symlink() || !root_meta.is_dir())
    {
        return None;
    }
    let dir = state_dir.join(subdir);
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
    let verified = verified_private_subdir(state_dir, subdir)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&verified, std::fs::Permissions::from_mode(0o700));
    }
    Some(verified)
}

pub(crate) fn create_private_new_file(path: &Path) -> io::Result<File> {
    if std::fs::symlink_metadata(path).is_ok() {
        return Err(io::Error::new(
            io::ErrorKind::AlreadyExists,
            "staged file already exists",
        ));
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
    let file = opts.open(path)?;
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        drop(file);
        remove_regular_file_safe(path);
        return Err(io::Error::other("staged path is not a regular file"));
    }
    Ok(file)
}

pub(crate) fn clear_readonly_if_regular(path: &Path) {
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
}

pub(crate) fn remove_regular_file_safe(path: &Path) {
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return;
    };
    if meta.file_type().is_symlink() || !meta.is_file() {
        return;
    }
    clear_readonly_if_regular(path);
    let _ = std::fs::remove_file(path);
}

pub(crate) fn remove_tree_no_symlinks(root: &Path, depth: usize) {
    if depth > 8 {
        return;
    }
    let Ok(meta) = std::fs::symlink_metadata(root) else {
        return;
    };
    if meta.file_type().is_symlink() {
        return;
    }
    if meta.is_file() {
        remove_regular_file_safe(root);
        return;
    }
    if !meta.is_dir() {
        return;
    }
    if let Ok(entries) = std::fs::read_dir(root) {
        for entry in entries.flatten() {
            let p = entry.path();
            let Ok(em) = std::fs::symlink_metadata(&p) else {
                continue;
            };
            if em.file_type().is_symlink() {
                // Unlink the symlink entry itself without ever following or touching its target.
                let _ = std::fs::remove_file(&p);
                #[cfg(target_os = "windows")]
                {
                    let _ = std::fs::remove_dir(&p);
                }
                continue;
            }
            if em.is_dir() {
                remove_tree_no_symlinks(&p, depth + 1);
            } else if em.is_file() {
                remove_regular_file_safe(&p);
            }
        }
    }
    let _ = std::fs::remove_dir(root);
}

/// Reads a bounded non-symlink regular JSON file under `<state_dir>/<subdir>/<filename>`
/// without rejecting symlinked `state_dir` roots (e.g. macOS `/var` -> `/private/var` temp dirs).
pub(crate) fn read_bounded_private_json_file(
    state_dir: &Path,
    subdir: &str,
    filename: &str,
    max_bytes: usize,
) -> Option<String> {
    let dir = state_dir.join(subdir);
    let dir_meta = std::fs::symlink_metadata(&dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.is_dir() {
        return None;
    }
    let path = dir.join(filename);
    let meta = std::fs::symlink_metadata(&path).ok()?;
    let ft = meta.file_type();
    if ft.is_symlink() || !ft.is_file() || meta.len() == 0 || meta.len() > max_bytes as u64 {
        return None;
    }
    let mut opts = OpenOptions::new();
    opts.read(true);
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.custom_flags(libc::O_NOFOLLOW);
    }
    let file = match opts.open(&path) {
        Ok(file) => file,
        #[cfg(target_os = "linux")]
        Err(err) if err.raw_os_error() == Some(libc::ELOOP) => return None,
        Err(_) => return None,
    };
    if !file.metadata().is_ok_and(|m| m.file_type().is_file()) {
        return None;
    }
    let cap = usize::try_from(meta.len()).unwrap_or(0);
    let mut bytes = Vec::with_capacity(cap);
    file.take((max_bytes + 1) as u64)
        .read_to_end(&mut bytes)
        .ok()?;
    if bytes.is_empty() || bytes.len() > max_bytes {
        return None;
    }
    String::from_utf8(bytes).ok()
}

pub(crate) fn atomic_promote_staged_file(
    staging_dir: &Path,
    partial_path: &Path,
    final_path: &Path,
) -> bool {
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

pub(crate) fn cleanup_private_subdir_files(state_dir: &Path, subdir: &str) {
    let Some(staging_dir) = verified_private_subdir(state_dir, subdir) else {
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

pub(crate) fn unix_now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .ok()
        .and_then(|d| i64::try_from(d.as_millis()).ok())
        .unwrap_or(0)
}
