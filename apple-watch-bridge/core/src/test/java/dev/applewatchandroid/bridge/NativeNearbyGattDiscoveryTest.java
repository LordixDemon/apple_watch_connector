package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.util.HexFormat;
import org.junit.Test;

public class NativeNearbyGattDiscoveryTest {
    private byte[] bytes(String hex) { return HexFormat.of().parseHex(hex); }
    private NativeNearbyGattDiscovery probe() { return new NativeNearbyGattDiscovery(true, 10000); }
    private void service(NativeNearbyGattDiscovery probe) {
        probe.start();
        assertArrayEquals(bytes("08210030000328"), probe.accept(4, bytes("0720003000"), 1).request());
    }
    @Test public void discoversNativeServiceAndCharacteristicWithoutAWriteOrSubscription() {
        try (var probe = probe()) {
            assertArrayEquals(bytes("060100ffff0028ae045ddc43d3909342456749e080a49f"), probe.start());
            assertThrows(IllegalStateException.class, probe::start);
            assertArrayEquals(bytes("08210030000328"), probe.accept(4, bytes("0720003000"), 1).request());
            assertNull(probe.accept(4, bytes("09152100182200cce349c57ba77a91cd43995bb1ad0baf"), 2).request());
            assertEquals("NATIVE_NEARBY_GATT_FOUND", probe.status());
        }
    }
    @Test public void leavesPeerServerTransactionsAndUnrelatedResponsesUntouched() {
        try (var probe = probe()) {
            probe.start();
            for (String packet : new String[]{"020001", "080100ffff0028", "1209000200", "1d010000", "0907", "010800000a"})
                assertNull(probe.accept(4, bytes(packet), 1));
            assertNull(probe.accept(0x40, bytes("0720003000"), 1));
            assertEquals("WAITING_FOR_SERVICE", probe.status());
        }
        assertThrows(IllegalArgumentException.class, () -> new NativeNearbyGattDiscovery(false, 10000));
    }
    @Test public void paginatesDeclarationsAndStopsOnNativeAbsenceOrError() {
        try (var probe = probe()) {
            service(probe);
            assertArrayEquals(bytes("08220030000328"), probe.accept(4, bytes("09072100022200002a"), 2).request());
            assertNull(probe.accept(4, bytes("010822000a"), 3).request());
            assertEquals("NATIVE_NEARBY_GATT_ABSENT", probe.status());
        }
        try (var probe = probe()) {
            probe.start(); probe.accept(4, bytes("0106010005"), 1);
            assertEquals("NATIVE_NEARBY_GATT_ERROR_5", probe.status());
        }
    }
    @Test public void rejectsMalformedHandlesWidthsPropertiesAndMultipleServices() {
        for (String packet : new String[]{"0720002000", "0700003000", "072000300031004000", "07"})
            try (var probe = probe()) {
                probe.start(); probe.accept(4, bytes(packet), 1);
                assertEquals("NATIVE_NEARBY_GATT_REJECTED", probe.status());
            }
        for (String packet : new String[]{"0915", "09072100022100002a", "09072000022200002a",
                "09152100102200cce349c57ba77a91cd43995bb1ad0baf"})
            try (var probe = probe()) {
                service(probe); probe.accept(4, bytes(packet), 2);
                assertEquals("NATIVE_NEARBY_GATT_REJECTED", probe.status());
            }
    }
    @Test public void deadlineAndDisconnectPreventLateDiscoveryFromContinuing() {
        try (var probe = probe()) {
            probe.start(); assertNull(probe.accept(4, bytes("0720003000"), 10000).request());
            assertEquals("NATIVE_NEARBY_GATT_TIMEOUT", probe.status());
            assertNull(probe.accept(4, bytes("0720003000"), 10001));
        }
        var probe = probe(); probe.start(); probe.poll(10000);
        assertEquals("NATIVE_NEARBY_GATT_TIMEOUT", probe.status());
        probe.close(); assertNull(probe.accept(4, bytes("0720003000"), 1));
    }
}
