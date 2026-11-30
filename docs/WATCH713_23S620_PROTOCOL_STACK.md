# Watch communication stack, as measured on a direct Watch7,13 / 23S620 pairing

This is a **reader's map** of the phone↔Watch protocol this repository implements, written from a working
direct pairing: Apple Watch SE 3 `Watch7,13`, watchOS 26.3 build `23S620`, rooted GrapheneOS Pixel 10 Pro,
AIDL `IBluetoothHci` HAL, no iPhone, no Cloud, no Health Connect. It is documentation, not implemented
behaviour, and it deliberately contains no key material, pairing state, anchor bytes or message dumps.

Three provenance levels are kept apart throughout, because mixing them is how this protocol gets misread:

| tag | meaning |
| --- | --- |
| **[measured]** | a byte, id, window or constant we observed on the 23S620 pairing itself |
| **[code]** | a constant asserted by this repository's codecs; line numbers verified in this document were re-read from `main` (`dd8b0d1b`) unless marked `fork@3e2ca6ec` |
| **[Apple]** | a symbol or string found in a locally extracted framework dump (iPhone Watch app, iOS 26.3) — it proves the name exists, not that our interpretation of its behaviour is right |
| **[23S303]** | a numeric claim inherited from upstream's earlier evidence sessions, which disassembled watchOS **26.2 / 23S303** and iPhone 26.6 / 23G71. It is **not** re-verified for 23S620 and should not be treated as SE 3 fact. |

`docs/live-20261005-sync/SETUP_CHAIN.md` is explicit about that build mix at its own §"НPS/PSY disassembly"
header; several numbers below exist only at that level.

## 1. Layer stack, bottom up

| # | layer | implemented by | notes |
| --- | --- | --- | --- |
| 1 | radio transport | `RootBluetoothHalHost` → `IBluetoothHci` AIDL (fork); `HidlBluetoothController`, `UsbBluetoothController` / `UsbHciProtocolHost` + `RealtekFirmwareLoader` (`main` only) | `main` has three transport families; the fork only drives the root AIDL HAL |
| 2 | HCI | `HciCodec` (+ `HciCodec.AclReassembler`, `HciAclCreditWindow`), `BluetoothLinkMaintenance`, `HciLeCodec` (`main`), `oneplus_hci` / `qualcomm_diag` in `crates/watch-protocol` | HCI opcode and ACL reassembly are shared with the Rust port |
| 3 | L2CAP fixed channels | `BluetoothFixedChannelRouter` | keeps ATT and LE signalling apart from IKE, SMP and BT_CL fragments so neither consumes the other's bytes |
| 4 | L2CAP ERTM | `L2capErtmCodec`, `L2capErtmSession`, `PinWaitErtmResponder` | **[code]** negotiated terminusLink profile: transmit window 32, `TARGET_MPS = 2042` (`L2capErtmSession.java:19`, oversize SDU rejected at `:75-77`). `PinWaitErtmResponder` answers the Watch's ERTM polls while a person types the PIN, so pairing survives a 30-second human |
| 5 | BT_CL / terminusLink | `BtClNormalLinkHandoff` (both), `BtClCodec`, `BtClControlPlane`, `L2capChannelMux` (`main` only); Rust `crates/watch-protocol/src/framing/bt_cl.rs` | signaling CID `0x003a` (`bt_cl.rs:9`), opcodes through `RAW_DATA = 0x91` (`:19`), pairing service name `com.apple.terminusPairing\0` (`:21`). The normal-link pipe is advertised **exactly once** as `service_id: 2`, `service_type: 1`, name `com.apple.terminusLink\0`, `flags: 1` = ERTM with FCS disabled (`crates/watch-protocol/src/normal_link.rs`, `ServiceRecord` block) |
| 6 | NetworkRelay | `NormalLinkPipeSession`, `NetworkRelayPacketCodec`, `NrLinkBluetoothPrelude` / `NrLinkBluetoothSession`, `NormalLinkIpTransport` (`main` only) | **[measured]** the first ERTM SDU on terminusLink is a fixed-length raw terminus prelude; later SDUs are NetworkRelay packets. **[code]** types 1..5 carry an Internet checksum over type/length/payload, fixed IPv6 types 100..105 carry Apple's two-byte header check instead (`NetworkRelayPacketCodec.java:12-13`, `TYPE_KNOWN_IPV6_ESP = 100` at `:25`); type 4 carries two independent IKE SAs, Class-D and Class-C (`NormalLinkPipeSession.java:13`) |
| 7 | IPsec / IKEv2 | `IkeV2Codec` with `OrdinaryIkeSaInit/Auth/Intermediate/Informational` and `AppleIkeEd25519Auth` (fork); `IkeV2SaInitCodec`, `IkeV2PairingExchangeCodec`, `IkeV2ProtectedPacketCrypto`, `IkeV2ControlAuthCodec`, `OrdinaryIkeAuthWireCodec` (`main`) | Rust twin: `IKEV2_POINT_TO_POINT_TYPE: u8 = 0x04` with the provenance comment "`NRTLVTypeIKEv2PointToPoint` according to `_createStringFromNRTLVType` in NetworkRelay" (`crates/watch-protocol/src/framing.rs`) |
| 8 | IPv6 / TCP / UDP inside the tunnel | `Ipv6TcpStream`, `Ipv6TcpPacketCodec`, `Ipv6UdpPacketCodec`, `Ipv6IcmpHandler`, `IdsIpv6TcpRouter` | **[measured]** watchOS 26.2 lost I-frames during the Check/snapshot burst; that observation is encoded as a comment in `Ipv6TcpStream` and still shapes how bursts are paced |
| 9 | IDS channels | `IdsControlChannelSession`, `IdsEncryptedDataChannelSession`, `IdsApplicationRoute`, `IdsServiceConnectorName`, `PostCommitIdsLiveTransport`, `IdsApplicationMessageAllocator`; `IdsServiceConnectorHandshakeEngine` / `IdsServiceConnectorState` (`main`) | **[code]** control channel: our Hello is emitted once and the peer's first complete control message must also be Hello (`IdsControlChannelSession.java:12-13`). Data channel: watchOS 26.2 `SetupEncryptedChannel` owns the local random contribution, SSRC and a dynamically allocated port; requests/replies and simultaneous opens are distinguished by that identity (`IdsEncryptedDataChannelSession` header comment) |
| 10 | application codecs | one per domain, §3 | protobuf or NSKeyedArchiver/binary-plist envelopes, never both in one message |

`LinkDirectorMessageCodec` sits between 7 and 9 and is worth its own row, because it is the only place the
phone announces *which link it actually established*:

```
NRLinkDirectorMessage v2, carried in IKE notify C60E          (LinkDirectorMessageCodec, [23S303])
version=2 | 0 | uint16 (3 + valueLength) | int32 0 | int64 identifier | uint8 type | uint16 valueLength [| value]
HELLO = 1 (no value)   DEVICE_LINK_STATE = 6 with value byte BLUETOOTH_SCALABLE = 1   → 19 + valueLength bytes total
application service request = type 20, value ≤ 1200 bytes
sequence seed = epochMicros − uptimeNanos / 2000
```

`BLUETOOTH_SCALABLE = 1` is the native link subtype 120; a direct L2CAP 121 would encode 8. The codec's own
header states these announcements never assert NanoRegistry pairing or setup completion — a phone may claim a
link type without claiming the Watch is paired.

## 2. Session lifecycle and its gates

`SetupProgressState` orders the visible phases: IDLE → STARTING → DISCOVERING → CONNECTING → PIN_REQUIRED →
SECURITY → IDS → REGISTRY → CONFIGURING → ACTIVATING → ACTIVATION_INPUT → ACTIVATED → SYNCING →
WAITING_FOR_WATCH → VERIFYING_RECONNECT → VERIFIED / FAILED / STOPPING / STOPPED. `observe()` only accepts a
monotonic rank and terminal states are frozen, so a late low-rank event cannot walk the UI backwards.

Post-commit work has its own state machine in `AppleWatchPostCommitCoordinator` (phases include
`WAITING_FOR_CLOCK`, `VERIFYING_OPERATIONAL_HEALTH`, `COMPLETE`, `FORWARD_RECOVERY_REQUIRED`; the action
`SEND_IDS_LOCAL_PAIRING_SETUP_COMPLETED` and an activation stage chain WAITING_SESSION_REQUEST →
WAITING_ACTIVATION_REQUEST → WAITING_OUTCOME). Its own comment is the rule to remember: **a published
message and its ACK cannot establish a physical Watch face.**

`main` additionally has a pairing-strategy layer the fork does not: `strategy/` (`PairingStrategy`,
`StrategyRegistry`, S1 simultaneous-legacy, S2 sequential, S3 direct-IPsec, S4 NetworkRelay) and `spi/`
(`PairingStrategyId`, `DiscoveryMatcher`, `WatchAdvertisedProfile`). Both `LegacyWatchDiscoveryMatcher` and
`WatchAdvertisedProfile` carry an explicit `strategyInferred` field — the code already labels strategy
selection from the advertisement as an inference, and `WatchAdvertisement` (`crates/watch-protocol/src/
advertisement.rs`) is the input: FE25 service-data subtype 6, decoded to `pairing_strategy`,
`pairing_version`, `product_major`, `product_minor`, `system_version[3]`.

Completion constants **[code]** in `AppleWatchPostCommitCoordinator.java:29-33`, identical on both trees:
`PAIRED_SYNC_PROGRESS_COMPLETE = 3`, `PAIRED_SYNC_GLOBAL_PROGRESS_COMPLETE = 100`,
`WATCH_PAIRED_SYNC_COMPLETE_STATE = 1`, `CAROUSEL_BUDDY_COMPLETED_EVENT = 6`. **[23S303]** the matching
`PSYWatchSyncState` / `PSYWatchSyncClientState` key names and the PBBridge command ids 36 / 21 / 18 / 3 / 4 come
from the earlier disassembly sessions; see §5 for why they are not SE 3 evidence.

## 3. Message catalogues by domain

### 3.1 Health (`com.apple.private.alloy.health.sync.classc`)

Message ids **[code]**, `NativeHealthSyncCodec.messageName` (`NativeHealthSyncCodec.java:23-37`):

| id | name | id | name |
| --- | --- | --- | --- |
| 1 | Restore | 8 | Start Workout App |
| 2 | **Changes** (the workhorse) | 9 | Companion UserNotification |
| 3 | Authorization | 10 | Tinker Pairing |
| 4 | Authorization Complete | 11 | Tinker Opt In |
| 5 | Routine | 12 | Tinker End to End Cloud Sync |
| 6 | FitnessFriends | 13 | Notification Instruction |
| 7 | Speculative Changes | | | |

Frame shape: `uint16 messageId`, then a priority byte that is **absent on a response and required on a
request**, then the protobuf. Schemas seen in the change-set codec: `OBJECT_COLLECTION`, `DELETED_SAMPLE`,
`VERSION_RANGE`, `CHANGE_SET`, `STATUS`, `ACTIVATION_RESTORE`, `AUTHORIZATION_REQUEST` / `RESPONSE` / `COMPLETE`.

Anchor handling **[code, fork@3e2ca6ec]**: `HealthAnchorCursorStore` keeps the Watch's own ANCHOR wire bytes so
the echo is byte-identical, keyed by entity name+code (or legacy type), and a STATUS carrying no anchors never
erases a known cursor. Outbound `ChangesRequested` echoes a known cursor instead of restarting a range.
Entity ids come from `NativeHealthTypeCatalog` (id 63 `HKCategoryTypeIdentifierSleepAnalysis`, 79 workouts,
102 workout routes, 144 ECG, 68 activation); sleep-stage semantics are in
`docs/WATCH713_23S620_SLEEP_STAGE_DERIVATION.md`.

Tombstones **[measured]**: entity 19 arrives as an `OBJECT_COLLECTION` whose children are only
`DELETED_SAMPLE` records — Watch-side tombstones rather than new samples (`NativeHealthObjectCodec.java:63-65`,
`fork@3e2ca6ec`) — and our projection counts them per type. The wire envelope never carries a "revision": a
re-scored sample arrives as delete-then-insert.

### 3.2 Clock faces (`com.apple.private.alloy.clockface.sync`)

| id | direction | meaning |
| --- | --- | --- |
| `0x65` | phone → Watch | full collection request; `ClockFaceSyncHeaderCodec.java:14`; rate-limited to one per 60 s by `ClockFaceSyncClient.reserveHeader` |
| `0x66` | Watch → phone | session start; `ClockFaceSyncAccept.java:14` |
| `0x67` | Watch → phone | batch, one entity change each; `:15` |
| `0x69` | Watch → phone | end; `:16` |

Request frame = `uint16 messageId + priority byte + protobuf`; reply frame = `uint16 messageId + protobuf`
with **no priority byte**. **[measured]** Echoing a `0x66` back starts a second session and the Watch cancels
both — this is the cheapest way to lose a clock-face sync. Receiver metadata goes in reply field 7; fields 5
and 6 stay zero. `ClockFaceSyncDiagnostics` labels these shapes as `type=0x67 batch`, `type=0x69 end`, and
`type=0x66 uuids=<count>` (`ClockFaceSyncDiagnostics.java:24-39`).

Header codec (`ClockFaceSyncHeaderCodec`): SYMessageHeader wire fields 1 = double timestamp on Apple's
978307200000 ms epoch, 2 = SYPeer (UUID strings, field 2 is the generation), 3 = SYVectorClock, 4 = version 2,
5 = sequence; `SYResetRequest` field 2 cancels one session and its timestamp text carries a `[WP]` prefix.
A delta session's deadline must sit 90…1800 s after the header timestamp (`ClockFaceDeltaProtocol.java:79-80`).

The message labels above the wire are Apple's own **[Apple]**, from `NanoTimeKit`: `+[NTKDSyncMessage
messageOfType:]`, `messageOfType:withCollectionIdentifier:clientId:`, `…withFaceUUID:`,
`colorSyncMessageWithData:domain:`, `messageTypeDescription:`, with instance accessors `label`, `messageType`,
`numberOfParts`, `partNumber`, `payloadSize`, `getPayloadDataIntoFile:`, `sequencer`, `faceUUID`,
`complicationClientID`, plus the identifier string `com.apple.NanoTimeKit.SyncMessage`. `messageType` is an
`int64` ivar — **the numeric values are not in the dump**, so the id table above is ours, measured, and the
Apple side only confirms the label list and the part/offset chunking model.

### 3.3 Bulletins (`com.apple.private.alloy.bulletindistributor`, `.settings`)

`BulletinDistributorCodec.java:28-41`: 1 ADD_BULLETIN, 2 REMOVE_BULLETIN, 3 ADD_SUMMARY, 4 CANCEL_BULLETIN,
5 ACKNOWLEDGE_ACTION, 6 SNOOZE_ACTION, 7 SUPPLEMENTARY_ACTION, 8 DISMISS_ACTION, 9 DID_PLAY_LIGHTS_AND_SIRENS,
12 ACK_INITIAL_SEQUENCE, 13 SET_SECTION_INFO, 14 SET_SECTION_SUBTYPE_ICON; update types 0 ADD / 1 MODIFY.
Bulletins are identified by three separate ids (`bulletinId`, `publisherBulletinId`, `recordId`) — collapsing
them is the usual reason an action tap appears to do nothing.

**[Apple]** the wire family ships inside **DeviceManagement**, not in the companion framework:
`BLTPBAddBulletinRequest`, `BLTPBAckInitialSequenceNumberRequest`, `BLTPBActionFactoryVersion`, `BLTPBBulletin`,
`BLTPBSetNotificationsSoundRequest` (ivars `_sectionID`, `_sound`). Section/subsection numeric ids are not in
the dumps. Settings keys `BPSNanoBulletinCoalescingBehavior`, `CriticalAlertEnabled`, `SendToNotificationCenter`,
`ShowsAlerts`, `ShowsCustomSettings`, `ShowsPreview`, `SoundEnabled`, `SectionId`, `SubsectionId`, `Subsections`,
`UpdateTimestamp` appear as BridgePreferences symbols.

### 3.4 NanoRegistry Class-D, settings, time

`NanoRegistryClassDCodec.java:17-23`: 1 DEVICE_WILL_UNPAIR, 3 PAIRING_MODE, 5 PING, 6 WATCH_MIGRATION_COMPLETION,
9 RTC_MIGRATION_METRIC_SESSION_ID, 10 PAIRING_SESSION_ID, 11 GRADUATION; message priority 300.

Defaults travel as paired-sync protobuf types 0 `USER_DEFAULTS` and 2 `USER_DEFAULT_BACKUP`
(`PairedSyncCodec.java:38`, `:40`). Time sync uses 4 SOURCE_TIME_ZONE, 6 REQUEST_STATE, 7 REQUEST_ACK,
8 CONVERT_BT_TIME, 12 AUTOMATIC_TIME (`TimeSyncLinkCodec.java:19-23`).

**[Apple]** the settings transport's own names back this up: `-[NPSServer synchronizeNanoDomain:keys:cloudEnabled:]`,
`sendSetting:keys:allowedSyncGroups:`, `sendSettingsInDomain:keys:`, `sendSettingsBackupInDomain:keys:container:isInitialSync:`,
topics `com.apple.nanoprefsync`, `com.apple.private.alloy.preferencessync`, `…pairedsync`, `com.apple.pairedsync`,
`com.apple.pairedsync.nanoprefsyncdfirst`, and transaction labels `.pairedsynctransaction`, `.idstransaction`,
`.resourcetransaction`, `.synchronizeuserdefaultsdomain`, `.restorremotesettingsfrombackup` (typo is verbatim in
the binary). 136 lines of `Bridge.nm.txt` mention a `_BPS*` constant, e.g. `_BPSDNDDomainKey`, `_BPSWorkoutDNDKey`,
`_BPSCellularDataCapabilityKey`, `_BPSActivationLockCapabilityKey`, `_BPSAutoUpdateCapabilityKey`, with key strings
`DND_WORKOUT_ID`, `WORKOUT_DND_ID`, `WORKOUT_SPORT_WATCH_MODE`, `FALL_DETECT_TRIGGERS_SOS_WORKOUTS_ID`.
The 107-entry `Bridge.settings-inventory.json` pairs each settings cell with its get/set selector pair.

App sync **[Apple]**: `com.apple.appconduit.remote_applications_installed` / `_updated` / `_uninstalled` /
`remote_application_db_resynced`, `com.apple.appconduitd.gizmostate`, `.AsyncTransaction`, `.device-connection`,
`com.apple.watchkit`, `com.apple.WatchPlaceholder`; PBBridge side `PBBProtoApplicationInstallRestrictionRequest`,
`PBBProtoDeviceManagementSetupRequest`, `PBBProtoDeviceName`, `PBBProtoBecameActive`, `PBBProtoCompanionTermsResponse`.
Time zone push: `-[PBBridgeCompanionController sendComputedTimeZoneToGizmo]` with message classes
`PBBGMessageComputedTimeZone` and `PBBProtoSendComputedTimeZone`.
OTA **[Apple]**: `com.apple.subridge`, `com.apple.subridged`, `com.apple.SUBManager.ipc`,
`com.apple.MobileAsset.SoftwareUpdate`, `SUBDescriptor` / `SUBDownload downloadWithDescriptor:andProgress:`; and the
update-aware pairing path is visible as `tellCompanionGizmoFinishedActivatingAsDeKOTA` plus the string
"We're in DeKOTA flow. Holding controller pushes."

## 4. Where our tree and `main` disagree

Things only `main` has: the pairing-strategy layer (§2), `BtClCodec`, `NanoRegistryProtobufWire`,
`PbBridgeWireCodec`, `AppSyncConduitCodec`, `ShoesProxyCodec`, `SoftwareUpdateCodec` / `SoftwareUpdateSession`,
`NativeHealthWorkoutCatalog`, HIDL and USB-OTG transports — plus a whole transport plane under
`apple-watch-bridge/protocol-runtime/src/main/java/dev/applewatchandroid/bridge/transport/`: `SmpEngine`,
`GattAttClient`, `HciTransport`, `BtClControlPlane`, `L2capChannelMux`, while `NormalLinkIpTransport` stays in
the core package.

Things only the fork has (branch `sync/upstream-picks` @ `3e2ca6ec`): the AIDL HAL launch path
(`RootCommandBroker`, `RootProcessLauncher`, generated `IBluetoothHci` stubs), `HealthAnchorCursorStore`,
`HealthObservationRecord` / `HealthObservationSummary`, `NativeHealthArchiveProbe`, `NativeHealthDeviceProfile`,
`HealthFeatureSettings`, and a single unsplit `NanoRegistryClassDCodec`. Both trees coexist with the same topic
list (`IdsApplicationRoute.java:12-34`), which is the stable part of the protocol and the right place to start
reading it.

## 5. Build mix: what the older evidence sessions do **not** prove for an SE 3

`NanoRegistry.strings.txt` and `Bridge.strings.txt` in our iOS 26.3 dumps contain `xpcWatchBuddyCompletedSetupSteps:`,
`setWatchBuddyCompletedSetupSteps:`, `com.apple.nanoregistry.devicedidpair`,
`NRPairedDeviceRegistryDeviceDidPairNotification`, `com.apple.nanoregistry.isbeginningtopair`,
`com.apple.nanoregistry.pairingerror`, `tellCompanionGizmoFinishedActivating`, `tellCompanionGizmoFinishedActivatingAsDeKOTA`,
`updateNanoRegistryToNormalState:`, `_recordThatWatchFinishedActivating`, `_objc_msgSend$prepareForInitialSync`.
They do **not** contain the key strings `PSYWatchSyncState`, `PSYWatchSyncClientState` or
`PSYWatchSyncStateChangedNotification` — verified absent in the Bridge strings, cfstrings and nm dumps, and in
`nanoprefsyncd.strings.txt` — even though `PSYActivityInfo`, `PSYRegistrySingleton`, `PSYSyncCoordinator`,
`PSYPlistFilter` and `PSYDeviceSyncStateEntry` are present in `PairedSync.nm.txt`. The strings
`"IDS connect timeout"`, `"unpair request from peer via IDS"` and `"IDS local pairing API failure"` are present
in NanoRegistry, which is the failure surface a direct connector should expect to meet.

Consequences for anything SE 3 specific:

1. Every `23S303` number in the older docs — NPS protobuf type numbers and field ids, PBBridge command ids,
   capability UUIDs — is a **hypothesis for 23S620** until re-observed. `LinkDirectorMessageCodec`'s own header
   still says 23S303.
2. Domain/label inventories that came from a 26.2 build should be re-run against a 26.3 simulator before being
   copied into a Watch7,13 profile.
3. Domains where **no** Apple evidence exists locally at all, in either build: HK sample payload sync,
   workout session data sync, and a Bridge-side clock-face sync client. Those three are ours-alone, measured
   only from our own side of the wire.

## 6. Holes worth filling next

- No published numeric catalogue maps ids → names → versions across domains; every domain keeps its own
  constants in its own codec. A single generated table would make §3 reviewable against a capture.
- `NTKDSyncMessage.messageType` values are unproven **[Apple]**; the clock-face ids in §3.2 are measured only on
  our side, and only on 23S620.
- No Apple-side evidence yet for whether the Watch ever pushes a clock-face update unprompted after `0x69` —
  asked in #19 as well, because it is the only remaining lever on face-mutation confirmation latency.
- Bulletin section/subsection numeric ids, and the settings value encoding (binary plist vs NSKeyedArchiver),
  are doc-claimed **[23S303]** and unverified for 23S620.
- The three no-evidence domains in §5 are where a direct connector is most likely to be silently wrong.
