package dev.applewatchandroid.bridge.transport;

import dev.applewatchandroid.bridge.BridgeClock;
import dev.applewatchandroid.bridge.BridgeCoreCodecs;
import dev.applewatchandroid.bridge.HostException;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Modular BLE GATT ATT client over {@link L2capChannelMux} for legacy Strategy 2/3 setup
 * ({@code NRExtensiblePair} service {@code 9AA4730F-...} and control characteristic {@code 5F6C6A23-...}).
 *
 * <p>Opens {@link HciTransport#openAttClientScope()} around each public client transaction so
 * Server-to-Client ATT responses pass through without interrupting concurrent Watch-initiated
 * ATT server requests.</p>
 */
public final class GattAttClient {
    public static final int DEFAULT_CLIENT_RX_MTU = 185;
    public static final long DEFAULT_SETTLE_MS = 150L;
    public static final long DEFAULT_LEGACY_S2_PASSCODE_SETTLE_MS = 550L;
    private static final int ATT_MIN_MTU = 23;
    private static final int ATT_OPCODE_NOTIFICATION = 0x1B;
    private static final int ATT_OPCODE_CONFIRMATION = 0x1E;
    private static final int ATT_OPCODE_MULTI_NOTIFICATION = 0x23;

    private static final int DEFAULT_SERVICE_CHANGED_CCCD_HANDLE = 0x0009;
    private static final int DEFAULT_METADATA_HANDLE = 0x001E;

    private final L2capChannelMux mux;
    private final long defaultSettleMs;
    private final long legacyS2PasscodeSettleMs;
    private volatile int discoveredMetadataHandle = DEFAULT_METADATA_HANDLE;
    private volatile boolean discoveredMetadataHandlePresent;

    public GattAttClient(L2capChannelMux mux) {
        this(mux, DEFAULT_SETTLE_MS, DEFAULT_LEGACY_S2_PASSCODE_SETTLE_MS);
    }

    public GattAttClient(L2capChannelMux mux, long defaultSettleMs, long legacyS2PasscodeSettleMs) {
        this.mux = Objects.requireNonNull(mux, "mux");
        this.defaultSettleMs = defaultSettleMs >= 0L ? defaultSettleMs : DEFAULT_SETTLE_MS;
        this.legacyS2PasscodeSettleMs = legacyS2PasscodeSettleMs >= 0L
                ? legacyS2PasscodeSettleMs : DEFAULT_LEGACY_S2_PASSCODE_SETTLE_MS;
    }

    public int exchangeMtu(int clientRxMtu, long timeoutMs) throws Exception {
        try (AutoCloseable scope = mux.transport().openAttClientScope()) {
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            return exchangeMtuScoped(clientRxMtu, deadline);
        }
    }

    public BridgeCoreCodecs.AttHandleRange discoverExtensiblePairService(long timeoutMs) throws Exception {
        try (AutoCloseable scope = mux.transport().openAttClientScope()) {
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            return discoverExtensiblePairServiceScoped(deadline);
        }
    }

    public int discoverExtensiblePairControlHandle(
            BridgeCoreCodecs.AttHandleRange range, long timeoutMs) throws Exception {
        Objects.requireNonNull(range, "range");
        try (AutoCloseable scope = mux.transport().openAttClientScope()) {
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            return discoverExtensiblePairControlHandleScoped(range, deadline);
        }
    }

    public void writeCharacteristic(int valueHandle, byte[] payload, long timeoutMs) throws Exception {
        Objects.requireNonNull(payload, "payload");
        try (AutoCloseable scope = mux.transport().openAttClientScope()) {
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            writeCharacteristicScoped(valueHandle, payload, deadline);
        }
    }

    /**
     * Executes the full {@code NRExtensiblePair} GATT setup sequence:
     * Exchange MTU -> discover {@code 9AA4730F} service -> discover {@code 5F6C6A23}
     * control characteristic -> write 6-byte {@code "NANO" + strategy + style}.
     *
     * @return the discovered control characteristic value handle that was written
     */
    public int writeNanoControl(int strategyWireId, int style, long timeoutMs) throws Exception {
        byte[] nanoPayload = BridgeCoreCodecs.encodeNanoControlPayload(strategyWireId, style);
        try (AutoCloseable scope = mux.transport().openAttClientScope()) {
            long deadline = BridgeClock.elapsedRealtime() + Math.max(0L, timeoutMs);
            int mtu = exchangeMtuScoped(DEFAULT_CLIENT_RX_MTU, deadline);
            mux.transport().log("GATT ATT MTU negotiated: " + mtu);
            BridgeCoreCodecs.AttHandleRange range = discoverExtensiblePairServiceScoped(deadline);
            int controlHandle;
            try {
                controlHandle = discoverExtensiblePairControlHandleScoped(range, deadline);
            } catch (HostException missingControl) {
                Integer fallbackControl = scanRemainingServicesForControlHandle(range.endHandle() + 1, deadline);
                if (fallbackControl != null) {
                    controlHandle = fallbackControl;
                } else {
                    logAllPrimaryServicesBestEffort(
                            Math.min(deadline, BridgeClock.elapsedRealtime() + 2_500L));
                    throw missingControl;
                }
            }
            // NOTE: every call below shares the single `deadline` and runs strictly in order.
            // ATT allows only one outstanding request per connection at a time (Bluetooth Core
            // Spec Vol 3 Part F): a client must not send a new request before the previous
            // one's real response arrives. An earlier revision gave the "best-effort" steps a
            // short local sub-deadline so an unresponsive step couldn't starve the mandatory
            // NANO write -- but giving up locally on a request that is still outstanding at the
            // Watch does not cancel it, so its real (merely slow) response can arrive later and
            // land on the *next* request's slot instead, corrupting the whole sequence (this
            // broke one live run: the Watch's real `err=0x03` response to the `0x001B` write
            // above was misattributed to the mandatory NANO write below). Never truncate an
            // individual step's wait below `deadline`; if a step must be skippable, fix it to
            // actually tolerate the Watch's real response (e.g. accept an ATT_ERROR_RSP), not
            // to abandon the request while it is still in flight.
            boolean directIpsecS3 = strategyWireId == 3;
            if (directIpsecS3 || discoveredMetadataHandlePresent) {
                probeHandleReadBestEffort(discoveredMetadataHandle, "meta", deadline);
            }
            // Mirror a real iPhone on Strategy 3: Service Changed CCCD (indicate), "push" to 1F9636E6, then NANO.
            // On Strategy 2 (older watchOS 3-6.1), avoid poking hardcoded Watch5,11 handles unless dynamically discovered.
            if (directIpsecS3) {
                writeBestEffort(DEFAULT_SERVICE_CHANGED_CCCD_HANDLE, new byte[]{0x02, 0x00}, deadline, "Service Changed CCCD");
                writeBestEffort(mux.extensiblePairPushHandle(), PUSH_TRIGGER, deadline, "push trigger");
            } else if (mux.hasDiscoveredExtensiblePairPushHandle()) {
                writeBestEffort(mux.extensiblePairPushHandle(), PUSH_TRIGGER, deadline, "push trigger");
            }
            writeCharacteristicScoped(controlHandle, nanoPayload, deadline);
            boolean legacyS2Passcode = strategyWireId == 2
                    && style == BridgeCoreCodecs.LEGACY_STYLE_PASSCODE;
            long settleMs = legacyS2Passcode ? legacyS2PasscodeSettleMs : defaultSettleMs;
            drainNotificationsBestEffort(settleMs, legacyS2Passcode);
            mux.transport().log(String.format(
                    Locale.US,
                    "GATT NANO control write acknowledged: strategy=%d style=%d handle=0x%04X settleMs=%d",
                    strategyWireId,
                    style,
                    controlHandle,
                    settleMs));
            return controlHandle;
        } finally {
            Arrays.fill(nanoPayload, (byte) 0);
        }
    }

    private int exchangeMtuScoped(int clientRxMtu, long deadline) throws Exception {
        byte[] req = BridgeCoreCodecs.buildAttExchangeMtuRequest(clientRxMtu);
        mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT EXCHANGE_MTU_REQ");
        byte[] rsp = awaitExpectedResponse(deadline, "ATT Exchange MTU");
        try {
            int opcode = rsp[0] & 0xFF;
            if (opcode == BridgeCoreCodecs.ATT_OPCODE_EXCHANGE_MTU_RSP) {
                int serverRxMtu = BridgeCoreCodecs.parseAttExchangeMtuResponse(rsp);
                return Math.max(ATT_MIN_MTU, Math.min(clientRxMtu, serverRxMtu));
            }
            if (opcode == BridgeCoreCodecs.ATT_OPCODE_ERROR_RSP) {
                BridgeCoreCodecs.AttErrorInfo err = BridgeCoreCodecs.parseAttErrorResponse(rsp);
                mux.transport().log("ATT MTU exchange error ignored: err=0x" + Integer.toHexString(err.errorCode()));
                return ATT_MIN_MTU;
            }
            throw new HostException("Unexpected ATT response opcode 0x" + Integer.toHexString(opcode)
                    + " to Exchange MTU");
        } finally {
            Arrays.fill(rsp, (byte) 0);
        }
    }

    private BridgeCoreCodecs.AttHandleRange discoverExtensiblePairServiceScoped(long deadline) throws Exception {
        byte[] findReq = BridgeCoreCodecs.buildAttFindExtensiblePairServiceRequest(1);
        mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, findReq, "ATT FIND_BY_TYPE_VALUE 9AA4730F");
        byte[] findRsp = awaitExpectedResponse(deadline, "ATT Find NRExtensiblePair Service");
        try {
            int opcode = findRsp[0] & 0xFF;
            if (opcode == BridgeCoreCodecs.ATT_OPCODE_FIND_BY_TYPE_VALUE_RSP) {
                List<BridgeCoreCodecs.AttHandleRange> ranges =
                        BridgeCoreCodecs.parseAttFindByTypeValueResponse(findRsp);
                if (ranges.isEmpty()) {
                    throw new HostException("ATT FIND_BY_TYPE_VALUE returned empty handle range list");
                }
                return ranges.get(0);
            }
            if (opcode != BridgeCoreCodecs.ATT_OPCODE_ERROR_RSP) {
                throw new HostException("Unexpected ATT response opcode 0x"
                        + Integer.toHexString(opcode) + " to FIND_BY_TYPE_VALUE");
            }
            BridgeCoreCodecs.AttErrorInfo err = BridgeCoreCodecs.parseAttErrorResponse(findRsp);
            if (err.errorCode() != BridgeCoreCodecs.ATT_ERR_REQUEST_NOT_SUPPORTED
                    && err.errorCode() != BridgeCoreCodecs.ATT_ERR_UNSUPPORTED_GROUP_TYPE
                    && err.errorCode() != BridgeCoreCodecs.ATT_ERR_ATTRIBUTE_NOT_FOUND) {
                throw new HostException(String.format(
                        Locale.US,
                        "NRExtensiblePair GATT service 9AA4730F discovery failed (err=0x%02X)",
                        err.errorCode()));
            }
        } finally {
            Arrays.fill(findRsp, (byte) 0);
        }

        return discoverExtensiblePairServiceByGroupType(deadline);
    }

    private BridgeCoreCodecs.AttHandleRange discoverExtensiblePairServiceByGroupType(long deadline) throws Exception {
        int start = 1;
        while (start <= 0xFFFF) {
            byte[] req = BridgeCoreCodecs.buildAttReadPrimaryServicesRequest(start, 0xFFFF);
            mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT READ_BY_GROUP_TYPE from " + start);
            byte[] rsp = awaitExpectedResponse(deadline, "ATT Read Primary Services");
            try {
                int opcode = rsp[0] & 0xFF;
                if (opcode == BridgeCoreCodecs.ATT_OPCODE_ERROR_RSP) {
                    BridgeCoreCodecs.AttErrorInfo err = BridgeCoreCodecs.parseAttErrorResponse(rsp);
                    if (err.errorCode() == BridgeCoreCodecs.ATT_ERR_ATTRIBUTE_NOT_FOUND) {
                        break;
                    }
                    throw new HostException(String.format(
                            Locale.US,
                            "ATT READ_BY_GROUP_TYPE failed at 0x%04X (err=0x%02X)",
                            start,
                            err.errorCode()));
                }
                if (opcode != BridgeCoreCodecs.ATT_OPCODE_READ_BY_GROUP_TYPE_RSP) {
                    throw new HostException("Unexpected ATT response opcode 0x"
                            + Integer.toHexString(opcode) + " to READ_BY_GROUP_TYPE");
                }
                List<BridgeCoreCodecs.AttPrimaryService> services =
                        BridgeCoreCodecs.parseAttReadPrimaryServicesResponse(rsp);
                int maxEnd = start;
                for (BridgeCoreCodecs.AttPrimaryService svc : services) {
                    if (svc.extensiblePairService()) {
                        return new BridgeCoreCodecs.AttHandleRange(svc.startHandle(), svc.endHandle());
                    }
                    if (svc.endHandle() > maxEnd) {
                        maxEnd = svc.endHandle();
                    }
                }
                if (services.isEmpty() || maxEnd >= 0xFFFF) {
                    break;
                }
                start = maxEnd + 1;
            } finally {
                Arrays.fill(rsp, (byte) 0);
            }
        }
        throw new HostException("Watch does not expose NRExtensiblePair GATT service 9AA4730F");
    }

    private int discoverExtensiblePairControlHandleScoped(
            BridgeCoreCodecs.AttHandleRange range, long deadline) throws Exception {
        int start = range.startHandle();
        Integer foundControlHandle = null;
        while (start <= range.endHandle()) {
            byte[] req = BridgeCoreCodecs.buildAttDiscoverCharacteristicsRequest(start, range.endHandle());
            mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT READ_BY_TYPE 0x2803 from " + start);
            byte[] rsp = awaitExpectedResponse(deadline, "ATT Discover Control Characteristic");
            try {
                int opcode = rsp[0] & 0xFF;
                if (opcode == BridgeCoreCodecs.ATT_OPCODE_ERROR_RSP) {
                    BridgeCoreCodecs.AttErrorInfo err = BridgeCoreCodecs.parseAttErrorResponse(rsp);
                    if (err.errorCode() == BridgeCoreCodecs.ATT_ERR_ATTRIBUTE_NOT_FOUND) {
                        break;
                    }
                    throw new HostException(String.format(
                            Locale.US,
                            "ATT READ_BY_TYPE failed at 0x%04X (err=0x%02X)",
                            start,
                            err.errorCode()));
                }
                if (opcode != BridgeCoreCodecs.ATT_OPCODE_READ_BY_TYPE_RSP) {
                    throw new HostException("Unexpected ATT response opcode 0x"
                            + Integer.toHexString(opcode) + " to READ_BY_TYPE");
                }
                List<BridgeCoreCodecs.AttCharacteristic> chars =
                        BridgeCoreCodecs.parseAttDiscoverCharacteristicsResponse(rsp);
                int maxDecl = start;
                for (BridgeCoreCodecs.AttCharacteristic ch : chars) {
                    mux.transport().log(String.format(
                            Locale.US,
                            "GATT 9AA4730F CHAR: decl=0x%04X props=0x%02X val=0x%04X uuid=%s",
                            ch.declarationHandle(),
                            ch.properties(),
                            ch.valueHandle(),
                            formatUuidHex(ch.uuidBytes())));
                    if (ch.extensiblePairControl() && foundControlHandle == null) {
                        foundControlHandle = ch.valueHandle();
                    } else if (isPushTriggerCharacteristic(ch.uuidBytes())) {
                        mux.setExtensiblePairPushHandle(ch.valueHandle());
                    } else if ((ch.properties() & 0x02) != 0 && (ch.properties() & 0x08) == 0) {
                        discoveredMetadataHandle = ch.valueHandle();
                        discoveredMetadataHandlePresent = true;
                    }
                    if (ch.declarationHandle() > maxDecl) {
                        maxDecl = ch.declarationHandle();
                    }
                }
                if (chars.isEmpty() || maxDecl >= range.endHandle()) {
                    break;
                }
                start = maxDecl + 1;
            } finally {
                Arrays.fill(rsp, (byte) 0);
            }
        }
        if (foundControlHandle != null) {
            return foundControlHandle;
        }
        probeExtensiblePairDescriptorsBestEffort(range, deadline);
        throw new HostException("NRExtensiblePair control characteristic 5F6C6A23 not found");
    }

    private void probeExtensiblePairDescriptorsBestEffort(
            BridgeCoreCodecs.AttHandleRange range, long deadline) {
        try {
            int start = range.startHandle();
            while (start <= range.endHandle() && BridgeClock.elapsedRealtime() < deadline) {
                byte[] req = new byte[]{
                        0x04,
                        (byte) (start & 0xFF), (byte) ((start >>> 8) & 0xFF),
                        (byte) (range.endHandle() & 0xFF), (byte) ((range.endHandle() >>> 8) & 0xFF)
                };
                mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT FIND_INFO alt 0x" + Integer.toHexString(start));
                byte[] rsp = awaitExpectedResponse(deadline, "ATT Find Info alt");
                try {
                    int op = rsp[0] & 0xFF;
                    if (op != 0x05 || rsp.length < 4) {
                        break;
                    }
                    int fmt = rsp[1] & 0xFF;
                    int itemLen = fmt == 1 ? 4 : (fmt == 2 ? 18 : -1);
                    if (itemLen < 0) break;
                    int maxH = start - 1;
                    for (int off = 2; off + itemLen <= rsp.length; off += itemLen) {
                        int h = (rsp[off] & 0xFF) | ((rsp[off + 1] & 0xFF) << 8);
                        byte[] u = Arrays.copyOfRange(rsp, off + 2, off + itemLen);
                        mux.transport().log(String.format(
                                Locale.US, "GATT 9AA4730F ALT ATTR: handle=0x%04X uuid=%s", h, formatUuidHex(u)));
                        if (h > maxH) maxH = h;
                    }
                    if (maxH >= range.endHandle() || maxH < start) break;
                    start = maxH + 1;
                } finally {
                    Arrays.fill(rsp, (byte) 0);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private Integer scanRemainingServicesForControlHandle(int startHandle, long deadline) {
        try {
            int start = startHandle;
            while (start > 0 && start <= 0xFFFF) {
                byte[] req = BridgeCoreCodecs.buildAttReadPrimaryServicesRequest(start, 0xFFFF);
                mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT READ_BY_GROUP_TYPE ALT " + start);
                byte[] rsp = awaitExpectedResponse(deadline, "ATT Alt Primary Service Scan");
                try {
                    int opcode = rsp[0] & 0xFF;
                    if (opcode != BridgeCoreCodecs.ATT_OPCODE_READ_BY_GROUP_TYPE_RSP) {
                        break;
                    }
                    List<BridgeCoreCodecs.AttPrimaryService> services =
                            BridgeCoreCodecs.parseAttReadPrimaryServicesResponse(rsp);
                    int maxEnd = start;
                    for (BridgeCoreCodecs.AttPrimaryService svc : services) {
                        if (svc.extensiblePairService()) {
                            return discoverExtensiblePairControlHandleScoped(
                                    new BridgeCoreCodecs.AttHandleRange(svc.startHandle(), svc.endHandle()),
                                    deadline);
                        }
                        if (svc.endHandle() > maxEnd) {
                            maxEnd = svc.endHandle();
                        }
                    }
                    if (services.isEmpty() || maxEnd >= 0xFFFF) {
                        break;
                    }
                    start = maxEnd + 1;
                } finally {
                    Arrays.fill(rsp, (byte) 0);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void writeCharacteristicScoped(int valueHandle, byte[] payload, long deadline) throws Exception {
        byte[] req = BridgeCoreCodecs.buildAttWriteRequest(valueHandle, payload);
        try {
            mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT WRITE_REQ handle=0x"
                    + Integer.toHexString(valueHandle));
        } finally {
            Arrays.fill(req, (byte) 0);
        }
        byte[] rsp = awaitExpectedResponse(deadline, "ATT Write Characteristic");
        try {
            int opcode = rsp[0] & 0xFF;
            if (opcode == BridgeCoreCodecs.ATT_OPCODE_ERROR_RSP) {
                BridgeCoreCodecs.AttErrorInfo err = BridgeCoreCodecs.parseAttErrorResponse(rsp);
                throw new HostException(String.format(
                        Locale.US,
                        "Watch rejected ATT characteristic write: handle=0x%04X err=0x%02X",
                        err.attributeHandle(),
                        err.errorCode()));
            }
            if (!BridgeCoreCodecs.isAttWriteResponse(rsp)) {
                throw new HostException("Unexpected ATT response opcode 0x"
                        + Integer.toHexString(opcode) + " to WRITE_REQ");
            }
        } finally {
            Arrays.fill(rsp, (byte) 0);
        }
    }

    private byte[] awaitExpectedResponse(long deadline, String label) throws Exception {
        while (true) {
            long remaining = deadline - BridgeClock.elapsedRealtime();
            if (remaining <= 0) {
                throw new HostException("Timed out waiting for " + label);
            }
            byte[] rsp = mux.awaitAttClientResponse(remaining, label);
            if (rsp.length == 0) {
                continue;
            }
            int opcode = rsp[0] & 0xFF;
            if (opcode == ATT_OPCODE_NOTIFICATION
                    || opcode == ATT_OPCODE_CONFIRMATION
                    || opcode == ATT_OPCODE_MULTI_NOTIFICATION) {
                logClientAsyncAttPdu("await", rsp);
                Arrays.fill(rsp, (byte) 0);
                continue;
            }
            return rsp;
        }
    }

    private void logAllPrimaryServicesBestEffort(long deadline) {
        try {
            int start = 1;
            while (start <= 0xFFFF) {
                byte[] req = BridgeCoreCodecs.buildAttReadPrimaryServicesRequest(start, 0xFFFF);
                mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT READ_BY_GROUP_TYPE SCAN " + start);
                byte[] rsp = awaitExpectedResponse(deadline, "ATT Primary Service Scan");
                try {
                    int opcode = rsp[0] & 0xFF;
                    if (opcode == BridgeCoreCodecs.ATT_OPCODE_ERROR_RSP) {
                        break;
                    }
                    if (opcode != BridgeCoreCodecs.ATT_OPCODE_READ_BY_GROUP_TYPE_RSP) {
                        break;
                    }
                    List<BridgeCoreCodecs.AttPrimaryService> services =
                            BridgeCoreCodecs.parseAttReadPrimaryServicesResponse(rsp);
                    int maxEnd = start;
                    for (BridgeCoreCodecs.AttPrimaryService svc : services) {
                        mux.transport().log(String.format(
                                Locale.US,
                                "GATT PRIMARY SVC: 0x%04X..0x%04X uuid=%s",
                                svc.startHandle(),
                                svc.endHandle(),
                                formatUuidHex(svc.uuidBytes())));
                        if (svc.endHandle() > maxEnd) {
                            maxEnd = svc.endHandle();
                        }
                    }
                    if (services.isEmpty() || maxEnd >= 0xFFFF) {
                        break;
                    }
                    start = maxEnd + 1;
                } finally {
                    Arrays.fill(rsp, (byte) 0);
                }
            }
        } catch (Exception ignored) {
            // Diagnostic service listing is best-effort.
        }
    }

    private static final byte[] PUSH_TRIGGER = {'p', 'u', 's', 'h'};

    private void writeBestEffort(int handle, byte[] value, long deadline, String label) {
        String result;
        try {
            writeCharacteristicScoped(handle, value, deadline);
            result = "OK";
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            int i = m.indexOf("err=");
            result = i >= 0 ? m.substring(i) : "FAIL";
        }
        mux.transport().log(String.format(Locale.US, "GATT %s write handle=0x%04X -> %s", label, handle, result));
    }

    /** Public hook: re-send the iPhone-style "push" trigger (used right before SMP passkey rounds). */
    public void writePushTrigger(long timeoutMs) {
        try (AutoCloseable scope = mux.transport().openAttClientScope()) {
            long deadline = BridgeClock.elapsedRealtime() + Math.max(500L, timeoutMs);
            writeBestEffort(mux.extensiblePairPushHandle(), PUSH_TRIGGER, deadline, "push#2");
        } catch (Exception ignored) {
        }
    }

    private static boolean isPushTriggerCharacteristic(byte[] leUuid) {
        return leUuid != null
                && leUuid.length == 16
                && (leUuid[15] & 0xFF) == 0x1F
                && (leUuid[14] & 0xFF) == 0x96
                && (leUuid[13] & 0xFF) == 0x36
                && (leUuid[12] & 0xFF) == 0xE6;
    }

    private void drainNotificationsBestEffort(long waitMs, boolean stopOnSmpSignal) {
        long deadline = BridgeClock.elapsedRealtime() + waitMs;
        while (BridgeClock.elapsedRealtime() < deadline) {
            if (stopOnSmpSignal && mux.hasDeferredSmpPdu()) {
                mux.transport().log("GATT post-NANO settle ended early: Watch signaled SMP readiness.");
                break;
            }
            long rem = deadline - BridgeClock.elapsedRealtime();
            if (rem <= 0) break;
            long slice = stopOnSmpSignal ? Math.min(rem, 50L) : rem;
            try {
                byte[] pdu = mux.pollAttClientResponse(slice, "GATT notification drain");
                if (pdu == null) {
                    if (!stopOnSmpSignal) {
                        break;
                    }
                    continue;
                }
                try {
                    logClientAsyncAttPdu("post-NANO", pdu);
                } finally {
                    Arrays.fill(pdu, (byte) 0);
                }
            } catch (Exception ignored) {
                break;
            }
        }
    }

    private void logClientAsyncAttPdu(String stage, byte[] pdu) {
        if (pdu == null || pdu.length < 3) return;
        int op = pdu[0] & 0xFF;
        int handle = (pdu[1] & 0xFF) | ((pdu[2] & 0xFF) << 8);
        mux.transport().log(String.format(
                Locale.US, "GATT ASYNC ATT [%s]: op=0x%02X handle=0x%04X len=%d",
                stage, op, handle, pdu.length - 3));
    }

    private void probeHandleReadBestEffort(int handle, String label, long deadline) {
        try {
            byte[] req = new byte[]{0x0A, (byte) (handle & 0xFF), (byte) ((handle >>> 8) & 0xFF)};
            mux.sendL2cap(BridgeCoreCodecs.ATT_FIXED_CID, req, "ATT READ_REQ " + label);
            byte[] rsp = awaitExpectedResponse(deadline, "ATT Read " + label);
            try {
                int op = rsp[0] & 0xFF;
                if (op == BridgeCoreCodecs.ATT_OPCODE_ERROR_RSP) {
                    BridgeCoreCodecs.AttErrorInfo err = BridgeCoreCodecs.parseAttErrorResponse(rsp);
                    mux.transport().log(String.format(
                            Locale.US, "GATT READ %s -> ERROR 0x%02X", label, err.errorCode()));
                } else if (op == 0x0B) { // ATT_READ_RSP
                    int len = rsp.length - 1;
                    mux.transport().log(String.format(
                            Locale.US, "GATT READ %s -> len=%d; value logged=false.", label, len));
                } else {
                    mux.transport().log("GATT READ " + label + " -> op=0x" + Integer.toHexString(op));
                }
            } finally {
                Arrays.fill(rsp, (byte) 0);
            }
        } catch (Exception e) {
            mux.transport().log("GATT READ " + label + " -> exc=" + e.getMessage());
        }
    }

    private static String formatUuidHex(byte[] leUuid) {
        if (leUuid == null) return "null";
        if (leUuid.length == 2) {
            return String.format(Locale.US, "0x%02X%02X", leUuid[1] & 0xFF, leUuid[0] & 0xFF);
        }
        if (leUuid.length == 16) {
            StringBuilder sb = new StringBuilder(36);
            for (int i = 15; i >= 0; i--) {
                sb.append(String.format(Locale.US, "%02X", leUuid[i] & 0xFF));
                if (i == 12 || i == 10 || i == 8 || i == 6) sb.append('-');
            }
            return sb.toString();
        }
        return BridgeCoreCodecs.toHex(leUuid);
    }
}
