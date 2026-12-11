package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.security.SecureRandom;
import org.junit.Test;

public final class IdsControlChannelCloseTest {
    private static final String REMOTE = "11111111-2222-3333-4444-555555555555";
    private static final String LOCAL = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";

    @Test
    public void closeChannelRoundTripsThroughTheStrictDecoder() {
        var close = new IdsControlChannelCodec.CloseChannelMessage(REMOTE, LOCAL,
                "localdelivery", "idstest", "UTunDelivery-Default-Urgent-C");
        byte[] payload = IdsControlChannelWireCodec.encodePayload(close);
        assertEquals(IdsControlChannelCodec.TYPE_CLOSE_CHANNEL, payload[0] & 0xff);
        var decoded = IdsControlChannelWireCodec.decodePayload(payload);
        assertTrue(decoded instanceof IdsControlChannelCodec.CloseChannelMessage);
        var parsed = (IdsControlChannelCodec.CloseChannelMessage) decoded;
        assertEquals(REMOTE, parsed.remoteConnectionGuid);
        assertEquals(LOCAL, parsed.forLocalGuid);
        assertEquals("idstest", parsed.service);
        assertEquals("UTunDelivery-Default-Urgent-C", parsed.name);
    }

    @Test
    public void malformedCloseChannelStaysGenericInsteadOfPoisoningControl() {
        var decoded = IdsControlChannelWireCodec.decodePayload(new byte[]{
                (byte) IdsControlChannelCodec.TYPE_CLOSE_CHANNEL, 0, 9});
        assertTrue(decoded instanceof IdsControlChannelCodec.GenericControlMessage);
    }

    @Test
    public void controlResetKeepsTheSessionAndAllowsAFreshHello() {
        var session = IdsControlChannelSession.createDefaultPaired(new SecureRandom(),
                "01234567-89ab-cdef-0123-456789abcdef", true, IdsServiceMapState.APPLE_FIRST_STREAM_ID)
                .useProfile(CompanionProtocolProfile.IOS_LEGACY_S3);
        session.startHello();
        assertTrue(session.localHelloSent());
        session.resetConnection();
        assertFalse(session.localHelloSent());
        assertFalse(session.remoteHelloReceived());
        byte[] hello = session.startHello();
        assertTrue(hello.length > 0);
        session.close();
    }
}
