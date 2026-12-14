package dev.applewatchandroid.bridge;

import android.content.Intent;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for operational startup lifecycle: boot/package-replacement resume rules,
 * startup Wi-Fi credential auto-sync guards, and per-pair reconnect sync coalescing.
 */
public final class OperationalStartupLifecycleTest {

    @Test
    public void acceptsBootAndOwnPackageReplacement() {
        assertTrue(OperationalBootReceiver.isReconnectBroadcast(Intent.ACTION_BOOT_COMPLETED));
        assertTrue(OperationalBootReceiver.isReconnectBroadcast(Intent.ACTION_MY_PACKAGE_REPLACED));
    }

    @Test
    public void ignoresDirectBootOtherPackageUpdatesAndMissingActions() {
        assertFalse(OperationalBootReceiver.isReconnectBroadcast(Intent.ACTION_LOCKED_BOOT_COMPLETED));
        assertFalse(OperationalBootReceiver.isReconnectBroadcast(Intent.ACTION_PACKAGE_REPLACED));
        assertFalse(OperationalBootReceiver.isReconnectBroadcast(null));
    }

    @Test
    public void requiresEnabledSettingConfirmedPairAndBluetoothOrPermittedUsb() {
        String pair = "11111111-2222-4333-8444-555555555555";
        assertTrue(OperationalBootReceiver.shouldResume(
                Intent.ACTION_BOOT_COMPLETED, true, pair, true, false));
        assertTrue(OperationalBootReceiver.shouldResume(
                Intent.ACTION_MY_PACKAGE_REPLACED, true, pair, false, true));
        assertFalse(OperationalBootReceiver.shouldResume(
                Intent.ACTION_BOOT_COMPLETED, false, pair, true, true));
        assertFalse(OperationalBootReceiver.shouldResume(
                Intent.ACTION_BOOT_COMPLETED, true, null, true, true));
        assertFalse(OperationalBootReceiver.shouldResume(
                Intent.ACTION_BOOT_COMPLETED, true, "   ", true, true));
        assertFalse(OperationalBootReceiver.shouldResume(
                Intent.ACTION_BOOT_COMPLETED, true, pair, false, false));
        assertFalse(OperationalBootReceiver.shouldResume(
                Intent.ACTION_LOCKED_BOOT_COMPLETED, true, pair, true, true));
    }

    @Test
    public void startupWifiAutoSyncRequiresRootOrSavedCredentials() {
        assertFalse(
                "Unprivileged USB/shared HCI must skip startup SYNC_WIFI when no Wi-Fi credentials are saved",
                OperationalWatchService.shouldAutoSyncInitialWifi(false, false));
        assertTrue(
                "Unprivileged USB/shared HCI must auto-sync startup SYNC_WIFI when credentials are saved",
                OperationalWatchService.shouldAutoSyncInitialWifi(false, true));
        assertTrue(
                "Root transport reads system WifiConfigStore.xml directly even without saved Companion credentials",
                OperationalWatchService.shouldAutoSyncInitialWifi(true, false));
        assertTrue(
                "Root transport with saved credentials still auto-syncs on startup",
                OperationalWatchService.shouldAutoSyncInitialWifi(true, true));
    }

    @Test
    public void credentialStoreDetectsSavedCredentialFileWithoutAndroidKeystore() throws Exception {
        assertFalse(BridgeWifiCredentialStore.hasSavedCredentials((File) null));

        File tempDir = Files.createTempDirectory("bridge-wifi-guard").toFile();
        try {
            assertFalse(BridgeWifiCredentialStore.hasSavedCredentials(tempDir));

            File credentialFile = new File(tempDir, "wifi-credential.v1.aesgcm");
            Files.write(credentialFile.toPath(), "AWWF1".getBytes(StandardCharsets.US_ASCII));
            assertTrue(BridgeWifiCredentialStore.hasSavedCredentials(tempDir));

            assertTrue(credentialFile.delete());
            assertFalse(BridgeWifiCredentialStore.hasSavedCredentials(tempDir));
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tempDir.delete();
        }
    }

    @Test
    public void reconnectGateCoalescesPerPairAndInterval() {
        var gate = new ReconnectSyncGate();
        assertTrue(gate.due("device-about", "pair-a", 1_000, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertFalse(gate.due("device-about", "pair-a", 60_000, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertTrue(gate.due("other", "pair-a", 60_000, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertTrue(gate.due("device-about", "pair-a",
                1_000 + ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
        assertTrue("A different pair is never rate-limited by the previous one",
                gate.due("device-about", "pair-b",
                        2_000 + ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS, ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS));
    }
}
