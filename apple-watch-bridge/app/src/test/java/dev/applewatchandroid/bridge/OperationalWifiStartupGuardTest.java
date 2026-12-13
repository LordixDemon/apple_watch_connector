package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

public final class OperationalWifiStartupGuardTest {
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
}
