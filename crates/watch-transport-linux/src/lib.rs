//! Linux composition: Rust owns worker/session lifetime and the HCI broker;
//! the shared JVM engine supplies the verified Watch protocol.
#[cfg(not(target_os = "windows"))]
mod adapters;
#[cfg(target_os = "windows")]
#[path = "windows_adapters.rs"]
mod adapters;
mod app_install_staging;
mod b64;
mod backend;
mod health;
#[cfg(all(test, not(target_os = "windows")))]
mod rtl8852ce;
mod staged_upload;
mod staging_fs;
mod state;
mod wallet_staging;
mod watch_connectivity;
mod watch_settings;
#[cfg(all(test, not(target_os = "windows")))]
#[path = "windows_adapters.rs"]
mod windows_adapters;
#[cfg(any(test, target_os = "windows"))]
mod windows_usb_backend;
mod worker;

#[cfg(target_os = "windows")]
pub mod usb;

pub use backend::{CONTROL_SOCKET_METHODS, LinuxBackend, is_control_socket_method};
pub use backend::LinuxBackend as DesktopProtocolBackend;
