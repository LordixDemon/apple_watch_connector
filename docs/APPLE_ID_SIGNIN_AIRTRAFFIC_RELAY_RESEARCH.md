# Apple ID sign-in, AirTraffic account handoff, and relay SOCKS upstream

Research notes from bringing up a Series 7 (Watch6,7, watchOS 26.6.1) on a Windows
host, plus two small bridge changes that fall out of it. Everything here is
observational; no account secrets, tokens, or payload bytes are recorded.

## 1. AirTraffic account-handoff channel admits Class-D

The Watch opens a dedicated encrypted IDS connector
`account/com.apple.private.alloy.airtraffic/domain` and, on a media/App Store
trigger, sends an AirTraffic request over it:

```
req cmd=SyncKeybag dataClass=AirFair2
paramKeys=[DeviceCert, KeybagData, HWInfoString, AccountDSIDs,
           KeyTypeVersion, KeyTypeDeviceType]
```

This is the FairPlay (AirFair2) keybag-sync handoff to the paired "phone". The
account variant of the channel arrives on **Class-D**, while the earlier
media-sync measurements (`WATCH61_23U95_AIRTRAFFIC_MEDIA_SYNC.md`) used Class-C.
`IdsEncryptedChannelPolicy.airTraffic()` pins a single class, so
`IdsServiceConnectorCoordinator.routeForIncoming` failed closed
(`SERVICE_REJECTED_BY_POLICY`) when the class differed.

Change: `IdsEncryptedChannelPolicy.ChannelSpec` now declares its set of allowed
data classes, and `IdsEncryptedChannelPolicy.airTraffic()` explicitly admits both
**Class-C** (media sync) and **Class-D** (account/FairPlay keybag handoff) on the
normal connector (port 61314), enforced consistently by both `routeForIncoming`
and `requireCanonicalRoute`. Wrong connectors (Cloud / 61315), `null`/disallowed
classes, and `PRODUCTION_DEFAULT` still fail closed. With the fix the connector
is accepted (`DATA_SERVICE_ACCEPTED` → `IDS AIRTRAFFIC JOINED`) and the Watch
answers the host Ping; the request above becomes observable.

## 2. Per-host SOCKS upstream for the internet relay

Some relay targets are intermittently blocked on certain egress networks
(observed: `bag.itunes.apple.com`, `*.mzstatic.com`), which stalls App Store
configuration ("infinite loading"). `WatchInternetRelaySession` now supports an
optional per-host SOCKS upstream:

```
-Dwatch.relay.socksProxy=host:port
-Dwatch.relay.proxyHosts=bag.itunes.apple.com,*.mzstatic.com
```

Matching hosts (exact/suffix such as `bag.itunes.apple.com` or `mzstatic.com`,
subdomain wildcard `*.mzstatic.com` / `.mzstatic.com`, or `*`) dial through the
SOCKS5 proxy (also accepts `[ipv6]:port` and optional `socks5://` / `socks5h://` /
`socks://` prefix) with an **unresolved** domain address so DNS happens at the
proxy, bypassing a local sinkhole. Non-public IP literals (including obfuscated
numeric and IPv6 forms) and local/private hostnames (`localhost`, `*.local`,
`*.internal`, `*.home.arpa`, `*.onion`, etc.) are still rejected before dialing
the SOCKS proxy. Because remote DNS delegates post-resolution IP checks to the
SOCKS server, prefer scoping `watch.relay.proxyHosts` to explicit Apple domains
and only use `*` with a SOCKS5 upstream that enforces private/loopback egress
filtering. Non-matching hosts keep the existing direct public dial path
(`NsurlSessionProxySession.isSafePublicAddress`, `Proxy.NO_PROXY`). With the
proxy, `bag.itunes.apple.com` and the `mzstatic` hosts complete normally.
`gsa.apple.com` is deliberately **not** proxied (it works direct; proxying it
yielded a self-signed certificate).

## 3. Apple ID sign-in (GSA / GrandSlam) — research status

Sign-in on the Watch is handed off to the paired phone (no local on-watch entry);
the companion must therefore authenticate to Apple ID itself (Path A). Findings:

- **Protocol.** GSA endpoint `https://gsa.apple.com/grandslam/GsService2`, plist
  body `{Header:{Version:"1.0.1"}, Request:{cpd, ...}}`. SRP-6a with the RFC 5054
  2048-bit group, SHA-256, no username in X. `init` sends `A2k,u,ps=["s2k","s2k_fo"],
  o="init"`; the response gives `s,B,i,c,sp`. Password is `SHA256(pw)` (hex for
  `s2k_fo`) fed through PBKDF2-HMAC-SHA256 (32-byte key). `complete` sends
  `c,M1,u,o="complete"`; the response `spd` is AES-CBC-decrypted with a key/IV
  derived from the SRP session key (`HMAC(session_key,"extra data key:"/"extra data
  iv:")`). `Status.au` signals 2FA (`secondaryAuth` /
  `trustedDeviceSecondaryAuth`); SMS 2FA uses `gsa.apple.com/auth/verify/phone`.
  Reference implementation: FindMy.py `findmy/reports/account.py`.
- **Anisette / ADI is the hard part.** Since ~2026-11-20 Apple rejects ADI
  provisioning made with the Apple Music for Android libraries
  (`libCoreADI.so`/`libstoreservicescore.so`): `finishMachineProvisioning` returns
  `-29003 "possible environment mismatch"`. The Android-library anisette servers
  (anisette-v3-server v2.2.2, omnisette) therefore fail to provision. A
  **native-c** Mac anisette source (e.g. `mac-ani.jkcoxson.com`) still provisions a
  **stable** machine and is accepted; GSA `init` returns `Status.ec=0` with it.
  The `X-MMe-Client-Info` must match the anisette source and use `Mac OS X;` (not
  `macOS;`) with `com.apple.akd/1.0` (not `com.apple.dt.Xcode`).
- **2FA is mandatory.** An account without 2FA is restricted for device sign-in.
  Observed `complete` codes: `-20209` (account locked), `-36607` ("Try again later"
  — restriction/cooldown, also seen when 2FA is not enrolled), `-22406` (wrong
  password). Repeated attempts extend the restriction; a fresh account with 2FA
  enabled from creation, set up on a genuine Apple device and a clean network, is
  the reliable path.

## 4. Target app regional availability

The Apple Watch companion app for vivo phones is **Origin Health Connect** /
«Здоровье Origin: синхронизация» (`com.origin.iwatch.connection`, trackId
6794502764, vivo Mobile Communication), available in **RU, US, IN** (free, iOS 15+,
Watch4+, updates via the on-watch App Store). The CN-store sibling
`vivo健康互联` (`com.vivo.iwatch.connection`, trackId 6742041004) is China-only.
Whether the watch app functions without an iPhone bridge remains an open question
for the device owner to verify.

## Status

AirTraffic Class-D admission and the relay SOCKS upstream are implemented and
exercised live. Apple ID sign-in is still research: GSA `init` succeeds with a
native-c anisette source; completing sign-in depends on a 2FA-enrolled account in
good standing. Account handoff to the Watch (`IdsRemoteAccountExchange`
accountMap/SYNC), FairPlay keybag sync, and App Store install remain future work.
