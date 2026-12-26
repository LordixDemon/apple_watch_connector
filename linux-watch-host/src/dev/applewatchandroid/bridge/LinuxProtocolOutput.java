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
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.applewatchandroid.bridge.ProtocolHost.*;

/** Consumes private persistence envelopes before stdout, Rust or the disk journal. */
final class LinuxProtocolOutput implements AutoCloseable {
    private static final int MAX_LINE = 512 * 1024;
    private static final byte[] CLOCK_FACE_PREFIX_BYTES =
            ClockFaceObservationCodec.PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DESKTOP_APPS_PREFIX_BYTES =
            WatchAppCatalogCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DESKTOP_STORAGE_PREFIX_BYTES =
            WatchStorageCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DESKTOP_APP_PREFS_PREFIX_BYTES =
            WatchAppPreferencesCodec.DESKTOP_PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DESKTOP_APP_INSTALL_PREFIX_BYTES =
            WatchAppInstallCodec.DESKTOP_INSTALL_PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DESKTOP_PROFILES_PREFIX_BYTES =
            WatchAppInstallCodec.DESKTOP_PROFILES_PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DESKTOP_WC_STATE_PREFIX_BYTES =
            WatchConnectivityCodec.DESKTOP_STATE_PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DESKTOP_WC_EVENT_PREFIX_BYTES =
            WatchConnectivityCodec.DESKTOP_EVENT_PREFIX.getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_FACE_WIRE_LINE =
            4 * ((ClockFaceObservationCodec.MAX_FRAME + 2) / 3) + 32;
    private static final int MAX_FACE_PROJECTION_BYTES = 2 * 1024 * 1024 - 1;
    private final PrintStream previous;
    private final PrintStream filtered;
    private final Journal journal;
    private final DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
    private volatile LinuxHealthController health;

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

    private void writeUtf8Line(String line) throws IOException {
        // System.out's platform encoding (e.g. GBK on Chinese Windows) can differ from UTF-8;
        // Rust's event pipe always parses strict UTF-8 lines.
        previous.write((line + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private void accept(String text, DesktopSecretStore secrets, BlockingQueue<Boolean> bonds,
                        BlockingQueue<Boolean> records) throws IOException {
        LinuxHealthController currentHealth = health;
        String prefix = text.startsWith(BOND_SECRET_PREFIX) ? BOND_SECRET_PREFIX
                : text.startsWith(PAIRING_SESSION_PREFIX) ? PAIRING_SESSION_PREFIX : null;
        if (prefix == null) {
            if (text.startsWith(LOCAL_IDENTITY_PREFIX) || text.startsWith(LOCAL_IDS_PUBLIC_PREFIX)
                    || text.startsWith(RESTORED_PAIRING_SESSION_PREFIX)) {
                throw new IOException("Unexpected private output envelope");
            }
            if ("BRIDGE_TRANSPORT_V1:DOWN".equals(text)) {
                projector.reset();
                if (currentHealth != null) {
                    currentHealth.onTransportDown();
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
            if (text.startsWith(WatchAppCatalogCodec.BRIDGE_PREFIX)) {
                byte[] utf8 = null;
                try {
                    WatchAppCatalogCodec.Snapshot snapshot = WatchAppCatalogCodec.decodeJson(
                            text.substring(WatchAppCatalogCodec.BRIDGE_PREFIX.length()));
                    utf8 = WatchAppCatalogCodec.encodeUtf8(snapshot);
                    if (utf8.length <= WatchAppCatalogCodec.MAX_JSON_BYTES) {
                        previous.write(DESKTOP_APPS_PREFIX_BYTES);
                        previous.write(utf8);
                        previous.write('\n');
                        previous.flush();
                    }
                } catch (IllegalArgumentException invalid) {
                    // Malformed Watch apps payload is dropped silently and never written to protocol.log.
                } finally {
                    if (utf8 != null) {
                        Arrays.fill(utf8, (byte) 0);
                    }
                }
                return;
            }
            if (text.startsWith(WatchStorageCodec.BRIDGE_PREFIX)) {
                byte[] utf8 = null;
                try {
                    WatchStorageCodec.Snapshot snapshot = WatchStorageCodec.decodeJson(
                            text.substring(WatchStorageCodec.BRIDGE_PREFIX.length()));
                    utf8 = WatchStorageCodec.encodeUtf8(snapshot);
                    if (utf8.length <= WatchStorageCodec.MAX_JSON_BYTES) {
                        previous.write(DESKTOP_STORAGE_PREFIX_BYTES);
                        previous.write(utf8);
                        previous.write('\n');
                        previous.flush();
                    }
                } catch (IllegalArgumentException invalid) {
                    // Malformed Watch storage payload is dropped silently and never written to protocol.log.
                } finally {
                    if (utf8 != null) {
                        Arrays.fill(utf8, (byte) 0);
                    }
                }
                return;
            }
            if (text.startsWith(WatchAppPreferencesCodec.BRIDGE_PREFIX)) {
                byte[] utf8 = null;
                try {
                    WatchAppPreferencesCodec.Snapshot snapshot = WatchAppPreferencesCodec.decodeJson(
                            text.substring(WatchAppPreferencesCodec.BRIDGE_PREFIX.length()));
                    utf8 = WatchAppPreferencesCodec.encodeUtf8(snapshot);
                    if (utf8.length <= WatchAppPreferencesCodec.MAX_JSON_BYTES) {
                        previous.write(DESKTOP_APP_PREFS_PREFIX_BYTES);
                        previous.write(utf8);
                        previous.write('\n');
                        previous.flush();
                    }
                } catch (IllegalArgumentException invalid) {
                    // Malformed Watch app preferences payload is dropped silently and never written to protocol.log.
                } finally {
                    if (utf8 != null) {
                        Arrays.fill(utf8, (byte) 0);
                    }
                }
                return;
            }
            if (text.startsWith(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX)) {
                byte[] utf8 = null;
                try {
                    WatchAppInstallCodec.InstallSnapshot snapshot = WatchAppInstallCodec.decodeInstallJson(
                            text.substring(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX.length()));
                    utf8 = WatchAppInstallCodec.encodeInstallUtf8(snapshot);
                    if (utf8.length <= WatchAppInstallCodec.MAX_INSTALL_JSON_BYTES) {
                        previous.write(DESKTOP_APP_INSTALL_PREFIX_BYTES);
                        previous.write(utf8);
                        previous.write('\n');
                        previous.flush();
                    }
                } catch (IllegalArgumentException invalid) {
                    // Malformed Watch app install payload is dropped silently and never written to protocol.log.
                } finally {
                    if (utf8 != null) {
                        Arrays.fill(utf8, (byte) 0);
                    }
                }
                return;
            }
            if (text.startsWith(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX)) {
                byte[] utf8 = null;
                try {
                    WatchAppInstallCodec.ProfilesSnapshot snapshot = WatchAppInstallCodec.decodeProfilesJson(
                            text.substring(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX.length()));
                    utf8 = WatchAppInstallCodec.encodeProfilesUtf8(snapshot);
                    if (utf8.length <= WatchAppInstallCodec.MAX_PROFILES_JSON_BYTES) {
                        previous.write(DESKTOP_PROFILES_PREFIX_BYTES);
                        previous.write(utf8);
                        previous.write('\n');
                        previous.flush();
                    }
                } catch (IllegalArgumentException invalid) {
                    // Malformed Watch profiles payload is dropped silently and never written to protocol.log.
                } finally {
                    if (utf8 != null) {
                        Arrays.fill(utf8, (byte) 0);
                    }
                }
                return;
            }
            if (text.startsWith(WatchConnectivityCodec.BRIDGE_STATE_PREFIX)) {
                byte[] utf8 = null;
                try {
                    WatchConnectivityCodec.LiveState state = WatchConnectivityCodec.decodeStateJson(
                            text.substring(WatchConnectivityCodec.BRIDGE_STATE_PREFIX.length()));
                    utf8 = WatchConnectivityCodec.encodeStateUtf8(state);
                    if (utf8.length <= WatchConnectivityCodec.MAX_STATE_JSON_BYTES) {
                        previous.write(DESKTOP_WC_STATE_PREFIX_BYTES);
                        previous.write(utf8);
                        previous.write('\n');
                        previous.flush();
                    }
                } catch (IllegalArgumentException invalid) {
                    // Malformed WC state payload is dropped silently and never written to protocol.log.
                } finally {
                    if (utf8 != null) {
                        Arrays.fill(utf8, (byte) 0);
                    }
                }
                return;
            }
            if (text.startsWith(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX)) {
                byte[] utf8 = null;
                try {
                    WatchConnectivityCodec.Event event = WatchConnectivityCodec.decodeEventJson(
                            text.substring(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX.length()));
                    utf8 = WatchConnectivityCodec.encodeEventUtf8(event);
                    if (utf8.length <= WatchConnectivityCodec.MAX_EVENT_JSON_BYTES) {
                        previous.write(DESKTOP_WC_EVENT_PREFIX_BYTES);
                        previous.write(utf8);
                        previous.write('\n');
                        previous.flush();
                    }
                } catch (IllegalArgumentException invalid) {
                    // Malformed WC event payload is dropped silently and never written to protocol.log.
                } finally {
                    if (utf8 != null) {
                        Arrays.fill(utf8, (byte) 0);
                    }
                }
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
                    writeUtf8Line("LINUX_PAIR_ID_V1:" + OperationalSessionPolicy.pairingId(parsed));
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
                Files.move(path, path.resolveSibling("protocol.previous.log"), StandardCopyOption.REPLACE_EXISTING);
            }
            output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW);
            if (Files.getFileStore(path).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            bytes = 0;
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
