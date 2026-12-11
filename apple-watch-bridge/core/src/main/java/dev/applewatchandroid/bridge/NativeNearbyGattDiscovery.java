package dev.applewatchandroid.bridge;

import java.util.Arrays;

/** Read-only WPNearby discovery on the existing encrypted link. Never subscribes or writes. */
final class NativeNearbyGattDiscovery implements AutoCloseable {
    // Watch 21S71 WPNearby.populateClientGATT: / connectedDevice:withError:shouldDiscover:.
    private static final byte[] SERVICE = parseHex("ae045ddc43d3909342456749e080a49f");
    private static final byte[] CHARACTERISTIC = parseHex("cce349c57ba77a91cd43995bb1ad0baf");
    private final long deadline;
    private String status = "NEW";
    private int start, end, expectedRequest, pages, valueHandle;

    NativeNearbyGattDiscovery(boolean encrypted, long deadline) {
        if (!encrypted || deadline < 0) throw new IllegalArgumentException();
        this.deadline = deadline;
    }

    byte[] start() {
        if (!"NEW".equals(status)) throw new IllegalStateException();
        byte[] request = new byte[23];
        request[0] = 6; request[1] = 1; request[3] = request[4] = (byte)255;
        request[5] = 0; request[6] = 0x28;
        System.arraycopy(SERVICE, 0, request, 7, 16);
        expectedRequest = 6; status = "WAITING_FOR_SERVICE";
        return request;
    }

    /** Null leaves server requests, notifications and unrelated client responses with their owner. */
    Result accept(int cid, byte[] pdu, long now) {
        if (cid != BluetoothLinkMaintenance.ATT_CID || pdu == null || pdu.length == 0
                || !status.startsWith("WAITING_")) return null;
        int opcode = pdu[0] & 255;
        if (opcode != expectedRequest + 1 && !(opcode == 1 && pdu.length >= 2
                && (pdu[1] & 255) == expectedRequest)) return null;
        if (now >= deadline) { status = "NATIVE_NEARBY_GATT_TIMEOUT"; return new Result(null); }
        try {
            if (opcode == 1) {
                if (pdu.length != 5) throw new IllegalArgumentException();
                status = (pdu[4] & 255) == 10 ? "NATIVE_NEARBY_GATT_ABSENT"
                        : "NATIVE_NEARBY_GATT_ERROR_" + (pdu[4] & 255);
                return new Result(null);
            }
            if (expectedRequest == 6) {
                // This UUID names one service. Multiple or invalid ranges are not usable.
                if (pdu.length != 5) throw new IllegalArgumentException();
                start = u16(pdu, 1); end = u16(pdu, 3);
                if (start == 0 || end <= start) throw new IllegalArgumentException();
                start++; expectedRequest = 8; status = "WAITING_FOR_CHARACTERISTIC";
                return new Result(characteristics());
            }
            if (pdu.length < 2 || ++pages > 32) throw new IllegalArgumentException();
            int size = pdu[1] & 255;
            if ((size != 7 && size != 21) || pdu.length <= 2 || (pdu.length - 2) % size != 0)
                throw new IllegalArgumentException();
            int last = start - 1;
            boolean found = false;
            for (int i = 2; i < pdu.length; i += size) {
                int declaration = u16(pdu, i), value = u16(pdu, i + 3);
                if (declaration <= last || declaration < start || declaration > end
                        || value <= declaration || value > end) throw new IllegalArgumentException();
                last = declaration;
                if (size == 21 && Arrays.equals(CHARACTERISTIC, 0, 16, pdu, i + 5, i + 21)) {
                    if (found || ((pdu[i + 2] & 255) & 0x18) != 0x18) throw new IllegalArgumentException();
                    found = true;
                    valueHandle = value;
                }
            }
            if (found) { status = "NATIVE_NEARBY_GATT_FOUND"; return new Result(null); }
            if (last >= end) { status = "NATIVE_NEARBY_GATT_ABSENT"; return new Result(null); }
            start = last + 1;
            return new Result(characteristics());
        } catch (IllegalArgumentException rejected) {
            status = "NATIVE_NEARBY_GATT_REJECTED";
            return new Result(null);
        }
    }

    private byte[] characteristics() {
        return new byte[]{8, (byte)start, (byte)(start >>> 8), (byte)end, (byte)(end >>> 8), 3, 0x28};
    }

    void poll(long now) {
        if (now >= deadline && status.startsWith("WAITING_")) status = "NATIVE_NEARBY_GATT_TIMEOUT";
    }
    String status() { return status; }
    int valueHandle() { if (!"NATIVE_NEARBY_GATT_FOUND".equals(status)) throw new IllegalStateException(); return valueHandle; }
    int serviceEnd() { if (!"NATIVE_NEARBY_GATT_FOUND".equals(status)) throw new IllegalStateException(); return end; }
    @Override public void close() { status = "CLOSED"; }
    record Result(byte[] request) { }
    private static int u16(byte[] pdu, int offset) { return (pdu[offset] & 255) | ((pdu[offset + 1] & 255) << 8); }

    private static byte[] parseHex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
