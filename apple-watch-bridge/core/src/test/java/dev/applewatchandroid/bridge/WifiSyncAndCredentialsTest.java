package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class WifiSyncAndCredentialsTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String STATUS =
            "Wifi is enabled\nWifiInfo: SSID: \"Test café\", BSSID: 00:11:22:33:44:55, Security type: 2, Supplicant state: COMPLETED\nNetworkCapabilities: [ NOT_METERED&INTERNET&VALIDATED ]";
    private static final String SCAN =
            "  00:11:22:33:44:55 5785 -51 0.0 Test café [WPA2-PSK-CCMP-128][RSN-PSK-CCMP-128][ESS]\n";
    private static final String CONFIG = "<WifiConfigStoreData><NetworkList><Network><WifiConfiguration>"
            + "<string name=\"SSID\">&quot;Test café&quot;</string>"
            + "<string name=\"PreSharedKey\">&quot;testpass123&quot;</string>"
            + "<boolean name=\"HiddenSSID\" value=\"false\"/>"
            + "<byte-array name=\"AllowedKeyMgmt\" num=\"1\">02</byte-array>"
            + "</WifiConfiguration></Network></NetworkList></WifiConfigStoreData>";

    private static InitialWifiSyncWorker.Context context(
            boolean activation, boolean prepared, boolean ids, boolean operational) {
        return new InitialWifiSyncWorker.Context(PAIR, 7, activation, prepared, ids, operational);
    }

    private static void awaitRead(InitialWifiSyncWorker worker) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (worker.phase() == InitialWifiSyncWorker.Phase.READING && System.nanoTime() < end) {
            Thread.sleep(1);
        }
        assertNotEquals(InitialWifiSyncWorker.Phase.READING, worker.phase());
    }

    private static byte[] xml(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static Object resolve(Object value, List<?> objects) {
        if (!(value instanceof AppleBinaryPropertyList.Uid uid)) {
            return value;
        }
        Object raw = objects.get(uid.value());
        if (!(raw instanceof Map<?, ?> map)) {
            return raw;
        }
        if (map.containsKey("NS.keys")) {
            Map<String, Object> result = new LinkedHashMap<>();
            var keys = (List<?>) map.get("NS.keys");
            var values = (List<?>) map.get("NS.objects");
            for (int i = 0; i < keys.size(); i++) {
                result.put((String) resolve(keys.get(i), objects), resolve(values.get(i), objects));
            }
            return result;
        }
        return ((List<?>) map.get("NS.objects")).stream().map(child -> resolve(child, objects)).toList();
    }

    private static Map<?, ?> unpack(byte[] archive) {
        var plist = (Map<?, ?>) AppleBinaryPropertyList.decode(archive);
        assertEquals("NSKeyedArchiver", plist.get("$archiver"));
        assertEquals(100000L, plist.get("$version"));
        var objects = (List<?>) plist.get("$objects");
        for (Object object : objects) {
            if (object instanceof Map<?, ?> descriptor && descriptor.containsKey("$classname")) {
                assertTrue(List.of("NSDictionary", "NSArray").contains(descriptor.get("$classname")));
                assertEquals(List.of(descriptor.get("$classname"), "NSObject"), descriptor.get("$classes"));
            }
        }
        return (Map<?, ?>) resolve(((Map<?, ?>) plist.get("$top")).get("root"), objects);
    }

    private static void refused(String config, String status, String scan) {
        try {
            AndroidWifiNetwork.select(xml(config), status, scan);
            fail("Unsupported network accepted");
        } catch (IllegalArgumentException expected) {
            assertEquals("Current Wi-Fi network cannot be shared", expected.getMessage());
            assertNull(expected.getCause());
        }
    }

    // --- InitialWifiSyncWorker ---

    @Test
    public void waitsForActivationCorrelatedInitialSyncAndLiveIdsAndExcludesOperational() {
        AtomicInteger calls = new AtomicInteger();
        try (var worker = new InitialWifiSyncWorker(() -> {
            calls.incrementAndGet();
            return new byte[]{1};
        })) {
            assertFalse(worker.request(context(false, true, true, false), 0));
            assertFalse(worker.request(context(true, false, true, false), 0));
            assertFalse(worker.request(context(true, true, false, false), 0));
            assertFalse(worker.request(context(true, true, true, true), 0));
            assertEquals(0, calls.get());
        }
    }

    @Test
    public void transfersOneArchiveOnceWithoutRepeatingOnLaterSetupTicks() throws Exception {
        byte[] secret = {1, 2, 3};
        AtomicInteger calls = new AtomicInteger();
        try (var worker = new InitialWifiSyncWorker(() -> {
            calls.incrementAndGet();
            return secret;
        })) {
            var context = context(true, true, true, false);
            assertTrue(worker.request(context, 10));
            awaitRead(worker);
            assertSame(secret, worker.take(context, 11));
            assertNull(worker.take(context, 12));
            worker.sent();
            assertFalse(worker.request(context, 20_000));
            assertEquals(1, calls.get());
            assertEquals(InitialWifiSyncWorker.Phase.IDS_QUEUED, worker.phase());
            BridgeTestBytes.wipe(secret);
        }
    }

    @Test
    public void networkUnavailableRetriesAreBoundedAndDelayed() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (var worker = new InitialWifiSyncWorker(() -> {
            calls.incrementAndGet();
            throw new IllegalStateException();
        })) {
            var context = context(true, true, true, false);
            for (int attempt = 0; attempt < InitialWifiSyncWorker.MAX_ATTEMPTS; attempt++) {
                long now = attempt * InitialWifiSyncWorker.RETRY_MS;
                assertTrue(worker.request(context, now));
                awaitRead(worker);
                assertFalse(worker.request(context, now + 1));
            }
            assertEquals(InitialWifiSyncWorker.Phase.UNAVAILABLE, worker.phase());
            assertFalse(worker.request(context, 1_000_000));
            assertEquals(InitialWifiSyncWorker.MAX_ATTEMPTS, calls.get());
        }
    }

    @Test
    public void stalePairGenerationDisconnectedAndExpiredArchivesAreWiped() throws Exception {
        var contexts = new InitialWifiSyncWorker.Context[]{
            new InitialWifiSyncWorker.Context(UUID.randomUUID(), 7, true, true, true, false),
            new InitialWifiSyncWorker.Context(PAIR, 8, true, true, true, false),
            context(true, true, false, false),
            context(true, true, true, false)
        };
        for (int i = 0; i < contexts.length; i++) {
            byte[] secret = {7, 8};
            try (var worker = new InitialWifiSyncWorker(() -> secret)) {
                worker.request(context(true, true, true, false), 0);
                awaitRead(worker);
                assertNull(worker.take(contexts[i], i == 3 ? InitialWifiSyncWorker.ARCHIVE_TTL_MS + 1 : 1));
                assertArrayEquals(new byte[2], secret);
            }
        }
    }

    @Test
    public void closeWipesLateReaderResultEvenIfReaderIgnoresInterruption() throws Exception {
        byte[] secret = {9, 9};
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var worker = new InitialWifiSyncWorker(() -> {
            entered.countDown();
            while (release.getCount() != 0) {
                try {
                    release.await();
                } catch (InterruptedException ignored) { }
            }
            return secret;
        });
        worker.request(context(true, true, true, false), 0);
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            worker.close();
        } finally {
            release.countDown();
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!Arrays.equals(new byte[2], secret) && System.nanoTime() < end) {
            Thread.sleep(1);
        }
        assertArrayEquals(new byte[2], secret);
        assertEquals(InitialWifiSyncWorker.Phase.CLOSED, worker.phase());
    }

    // --- WifiCredentialEnvelope ---

    @Test
    public void roundTripMatchesWifiNetworkSyncArchive() {
        byte[] encoded = WifiCredentialEnvelope.encode("HomeNet-5G", "correcthorsebattery");
        assertEquals("HomeNet-5G", WifiCredentialEnvelope.extractSsid(encoded));
        byte[] actualArchive = WifiCredentialEnvelope.decodeToArchive(encoded);
        byte[] expectedArchive = WifiNetworkSyncCodec.addWpa2("HomeNet-5G", "correcthorsebattery");
        assertArrayEquals(expectedArchive, actualArchive);
    }

    @Test
    public void rejectsShortPasswordOrCorruptedMagic() {
        assertThrows(IllegalArgumentException.class, () -> WifiCredentialEnvelope.encode("HomeNet", "short"));

        byte[] encoded = WifiCredentialEnvelope.encode("HomeNet", "validpass123");
        encoded[0] ^= 0x01;
        assertThrows(IllegalArgumentException.class, () -> WifiCredentialEnvelope.decodeToArchive(encoded));
    }

    // --- WifiNetworkSync ---

    @Test
    public void nativeArchiveIsSingleV2AddWithPasswordAndRsn() {
        var root = unpack(AndroidWifiNetwork.select(xml(CONFIG), STATUS, SCAN).archive());
        assertEquals(1, root.size());
        var v2 = (Map<?, ?>) root.get("V2");
        assertEquals(1, v2.size());
        var network = (Map<?, ?>) v2.get("ADD");
        assertEquals("Test café", network.get("SSID_STR"));
        assertEquals("testpass123", network.get("WiFiNetworkPasswordString"));
        assertEquals(2L, network.get("AP_MODE"));
        assertEquals(false, network.get("IS_NETWORK_CAPTIVE"));
        // Native wifid maps true to CWFNetworkProfile's hidden state. The
        // Unicode SSID must stay intact while its broadcast status is false.
        assertEquals(false, network.get("UserDirected"));
        var rsn = (Map<?, ?>) network.get("RSN_IE");
        assertEquals(4L, rsn.get("IE_KEY_RSN_MCIPHER"));
        assertEquals(List.of(4L), rsn.get("IE_KEY_RSN_UCIPHERS"));
        assertEquals(List.of(2L), rsn.get("IE_KEY_RSN_AUTHSELS"));
        assertFalse(root.containsKey("REMOVE"));
        assertFalse(root.containsKey("KnownNetworks"));
    }

    @Test
    public void noCredentialsInCommandOrDiagnostics() {
        assertEquals(
                "AndroidWifiNetwork[credentials withheld]",
                AndroidWifiNetwork.select(xml(CONFIG), STATUS, SCAN).toString());
        assertTrue(OperationalCommandPolicy.isAllowed(WifiNetworkSyncCodec.COMMAND));
        assertFalse(OperationalCommandPolicy.isAllowed(WifiNetworkSyncCodec.COMMAND + ":testpass123"));
        assertFalse(OperationalCommandPolicy.isAllowed(WifiNetworkSyncCodec.COMMAND + "\nFINISH_SETUP"));
        assertEquals(
                IdsUtunConnectionName.PROTECTION_CLASS_C,
                IdsApplicationRoute.forTopic(WifiNetworkSyncCodec.TOPIC).idsProtectionClass);
    }

    @Test
    public void disconnectedRefused() {
        refused(CONFIG, STATUS.replace("COMPLETED", "DISCONNECTED"), SCAN);
    }

    @Test
    public void captiveOrUnvalidatedRefused() {
        refused(CONFIG, STATUS.replace("&VALIDATED", ""), SCAN);
    }

    @Test
    public void enterpriseRefused() {
        refused(CONFIG.replace(">02<", ">04<"), STATUS, SCAN);
    }

    @Test
    public void saeRefused() {
        refused(CONFIG, STATUS.replace("Security type: 2,", "Security type: 4,"), SCAN);
    }

    @Test
    public void missingActualScanRefused() {
        refused(CONFIG, STATUS, SCAN.replace("00:11:22:33:44:55", "00:11:22:33:44:66"));
    }

    @Test
    public void mixedCipherRefused() {
        refused(CONFIG, STATUS, SCAN.replace("CCMP-128", "CCMP-128+TKIP"));
    }

    @Test
    public void hiddenRefused() {
        refused(CONFIG.replace("value=\"false\"", "value=\"true\""), STATUS, SCAN);
    }

    @Test
    public void unknownSsidRefused() {
        refused(CONFIG.replace("Test café", "Different"), STATUS, SCAN);
    }

    @Test
    public void duplicateNetworkRefused() {
        String record = CONFIG.substring(CONFIG.indexOf("<Network>"), CONFIG.indexOf("</Network>") + 10);
        refused(CONFIG.replace("</NetworkList>", record + "</NetworkList>"), STATUS, SCAN);
    }

    @Test
    public void duplicateSecretRefused() {
        refused(
                CONFIG.replace("</WifiConfiguration>", "<string name=\"PreSharedKey\">secret</string></WifiConfiguration>"),
                STATUS,
                SCAN);
    }

    @Test
    public void externalEntityRefusedWithoutLogging() {
        refused(
                "<!DOCTYPE WifiConfigStoreData [<!ENTITY secret SYSTEM 'file:///etc/passwd'>]>" + CONFIG,
                STATUS,
                SCAN);
    }

    @Test
    public void malformedXmlRefused() {
        refused(CONFIG.substring(0, 30), STATUS, SCAN);
    }

    @Test
    public void wideConfigRefused() {
        try {
            AndroidWifiNetwork.select(new byte[AndroidWifiNetwork.MAX_CONFIG + 1], STATUS, SCAN);
            fail();
        } catch (IllegalArgumentException expected) {
            assertFalse(expected.getMessage().contains("Test"));
        }
    }

    @Test
    public void invalidCredentialsRefusedByCodec() {
        for (String password : List.of("short", "x".repeat(64), "password\n", "пароль123")) {
            assertThrows(IllegalArgumentException.class, () -> WifiNetworkSyncCodec.addWpa2("test", password));
        }
        assertThrows(IllegalArgumentException.class, () -> WifiNetworkSyncCodec.addWpa2("é".repeat(17), "testpass123"));
    }
}
