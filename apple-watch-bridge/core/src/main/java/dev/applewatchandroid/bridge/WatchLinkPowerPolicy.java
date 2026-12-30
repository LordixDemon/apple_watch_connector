package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.spi.PairingStrategyId;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/**
 * Idle behaviour of the LE Watch link (we are the LE central, like an iPhone).
 *
 * <p>Ground truth for the default ({@link Mode#IOS}) behaviour:</p>
 * <ul>
 *   <li>Apple's ERTM is spec ERTM (Core v5.4 Vol 3 Part A 8.6): retransmission and monitor timers
 *   only run while I-frames are unacknowledged or a Poll is outstanding. A Watch paired to an iPhone
 *   receives no S-frame at all while idle; the iPhone only acknowledges I-frames and answers Polls
 *   with Final. The LE link layer already acknowledges and retransmits every PDU, and the LE
 *   supervision time-out detects a lost Watch.</li>
 *   <li>iOS 17.1 bluetoothd accepts a peripheral's connection-parameter update unless it violates
 *   a fixed rule set ({@link #iosAcceptsPeerRequest}).</li>
 *   <li>iOS terminusd drives "BT link requirements" (packets/s, bytes/s) into bluetoothd
 *   connection-latency levels: fast while traffic needs it, relaxed otherwise
 *   ({@link LeScheduler}).</li>
 * </ul>
 *
 * <p>WatchOS 10 Strategy 3 pairs default to {@link Mode#IOS}. Strategy 4 pairs use
 * {@link Mode#LEGACY} unless configured to use an iOS mode. Other links always use legacy mode.</p>
 */
final class WatchLinkPowerPolicy {
    /** Flag file under the protocol files directory: {@code legacy}, {@code ios-fixed-params} or {@code ios}. */
    static final String MODE_FILE = "link-power-mode";
    /** JVM property with the same values; wins over the file. */
    static final String MODE_PROPERTY = "watch.link.power";

    enum Mode {
        /** Silent idle ERTM, iOS acceptance of peer updates, relaxed idle LE parameters. */
        IOS,
        /** Silent idle ERTM and iOS acceptance of peer updates; never initiates its own updates. */
        IOS_FIXED_PARAMS,
        /** Pre-existing behaviour: RR every quiet slice, 3 s Poll, peer updates rejected. */
        LEGACY;

        boolean silentIdle() { return this != LEGACY; }
        boolean acceptsPeerUpdates() { return this != LEGACY; }
        boolean relaxesWhenIdle() { return this == IOS; }

        static Mode parse(String value) {
            if (value == null) return null;
            String v = value.trim().toLowerCase(Locale.ROOT);
            return switch (v) {
                case "legacy", "keepalive", "off" -> LEGACY;
                case "ios-fixed-params", "fixed", "no-le-update" -> IOS_FIXED_PARAMS;
                case "ios", "on" -> IOS;
                default -> null;
            };
        }
    }

    /** Returns an explicit override, or null to use the link's default. */
    static Mode resolveMode(Path filesDirectory) {
        String propertyValue = System.getProperty(MODE_PROPERTY, "").trim();
        if ("default".equalsIgnoreCase(propertyValue)) return null;
        Mode property = Mode.parse(propertyValue);
        if (property != null) return property;
        if (filesDirectory != null) {
            try {
                Path file = filesDirectory.resolve(MODE_FILE);
                if (Files.isRegularFile(file) && Files.size(file) <= 64) {
                    Mode fromFile = Mode.parse(new String(Files.readAllBytes(file), StandardCharsets.US_ASCII));
                    if (fromFile != null) return fromFile;
                }
            } catch (Exception ignored) {
                // Fall through to the default.
            }
        }
        return null;
    }

    static Mode forStrategy(PairingStrategyId strategy, Mode configured) {
        if (strategy == PairingStrategyId.DIRECT_IPSEC_S3) {
            return configured == null ? Mode.IOS : configured;
        }
        if (strategy == PairingStrategyId.NETWORK_RELAY_S4 && configured != null) {
            return configured;
        }
        return Mode.LEGACY;
    }

    private WatchLinkPowerPolicy() {}

    // ------------------------------------------------------------------ ERTM

    /**
     * First ERTM retransmission delay for a newly oldest unacknowledged I-frame: the spec retransmission
     * time-out on an operational silent-idle link, otherwise the caller's setup/legacy delay.
     */
    static long firstErtmRetransmitDelayMs(Mode mode, boolean operational, long legacyDelayMs) {
        return operational && mode != null && mode.silentIdle()
                ? Math.max(legacyDelayMs, ErtmKeepalive.RETRANSMISSION_TIMEOUT_MS) : legacyDelayMs;
    }

    enum Keepalive { NONE, RECEIVER_READY, POLL }

    /**
     * Decides what to send on a quiet receive slice.
     *
     * <p>Silent-idle modes follow Core v5.4 Vol 3 Part A 8.6 timer semantics with the spec default
     * time-outs (5.4): when I-frames have stayed unacknowledged for the retransmission time-out an RR
     * Poll is sent; an unanswered Poll is repeated each monitor time-out. Nothing is sent while nothing
     * is outstanding.</p>
     */
    static final class ErtmKeepalive {
        static final long RETRANSMISSION_TIMEOUT_MS = 2_000L;
        static final long MONITOR_TIMEOUT_MS = 12_000L;
        static final long LEGACY_POLL_INTERVAL_MS = 3_000L;

        private final Mode mode;
        private long lastPollMs = Long.MIN_VALUE / 2;
        private long progressMs = Long.MIN_VALUE / 2;
        private int lastOutstanding = -1;
        private int lastOldestTx = -1;

        ErtmKeepalive(Mode mode) {
            this.mode = mode == null ? Mode.LEGACY : mode;
        }

        Mode mode() { return mode; }

        void reset() {
            lastPollMs = Long.MIN_VALUE / 2;
            progressMs = Long.MIN_VALUE / 2;
            lastOutstanding = -1;
            lastOldestTx = -1;
        }

        /**
         * @param outstanding unacknowledged I-frames
         * @param oldestTx TxSeq of the oldest unacknowledged I-frame, or -1
         * @param transmitBlocked a Poll is awaiting Final, or the peer sent RNR
         */
        Keepalive onQuietSlice(long nowMs, int outstanding, int oldestTx, boolean transmitBlocked) {
            if (!mode.silentIdle()) {
                if (nowMs - lastPollMs >= LEGACY_POLL_INTERVAL_MS) {
                    lastPollMs = nowMs;
                    return Keepalive.POLL;
                }
                return Keepalive.RECEIVER_READY;
            }
            if (outstanding <= 0 || lastOutstanding <= 0
                    || outstanding < lastOutstanding || oldestTx != lastOldestTx) {
                // Nothing waiting, first frame just became outstanding, or the Watch acknowledged something.
                progressMs = nowMs;
                lastOutstanding = outstanding;
                lastOldestTx = oldestTx;
            } else if (outstanding > lastOutstanding) {
                // Additional frames queued behind the same stalled oldestTx must not reset its timer.
                lastOutstanding = outstanding;
            }
            if (transmitBlocked) {
                // Monitor timer: repeat the Poll until the Watch answers with Final (or RR after RNR).
                if (nowMs - lastPollMs >= MONITOR_TIMEOUT_MS) {
                    lastPollMs = nowMs;
                    return Keepalive.POLL;
                }
                return Keepalive.NONE;
            }
            if (outstanding > 0
                    && nowMs - progressMs >= RETRANSMISSION_TIMEOUT_MS
                    && nowMs - lastPollMs >= RETRANSMISSION_TIMEOUT_MS) {
                lastPollMs = nowMs;
                return Keepalive.POLL;
            }
            return Keepalive.NONE;
        }
    }

    // ------------------------------------------------------- LE parameters

    /** LE connection parameters in HCI units (1.25 ms, events, 10 ms). */
    record LeParameters(int minInterval, int maxInterval, int latency, int timeout) {
        double maxIntervalMs() { return maxInterval * 1.25; }
        int timeoutMs() { return timeout * 10; }
        @Override public String toString() {
            return String.format(Locale.US, "interval=%.2f-%.2fms latency=%d timeout=%dms",
                    minInterval * 1.25, maxInterval * 1.25, latency, timeout * 10);
        }
    }

    /** Active: 30-50 ms, latency 0, 5 s; used when the link wakes from the idle set. */
    static final LeParameters ACTIVE = new LeParameters(0x18, 0x28, 0, 0x01F4);
    /**
     * Idle: 60-75 ms, peripheral latency 4, 5 s. Chosen inside iOS's own acceptance rules
     * (latency <= 4, interval*(latency+1) = 375 ms <= 2 s, timeout >= 3*375 ms). Halves the central's
     * connection events versus 30 ms and lets the Watch skip up to four events while it has nothing
     * to send.
     */
    static final LeParameters IDLE = new LeParameters(0x30, 0x3C, 4, 0x01F4);

    /**
     * iOS 17.1 (21B90) bluetoothd default validator for a peripheral's Connection Parameter Update
     * Request: spec ranges, min interval >= 10 ms, max-min >= 10 ms, maxInterval*(latency+1) <= 2 s,
     * latency <= 4, timeout <= 6 s and timeout >= 3*maxInterval*(latency+1).
     */
    static boolean iosAcceptsPeerRequest(LeParameters p) {
        if (p == null) return false;
        if (p.minInterval < 6 || p.minInterval > 3200) return false;
        if (p.maxInterval < 6 || p.maxInterval > 3200) return false;
        if (p.maxInterval < p.minInterval) return false;
        if (p.latency < 0 || p.latency > 500) return false;
        if (p.timeout < 10 || p.timeout > 3200) return false;
        double maxMs = p.maxIntervalMs();
        double perWake = maxMs * (p.latency + 1);
        if (perWake > 2000.0) return false;
        if (p.minInterval * 1.25 < 10.0) return false;
        if ((p.maxInterval - p.minInterval) * 1.25 < 10.0) return false;
        if (p.latency >= 5) return false;
        int timeoutMs = p.timeoutMs();
        if (timeoutMs > 6000) return false;
        return !(perWake * 3 > timeoutMs);
    }

    /** HCI LE Connection Update (0x2013) with CE length 0..0. */
    static byte[] connectionUpdateCommand(int handle, LeParameters p) {
        byte[] parameters = new byte[14];
        put16(parameters, 0, handle & 0x0FFF);
        put16(parameters, 2, p.minInterval);
        put16(parameters, 4, p.maxInterval);
        put16(parameters, 6, p.latency);
        put16(parameters, 8, p.timeout);
        return HciCodec.buildCommand(0x2013, parameters);
    }

    /**
     * Answer to HCI LE Remote Connection Parameter Request (subevent 0x06): Reply (0x2020) when iOS
     * would accept, otherwise Negative Reply 0x3B. Returns null when the event is not for
     * {@code connectionHandle}.
     */
    static byte[] remoteParameterRequestAnswer(byte[] event, int connectionHandle) {
        LeParameters requested = remoteParameterRequest(event, connectionHandle);
        if (requested == null) return null;
        if (!iosAcceptsPeerRequest(requested)) {
            return BluetoothLinkMaintenance.remoteParameterRequestRejection(event, connectionHandle);
        }
        byte[] parameters = new byte[14];
        parameters[0] = event[3];
        parameters[1] = (byte) (event[4] & 0x0F);
        put16(parameters, 2, requested.minInterval);
        put16(parameters, 4, requested.maxInterval);
        put16(parameters, 6, requested.latency);
        put16(parameters, 8, requested.timeout);
        return HciCodec.buildCommand(0x2020, parameters);
    }

    /** True when {@code command} is the positive LE Remote Connection Parameter Request Reply. */
    static boolean isRemoteParameterReply(byte[] command) {
        return command != null && command.length >= 2 && (command[0] & 255) == 0x20 && (command[1] & 255) == 0x20;
    }

    static LeParameters remoteParameterRequest(byte[] event, int connectionHandle) {
        if (event == null || event.length != 13 || (event[0] & 255) != 0x3e
                || (event[1] & 255) != 11 || event[2] != 6
                || (u16(event, 3) & 0x0FFF) != connectionHandle) return null;
        return new LeParameters(u16(event, 5), u16(event, 7), u16(event, 9), u16(event, 11));
    }

    /** LE Connection Update Complete (subevent 0x03) for the handle: {status, interval, latency, timeout}. */
    static int[] connectionUpdateComplete(byte[] event, int connectionHandle) {
        if (event == null || event.length < 12 || (event[0] & 255) != 0x3e || event[2] != 3
                || (u16(event, 4) & 0x0FFF) != connectionHandle) return null;
        return new int[]{event[3] & 255, u16(event, 6), u16(event, 8), u16(event, 10)};
    }

    /**
     * Central-side idle/active parameter scheduler, like iOS link requirements: a burst of traffic
     * (or a forced need such as setup or queued application messages) selects {@link #ACTIVE};
     * {@link #IDLE_AFTER_MS} without such load selects the idle set. At most one update is in flight;
     * failures back off instead of retrying.
     *
     * <p>A new connection starts on its creation parameters, which are treated as active (they are
     * at least as fast as {@link #ACTIVE}), so a busy fresh link is never slowed down.</p>
     */
    static final class LeScheduler {
        static final long IDLE_AFTER_MS = 20_000L;
        static final long BURST_WINDOW_MS = 2_000L;
        static final int BURST_FRAMES = 6;
        static final long MIN_SPACING_MS = 5_000L;
        static final long PENDING_TIMEOUT_MS = 10_000L;
        static final long FAILURE_BACKOFF_MS = 120_000L;

        private final Mode mode;
        private int handle = -1;
        private LeParameters current = ACTIVE;
        private LeParameters idleTarget = IDLE;
        private LeParameters pending;
        private long pendingSinceMs;
        private long lastUpdateMs = Long.MIN_VALUE / 2;
        private long lastBusyMs;
        private long backoffUntilMs = Long.MIN_VALUE / 2;
        private final long[] frameTimes = new long[BURST_FRAMES];
        private int frameIndex;

        LeScheduler(Mode mode) {
            this.mode = mode == null ? Mode.LEGACY : mode;
        }

        Mode mode() { return mode; }
        synchronized LeParameters current() { return current; }
        synchronized LeParameters pending() { return pending; }

        /** A new LE connection always starts with the creation parameters. */
        synchronized void connected(int connectionHandle, long nowMs) {
            handle = connectionHandle;
            current = ACTIVE;
            idleTarget = IDLE;
            pending = null;
            lastBusyMs = nowMs;
            lastUpdateMs = Long.MIN_VALUE / 2;
            backoffUntilMs = Long.MIN_VALUE / 2;
            Arrays.fill(frameTimes, Long.MIN_VALUE / 2);
            frameIndex = 0;
        }

        /** One information-carrying frame in either direction. */
        synchronized void frame(long nowMs) {
            frameTimes[frameIndex] = nowMs;
            frameIndex = (frameIndex + 1) % BURST_FRAMES;
            // The oldest of the last BURST_FRAMES frames is inside the window: sustained traffic.
            if (nowMs - frameTimes[frameIndex] <= BURST_WINDOW_MS) lastBusyMs = nowMs;
        }

        /** The Watch asked for parameters iOS would accept; the controller is applying them. */
        synchronized void peerAccepted(LeParameters requested, long nowMs) {
            peerAccepted(handle, requested, nowMs);
        }

        /** Records an accepted peer update, binding the connection handle if not yet attached. */
        synchronized void peerAccepted(int connectionHandle, LeParameters requested, long nowMs) {
            if (requested == null) return;
            if (connectionHandle >= 0 && handle != connectionHandle) {
                connected(connectionHandle, nowMs);
            }
            // Only replace the idle target when the peer asked for a power-saving profile;
            // fast active bursts requested by the Watch must not disable later idle relaxation.
            if (isRelaxedProfile(requested)) {
                idleTarget = requested;
            } else {
                lastBusyMs = nowMs;
            }
            pending = requested;
            pendingSinceMs = nowMs;
            lastUpdateMs = nowMs;
        }

        synchronized boolean hasPendingUpdate(long nowMs) {
            return pending != null && nowMs - pendingSinceMs < PENDING_TIMEOUT_MS;
        }

        synchronized void onCommandSendFailed(long nowMs) {
            pending = null;
            backoffUntilMs = nowMs + FAILURE_BACKOFF_MS;
        }

        /** Transfers negotiated parameters from an earlier setup-phase scheduler on the same handle. */
        synchronized void adoptExistingConnection(LeScheduler previous, int connectionHandle, long nowMs) {
            if (connectionHandle < 0) return;
            if (previous != null) {
                synchronized (previous) {
                    if (previous.handle == connectionHandle) {
                        handle = previous.handle;
                        current = previous.current;
                        idleTarget = previous.idleTarget;
                        pending = previous.pending;
                        pendingSinceMs = previous.pendingSinceMs;
                        lastUpdateMs = previous.lastUpdateMs;
                        lastBusyMs = Math.max(previous.lastBusyMs, nowMs);
                        backoffUntilMs = previous.backoffUntilMs;
                        Arrays.fill(frameTimes, Long.MIN_VALUE / 2);
                        frameIndex = 0;
                        return;
                    }
                }
            }
            connected(connectionHandle, nowMs);
        }

        private static boolean isRelaxedProfile(LeParameters p) {
            return p.latency > 0 || p.minInterval >= IDLE.minInterval;
        }

        /** Returns the HCI command to send now, or null. */
        synchronized byte[] poll(long nowMs, int connectionHandle, boolean forceActive) {
            if (!mode.relaxesWhenIdle() || connectionHandle < 0) return null;
            if (connectionHandle != handle) connected(connectionHandle, nowMs);
            if (forceActive) lastBusyMs = nowMs;
            if (pending != null) {
                if (nowMs - pendingSinceMs < PENDING_TIMEOUT_MS) return null;
                // No completion event: assume the update did not happen and back off.
                pending = null;
                backoffUntilMs = nowMs + FAILURE_BACKOFF_MS;
            }
            if (nowMs < backoffUntilMs || nowMs - lastUpdateMs < MIN_SPACING_MS) return null;
            boolean busy = nowMs - lastBusyMs < IDLE_AFTER_MS;
            LeParameters want = busy ? ACTIVE : idleTarget;
            if (want.equals(current)) return null;
            pending = want;
            pendingSinceMs = nowMs;
            lastUpdateMs = nowMs;
            return connectionUpdateCommand(connectionHandle, want);
        }

        /** Applies an LE Connection Update Complete; returns a log line or null. */
        synchronized String onEvent(byte[] event, long nowMs) {
            if (handle < 0) return null;
            int[] complete = connectionUpdateComplete(event, handle);
            if (complete == null) return null;
            LeParameters requested = pending;
            pending = null;
            if (complete[0] != 0) {
                backoffUntilMs = nowMs + FAILURE_BACKOFF_MS;
                return String.format(Locale.US,
                        "LE PARAMETERS: update to %s failed status=0x%02X; keeping %s, retry in %d s.",
                        requested, complete[0], current, FAILURE_BACKOFF_MS / 1000);
            }
            int interval = complete[1];
            if (requested != null && interval >= requested.minInterval && interval <= requested.maxInterval) {
                current = requested;
            } else {
                current = new LeParameters(interval, interval, complete[2], complete[3]);
            }
            return String.format(Locale.US,
                    "LE PARAMETERS: now interval=%.2fms latency=%d timeout=%dms (%s).",
                    interval * 1.25, complete[2], complete[3] * 10,
                    current.equals(ACTIVE) ? "active" : current.equals(idleTarget) ? "idle" : "peer/other");
        }
    }

    /** True for an ERTM PDU (control field first) that carries an I-frame, not an S-frame. */
    static boolean isInformationFrame(byte[] ertmPdu) {
        return ertmPdu != null && ertmPdu.length >= 2 && (ertmPdu[0] & 1) == 0;
    }

    private static void put16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >>> 8);
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }
}
