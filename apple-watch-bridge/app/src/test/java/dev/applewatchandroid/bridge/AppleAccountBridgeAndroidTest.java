package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.os.Bundle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.Test;

/**
 * JVM unit tests for Android-side Apple Account auth material handoff ({@link OperationalWatchService})
 * and IPC session/accountType validation ({@link AppleAccountCompanionIpcHandler}).
 */
public final class AppleAccountBridgeAndroidTest {
    private static final UUID PAIR_1 = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID PAIR_2 = UUID.fromString("22222222-3333-4444-8555-666666666666");
    private static final UUID EPOCH_1 = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID EPOCH_2 = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff");

    @Test
    public void awaitAuthMaterialResultReturnsNonDestroyedMaterialOnHappyPathAndClosesOnErrors()
            throws Exception {
        Map<UUID, CompletableFuture<WatchAnisetteMaterialIpcCodec.Material>> pending = new HashMap<>();
        UUID reqOk = UUID.randomUUID();
        long highBitRinfo = 0x8000_0000_0000_0099L;

        WatchAccountsInfoCodec.WatchAkDevice sourceDev = new WatchAccountsInfoCodec.WatchAkDevice(
                "UDID-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                "PROV-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>".getBytes(StandardCharsets.UTF_8),
                "AA:BB:CC:DD:EE:01".getBytes(StandardCharsets.UTF_8),
                "MLB-ANDROID-123".getBytes(StandardCharsets.UTF_8),
                "MREX3LL/A".getBytes(StandardCharsets.UTF_8),
                "1", "2", "en_US", 3L, 4L, 5L, 2L);
        WatchAnisetteCodec.AnisetteData sourceAnis = new WatchAnisetteCodec.AnisetteData(
                "MID-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                "OTP-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                highBitRinfo);
        WatchAnisetteMaterialIpcCodec.Material delivered;
        try {
            delivered = WatchAnisetteMaterialIpcCodec.Material.success(
                    PAIR_1, EPOCH_1, reqOk, sourceDev, sourceAnis);
        } finally {
            sourceDev.destroy();
            sourceAnis.destroy();
        }

        // Happy path: awaitAuthMaterialResult MUST hand off a live, non-destroyed Material!
        try (WatchAnisetteMaterialIpcCodec.Material result =
                     OperationalWatchService.awaitAuthMaterialResult(pending, reqOk, 5_000L, () -> {
                         CompletableFuture<WatchAnisetteMaterialIpcCodec.Material> f;
                         synchronized (pending) {
                             f = pending.get(reqOk);
                         }
                         assertNotNull(f);
                         assertTrue(f.complete(delivered));
                         return true;
                     })) {
            assertFalse("Returned Material must NOT be destroyed in finally", result.isDestroyed());
            assertTrue(result.ok());
            try (WatchAccountsInfoCodec.WatchAkDevice dev = result.copyWatchDevice();
                 WatchAnisetteCodec.AnisetteData anis = result.copyAnisette()) {
                assertNotNull("copyWatchDevice() must succeed on returned Material", dev);
                assertNotNull("copyAnisette() must succeed on returned Material", anis);
                assertFalse(dev.isDestroyed());
                assertFalse(anis.isDestroyed());
                assertEquals("UDID-ANDROID-LIVE",
                        new String(dev.uniqueDeviceIdentifierUtf8(), StandardCharsets.UTF_8));
                assertEquals("MLB-ANDROID-123",
                        new String(dev.mlbSerialNumberUtf8(), StandardCharsets.UTF_8));
                assertEquals("AA:BB:CC:DD:EE:01",
                        new String(dev.romAddressUtf8(), StandardCharsets.UTF_8));
                assertEquals("MID-ANDROID-LIVE",
                        new String(anis.machineIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("OTP-ANDROID-LIVE",
                        new String(anis.oneTimePasswordUtf8(), StandardCharsets.UTF_8));
                assertEquals(highBitRinfo, anis.routingInfo());
            }
        }
        assertTrue("Pending map must be empty after happy path", pending.isEmpty());

        // Error material (!ok): throws errorCode AND destroys the received Material.
        UUID reqErr = UUID.randomUUID();
        WatchAnisetteMaterialIpcCodec.Material failMaterial =
                WatchAnisetteMaterialIpcCodec.Material.failure(PAIR_1, EPOCH_1, reqErr, "ANISETTE_MALFORMED");
        IOException errEx = assertThrows(IOException.class, () ->
                OperationalWatchService.awaitAuthMaterialResult(pending, reqErr, 5_000L, () -> {
                    synchronized (pending) {
                        pending.get(reqErr).complete(failMaterial);
                    }
                    return true;
                }));
        assertEquals("ANISETTE_MALFORMED", errEx.getMessage());
        assertTrue("Failed Material must be destroyed on error path", failMaterial.isDestroyed());
        assertTrue(pending.isEmpty());

        // Send failure: removes pending entry and cancels future so late completion cannot leak.
        UUID reqSendFail = UUID.randomUUID();
        IOException sendEx = assertThrows(IOException.class, () ->
                OperationalWatchService.awaitAuthMaterialResult(pending, reqSendFail, 5_000L, () -> false));
        assertEquals("WATCH_NOT_CONNECTED", sendEx.getMessage());
        assertTrue(pending.isEmpty());
    }

    @Test
    public void validateOptionalWatchSessionEnforcesPairAndEpochAndRejectsStaleSessions() {
        // Disconnected Watch returns WATCH_NOT_CONNECTED regardless of optional pair/epoch.
        assertEquals("WATCH_NOT_CONNECTED",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        null, null, false, PAIR_1.toString(), EPOCH_1));
        assertEquals("WATCH_NOT_CONNECTED",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), EPOCH_1.toString(), true, null, EPOCH_1));
        assertEquals("WATCH_NOT_CONNECTED",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), EPOCH_1.toString(), true, PAIR_1.toString(), null));

        // Connected Watch: omitted or matching pairId/epoch passes (returns null).
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                null, null, true, PAIR_1.toString(), EPOCH_1));
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                PAIR_1.toString(), EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                PAIR_1.toString(), null, true, PAIR_1.toString(), EPOCH_1));
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                null, EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));

        // Stale or malformed pairId/epoch returns SESSION_MISMATCH.
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_2.toString(), EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), EPOCH_2.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        "not-a-uuid", EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), "", true, PAIR_1.toString(), EPOCH_1));

        // Bundle-level validation handles matching, stale, and non-String values fail-closed.
        Bundle matching = mock(Bundle.class);
        when(matching.containsKey("pairId")).thenReturn(true);
        when(matching.get("pairId")).thenReturn(PAIR_1.toString());
        when(matching.containsKey("epoch")).thenReturn(true);
        when(matching.get("epoch")).thenReturn(EPOCH_1.toString());
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSession(
                matching, true, PAIR_1.toString(), EPOCH_1));

        Bundle staleEpoch = mock(Bundle.class);
        when(staleEpoch.containsKey("pairId")).thenReturn(true);
        when(staleEpoch.get("pairId")).thenReturn(PAIR_1.toString());
        when(staleEpoch.containsKey("epoch")).thenReturn(true);
        when(staleEpoch.get("epoch")).thenReturn(EPOCH_2.toString());
        assertEquals("SESSION_MISMATCH", AppleAccountCompanionIpcHandler.validateOptionalWatchSession(
                staleEpoch, true, PAIR_1.toString(), EPOCH_1));

        Bundle nonStringPair = mock(Bundle.class);
        when(nonStringPair.containsKey("pairId")).thenReturn(true);
        when(nonStringPair.get("pairId")).thenReturn(Integer.valueOf(42));
        assertEquals("SESSION_MISMATCH", AppleAccountCompanionIpcHandler.validateOptionalWatchSession(
                nonStringPair, true, PAIR_1.toString(), EPOCH_1));
    }

    @Test
    public void supportedWatchSyncAccountTypeRestrictedToITunesStoreAndAppleAccount() {
        assertTrue(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE));
        assertTrue(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                "com.apple.account.GameCenter"));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                "com.apple.account.iCloud"));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(""));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(null));
    }
}
