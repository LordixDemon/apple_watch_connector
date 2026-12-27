//! Off-FFI 4-endpoint direct-egress TCP readiness prober for autonomous
//! Apple Pay / APNs / On-Watch App Store endpoint reachability checks.

use crate::{staging_fs::unix_now_ms, state::LocalReadinessProbe};
use std::{
    net::{SocketAddr, TcpStream, ToSocketAddrs},
    sync::mpsc,
    time::{Duration, Instant},
};

const READINESS_PROBE_WALL_TIMEOUT: Duration = Duration::from_secs(5);
const READINESS_SINGLE_PORT_TIMEOUT: Duration = Duration::from_secs(4);
const READINESS_MULTI_PORT_TIMEOUT: Duration = Duration::from_secs(2);
const READINESS_MIN_ADDR_TIMEOUT: Duration = Duration::from_millis(500);
const READINESS_MAX_ADDRS_PER_PORT: usize = 4;

pub(super) fn interleave_probe_addrs(
    addrs: impl IntoIterator<Item = SocketAddr>,
) -> Vec<SocketAddr> {
    let mut v4 = Vec::new();
    let mut v6 = Vec::new();
    for addr in addrs {
        match addr {
            SocketAddr::V4(_) => {
                if !v4.contains(&addr) {
                    v4.push(addr);
                }
            }
            SocketAddr::V6(_) => {
                if !v6.contains(&addr) {
                    v6.push(addr);
                }
            }
        }
    }
    let mut out = Vec::with_capacity(READINESS_MAX_ADDRS_PER_PORT);
    let mut i4 = 0usize;
    let mut i6 = 0usize;
    while out.len() < READINESS_MAX_ADDRS_PER_PORT && (i4 < v4.len() || i6 < v6.len()) {
        if i4 < v4.len() {
            out.push(v4[i4]);
            i4 += 1;
        }
        if out.len() < READINESS_MAX_ADDRS_PER_PORT && i6 < v6.len() {
            out.push(v6[i6]);
            i6 += 1;
        }
    }
    out
}

pub(super) fn port_probe_budget(port_count: usize, wall_remaining: Duration) -> Duration {
    let cap = if port_count > 1 {
        READINESS_MULTI_PORT_TIMEOUT
    } else {
        READINESS_SINGLE_PORT_TIMEOUT
    };
    wall_remaining.min(cap)
}

pub(super) fn addr_probe_timeout(
    port_remaining: Duration,
    wall_remaining: Duration,
    remaining_addrs: usize,
) -> Option<Duration> {
    let effective = port_remaining.min(wall_remaining);
    if effective.is_zero() || remaining_addrs == 0 {
        return None;
    }
    let fair_share = effective / (remaining_addrs as u32);
    Some(fair_share.max(READINESS_MIN_ADDR_TIMEOUT).min(effective))
}

fn probe_tcp_endpoint(
    host: &str,
    port: u16,
    port_deadline: Instant,
    wall_deadline: Instant,
) -> bool {
    let now = Instant::now();
    if now >= port_deadline || now >= wall_deadline {
        return false;
    }
    let Ok(addrs) = (host, port).to_socket_addrs() else {
        return false;
    };
    let candidates = interleave_probe_addrs(addrs);
    let total = candidates.len();
    for (idx, addr) in candidates.into_iter().enumerate() {
        let now = Instant::now();
        let port_remaining = port_deadline.saturating_duration_since(now);
        let wall_remaining = wall_deadline.saturating_duration_since(now);
        let Some(timeout) = addr_probe_timeout(port_remaining, wall_remaining, total - idx) else {
            break;
        };
        if let Ok(stream) = TcpStream::connect_timeout(&addr, timeout) {
            drop(stream);
            return true;
        }
    }
    false
}

/// Runs the 4 hardcoded Apple Pay / APNs / App Store direct-egress TCP probes in parallel
/// with a hard 5 s wall-clock deadline covering BOTH DNS resolution and TCP connect.
pub(super) fn run_direct_egress_readiness_probe() -> LocalReadinessProbe {
    let deadline = Instant::now() + READINESS_PROBE_WALL_TIMEOUT;
    let (tx, rx) = mpsc::channel::<(u8, bool)>();

    let endpoints: [(u8, &'static str, &'static [u16]); 4] = [
        (0, "smp-device.apple.com", &[443]),
        (1, "courier.push.apple.com", &[5223, 443]),
        (2, "bag.itunes.apple.com", &[443]),
        (3, "is1-ssl.mzstatic.com", &[443]),
    ];

    for (idx, host, ports) in endpoints {
        let sender = tx.clone();
        let _ = std::thread::Builder::new()
            .name(format!("watch-readiness-probe-{idx}"))
            .spawn(move || {
                let mut ok = false;
                let port_count = ports.len();
                for &port in ports {
                    let now = Instant::now();
                    let wall_remaining = deadline.saturating_duration_since(now);
                    if wall_remaining.is_zero() {
                        break;
                    }
                    let port_deadline = now + port_probe_budget(port_count, wall_remaining);
                    if probe_tcp_endpoint(host, port, port_deadline, deadline) {
                        ok = true;
                        break;
                    }
                }
                let _ = sender.send((idx, ok));
            });
    }
    drop(tx);

    let mut results: [Option<bool>; 4] = [None; 4];
    let mut received = 0usize;
    while received < 4 {
        let remaining = deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() {
            break;
        }
        match rx.recv_timeout(remaining) {
            Ok((idx, ok)) => {
                if let Some(slot) = results.get_mut(idx as usize)
                    && slot.is_none()
                {
                    *slot = Some(ok);
                    received += 1;
                }
            }
            Err(_) => break,
        }
    }

    let apple_pay = results[0].unwrap_or(false);
    let apns = results[1].unwrap_or(false);
    let app_store_bag = results[2].unwrap_or(false);
    let app_store_cdn = results[3].unwrap_or(false);
    let any_failed = !(apple_pay && apns && app_store_bag && app_store_cdn);

    LocalReadinessProbe {
        probe_revision: 0,
        last_probe_at_ms: unix_now_ms(),
        apple_pay_endpoint_reachable: Some(apple_pay),
        apns_endpoint_reachable: Some(apns),
        app_store_bag_reachable: Some(app_store_bag),
        app_store_cdn_reachable: Some(app_store_cdn),
        probe_via_socks_proxy: false,
        last_probe_error_code: any_failed.then(|| "PROBE_FAILED".to_owned()),
    }
}
