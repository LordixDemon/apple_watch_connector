package dev.applewatchandroid.bridge;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AclDiagnosticTest {
    @Test public void applicationChannelsStayPrivateEvenWithVerboseLogging() {
        assertFalse(HalTransportSession.allowAclBytes(5, false));
        assertTrue(HalTransportSession.allowAclBytes(1, true));
        assertTrue(HalTransportSession.allowAclBytes(5, true));
        assertFalse(HalTransportSession.allowAclBytes(6, true));
        assertFalse(HalTransportSession.allowAclBytes(0x40, true));
    }
}
