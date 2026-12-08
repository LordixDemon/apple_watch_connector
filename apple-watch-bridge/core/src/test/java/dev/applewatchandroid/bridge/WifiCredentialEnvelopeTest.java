package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

public final class WifiCredentialEnvelopeTest {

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
        try {
            WifiCredentialEnvelope.encode("HomeNet", "short");
            fail("Expected short password rejection");
        } catch (IllegalArgumentException expected) { }

        byte[] encoded = WifiCredentialEnvelope.encode("HomeNet", "validpass123");
        encoded[0] ^= 0x01;
        try {
            WifiCredentialEnvelope.decodeToArchive(encoded);
            fail("Expected bad magic rejection");
        } catch (IllegalArgumentException expected) { }
    }
}
