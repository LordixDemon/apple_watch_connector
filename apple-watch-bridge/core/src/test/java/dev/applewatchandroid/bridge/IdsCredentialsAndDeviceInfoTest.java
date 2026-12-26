package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

public final class IdsCredentialsAndDeviceInfoTest {

    // --- IdsCredentialsDiagnosticsTest ---

    @Test
        public void nestedAccountSyncReportsOnlyKnownSelectorAndShape() {
            byte[] payload = AppleBinaryPropertyList.encode(java.util.Map.of("command", 15L,
                    "sync-payload", java.util.Map.of("command", 5L, "secret@example.invalid", "private-value",
                            "sps-phone-numbers", java.util.List.of("+12025550123"), "sps-device-udid", IdsCredentialsAndDeviceInfoTest.UDID)));
            String description = IdsCredentialsDiagnostics.describe(payload);
            assertTrue(description.contains("command=command(15)"));
            assertTrue(description.contains("sync-payload=dictionary(4)"));
            assertTrue(description.contains("sync-payload.command=command(5)"));
            assertFalse(description.contains("secret"));
            assertFalse(description.contains("private-value"));
            assertTrue(description.contains("sps-phone-numbers=array(1)"));
            assertTrue(description.contains("sps-device-udid=string("));
            assertFalse(description.contains("1202555"));
            assertFalse(description.contains(IdsCredentialsAndDeviceInfoTest.UDID));
        }

    @Test
        public void serviceDiscoveryShowsOnlyBoundedAppleTopics() {
            String description = IdsCredentialsDiagnostics.describe(AppleBinaryPropertyList.encode(
                    java.util.Map.of("command",17L,"serviceTypes",java.util.List.of("com.apple.private.alloy.bluetoothregistry", "person@example.invalid"))));
            assertTrue(description.contains("com.apple.private.alloy.bluetoothregistry"));
            assertTrue(description.contains("redacted-service"));
            assertFalse(description.contains("person@"));
        }

    @Test
        public void remoteAccountInventoryDoesNotExposeAccountContents() {
            String description = IdsCredentialsDiagnostics.describe(AppleBinaryPropertyList.encode(
                    java.util.Map.of("command",18L,"accountMap",java.util.Map.of(
                            "com.apple.private.alloy.bluetoothregistry",java.util.List.of(java.util.Map.of("secret", "private@example.invalid"))))));
            assertTrue(description.contains("bluetoothregistry=array(1)"));
            assertFalse(description.contains("secret"));
            assertFalse(description.contains("private@"));
        }

    @Test
        public void describesTypesWithoutCredentialOrIdentifierValues() throws Exception {
            byte[] payload;
            try (java.io.InputStream source = getClass().getResourceAsStream(
                    "/ids/credentials-diagnostics.bplist")) {
                assertNotNull(source);
                payload = source.readAllBytes();
            }
            String description = IdsCredentialsDiagnostics.describe(payload);
            assertTrue(description.contains("type=command(3)"));
            assertTrue(description.contains("token=bytes(4)"));
            assertTrue(description.contains("nested=dictionary(1)"));
            assertFalse(description.contains("private@example.invalid"));
            assertFalse(description.contains("+380123456789"));
            assertFalse(description.contains("sensitive-user-key"));
            assertFalse(description.contains("secret"));
        }

    @Test
        public void unknownAndMalformedPayloadsAreBoundedAndDoNotThrow() {
            assertEquals("non-bplist bytes=3", IdsCredentialsDiagnostics.describe(new byte[3]));
            assertEquals("invalid-bplist bytes=8", IdsCredentialsDiagnostics.describe(
                    "bplist00".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
            assertEquals("oversized bytes=65537", IdsCredentialsDiagnostics.describe(new byte[65537]));
        }

    // --- IdsCredentialsDiagnosticsDeviceInfoTest ---

    @Test
        public void logsWatchDescriptorValues() {
            Map<String, Object> privateData = new LinkedHashMap<>();
            privateData.put("v", "1");
            privateData.put("pn", "Watch7,5");
            privateData.put("pv", "26.2");
            privateData.put("pb", "23S303");
            privateData.put("u", "F0E1D2C3-B4A5-4678-90AB-CDEF01234567");

            Map<String, Object> message = new LinkedHashMap<>();
            message.put("command", 12L);
            message.put("device-name", "Watch");
            message.put("hardware-version", "Watch7,5");
            message.put("identifier", "F0E1D2C3-B4A5-4678-90AB-CDEF01234567");
            message.put("unique-id", "00112233-4455-6677-8899-AABBCCDDEEFF");
            message.put("success", Boolean.TRUE);
            message.put("encryption-key", new byte[249]);
            message.put("private-device-data", privateData);

            byte[] payload = AppleBinaryPropertyList.encode(message);
            String description = IdsCredentialsDiagnostics.describeDeviceInfoValues(payload);
            assertTrue(description, description.startsWith("DEVICE INFO VALUES:"));
            assertTrue(description, description.contains("\"Watch7,5\""));
            assertTrue(description, description.contains("\"26.2\""));
            assertTrue(description, description.contains("\"23S303\""));
            assertTrue(description, description.contains("F0E1D2C3-B4A5-4678-90AB-CDEF01234567"));
            assertTrue(description, description.contains("success=true"));
        }

    @Test
        public void expandsNestedBplistPrivateData() {
            Map<String, String> privateData = new LinkedHashMap<>();
            privateData.put("pn", "Watch7,5");
            privateData.put("pb", "23S303");
            byte[] packed = AppleBinaryPropertyList.encode(privateData);

            Map<String, Object> message = new LinkedHashMap<>();
            message.put("command", 12L);
            message.put("private-device-data", packed);

            String description = IdsCredentialsDiagnostics.describeDeviceInfoValues(
                    AppleBinaryPropertyList.encode(message));
            assertTrue(description, description.contains("\"23S303\""));
            assertTrue(description, description.contains("\"Watch7,5\""));
        }

    @Test
        public void ignoresOtherCommands() {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("command", 11L);
            message.put("unique-id", "00112233-4455-6677-8899-AABBCCDDEEFF");
            assertNull(IdsCredentialsDiagnostics.describeDeviceInfoValues(
                    AppleBinaryPropertyList.encode(message)));
        }

    @Test
        public void rejectsNonBplist() {
            assertNull(IdsCredentialsDiagnostics.describeDeviceInfoValues(new byte[]{1, 2, 3}));
            assertNull(IdsCredentialsDiagnostics.describeDeviceInfoValues(null));
        }

    // --- IdsDeviceIdentifierTest ---

    private static final String CURRENT = "aabbccdd-1122-4333-8444-556677889900";

    private static final String OTHER = "00112233-4455-4666-8777-8899aabbccdd";

    @Test
        public void adoptsExistingPairingOnceAndDoesNotRotateForSubsequentPairingRuns() {
            String adopted = IdsDeviceIdentifier.choose(null, CURRENT.toUpperCase(java.util.Locale.ROOT));
            assertEquals(CURRENT, adopted);
            String persisted = IdsDeviceIdentifier.decode(IdsDeviceIdentifier.encode(adopted));
            assertEquals(CURRENT, IdsDeviceIdentifier.choose(persisted, OTHER));
            assertEquals(CURRENT, IdsDeviceIdentifier.choose(persisted, null));
            assertEquals(CURRENT.toUpperCase(java.util.Locale.ROOT), IosCompanionProfile26_6.wireIdsDeviceIdentifier(persisted));
        }

    @Test
        public void corruptIdentityIsRejectedWithoutSilentlyReplacingAnExistingDevice() {
            assertThrows(IllegalArgumentException.class, () -> IdsDeviceIdentifier.choose("broken", CURRENT));
            assertThrows(IllegalArgumentException.class, () -> IdsDeviceIdentifier.decode(CURRENT.getBytes(StandardCharsets.US_ASCII)));
            assertThrows(IllegalArgumentException.class, () -> IdsDeviceIdentifier.canonical("00000000-0000-0000-0000-000000000000"));
            assertThrows(IllegalArgumentException.class, () -> IdsDeviceIdentifier.canonical("1-2-3-4-5"));
        }

    // --- IdsDeviceInfoExchangeTest ---

    private static final String PHONE = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";

    private static final String WATCH = "11111111-2222-4333-8444-555555555555";

    private static final String D = "idstest/localdelivery/UTunDelivery-Default-Urgent-D";

    private static final String C = "idstest/localdelivery/UTunDelivery-Default-Urgent-C";

    private static byte[] phoneKeys;

    private static byte[] watchKeys;

    @BeforeClass public static void keys() {
            try (IdsMessageProtectionIdentity phone = IdsMessageProtectionIdentity.generate(new SecureRandom());
                 IdsMessageProtectionIdentity watch = IdsMessageProtectionIdentity.generate(new SecureRandom())) {
                phoneKeys = phone.publicBundle(); watchKeys = watch.publicBundle();
            }
        }

    @AfterClass public static void clean() { java.util.Arrays.fill(phoneKeys, (byte) 0); java.util.Arrays.fill(watchKeys, (byte) 0); }

    @Test
        public void mutualDeviceInfoNeedsPeerKeysAndOurOwnReplyDelivery() {
            try (IdsDeviceInfoExchange phone = new IdsDeviceInfoExchange(phoneKeys, PHONE, WATCH, false);
                 IdsDeviceInfoExchange watch = new IdsDeviceInfoExchange(watchKeys, WATCH, PHONE, false)) {
                byte[] phoneRequest = phone.begin();
                byte[] watchRequest = watch.begin();
                assertNull(phone.begin());
                byte[] phoneReply = phone.accept(watchRequest);
                byte[] watchReply = watch.accept(phoneRequest);
                Map<?, ?> message = (Map<?, ?>) AppleBinaryPropertyList.decode(phoneReply);
                assertEquals(12L, message.get("command"));
                assertEquals(((Map<?, ?>) AppleBinaryPropertyList.decode(watchRequest)).get("unique-id"), message.get("unique-id"));
                assertEquals(Boolean.TRUE, message.get("success"));
                Map<String, String> expectedPrivateData = new LinkedHashMap<>();
                expectedPrivateData.put("v", "1");
                expectedPrivateData.put("pn", "iPhone OS");
                expectedPrivateData.put("pv", "26.6");
                expectedPrivateData.put("pb", "23G71");
                expectedPrivateData.put("ap", "1");
                expectedPrivateData.put("h", "1");
                expectedPrivateData.put("t", "1");
                expectedPrivateData.put("s", "1");
                expectedPrivateData.put("m", "1");
                expectedPrivateData.put("p", "1");
                expectedPrivateData.put("c", "1");
                expectedPrivateData.put("ec", "8");
                expectedPrivateData.put("u", PHONE.toUpperCase(java.util.Locale.ROOT));
                assertEquals(expectedPrivateData,
                        message.get("private-device-data"));
                assertEquals(PHONE.toUpperCase(java.util.Locale.ROOT), message.get("identifier"));
                phone.onResponseQueued(7); watch.onResponseQueued(9);
                phone.accept(watchReply); watch.accept(phoneReply);
                assertFalse(phone.ready());
                // Sender verification is available before delivery of our own response.
                assertTrue(phone.hasVerifiedPeerIdentity());
                assertEquals(WATCH.toUpperCase(java.util.Locale.ROOT),phone.verifiedPeerIdentifier());
                Map<String,byte[]> received=IdsMessageProtectionIdentity.parsePublicBundle(watchKeys);
                try { assertArrayEquals(received.get("A"),phone.peerClassAPublicKey()); }
                finally { IdsMessageProtectionIdentity.wipeValues(received); }
                assertFalse(phone.onAcknowledgement(C, 7));
                assertFalse(phone.onAcknowledgement(D, 8));
                assertTrue(phone.onAcknowledgement(D, 7));
                assertTrue(phone.ready());
                assertTrue(watch.onAcknowledgement(D, 9));
                assertTrue(watch.ready());
            }
        }

    @Test
        public void reconnectStillRequiresFreshPeerInfoAndRejectsWrongIdentity() {
            try (IdsDeviceInfoExchange phone = new IdsDeviceInfoExchange(phoneKeys, PHONE, WATCH, true);
                 IdsDeviceInfoExchange watch = new IdsDeviceInfoExchange(watchKeys, WATCH, PHONE, false)) {
                assertFalse(phone.ready());
                assertFalse(phone.hasVerifiedPeerIdentity());
                assertThrows(IllegalStateException.class,phone::peerClassAPublicKey);
                byte[] request = phone.begin();
                Map<?, ?> decoded = (Map<?, ?>) AppleBinaryPropertyList.decode(watch.accept(request));
                Map<String, Object> changed = new LinkedHashMap<>();
                decoded.forEach((k, v) -> changed.put((String) k, v));
                changed.put("unique-id", "66666666-7777-4888-8999-aaaaaaaaaaaa");
                phone.accept(AppleBinaryPropertyList.encode(changed));
                assertFalse(phone.ready());
                changed.put("unique-id", decoded.get("unique-id"));
                changed.put("identifier", "66666666-7777-4888-8999-aaaaaaaaaaaa");
                assertThrows(IllegalArgumentException.class, () -> phone.accept(AppleBinaryPropertyList.encode(changed)));
                assertFalse(phone.ready());
                phone.accept(watch.accept(request));
                assertTrue(phone.ready());
            }
        }

    @Test
        public void deviceInfoRetryClockHandlesIntervalCapNegativeTimeNonMonotonicAndClose() {
            byte[] first = null;
            byte[] retry1 = null;
            byte[] retry2 = null;
            byte[] retry3 = null;
            byte[] watchReply = null;
            try (IdsDeviceInfoExchange phone = new IdsDeviceInfoExchange(phoneKeys, PHONE, WATCH, false);
                 IdsDeviceInfoExchange watch = new IdsDeviceInfoExchange(watchKeys, WATCH, PHONE, false)) {
                first = phone.begin();
                assertNotNull(first);
                assertNull(phone.begin());
                String requestId = (String) ((Map<?, ?>) AppleBinaryPropertyList.decode(first)).get("unique-id");

                // Zero-arg begin() does not arm clock; first nextRetryRequest(t0) arms without emitting.
                assertNull(phone.nextRetryRequest(10_000L));
                assertNull(phone.nextRetryRequest(21_999L));
                assertEquals(0, phone.retryCount());

                // Non-monotonic timestamp returns null and does not advance retryCount.
                assertNull(phone.nextRetryRequest(5_000L));
                assertEquals(0, phone.retryCount());

                // First retry at >= 12_000ms reuses exact unique-id and command=11.
                retry1 = phone.nextRetryRequest(22_000L);
                assertNotNull(retry1);
                Map<?, ?> d1 = (Map<?, ?>) AppleBinaryPropertyList.decode(retry1);
                assertEquals(11L, d1.get("command"));
                assertEquals(requestId, d1.get("unique-id"));
                assertEquals(1, phone.retryCount());

                // localInfoDelivered is preserved across retries.
                phone.onResponseQueued(42L);
                assertTrue(phone.onAcknowledgement(D, 42L));
                assertTrue(phone.summary().contains("localInfoDelivered=true"));

                assertNull(phone.nextRetryRequest(33_999L));
                retry2 = phone.nextRetryRequest(34_000L);
                assertNotNull(retry2);
                assertEquals(requestId, ((Map<?, ?>) AppleBinaryPropertyList.decode(retry2)).get("unique-id"));
                assertTrue(phone.summary().contains("localInfoDelivered=true"));

                retry3 = phone.nextRetryRequest(46_000L);
                assertNotNull(retry3);
                assertEquals(requestId, ((Map<?, ?>) AppleBinaryPropertyList.decode(retry3)).get("unique-id"));
                assertEquals(IdsDeviceInfoExchange.MAX_RETRIES, phone.retryCount());
                assertTrue(phone.summary().contains("localInfoDelivered=true"));

                // MAX_RETRIES = 3 cap stops further retries.
                assertNull(phone.nextRetryRequest(100_000L));
                assertEquals(IdsDeviceInfoExchange.MAX_RETRIES, phone.retryCount());
            } finally {
                java.util.Arrays.fill(first == null ? new byte[0] : first, (byte) 0);
                java.util.Arrays.fill(retry1 == null ? new byte[0] : retry1, (byte) 0);
                java.util.Arrays.fill(retry2 == null ? new byte[0] : retry2, (byte) 0);
                java.util.Arrays.fill(retry3 == null ? new byte[0] : retry3, (byte) 0);
            }

            // begin(nowMs) with negative desktop timestamps, duplicate begin(nowMs2), peerInfoReceived, and close().
            byte[] negFirst = null;
            byte[] negRetry = null;
            byte[] negReply = null;
            IdsDeviceInfoExchange negPhone = new IdsDeviceInfoExchange(phoneKeys, PHONE, WATCH, false);
            try (IdsDeviceInfoExchange watch = new IdsDeviceInfoExchange(watchKeys, WATCH, PHONE, false)) {
                negFirst = negPhone.begin(-50_000L);
                assertNotNull(negFirst);
                String negId = (String) ((Map<?, ?>) AppleBinaryPropertyList.decode(negFirst)).get("unique-id");

                // Duplicate begin(nowMs2) returns null without resetting the clock.
                assertNull(negPhone.begin(-40_000L));
                assertNull(negPhone.nextRetryRequest(-38_001L));
                assertNull(negPhone.nextRetryRequest(-60_000L)); // non-monotonic
                negRetry = negPhone.nextRetryRequest(-38_000L);
                assertNotNull(negRetry);
                assertEquals(11L, ((Map<?, ?>) AppleBinaryPropertyList.decode(negRetry)).get("command"));
                assertEquals(negId, ((Map<?, ?>) AppleBinaryPropertyList.decode(negRetry)).get("unique-id"));

                // peerInfoReceived stops further retries.
                negReply = watch.accept(negFirst);
                negPhone.accept(negReply);
                assertNull(negPhone.nextRetryRequest(-10_000L));
            } finally {
                negPhone.close();
                if (negFirst != null) java.util.Arrays.fill(negFirst, (byte) 0);
                if (negRetry != null) java.util.Arrays.fill(negRetry, (byte) 0);
                if (negReply != null) java.util.Arrays.fill(negReply, (byte) 0);
                if (watchReply != null) java.util.Arrays.fill(watchReply, (byte) 0);
            }
            assertThrows(IllegalStateException.class, () -> negPhone.begin(0L));
            assertThrows(IllegalStateException.class, () -> negPhone.nextRetryRequest(0L));
        }

    @Test
        public void observedPeerIdentifierRequiresExplicitOptInAndRejectsZeroOrReflectedUuid() {
            byte[] reqDefault = null;
            byte[] replyDefault = null;
            byte[] reqLegacy = null;
            byte[] replyLegacy = null;
            byte[] badZero = null;
            byte[] badReflected = null;
            byte[] lowercaseReply = null;
            byte[] peerKeyA = null;
            try (IdsDeviceInfoExchange defaultPhone = new IdsDeviceInfoExchange(phoneKeys, PHONE, null, false);
                 IdsDeviceInfoExchange watch = new IdsDeviceInfoExchange(watchKeys, WATCH, PHONE, false)) {
                reqDefault = defaultPhone.begin();
                replyDefault = watch.accept(reqDefault);
                // Default 4-arg constructor with expectedPeerIdentifier == null stays strictly fail-closed (S4).
                defaultPhone.accept(replyDefault);
                assertFalse(defaultPhone.hasVerifiedPeerIdentity());
                assertThrows(IllegalStateException.class, defaultPhone::verifiedPeerIdentifier);
                assertThrows(IllegalStateException.class, defaultPhone::peerClassAPublicKey);

                // Even without opt-in, zero UUID and reflected localIdentifier are unconditionally rejected.
                Map<?, ?> decodedDefault = (Map<?, ?>) AppleBinaryPropertyList.decode(replyDefault);
                Map<String, Object> zeroMap = new LinkedHashMap<>();
                decodedDefault.forEach((k, v) -> zeroMap.put((String) k, v));
                zeroMap.put("identifier", "00000000-0000-0000-0000-000000000000");
                badZero = AppleBinaryPropertyList.encode(zeroMap);
                byte[] zeroBytes = badZero;
                assertThrows(IllegalArgumentException.class, () -> defaultPhone.accept(zeroBytes));

                Map<String, Object> reflectedMap = new LinkedHashMap<>();
                decodedDefault.forEach((k, v) -> reflectedMap.put((String) k, v));
                reflectedMap.put("identifier", PHONE);
                badReflected = AppleBinaryPropertyList.encode(reflectedMap);
                byte[] reflectedBytes = badReflected;
                assertThrows(IllegalArgumentException.class, () -> defaultPhone.accept(reflectedBytes));
            } finally {
                if (reqDefault != null) java.util.Arrays.fill(reqDefault, (byte) 0);
                if (replyDefault != null) java.util.Arrays.fill(replyDefault, (byte) 0);
                if (badZero != null) java.util.Arrays.fill(badZero, (byte) 0);
                if (badReflected != null) java.util.Arrays.fill(badReflected, (byte) 0);
            }

            IdsDeviceInfoExchange legacyPhone = new IdsDeviceInfoExchange(phoneKeys, PHONE, null, false, true);
            try (IdsDeviceInfoExchange watch = new IdsDeviceInfoExchange(watchKeys, WATCH, PHONE, false)) {
                assertFalse(legacyPhone.hasVerifiedPeerIdentity());
                reqLegacy = legacyPhone.begin();
                replyLegacy = watch.accept(reqLegacy);

                Map<?, ?> decoded = (Map<?, ?>) AppleBinaryPropertyList.decode(replyLegacy);
                Map<String, Object> zeroMap = new LinkedHashMap<>();
                decoded.forEach((k, v) -> zeroMap.put((String) k, v));
                zeroMap.put("identifier", "00000000-0000-0000-0000-000000000000");
                badZero = AppleBinaryPropertyList.encode(zeroMap);
                byte[] zeroBytes = badZero;
                assertThrows(IllegalArgumentException.class, () -> legacyPhone.accept(zeroBytes));
                assertFalse(legacyPhone.hasVerifiedPeerIdentity());

                Map<String, Object> reflectedMap = new LinkedHashMap<>();
                decoded.forEach((k, v) -> reflectedMap.put((String) k, v));
                reflectedMap.put("identifier", PHONE.toLowerCase(java.util.Locale.ROOT));
                badReflected = AppleBinaryPropertyList.encode(reflectedMap);
                byte[] reflectedBytes = badReflected;
                assertThrows(IllegalArgumentException.class, () -> legacyPhone.accept(reflectedBytes));
                assertFalse(legacyPhone.hasVerifiedPeerIdentity());

                // Lowercase valid peer UUID is accepted and canonicalized to uppercase.
                Map<String, Object> lowerMap = new LinkedHashMap<>();
                decoded.forEach((k, v) -> lowerMap.put((String) k, v));
                lowerMap.put("identifier", WATCH.toLowerCase(java.util.Locale.ROOT));
                lowercaseReply = AppleBinaryPropertyList.encode(lowerMap);
                legacyPhone.accept(lowercaseReply);

                assertTrue(legacyPhone.hasVerifiedPeerIdentity());
                assertEquals(WATCH.toUpperCase(java.util.Locale.ROOT), legacyPhone.verifiedPeerIdentifier());
                Map<String, byte[]> expectedWatchKeys = IdsMessageProtectionIdentity.parsePublicBundle(watchKeys);
                try {
                    peerKeyA = legacyPhone.peerClassAPublicKey();
                    assertArrayEquals(expectedWatchKeys.get("A"), peerKeyA);
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(expectedWatchKeys);
                }

                legacyPhone.close();
                assertFalse(legacyPhone.hasVerifiedPeerIdentity());
                assertThrows(IllegalStateException.class, legacyPhone::verifiedPeerIdentifier);
                assertThrows(IllegalStateException.class, legacyPhone::peerClassAPublicKey);
            } finally {
                legacyPhone.close();
                if (reqLegacy != null) java.util.Arrays.fill(reqLegacy, (byte) 0);
                if (replyLegacy != null) java.util.Arrays.fill(replyLegacy, (byte) 0);
                if (badZero != null) java.util.Arrays.fill(badZero, (byte) 0);
                if (badReflected != null) java.util.Arrays.fill(badReflected, (byte) 0);
                if (lowercaseReply != null) java.util.Arrays.fill(lowercaseReply, (byte) 0);
                if (peerKeyA != null) java.util.Arrays.fill(peerKeyA, (byte) 0);
            }
        }

    // --- IdsRemoteAccountExchangeTest ---

    private static final String REQUEST = "00112233-4455-6677-8899-aabbccddeeff";

    @Test public void spsReceiptIsPositiveOnlyAfterTheReceiverPersistsIt() throws Exception {
            byte[] request = AppleBinaryPropertyList.encode(Map.of("command",15L,"unique-id",REQUEST,
                    "sync-payload",Map.of("command",5L,"sps-device-udid",IdsCredentialsAndDeviceInfoTest.UDID,"sps-phone-numbers",List.of())));
            java.util.List<byte[]> persisted = new java.util.ArrayList<>();
            try (var reply = IdsRemoteAccountExchange.accept(request, info -> persisted.add(info.serialize()))) {
                assertEquals(1,persisted.size());
                try (var parsed = IdsSpsCompanionInfo.parse(persisted.get(0))) {
                    assertTrue(parsed.summary().contains("phoneNumberCount=0"));
                }
                assertEquals(Map.of("command",16L,"unique-id",REQUEST,"success",true), AppleBinaryPropertyList.decode(reply.payload));
                assertTrue(reply.summary.contains("receipt acknowledged"));
                assertFalse(reply.summary.contains(IdsCredentialsAndDeviceInfoTest.UDID));
            }
            assertThrows(java.io.IOException.class, () -> IdsRemoteAccountExchange.accept(request,
                    info -> { throw new java.io.IOException("simulated storage failure"); }));
            // With no receiver, accepting the same RPC still cannot claim success.
            try (var reply = IdsRemoteAccountExchange.accept(request)) {
                assertEquals(false, ((Map<?, ?>)AppleBinaryPropertyList.decode(reply.payload)).get("success"));
            }
        }

    @Test public void fourServiceFetchReceivesCorrelatedEmptyAccountArrays() {
            var services = List.of("com.apple.madrid", "com.apple.ess", "com.apple.private.alloy.fixture", "com.apple.private.alloy.test");
            byte[] request = AppleBinaryPropertyList.encode(Map.of("command", 17L,
                    "unique-id", REQUEST, "serviceTypes", services));
            byte[] returned;
            try (var reply = IdsRemoteAccountExchange.accept(request)) {
                assertEquals(18, reply.command);
                returned = reply.payload;
                var data = (Map<?, ?>) AppleBinaryPropertyList.decode(returned);
                assertEquals(18L, data.get("command"));
                assertEquals(REQUEST, data.get("unique-id"));
                assertEquals(3, data.size());
                assertFalse(data.containsKey("success"));
                var map = (Map<?, ?>) data.get("accountMap");
                assertEquals(4, map.size());
                services.forEach(service -> assertEquals(List.of(), map.get(service)));
            }
            assertArrayEquals(new byte[returned.length], returned);
            try (var duplicate = IdsRemoteAccountExchange.accept(request)) {
                assertEquals(18, duplicate.command);
            }
        }

    @Test public void accountSyncDoesNotInventSuccessfulProvisioning() {
            byte[] request = AppleBinaryPropertyList.encode(Map.of("command", 15L, "unique-id", REQUEST,
                    "sync-payload", Map.of("command", 1L, "account-info", List.of(), "service", "com.apple.madrid")));
            try (var reply = IdsRemoteAccountExchange.accept(request)) {
                var data = (Map<?, ?>) AppleBinaryPropertyList.decode(reply.payload);
                assertEquals(Map.of("command", 16L, "unique-id", REQUEST, "success", false), data);
                assertTrue(reply.summary.contains("unsupported"));
            }
        }

    @Test public void unrelatedAndMalformedRequestsDoNotGenerateFabricatedReplies() {
            for (long command : new long[]{11, 12, 16, 18, 99}) {
                assertNull(IdsRemoteAccountExchange.accept(AppleBinaryPropertyList.encode(Map.of("command", command))));
            }
            for (Object services : List.of("not-an-array", List.of(17L), List.of("invalid topic"), java.util.Collections.nCopies(65, "com.apple.madrid"))) {
                assertThrows(IllegalArgumentException.class, () -> IdsRemoteAccountExchange.accept(
                        AppleBinaryPropertyList.encode(Map.of("command", 17L, "unique-id", REQUEST, "serviceTypes", services))));
            }
            assertThrows(IllegalArgumentException.class, () -> IdsRemoteAccountExchange.accept(
                    AppleBinaryPropertyList.encode(Map.of("command", 17L, "unique-id", "1-2-3-4-5", "serviceTypes", List.of()))));
            assertThrows(IllegalArgumentException.class, () -> IdsRemoteAccountExchange.accept(new byte[32769]));
            assertThrows(IllegalArgumentException.class, () -> IdsRemoteAccountExchange.accept(
                    AppleBinaryPropertyList.encode(Map.of("command", 15L, "unique-id", REQUEST))));
        }

    // --- IdsSpsCompanionInfoTest ---

    static final String UDID = "00008020-0011223344556677";

    @Test public void independentPlistFixtureIsCanonicalAndDoesNotLogValues() throws Exception {
            byte[] fixture;
            try (var source = getClass().getResourceAsStream("/ids/sps-independent.bplist")) {
                assertNotNull(source); fixture = source.readAllBytes();
            }
            try (var info = IdsSpsCompanionInfo.parse(fixture)) {
                var data = (Map<?, ?>) AppleBinaryPropertyList.decode(info.serialize());
                assertEquals(UDID, data.get("sps-device-udid"));
                assertEquals(List.of("+12025550123", "tel:+12025550124"), data.get("sps-phone-numbers"));
                assertTrue(info.summary().contains("phoneNumberCount=2"));
                assertFalse(info.summary().contains(UDID));
                assertFalse(info.summary().contains("1202555"));
            }
        }

    @Test public void unorderedDuplicatesAndUnrelatedFieldsDoNotChangeStoredMetadata() {
            var first = Map.of("command",5L,"sps-device-udid",UDID,"sps-phone-numbers",List.of("+12025550123", "+12025550124"));
            var second = Map.of("command",5L,"sps-device-udid",UDID,"sps-phone-numbers",List.of("+12025550124", "+12025550123", "+12025550123"), "unused-token", new byte[]{1,2,3});
            try (var a = IdsSpsCompanionInfo.fromMessage(first); var b = IdsSpsCompanionInfo.fromMessage(second)) {
                assertArrayEquals(a.serialize(), b.serialize());
                assertEquals(3, ((Map<?, ?>)AppleBinaryPropertyList.decode(b.serialize())).size());
            }
        }

    @Test public void emptyPhoneListIsValidButMalformedMetadataIsRejected() {
            try (var empty = IdsSpsCompanionInfo.fromMessage(Map.of("command",5L,"sps-device-udid",UDID,"sps-phone-numbers",List.of()))) {
                assertTrue(empty.summary().contains("phoneNumberCount=0"));
            }
            for (Object numbers : List.of("not-a-list", List.of(1L), List.of("private@example.invalid"), java.util.Collections.nCopies(17,"+12025550123"))) {
                assertThrows(IllegalArgumentException.class, () -> IdsSpsCompanionInfo.fromMessage(
                        Map.of("command",5L,"sps-device-udid",UDID,"sps-phone-numbers",numbers)));
            }
            assertThrows(IllegalArgumentException.class, () -> IdsSpsCompanionInfo.fromMessage(
                    Map.of("command",5L,"sps-device-udid","", "sps-phone-numbers",List.of())));
            assertThrows(IllegalArgumentException.class, () -> IdsSpsCompanionInfo.parse(new byte[4097]));
            var info = IdsSpsCompanionInfo.fromMessage(Map.of("command",5L,"sps-device-udid",UDID,"sps-phone-numbers",List.of()));
            info.close();
            assertThrows(IllegalStateException.class, info::serialize);
        }
}
