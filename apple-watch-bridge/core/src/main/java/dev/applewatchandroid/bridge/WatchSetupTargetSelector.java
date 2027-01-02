package dev.applewatchandroid.bridge;

import java.util.LinkedHashMap;
import java.util.Map;

/** Joins scan-response setup data only to a recently observed connectable peer. */
final class WatchSetupTargetSelector {
    private static final long RESPONSE_WINDOW_MS = 2_000;
    private static final int MAX_CANDIDATES = 64;

    private record ConnectablePeer(long seenAtMs, int lastValidRssi) {}

    private final Map<String, ConnectablePeer> connectable = new LinkedHashMap<>();

    HciCodec.AdvertisingReport accept(HciCodec.AdvertisingReport report, long elapsedMs) {
        if (report == null || report.address == null || report.address.length != 6
                || (report.addressType != 0 && report.addressType != 1)) return null;
        connectable.entrySet().removeIf(entry ->
                elapsedMs - entry.getValue().seenAtMs() > RESPONSE_WINDOW_MS
                        || elapsedMs < entry.getValue().seenAtMs());
        String address = report.addressType + ":" + HciCodec.toHex(report.address);
        int effectiveValidRssi = Integer.MIN_VALUE;
        if (report.isConnectableUndirected()) {
            ConnectablePeer prev = connectable.get(address);
            effectiveValidRssi = HciCodec.isValidRssi(report.rssi)
                    ? report.rssi
                    : (prev != null ? prev.lastValidRssi() : Integer.MIN_VALUE);
            connectable.remove(address);
            connectable.put(address, new ConnectablePeer(elapsedMs, effectiveValidRssi));
            if (connectable.size() > MAX_CANDIDATES) {
                connectable.remove(connectable.keySet().iterator().next());
            }
        }
        if (report.isExpectedTarget()) return report;
        if (report.isConnectableUndirected()
                && report.setup != null
                && !HciCodec.isValidRssi(report.rssi)
                && HciCodec.isValidRssi(effectiveValidRssi)) {
            var combined = new HciCodec.AdvertisingReport(
                    report.eventType,
                    report.addressType,
                    report.address,
                    effectiveValidRssi,
                    report.data,
                    report.setup,
                    report.extendedReport);
            return combined.isExpectedTarget() ? combined : null;
        }
        if (!report.isScanResponse() || report.setup == null) return null;
        ConnectablePeer peer = connectable.get(address);
        if (peer == null) return null;
        int effectiveRssi = HciCodec.isValidRssi(report.rssi) ? report.rssi : peer.lastValidRssi();
        if (!HciCodec.isValidRssi(effectiveRssi)) return null;
        // The connectability comes from ADV_IND; all setup bytes come from the
        // actual SCAN_RSP. No identifiers, metadata or PIN binding are invented.
        var combined = new HciCodec.AdvertisingReport(0, report.addressType, report.address,
                effectiveRssi, report.data, report.setup);
        return combined.isExpectedTarget() ? combined : null;
    }
}
