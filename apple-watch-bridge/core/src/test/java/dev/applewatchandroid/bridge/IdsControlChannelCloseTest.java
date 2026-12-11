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

    @Test
    public void controlResetAllowsChangedRemoteInstanceIdToRebuildServiceMap() {
        var session = IdsControlChannelSession.createDefaultPaired(new SecureRandom(),
                "01234567-89ab-cdef-0123-456789abcdef", true, IdsServiceMapState.APPLE_FIRST_STREAM_ID);
        try {
            var firstInstance = java.util.UUID.fromString("11111111-1111-4111-8111-111111111111");
            var secondInstance = java.util.UUID.fromString("22222222-2222-4222-8222-222222222222");
            var deviceId = java.util.UUID.fromString("33333333-3333-4333-8333-333333333333");
            byte[] firstHello = IdsControlChannelCodec.encodeFramed(new IdsControlChannelCodec.HelloMessage(
                    "5", "watchOS", "10.1.1", "21S71", "Watch5,10", 21, 18, 21, firstInstance, deviceId, 0x7ff, 32));
            session.acceptTcpBytes(firstHello).forEach(IdsControlChannelCodec.Message::destroy);
            assertEquals(firstInstance, session.serviceMap().remoteInstanceId());

            session.resetConnection();
            byte[] secondHello = IdsControlChannelCodec.encodeFramed(new IdsControlChannelCodec.HelloMessage(
                    "5", "watchOS", "10.1.1", "21S71", "Watch5,10", 21, 18, 21, secondInstance, deviceId, 0x7ff, 32));
            session.acceptTcpBytes(secondHello).forEach(IdsControlChannelCodec.Message::destroy);
            assertTrue(session.remoteHelloReceived());
            assertEquals(secondInstance, session.serviceMap().remoteInstanceId());

            // Same-connection duplicate Hello with different instance still poisons/rejects.
            byte[] thirdHello = IdsControlChannelCodec.encodeFramed(new IdsControlChannelCodec.HelloMessage(
                    "5", "watchOS", "10.1.1", "21S71", "Watch5,10", 21, 18, 21, firstInstance, deviceId, 0x7ff, 32));
            org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> session.acceptTcpBytes(thirdHello));
        } finally {
            session.close();
        }
    }

    @Test
    public void plaintextSetupReplyRecordsRemoteGuidSoCloseChannelMatches() {
        var connector = IdsServiceConnectorName.localDelivery("UTunDelivery-Default-Urgent-C");
        var session = IdsEncryptedDataChannelSession.openOutgoing(
                new IdsPortMap(), new IdsSsrcMap(), new SecureRandom(), connector);
        try {
            assertFalse(session.established());
            var close = new IdsControlChannelCodec.CloseChannelMessage(
                    REMOTE, session.localGuid(), "idstest", "localdelivery", "UTunDelivery-Default-Urgent-C");
            assertFalse(session.matchesClose(close));
            session.markPlaintextEstablished(REMOTE);
            assertTrue(session.established());
            assertTrue(session.matchesClose(close));
            var stale = new IdsControlChannelCodec.CloseChannelMessage(
                    "99999999-2222-3333-4444-555555555555", session.localGuid(),
                    "idstest", "localdelivery", "UTunDelivery-Default-Urgent-C");
            assertFalse(session.matchesClose(stale));
        } finally {
            session.close();
        }
    }
}
