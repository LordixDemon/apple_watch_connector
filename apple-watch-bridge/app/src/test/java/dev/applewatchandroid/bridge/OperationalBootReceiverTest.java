package dev.applewatchandroid.bridge;

import android.content.Intent;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OperationalBootReceiverTest {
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
}
