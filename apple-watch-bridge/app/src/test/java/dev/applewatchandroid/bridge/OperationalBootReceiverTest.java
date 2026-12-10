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
}
