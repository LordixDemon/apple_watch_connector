package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Function;
import static dev.applewatchandroid.bridge.ProtocolHost.*;

/** Consumes private persistence envelopes before stdout, Rust or the disk journal. */
final class LinuxProtocolOutput implements AutoCloseable {
    private static final int MAX_LINE = 512 * 1024;
    private static final byte[] CLOCK_FACE_PREFIX_BYTES =
            ClockFaceObservationCodec.PREFIX.getBytes(StandardCharsets.US_ASCII);

    private record BridgeJsonForwardRule(
            String bridgePrefix,
            byte[] desktopPrefixBytes,
            int maxBytes,
            BiFunction<String, DesktopAppleAccountAuthController, byte[]> validatorAndEncoder) {
        BridgeJsonForwardRule(
                String bridgePrefix,
                byte[] desktopPrefixBytes,
                int maxBytes,
                Function<String, byte[]> validatorAndEncoder) {
            this(bridgePrefix, desktopPrefixBytes, maxBytes,
                    (raw, ignoredAuth) -> validatorAndEncoder.apply(raw));
        }
    }

    private static final List<BridgeJsonForwardRule> BRIDGE_JSON_FORWARD_RULES = List.of(
            new BridgeJsonForwardRule(
                    WatchAppCatalogCodec.BRIDGE_PREFIX,
                    WatchAppCatalogCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchAppCatalogCodec.MAX_JSON_BYTES,
                    raw -> WatchAppCatalogCodec.encodeUtf8(WatchAppCatalogCodec.decodeJson(raw))),
            new BridgeJsonForwardRule(
                    WatchStorageCodec.BRIDGE_PREFIX,
                    WatchStorageCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchStorageCodec.MAX_JSON_BYTES,
                    raw -> WatchStorageCodec.encodeUtf8(WatchStorageCodec.decodeJson(raw))),
            new BridgeJsonForwardRule(
                    WatchAccountsInfoCodec.BRIDGE_PREFIX,
                    WatchAccountsInfoCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchAccountsInfoCodec.MAX_JSON_BYTES,
                    (raw, auth) -> {
                        WatchAccountsInfoCodec.Snapshot accounts = WatchAccountsInfoCodec.decodeJson(raw);
                        byte[] utf8 = WatchAccountsInfoCodec.encodeUtf8(accounts);
                        if (auth != null) {
                            auth.onWatchAccountsObserved(accounts);
                        }
                        return utf8;
                    }),
            new BridgeJsonForwardRule(
                    WatchAccountSyncCodec.BRIDGE_PREFIX,
                    WatchAccountSyncCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchAccountSyncCodec.MAX_JSON_BYTES,
                    (raw, auth) -> {
                        WatchAccountSyncCodec.SyncSnapshot sync = WatchAccountSyncCodec.decodeJson(raw);
                        byte[] utf8 = WatchAccountSyncCodec.encodeUtf8(sync);
                        if (auth != null) {
                            auth.onWatchAccountSyncObserved(sync);
                        }
                        return utf8;
                    }),
            new BridgeJsonForwardRule(
                    AppleAccountAuthStatusCodec.BRIDGE_PREFIX,
                    AppleAccountAuthStatusCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    AppleAccountAuthStatusCodec.MAX_JSON_BYTES,
                    raw -> AppleAccountAuthStatusCodec.encodeUtf8(AppleAccountAuthStatusCodec.decodeJson(raw))),
            new BridgeJsonForwardRule(
                    WatchAppPreferencesCodec.BRIDGE_PREFIX,
                    WatchAppPreferencesCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchAppPreferencesCodec.MAX_JSON_BYTES,
                    raw -> WatchAppPreferencesCodec.encodeUtf8(WatchAppPreferencesCodec.decodeJson(raw))),
            new BridgeJsonForwardRule(
                    WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX,
                    WatchAppInstallCodec.DESKTOP_INSTALL_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchAppInstallCodec.MAX_INSTALL_JSON_BYTES,
                    raw -> WatchAppInstallCodec.encodeInstallUtf8(WatchAppInstallCodec.decodeInstallJson(raw))),
            new BridgeJsonForwardRule(
                    WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX,
                    WatchAppInstallCodec.DESKTOP_PROFILES_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchAppInstallCodec.MAX_PROFILES_JSON_BYTES,
                    raw -> WatchAppInstallCodec.encodeProfilesUtf8(WatchAppInstallCodec.decodeProfilesJson(raw))),
            new BridgeJsonForwardRule(
                    WatchConnectivityCodec.BRIDGE_STATE_PREFIX,
                    WatchConnectivityCodec.DESKTOP_STATE_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchConnectivityCodec.MAX_STATE_JSON_BYTES,
                    raw -> WatchConnectivityCodec.encodeStateUtf8(WatchConnectivityCodec.decodeStateJson(raw))),
            new BridgeJsonForwardRule(
                    WatchConnectivityCodec.BRIDGE_EVENT_PREFIX,
                    WatchConnectivityCodec.DESKTOP_EVENT_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchConnectivityCodec.MAX_EVENT_JSON_BYTES,
                    raw -> WatchConnectivityCodec.encodeEventUtf8(WatchConnectivityCodec.decodeEventJson(raw))),
            new BridgeJsonForwardRule(
                    WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX,
                    WatchWalletSyncCodec.DESKTOP_WALLET_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchWalletSyncCodec.MAX_WALLET_JSON_BYTES,
                    raw -> WatchWalletSyncCodec.encodeWalletUtf8(WatchWalletSyncCodec.decodeWalletJson(raw))),
            new BridgeJsonForwardRule(
                    WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX,
                    WatchWalletSyncCodec.DESKTOP_READINESS_PREFIX.getBytes(StandardCharsets.US_ASCII),
                    WatchWalletSyncCodec.MAX_READINESS_JSON_BYTES,
                    raw -> WatchWalletSyncCodec.encodeReadinessUtf8(WatchWalletSyncCodec.decodeLiveReadinessJson(raw))));
    private static final int MAX_FACE_WIRE_LINE =
            4 * ((ClockFaceObservationCodec.MAX_FRAME + 2) / 3) + 32;
    private static final int MAX_FACE_PROJECTION_BYTES = 2 * 1024 * 1024 - 1;
    private final PrintStream previous;
    private final PrintStream filtered;
    private final Journal journal;
    private final DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
    private volatile LinuxHealthController health;
    private volatile DesktopAppleAccountAuthController accountAuth;

    LinuxProtocolOutput(Path path, DesktopSecretStore secrets, BlockingQueue<Boolean> bonds,
                        BlockingQueue<Boolean> records, AtomicBoolean stop) throws IOException {
        this(path, secrets, bonds, records, stop, null);
    }

    LinuxProtocolOutput(Path path, DesktopSecretStore secrets, BlockingQueue<Boolean> bonds,
                        BlockingQueue<Boolean> records, AtomicBoolean stop,
                        LinuxHealthController health) throws IOException {
        previous = System.out;
        this.health = health;
        journal = new Journal(path, 16 * 1024 * 1024);
        filtered = new PrintStream(new OutputStream() {
            private final ByteArrayOutputStream line = new ByteArrayOutputStream();
            private boolean clockFacePrefix = true;
            @Override public synchronized void write(int value) throws IOException {
                int size = line.size();
                // Full face envelopes can exceed the normal journal line bound.
                if (size >= MAX_FACE_WIRE_LINE
                        || (size >= MAX_LINE
                            && !(clockFacePrefix && size >= CLOCK_FACE_PREFIX_BYTES.length))) {
                    stop.set(true);
                    throw new IOException("Protocol line exceeded limit");
                }
                if (value != '\n') {
                    if (clockFacePrefix
                            && size < CLOCK_FACE_PREFIX_BYTES.length
                            && (byte) value != CLOCK_FACE_PREFIX_BYTES[size]) {
                        clockFacePrefix = false;
                    }
                    line.write(value);
                    return;
                }
                byte[] bytes = line.toByteArray();
                line.reset();
                clockFacePrefix = true;
                try {
                    // Strip trailing CR so Windows PrintStream.println ("\r\n") matches exact markers
                    // such as BRIDGE_TRANSPORT_V1:DOWN and keeps protocol.log LF-normalized.
                    int length = bytes.length > 0 && bytes[bytes.length - 1] == '\r'
                            ? bytes.length - 1
                            : bytes.length;
                    accept(new String(bytes, 0, length, StandardCharsets.UTF_8), secrets, bonds, records);
                } catch (IOException failure) {
                    stop.set(true);
                    writeUtf8Line("LINUX_OUTPUT_FAILED");
                    previous.flush();
                    throw failure;
                } finally { Arrays.fill(bytes, (byte) 0); }
            }
        }, true, StandardCharsets.UTF_8);
        System.setOut(filtered);
    }

    void attachHealth(LinuxHealthController health) {
        this.health = health;
    }

    void attachAccountAuth(DesktopAppleAccountAuthController accountAuth) {
        this.accountAuth = accountAuth;
    }

    private void writeUtf8Line(String line) throws IOException {
        // System.out's platform encoding (e.g. GBK on Chinese Windows) can differ from UTF-8;
        // Rust's event pipe always parses strict UTF-8 lines.
        previous.write((line + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private void accept(String text, DesktopSecretStore secrets, BlockingQueue<Boolean> bonds,
                        BlockingQueue<Boolean> records) throws IOException {
        LinuxHealthController currentHealth = health;
        DesktopAppleAccountAuthController currentAccountAuth = accountAuth;
        String prefix = text.startsWith(BOND_SECRET_PREFIX) ? BOND_SECRET_PREFIX
                : text.startsWith(PAIRING_SESSION_PREFIX) ? PAIRING_SESSION_PREFIX : null;
        if (prefix == null) {
            if (text.startsWith(LOCAL_IDENTITY_PREFIX) || text.startsWith(LOCAL_IDS_PUBLIC_PREFIX)
                    || text.startsWith(RESTORED_PAIRING_SESSION_PREFIX)
                    || text.startsWith(WatchAccountSyncIpcCodec.SEND_PREFIX)
                    || text.startsWith(WatchAnisetteMaterialIpcCodec.PREFIX)
                    || text.startsWith(DesktopAppleAccountIpcCodec.SEND_PREFIX)) {
                throw new IOException("Unexpected private output envelope");
            }
            if (currentAccountAuth != null) {
                if (text.startsWith("LINUX_PAIR_ID_V1:")) {
                    String rawPair = text.substring("LINUX_PAIR_ID_V1:".length()).trim();
                    if (BridgeCodecSupport.isCanonicalUuid(rawPair)) {
                        currentAccountAuth.onPairObserved(UUID.fromString(rawPair));
                    }
                } else if (text.startsWith("BRIDGE_TRANSPORT_V1:READY:")) {
                    String rawEpoch = text.substring("BRIDGE_TRANSPORT_V1:READY:".length()).trim();
                    if (BridgeCodecSupport.isCanonicalUuid(rawEpoch)) {
                        currentAccountAuth.onTransportReady(UUID.fromString(rawEpoch));
                    }
                }
            }
            if ("BRIDGE_TRANSPORT_V1:DOWN".equals(text)) {
                projector.reset();
                if (currentHealth != null) {
                    currentHealth.onTransportDown();
                }
                if (currentAccountAuth != null) {
                    currentAccountAuth.onTransportDown();
                }
            }
            if (currentHealth != null && currentHealth.handleLine(text)) {
                // Consume raw Health IPC frames inside JVM without exposing key/ciphertext to stdout or journal.
                return;
            }
            if (text.startsWith(ClockFaceObservationCodec.PREFIX)) {
                // Consume archives locally. Never write a face package to the journal.
                byte[] frame = null;
                String projection;
                try {
                    frame = java.util.Base64.getDecoder().decode(
                            text.substring(ClockFaceObservationCodec.PREFIX.length()));
                    ClockFaceObservationCodec.Observation decoded = ClockFaceObservationCodec.decode(frame);
                    projection = DesktopApplicationEventProjector.faceList(decoded, true);
                    if (projection.getBytes(StandardCharsets.UTF_8).length > MAX_FACE_PROJECTION_BYTES) {
                        projection = DesktopApplicationEventProjector.faceList(decoded, false);
                    }
                    if (projection.getBytes(StandardCharsets.UTF_8).length > MAX_FACE_PROJECTION_BYTES) {
                        return;
                    }
                } catch (IOException | IllegalArgumentException malformed) {
                    return;
                } finally {
                    if (frame != null) Arrays.fill(frame, (byte) 0);
                }
                writeUtf8Line(projection);
                previous.flush();
                return;
            }
            if (tryForwardBridgeJson(text, currentAccountAuth)) {
                return;
            }
            if (text.startsWith(WatchHardwareProperties.PREFIX)) {
                try {
                    WatchHardwareProperties.Properties props = WatchHardwareProperties.decodeJson(
                            text.substring(WatchHardwareProperties.PREFIX.length()));
                    // Strip internal-only UDID so raw Watch UDID never crosses stdout/UI or breaks state.rs.
                    WatchHardwareProperties.Properties stripped = new WatchHardwareProperties.Properties(
                            props.serialNumber(), props.bluetoothAddress(), props.wifiAddress());
                    if (!stripped.isEmpty()) {
                        writeUtf8Line(WatchHardwareProperties.DESKTOP_PREFIX
                                + WatchHardwareProperties.encodeJson(stripped));
                        previous.flush();
                        journal.append("DESKTOP DEVICE PROPERTIES RX: hasSerial=" + (stripped.serialNumber() != null)
                                + " hasBtMac=" + (stripped.bluetoothAddress() != null)
                                + " hasWifiMac=" + (stripped.wifiAddress() != null)
                                + "; values logged=false.");
                    }
                } catch (IllegalArgumentException invalid) {
                    journal.append("DESKTOP DEVICE PROPERTIES rejected; values logged=false.");
                }
                return;
            }
            if (text.startsWith(SysdiagnoseArchiveInventory.IPC_PREFIX)) {
                try {
                    SysdiagnoseArchiveInventory.Snapshot snapshot = SysdiagnoseArchiveInventory.decodeIpcJson(
                            text.substring(SysdiagnoseArchiveInventory.IPC_PREFIX.length()));
                    writeUtf8Line(SysdiagnoseArchiveInventory.IPC_PREFIX
                            + SysdiagnoseArchiveInventory.encodeIpcJson(
                                    snapshot.observedAt(),
                                    snapshot.correlated(),
                                    snapshot.entryCount(),
                                    snapshot.archives()));
                    previous.flush();
                    journal.append("DESKTOP SYSDIAGNOSE INVENTORY RX: correlated=" + snapshot.correlated()
                            + " entries=" + snapshot.entryCount()
                            + "; names logged=false.");
                } catch (IllegalArgumentException invalid) {
                    journal.append("DESKTOP SYSDIAGNOSE INVENTORY rejected; names logged=false.");
                }
                return;
            }
            if (text.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                String encoded = text.substring(BridgeCommandCodec.STATUS_PREFIX.length());
                byte[] frame = null;
                try {
                    if (encoded.isEmpty() || encoded.length() > 128) {
                        throw new IllegalArgumentException("Invalid command status frame length");
                    }
                    frame = BridgeBase64.decode(encoded, BridgeBase64.NO_WRAP);
                    BridgeCommandCodec.Status status = BridgeCommandCodec.decodeStatus(frame);
                    String wireJson = "DESKTOP_OPERATION_STATUS_V1:{\"requestId\":\""
                            + status.id().toString()
                            + "\",\"epoch\":\"" + status.epoch().toString()
                            + "\",\"status\":\""
                            + status.stage().name()
                            + "\"}";
                    writeUtf8Line(wireJson);
                    previous.flush();
                    journal.append("DESKTOP OPERATION STATUS: stage=" + status.stage().name()
                            + "; requestId logged=false.");
                } catch (IllegalArgumentException invalid) {
                    journal.append("DESKTOP OPERATION STATUS rejected; payload logged=false.");
                } finally {
                    if (frame != null) Arrays.fill(frame, (byte) 0);
                }
                return;
            }
            if (text.startsWith(BridgeApplicationEventCodec.PREFIX)) {
                var projected = projector.project(
                        text.substring(BridgeApplicationEventCodec.PREFIX.length()),
                        System.currentTimeMillis());
                for (String wireLine : projected.wireLines()) {
                    writeUtf8Line(wireLine);
                }
                previous.flush();
                journal.append(projected.logSummary());
                return;
            }
            int preview = text.indexOf(" bodyPreview=");
            String visible = preview < 0 ? text : text.substring(0, preview) + "; body logged=false.";
            writeUtf8Line(visible);
            previous.flush();
            journal.append(visible);
            return;
        }
        byte[] decoded = null;
        BlockingQueue<Boolean> acknowledgments = prefix.equals(BOND_SECRET_PREFIX) ? bonds : records;
        try {
            decoded = BridgeBase64.decode(text.substring(prefix.length()), BridgeBase64.NO_WRAP);
            if (prefix.equals(BOND_SECRET_PREFIX)) {
                BluetoothBondSecretRecord.validateSerialized(decoded);
                secrets.store("bond.sealed", decoded);
            } else {
                PairingSessionRecord parsed = PairingSessionRecord.parse(decoded);
                try {
                    secrets.store("pairing.sealed", decoded);
                    secrets.publishPair(parsed);
                    String pairId = OperationalSessionPolicy.pairingId(parsed);
                    if (currentAccountAuth != null && BridgeCodecSupport.isCanonicalUuid(pairId)) {
                        currentAccountAuth.onPairObserved(UUID.fromString(pairId));
                    }
                    writeUtf8Line("LINUX_PAIR_ID_V1:" + pairId);
                    writeUtf8Line("LINUX_RECORD_STATE_V1:" + parsed.state());
                } finally { parsed.destroy(); }
            }
            // store() has already performed fsync and authenticated readback.
            acknowledgments.offer(true);
        } catch (Exception failure) {
            acknowledgments.offer(false);
            writeUtf8Line("LINUX_SECRET_STORE_FAILED");
        } finally {
            if (decoded != null) Arrays.fill(decoded, (byte) 0);
            previous.flush();
        }
    }

    private boolean tryForwardBridgeJson(
            String text, DesktopAppleAccountAuthController currentAccountAuth) throws IOException {
        for (BridgeJsonForwardRule rule : BRIDGE_JSON_FORWARD_RULES) {
            if (!text.startsWith(rule.bridgePrefix())) {
                continue;
            }
            byte[] utf8 = null;
            try {
                String payload = text.substring(rule.bridgePrefix().length());
                utf8 = rule.validatorAndEncoder().apply(payload, currentAccountAuth);
                if (utf8 != null && utf8.length <= rule.maxBytes()) {
                    previous.write(rule.desktopPrefixBytes());
                    previous.write(utf8);
                    previous.write('\n');
                    previous.flush();
                }
            } catch (IllegalArgumentException invalid) {
                // Malformed bridge JSON payload is dropped silently and never written to protocol.log.
            } finally {
                if (utf8 != null) {
                    Arrays.fill(utf8, (byte) 0);
                }
            }
            return true;
        }
        return false;
    }

    @Override public void close() throws IOException {
        // Never close the real stdout pipe owned by the launcher.
        System.setOut(previous);
        filtered.close();
        journal.close();
    }

    static final class Journal implements AutoCloseable {
        private final Path path;
        private final long limit;
        private OutputStream output;
        private long bytes;

        Journal(Path path, long limit) throws IOException {
            this.path = path;
            this.limit = limit;
            rotate();
        }

        private void rotate() throws IOException {
            if (output != null) output.close();
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Invalid protocol journal");
                }
                Files.move(path, previousLogPath(path), StandardCopyOption.REPLACE_EXISTING);
            }
            output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW);
            if (Files.getFileStore(path).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            bytes = 0;
        }

        static Path previousLogPath(Path path) {
            String name = path.getFileName().toString();
            int dot = name.lastIndexOf('.');
            String backup = dot > 0
                    ? name.substring(0, dot) + ".previous" + name.substring(dot)
                    : name + ".previous";
            return path.resolveSibling(backup);
        }

        synchronized void append(String line) throws IOException {
            byte[] encoded = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (encoded.length > limit) throw new IOException("Journal entry exceeded limit");
            if (bytes + encoded.length > limit) rotate();
            output.write(encoded);
            output.flush();
            bytes += encoded.length;
        }

        @Override public synchronized void close() throws IOException { output.close(); }
    }
}
