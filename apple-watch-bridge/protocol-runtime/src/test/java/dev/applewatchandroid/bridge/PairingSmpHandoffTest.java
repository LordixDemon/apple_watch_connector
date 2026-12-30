package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic ACL/event traces through the real IKE ACK and SMP wait loops. */
public final class PairingSmpHandoffTest {
    private static final int HANDLE = 0x0042;
    private static final byte[] RESPONSE = {2, 3, 1, 0x2d, 16, 7, 7};
    private static final byte[] SECURITY = {0x0b, 0x2d};
    private final FakeController controller = new FakeController();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private PrintStream previousOutput;
    private HalTransportSession session;
    private BluetoothController.Callbacks callbacks;

    @Before public void setUp() throws Exception {
        previousOutput = System.out;
        System.setOut(new PrintStream(output, true, StandardCharsets.UTF_8));
        initSession();
    }

    private void initSession() throws Exception {
        controller.sent.clear();
        controller.sentCommands.clear();
        controller.commandHandler = null;
        controller.sharesController = false;
        output.reset();
        session = new HalTransportSession(controller, stopped,
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(), false, null);
        session.useFastTestTimings();
        field("connectionHandle").set(session, HANDLE);
        HciAclCreditWindow credits = (HciAclCreditWindow) field("aclCredits").get(session);
        credits.configure(16);
        credits.connected(HANDLE);
        callbacks = (BluetoothController.Callbacks) field("callbacks").get(session);
        controller.callbacks = callbacks;
        invoke("resetObservedLeLinkState");
    }

    @After public void tearDown() throws Exception {
        try { invoke("clearDeferredSmpPdus"); }
        finally { System.setOut(previousOutput); }
    }

    @Test public void retainsSecurityAndResponseBeforeFinalAckInOrder() throws Exception {
        peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        peer(BluetoothSmpCodec.FIXED_CID, RESPONSE);
        peerAck();
        finalAck();
        List<byte[]> retained = new ArrayList<>(deferred());
        assertEquals(2, retained.size());
        sendRequest();
        assertArrayEquals(RESPONSE, await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertEquals(0, deferred().size());
        for (byte[] pdu : retained) assertArrayEquals(new byte[pdu.length], pdu);
        assertEquals(1, controller.smpRequests());
        assertTrue(logs().contains("SMP RX DEFERRED"));
        assertTrue(logs().contains("SMP HANDOFF: final IKE transport ACK received"));
    }

    @Test public void acceptsSecurityAfterAckWithoutResendingRequest() throws Exception {
        peerAck();
        finalAck();
        sendRequest();
        peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        peer(BluetoothSmpCodec.FIXED_CID, RESPONSE);
        assertArrayEquals(RESPONSE, await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertEquals(1, controller.smpRequests());
        assertTrue(logs().contains("count=2"));
    }

    @Test public void preservesFollowingDeferredPublicKeyForNextPhase() throws Exception {
        byte[] key = new byte[64];
        Arrays.fill(key, (byte) 0x7e);
        byte[] keyPdu = BluetoothSmpCodec.pairingPublicKey(key);
        peer(BluetoothSmpCodec.FIXED_CID, RESPONSE);
        peer(BluetoothSmpCodec.FIXED_CID, keyPdu);
        peerAck();
        finalAck();
        sendRequest();
        assertArrayEquals(RESPONSE, await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertArrayEquals(keyPdu, await(BluetoothSmpCodec.PAIRING_PUBLIC_KEY, 500));
        assertFalse(logs().contains(HciCodec.toHex(key)));
        assertFalse(logs().contains(HciCodec.toHex(RESPONSE)));
    }

    @Test public void reassemblesEarlyFragmentedSmpBeforeAck() throws Exception {
        for (byte[] fragment : HciCodec.buildLeAclL2capFragments(
                HANDLE, BluetoothSmpCodec.FIXED_CID, RESPONSE, 5)) {
            callbacks.aclDataReceived(fragment);
        }
        peerAck();
        finalAck();
        sendRequest();
        assertArrayEquals(RESPONSE, await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertEquals(1, field("pairingSmpReceived").getInt(session));
    }

    @Test public void doesNotAdoptSmpFromAnotherHandle() throws Exception {
        for (byte[] packet : HciCodec.buildLeAclL2capFragments(
                HANDLE + 1, BluetoothSmpCodec.FIXED_CID, SECURITY, 256)) {
            callbacks.aclDataReceived(packet);
        }
        peerAck();
        finalAck();
        assertTrue(deferred().isEmpty());
        assertEquals(0, field("pairingSmpReceived").getInt(session));
    }

    @Test public void reportsEarlyPairingFailureRatherThanTimingOut() throws Exception {
        peer(BluetoothSmpCodec.FIXED_CID, new byte[]{5, 3});
        peerAck();
        finalAck();
        sendRequest();
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertTrue(failure.getMessage().contains("reason=0x03 (Authentication Requirements)"));
        assertFalse(failure.getMessage().contains("timed out"));
    }

    @Test public void reportsLivePairingFailure() throws Exception {
        sendRequest();
        peer(BluetoothSmpCodec.FIXED_CID, new byte[]{5, 9});
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertTrue(failure.getMessage().contains("Repeated Attempts"));
    }

    @Test public void rejectsMalformedSecurityRequest() throws Exception {
        sendRequest();
        peer(BluetoothSmpCodec.FIXED_CID, new byte[]{0x0b});
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertTrue(failure.getMessage().contains("Malformed SMP Security Request"));
        assertEquals(1, controller.smpRequests());
    }

    @Test public void doesNotRestartSecurityNegotiationDuringKeyExchange() throws Exception {
        peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_PUBLIC_KEY, 500));
        assertTrue(failure.getMessage().contains("Unexpected SMP opcode=0x0B"));
        assertEquals(0, controller.smpRequests());
    }

    @Test(timeout = 2500) public void acceptsDelayedResponseAfterSecurityRequest() throws Exception {
        sendRequest();
        peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        ScheduledExecutorService delivery = Executors.newSingleThreadScheduledExecutor();
        try {
            delivery.schedule(() -> peer(BluetoothSmpCodec.FIXED_CID, RESPONSE), 30, TimeUnit.MILLISECONDS);
            assertArrayEquals(RESPONSE, await(BluetoothSmpCodec.PAIRING_RESPONSE, 1000));
        } finally { delivery.shutdownNow(); delivery.awaitTermination(1, TimeUnit.SECONDS); }
        assertEquals(1, controller.smpRequests());
    }

    @Test(timeout = 2500) public void securityTrafficCannotExtendResponseDeadline() throws Exception {
        sendRequest();
        ScheduledExecutorService delivery = Executors.newSingleThreadScheduledExecutor();
        try {
            delivery.scheduleAtFixedRate(() -> peer(BluetoothSmpCodec.FIXED_CID, SECURITY),
                    0, 30, TimeUnit.MILLISECONDS);
            Exception failure = assertThrows(Exception.class,
                    () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 150));
            assertTrue(failure.getMessage(), failure.getMessage().contains("timed out after 150 ms"));
        } finally { delivery.shutdownNow(); delivery.awaitTermination(1, TimeUnit.SECONDS); }
        assertEquals(1, controller.smpRequests());
    }

    @Test public void silentPeerTimeoutIncludesHandoffAndControllerState() throws Exception {
        peerAck();
        finalAck();
        sendRequest();
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 20));
        assertTrue(failure.getMessage().contains("received=0"));
        assertTrue(failure.getMessage().contains("requestSubmittedAgeMs="));
        assertTrue(failure.getMessage().contains("finalIkeAckAgeMs="));
        assertTrue(failure.getMessage().contains("completed=2"));
        assertTrue(logs().contains("peer receipt unconfirmed"));
    }

    @Test public void failsClosedOnEarlySmpQueueOverflow() throws Exception {
        for (int count = 0; count < 17; count++) peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        peerAck();
        Exception failure = assertThrows(Exception.class, this::finalAck);
        assertTrue(failure.getMessage().contains("SMP deferred queue overflow"));
        assertEquals(16, deferred().size());
        List<byte[]> retained = new ArrayList<>(deferred());
        invoke("clearDeferredSmpPdus");
        for (byte[] pdu : retained) assertArrayEquals(new byte[pdu.length], pdu);
        assertEquals(0, controller.smpRequests());
    }

    @Test public void disconnectBeforeAckClearsDeferredSmp() throws Exception {
        peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        controller.afterWrite = this::disconnect;
        Exception failure = assertThrows(Exception.class, this::finalAck);
        assertTrue(failure.getMessage().contains("reason=0x13"));
        assertTrue(deferred().isEmpty());
        assertEquals(-1, field("connectionHandle").getInt(session));
        assertEquals(0, controller.smpRequests());
    }

    @Test public void disconnectDuringSmpIsReportedWithoutWaitingForTimeout() throws Exception {
        sendRequest();
        disconnect();
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertTrue(failure.getMessage().contains("reason=0x13"));
        assertFalse(failure.getMessage().contains("timed out"));
    }

    @Test public void cancellationWinsOverDeferredResponse() throws Exception {
        peer(BluetoothSmpCodec.FIXED_CID, RESPONSE);
        peerAck();
        finalAck();
        stopped.set(true);
        assertThrows(HalTransportSession.StopRequested.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
    }

    @Test public void controllerWriteFailureDoesNotClaimRequestSubmission() throws Exception {
        controller.failWrite = true;
        assertThrows(IOException.class, this::sendRequest);
        assertEquals(-1, field("smpRequestSubmittedAtMs").getLong(session));
        assertFalse(logs().contains("SMP REQUEST SUBMITTED"));
    }

    @Test public void controllerClosureWinsOverDeferredResponse() throws Exception {
        peer(BluetoothSmpCodec.FIXED_CID, RESPONSE);
        peerAck();
        finalAck();
        callbacks.transportFailed(new IOException("synthetic broker EOF"));
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertTrue(failure.getMessage().contains("controller transport failed"));
    }

    @Test public void boundsSecurityRequestFloodWithoutSendingAnotherRequest() throws Exception {
        sendRequest();
        for (int count = 0; count < 17; count++) peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
        Exception failure = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
        assertTrue(failure.getMessage().contains("Too many SMP Security Requests"));
        assertEquals(1, controller.smpRequests());
    }

    @Test public void retainsIdentityDistributionThatArrivesBeforeEncryptionEvent() throws Exception {
        byte[] identity = BluetoothSmpCodec.identityInformation(new byte[16]);
        callbacks.hciEventReceived(new byte[]{0x0f, 4, 0, 1, 0x19, 0x20});
        peer(BluetoothSmpCodec.FIXED_CID, identity);
        callbacks.hciEventReceived(new byte[]{8, 4, 0, (byte) HANDLE, 0, 1});
        invoke("startLeEncryption", new byte[16]);
        assertEquals(1, deferred().size());
        assertArrayEquals(identity, await(BluetoothSmpCodec.IDENTITY_INFORMATION, 500));
    }

    @Test public void encryptionPhaseAlsoFailsOnDeferredQueueOverflow() throws Exception {
        byte[] identity = BluetoothSmpCodec.identityInformation(new byte[16]);
        for (int count = 0; count < 17; count++) peer(BluetoothSmpCodec.FIXED_CID, identity);
        Exception failure = assertThrows(Exception.class,
                () -> invoke("startLeEncryption", new byte[16]));
        assertTrue(failure.getMessage().contains("SMP deferred queue overflow"));
    }

    @Test public void resendsCachedFinalAckOnByteIdenticalRetryWithEarlierReqSeq() throws Exception {
        try (RetryFixture fixture = new RetryFixture(true)) {
            peerWatchIFrame(23, 13, fixture.watchRequestPacket);
            peerSupervisoryRr(14);
            peerSupervisoryRr(15);

            Object result = finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher);
            assertEquals(15, fieldOf(result, "nextOutboundTxSequence"));
            assertEquals(24, fieldOf(result, "nextExpectedWatchTxSequence"));

            List<L2capErtmCodec.Frame> iFrames = controller.sentTerminusIFrames();
            assertEquals(2, iFrames.size());
            assertEquals(13, iFrames.get(0).txSequence);
            assertEquals(23, iFrames.get(0).requestSequence);
            assertEquals(14, iFrames.get(1).txSequence);
            assertEquals(24, iFrames.get(1).requestSequence);
            assertArrayEquals(iFrames.get(0).information, iFrames.get(1).information);
            assertEquals(List.of(24), controller.sentTerminusRrReqSeqs());
            assertTrue(logs().contains("WATCH REQUEST RETRY RX: authenticated byte-identical retry #1 TxSeq=23 ReqSeq=13"));
            assertTrue(logs().contains("SMP HANDOFF: final IKE transport ACK received"));
            assertFalse(logs().contains(HciCodec.toHex(fixture.watchRequestPacket)));
            assertFalse(logs().contains(HciCodec.toHex(fixture.ackPackets.get(0))));
        }
    }

    @Test public void resendsCachedFinalAckOnByteIdenticalRetryCarryingExpectedReqSeq() throws Exception {
        try (RetryFixture fixture = new RetryFixture(true)) {
            peerWatchIFrame(23, 14, fixture.watchRequestPacket);
            peerSupervisoryRr(15);

            Object result = finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher);
            assertEquals(15, fieldOf(result, "nextOutboundTxSequence"));
            assertEquals(24, fieldOf(result, "nextExpectedWatchTxSequence"));

            List<L2capErtmCodec.Frame> iFrames = controller.sentTerminusIFrames();
            assertEquals(2, iFrames.size());
            assertEquals(13, iFrames.get(0).txSequence);
            assertEquals(14, iFrames.get(1).txSequence);
            assertEquals(24, iFrames.get(1).requestSequence);
            assertArrayEquals(iFrames.get(0).information, iFrames.get(1).information);
            assertEquals(List.of(24), controller.sentTerminusRrReqSeqs());
            assertTrue(logs().contains("WATCH REQUEST RETRY RX: authenticated byte-identical retry #1 TxSeq=23 ReqSeq=14"));
        }
    }

    @Test public void preservesEarlySmpTrafficAcrossWatchRetryAndResend() throws Exception {
        try (RetryFixture fixture = new RetryFixture(false)) {
            peer(BluetoothSmpCodec.FIXED_CID, SECURITY);
            peerWatchIFrame(23, 13, fixture.watchRequestPacket);
            peer(BluetoothSmpCodec.FIXED_CID, RESPONSE);
            peerSupervisoryRr(15);

            Object result = finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher);
            assertEquals(15, fieldOf(result, "nextOutboundTxSequence"));
            assertEquals(24, fieldOf(result, "nextExpectedWatchTxSequence"));
            assertEquals(2, deferred().size());
            sendRequest();
            assertArrayEquals(RESPONSE, await(BluetoothSmpCodec.PAIRING_RESPONSE, 500));
            assertEquals(0, deferred().size());
        }
    }

    @Test public void handlesDuplicateErtmIFrameAndSequenceWraparound() throws Exception {
        try (RetryFixture fixture = new RetryFixture(false)) {
            peerWatchIFrame(62, 63, new byte[]{0x01, 0x02});
            peerWatchIFrame(63, 63, fixture.watchRequestPacket);
            peerSupervisoryRr(1);

            Object result = finalAckWithMatcher(63, 63, fixture.ackPackets, fixture.matcher);
            assertEquals(1, fieldOf(result, "nextOutboundTxSequence"));
            assertEquals(0, fieldOf(result, "nextExpectedWatchTxSequence"));
            List<L2capErtmCodec.Frame> iFrames = controller.sentTerminusIFrames();
            assertEquals(2, iFrames.size());
            assertEquals(63, iFrames.get(0).txSequence);
            assertEquals(0, iFrames.get(1).txSequence);
            assertEquals(0, iFrames.get(1).requestSequence);
            assertEquals(List.of(63, 0), controller.sentTerminusRrReqSeqs());
        }
    }

    @Test public void rejectsFreshEncryptionAndDifferentContentInBothReqSeqPositions() throws Exception {
        for (int reqSeq : new int[]{13, 14}) {
            initSession();
            try (RetryFixture fixture = new RetryFixture(false)) {
                byte[] freshSameBatch = IkeV2SessionCrypto.createPairingPrivateNotifyWatchRequestForTest(
                        fixture.random, fixture.keys, fixture.watchNotifies).get(0);
                peerWatchIFrame(23, reqSeq, freshSameBatch);
                Exception failure = assertThrows(Exception.class,
                        () -> finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher));
                assertTrue(failure.getMessage().contains("Unexpected Watch I-frame"));
                assertEquals(1, controller.sentTerminusIFrames().size());
                assertTrue(controller.sentTerminusRrReqSeqs().isEmpty());
            }

            initSession();
            try (RetryFixture fixture = new RetryFixture(false)) {
                List<ApplePairingNotifyPayloads.PrivateNotify> differentNotifies =
                        new ArrayList<>(fixture.watchNotifies.subList(0, 8));
                byte[] differentContent = IkeV2SessionCrypto.createPairingPrivateNotifyWatchRequestForTest(
                        fixture.random, fixture.keys, differentNotifies).get(0);
                peerWatchIFrame(23, reqSeq, differentContent);
                Exception failure = assertThrows(Exception.class,
                        () -> finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher));
                assertTrue(failure.getMessage().contains("Unexpected Watch I-frame"));
                assertEquals(1, controller.sentTerminusIFrames().size());
                assertTrue(controller.sentTerminusRrReqSeqs().isEmpty());
            }
        }
    }

    @Test public void ignoresOtherHandleAndBoundsRetryFloodAndRejectsStrictIFrameAndSupervisoryRej()
            throws Exception {
        try (RetryFixture fixture = new RetryFixture(false)) {
            byte[] wrongHandleIFrame = L2capErtmCodec.encodeInformationFrame(
                    HciCodec.TERMINUS_LOCAL_CID, 23, 13,
                    IkeV2Codec.encodeUikeFrame(new byte[]{0x7f, 0x00}), false);
            for (byte[] packet : HciCodec.buildLeAclL2capFragments(
                    HANDLE + 1, HciCodec.TERMINUS_LOCAL_CID, wrongHandleIFrame, 256)) {
                callbacks.aclDataReceived(packet);
            }
            peerSupervisoryRr(14);
            Object result = finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher);
            assertEquals(14, fieldOf(result, "nextOutboundTxSequence"));
            assertEquals(1, controller.sentTerminusIFrames().size());
        }

        initSession();
        try (RetryFixture fixture = new RetryFixture(false)) {
            for (int i = 0; i < 5; i++) {
                peerWatchIFrame(23 + i, 13 + i, fixture.watchRequestPacket);
            }
            Exception failure = assertThrows(Exception.class,
                    () -> finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher));
            assertTrue(failure.getMessage().contains("Too many Watch request retries"));
            assertEquals(5, controller.sentTerminusIFrames().size());
        }

        initSession();
        try (RetryFixture fixture = new RetryFixture(false)) {
            peerWatchIFrame(23, 14, fixture.watchRequestPacket);
            Exception failure = assertThrows(Exception.class, this::finalAck);
            assertTrue(failure.getMessage().contains("Unexpected Watch I-frame"));
        }

        initSession();
        try (RetryFixture fixture = new RetryFixture(false)) {
            peer(HciCodec.TERMINUS_LOCAL_CID, L2capErtmCodec.encodeSupervisoryFrame(
                    HciCodec.TERMINUS_LOCAL_CID, L2capErtmCodec.SUPERVISORY_REJ, 14, false, false, false));
            Exception failure = assertThrows(Exception.class,
                    () -> finalAckWithMatcher(13, 23, fixture.ackPackets, fixture.matcher));
            assertTrue(failure.getMessage().contains("Watch rejected"));
        }
    }

    private void peerWatchIFrame(int txSeq, int reqSeq, byte[] ikePacket) {
        byte[] uike = IkeV2Codec.encodeUikeFrame(ikePacket);
        byte[] ertm = L2capErtmCodec.encodeInformationFrame(
                HciCodec.TERMINUS_LOCAL_CID, txSeq, reqSeq, uike, false);
        peer(HciCodec.TERMINUS_LOCAL_CID, ertm);
    }

    private void peerSupervisoryRr(int reqSeq) {
        peer(HciCodec.TERMINUS_LOCAL_CID,
                L2capErtmCodec.encodeReceiverReady(HciCodec.TERMINUS_LOCAL_CID, reqSeq, false, false));
    }

    private Object finalAckWithMatcher(
            int nextOutboundTx,
            int nextWatchTx,
            List<byte[]> packets,
            IkeV2SessionCrypto.WatchRequestRetryMatcher matcher) throws Exception {
        Class<?> type = Class.forName(HalTransportSession.class.getName() + "$PairingTransportCursor");
        Constructor<?> constructor = type.getDeclaredConstructor(int.class, int.class);
        constructor.setAccessible(true);
        return invoke("sendPairingIkeOneWayAndAwaitAck",
                0x0041,
                constructor.newInstance(nextOutboundTx, nextWatchTx),
                packets,
                "PAIRING PRIVATE-NOTIFIES WATCH-REQUEST ACK",
                500L,
                matcher);
    }

    private int fieldOf(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }

    private static byte[] sequenceBytes(int first, int length) {
        byte[] output = new byte[length];
        for (int index = 0; index < output.length; index++) {
            output[index] = (byte) (first + index);
        }
        return output;
    }

    private static final class RetryFixture implements AutoCloseable {
        final SecureRandom random = new SecureRandom();
        final IkeV2SessionCrypto.IkeSaKeys keys = new IkeV2SessionCrypto.IkeSaKeys(
                sequenceBytes(0x00, 64),
                sequenceBytes(0x20, 36),
                sequenceBytes(0x50, 36),
                sequenceBytes(0x40, 64),
                sequenceBytes(0x80, 64),
                sequenceBytes(0x10, 8),
                sequenceBytes(0x30, 8),
                sequenceBytes(0xa0, 32),
                sequenceBytes(0xc0, 32));
        final BleSecureConnectionsCrypto.LocalOobMaterial oob =
                BleSecureConnectionsCrypto.generateLocalOob(random);
        final AppleNetworkRelayPairingMaterial networkKeys =
                AppleNetworkRelayPairingMaterial.generate(random);
        final AppleNetworkRelayInnerAddresses addresses =
                AppleNetworkRelayInnerAddresses.generate(random);
        final ApplePairingNotifyPayloads.LocalBatch batch =
                ApplePairingNotifyPayloads.createLocalBatch(
                        oob, networkKeys, addresses, "Android", "test-build", null);
        final List<ApplePairingNotifyPayloads.PrivateNotify> localNotifies = batch.notifies();
        final List<ApplePairingNotifyPayloads.PrivateNotify> watchNotifies =
                new ArrayList<>(localNotifies.subList(0, 9));
        final byte[] watchRequestPacket =
                IkeV2SessionCrypto.createPairingPrivateNotifyWatchRequestForTest(
                        random, keys, watchNotifies).get(0);
        final List<byte[]> ackPackets;
        final IkeV2SessionCrypto.PairingPrivateNotifyResponseAccumulator accumulator =
                new IkeV2SessionCrypto.PairingPrivateNotifyResponseAccumulator(keys);
        final IkeV2SessionCrypto.PairingPrivateNotifyResponse response;
        final IkeV2SessionCrypto.WatchRequestRetryMatcher matcher;

        RetryFixture(boolean peerRequestBeforeLocalAck) {
            byte[] emptyAck = IkeV2SessionCrypto.createPairingPrivateNotifyEmptyResponseForTest(
                    random, keys).get(0);
            if (peerRequestBeforeLocalAck) {
                assertNull(accumulator.accept(watchRequestPacket));
                response = accumulator.accept(emptyAck);
            } else {
                assertNull(accumulator.accept(emptyAck));
                response = accumulator.accept(watchRequestPacket);
            }
            ackPackets = IkeV2SessionCrypto.createWatchInformationalAcknowledgement(
                    random, keys, response.peerRequestMessageId);
            matcher = response.createRetryMatcher();
        }

        @Override public void close() {
            matcher.close();
            accumulator.destroy();
            response.destroy();
            for (ApplePairingNotifyPayloads.PrivateNotify notify : localNotifies) notify.destroy();
            for (ApplePairingNotifyPayloads.PrivateNotify notify : watchNotifies) notify.destroy();
            batch.destroy();
            addresses.destroy();
            networkKeys.destroy();
            oob.destroy();
        }
    }

    private void peer(int cid, byte[] pdu) {
        for (byte[] packet : HciCodec.buildLeAclL2capFragments(HANDLE, cid, pdu, 256)) {
            callbacks.aclDataReceived(packet);
        }
    }

    private void peerAck() {
        peer(HciCodec.TERMINUS_LOCAL_CID,
                L2capErtmCodec.encodeReceiverReady(HciCodec.TERMINUS_LOCAL_CID, 1, false, false));
    }

    private void disconnect() {
        callbacks.hciEventReceived(new byte[]{5, 4, 0, (byte) HANDLE, 0, 0x13});
    }

    private void finalAck() throws Exception {
        Class<?> type = Class.forName(HalTransportSession.class.getName() + "$PairingTransportCursor");
        Constructor<?> constructor = type.getDeclaredConstructor(int.class, int.class);
        constructor.setAccessible(true);
        invoke("sendPairingIkeOneWayAndAwaitAck", 0x0041, constructor.newInstance(0, 0),
                List.of(new byte[28]), "PAIRING PRIVATE-NOTIFIES WATCH-REQUEST ACK", 500L);
    }

    private void sendRequest() throws Exception {
        invoke("sendL2cap", BluetoothSmpCodec.FIXED_CID,
                BluetoothSmpCodec.createPairingRequest().encode(), "SMP PAIRING REQUEST");
    }

    private byte[] await(int opcode, long timeout) throws Exception {
        return (byte[]) invoke("awaitSmpPdu", opcode, timeout, "SMP test response");
    }

    @SuppressWarnings("unchecked") private BlockingQueue<byte[]> deferred() throws Exception {
        return (BlockingQueue<byte[]>) field("deferredSmpPdus").get(session);
    }

    private String logs() { return output.toString(StandardCharsets.UTF_8); }

    private Field field(String name) throws Exception {
        Field field = HalTransportSession.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private Object invoke(String name, Object... arguments) throws Exception {
        for (Method method : HalTransportSession.class.getDeclaredMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != arguments.length) continue;
            method.setAccessible(true);
            try { return method.invoke(session, arguments); }
            catch (InvocationTargetException error) {
                if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
                throw new AssertionError(error.getCause());
            }
        }
        throw new AssertionError("No method: " + name);
    }

    @Test public void configuresLocalLeCapabilitiesWhenSupported() throws Exception {
        controller.commandHandler = (opcode, cmd) -> {
            switch (opcode) {
                case HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT:
                    assertArrayEquals(new byte[]{0x01, 0x00},
                            Arrays.copyOfRange(cmd, 3, cmd.length));
                    emitComplete(opcode, 0x00);
                    break;
                case HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES:
                    callbacks.hciEventReceived(new byte[]{
                            0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                            0x20, 0x01, 0, 0, 0, 0, 0, 0});
                    break;
                case HciCodec.OPCODE_LE_SET_EVENT_MASK:
                    assertArrayEquals(new byte[]{0x6F, 0x08, 0, 0, 0, 0, 0, 0},
                            Arrays.copyOfRange(cmd, 3, cmd.length));
                    callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x01, 0x20, 0x00});
                    break;
                case HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH:
                    callbacks.hciEventReceived(new byte[]{
                            0x0E, 0x0C, 0x01, 0x2F, 0x20, 0x00,
                            (byte) 0xFB, 0x00, (byte) 0x90, 0x42,
                            (byte) 0xFB, 0x00, (byte) 0x90, 0x42});
                    break;
                case HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH:
                    assertArrayEquals(new byte[]{(byte) 251, 0x00, 0x48, 0x08},
                            Arrays.copyOfRange(cmd, 3, cmd.length));
                    callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x24, 0x20, 0x00});
                    break;
                case HciCodec.OPCODE_LE_SET_DEFAULT_PHY:
                    assertArrayEquals(new byte[]{0x00, 0x03, 0x03},
                            Arrays.copyOfRange(cmd, 3, cmd.length));
                    callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x31, 0x20, 0x00});
                    break;
                default:
                    throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("configureLocalLeCapabilities");
        assertTrue(field("localLeDataLengthSupported").getBoolean(session));
        assertTrue(field("localLe2mPhySupported").getBoolean(session));
        assertEquals(List.of(
                HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT,
                HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES,
                HciCodec.OPCODE_LE_SET_EVENT_MASK,
                HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH,
                HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH,
                HciCodec.OPCODE_LE_SET_DEFAULT_PHY), controller.sentOpcodes());
    }

    @Test public void fallsBackCleanlyWhenLocalLeFeaturesCommandUnsupported() throws Exception {
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT) {
                emitComplete(opcode, 0x01);
            } else if (opcode == HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES) {
                callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x03, 0x20, 0x01});
            } else if (opcode == HciCodec.OPCODE_LE_SET_EVENT_MASK) {
                assertArrayEquals(new byte[]{0x2F, 0x00, 0, 0, 0, 0, 0, 0},
                        Arrays.copyOfRange(cmd, 3, cmd.length));
                callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x01, 0x20, 0x00});
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("configureLocalLeCapabilities");
        assertFalse(field("localLeDataLengthSupported").getBoolean(session));
        assertFalse(field("localLe2mPhySupported").getBoolean(session));
        assertEquals(List.of(
                HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT,
                HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES,
                HciCodec.OPCODE_LE_SET_EVENT_MASK), controller.sentOpcodes());
    }

    @Test public void negotiatesLePhyAndDataLengthAndPreservesEarlyAclOrder() throws Exception {
        field("localLeDataLengthSupported").setBoolean(session, true);
        field("localLe2mPhySupported").setBoolean(session, true);
        byte[] earlyBtCl1 = HciCodec.buildBtClVersionPdu();
        byte[] earlyBtCl2 = HciCodec.buildRemoteServicesPdu(HciCodec.BT_CL_CURRENT_VERSION);

        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                assertArrayEquals(new byte[]{HANDLE, 0x00},
                        Arrays.copyOfRange(cmd, 3, cmd.length));
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, true, true);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                assertArrayEquals(new byte[]{HANDLE, 0x00, 0x00, 0x02, 0x02, 0x00, 0x00},
                        Arrays.copyOfRange(cmd, 3, cmd.length));
                callbacks.hciEventReceived(new byte[]{0x0F, 0x04, 0x00, 0x01, 0x32, 0x20});
                peer(HciCodec.BT_CL_SIGNALING_CID, earlyBtCl1);
                callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x00, HANDLE, 0x00, 0x02, 0x02});
            } else if (opcode == HciCodec.OPCODE_LE_SET_DATA_LENGTH) {
                assertArrayEquals(new byte[]{HANDLE, 0x00, (byte) 251, 0x00, 0x48, 0x08},
                        Arrays.copyOfRange(cmd, 3, cmd.length));
                peer(HciCodec.BT_CL_SIGNALING_CID, earlyBtCl2);
                callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x22, 0x20, 0x00});
                callbacks.hciEventReceived(new byte[]{
                        0x3E, 0x0B, 0x07, HANDLE, 0x00,
                        (byte) 251, 0x00, 0x48, 0x08, (byte) 251, 0x00, 0x48, 0x08});
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("negotiateLeLinkParameters", HANDLE);

        String diagnostics = (String) invoke("pairingSmpDiagnostics");
        assertTrue(diagnostics.contains("lePhy={observed=true,status=0x00,tx=2,rx=2}"));
        assertTrue(diagnostics.contains("leDle={observed=true,tx=251,rx=251}"));
        assertTrue(diagnostics.contains("leRemote={observed=true,status=0x00,edl=true,phy2m=true}"));
        assertTrue(logs().contains("LE LINK NEGOTIATION DONE"));
        assertFalse(controller.sentOpcodes().contains(HciCodec.OPCODE_LE_READ_PHY));

        // Early ACL packets pushed during PHY & DLE wait must come out in exact FIFO order.
        Method nextPacket = HalTransportSession.class.getDeclaredMethod("nextPacket", long.class);
        nextPacket.setAccessible(true);
        Field bytesField = Class.forName(HalTransportSession.class.getName() + "$Packet")
                .getDeclaredField("bytes");
        bytesField.setAccessible(true);
        HciCodec.AclReassembler reassembler = new HciCodec.AclReassembler();
        long deadline = BridgeClock.elapsedRealtime() + 500L;
        HciCodec.L2capPdu first = reassembler.accept((byte[]) bytesField.get(nextPacket.invoke(session, deadline)));
        HciCodec.L2capPdu second = reassembler.accept((byte[]) bytesField.get(nextPacket.invoke(session, deadline)));
        assertEquals(HciCodec.BT_CL_SIGNALING_CID, first.destinationCid);
        assertArrayEquals(earlyBtCl1, first.payload);
        assertEquals(HciCodec.BT_CL_SIGNALING_CID, second.destinationCid);
        assertArrayEquals(earlyBtCl2, second.payload);
    }

    @Test public void skipsRedundantNegotiationWhenControllerAlreadyUpdatedPhyAndDle() throws Exception {
        field("localLeDataLengthSupported").setBoolean(session, true);
        field("localLe2mPhySupported").setBoolean(session, true);
        callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x00, HANDLE, 0x00, 0x02, 0x02});
        callbacks.hciEventReceived(new byte[]{
                0x3E, 0x0B, 0x07, HANDLE, 0x00,
                (byte) 251, 0x00, 0x48, 0x08, (byte) 251, 0x00, 0x48, 0x08});
        // Pump both queued events through nextPacket via diagnostics before starting.
        Method nextPacket = HalTransportSession.class.getDeclaredMethod("nextPacket", long.class);
        nextPacket.setAccessible(true);
        long deadline = BridgeClock.elapsedRealtime() + 500L;
        nextPacket.invoke(session, deadline);
        nextPacket.invoke(session, deadline);

        invoke("negotiateLeLinkParameters", HANDLE);
        assertTrue(controller.sentOpcodes().isEmpty());
        assertTrue(((String) invoke("pairingSmpDiagnostics")).contains("lePhy={observed=true,status=0x00,tx=2,rx=2}"));
    }

    @Test public void continuesWithoutFailingOnCollisionOrUnsupportedPhyAndFailsFastOnDisconnect() throws Exception {
        field("localLeDataLengthSupported").setBoolean(session, true);
        field("localLe2mPhySupported").setBoolean(session, true);
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, true, true);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                callbacks.hciEventReceived(new byte[]{0x0F, 0x04, 0x00, 0x01, 0x32, 0x20});
                callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x2A, HANDLE, 0x00, 0x01, 0x01});
            } else if (opcode == HciCodec.OPCODE_LE_SET_DATA_LENGTH) {
                callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x22, 0x20, 0x01});
            }
        };

        invoke("negotiateLeLinkParameters", HANDLE);
        assertTrue(controller.sentOpcodes().contains(HciCodec.OPCODE_LE_SET_DATA_LENGTH));
        assertFalse(session.leConfig.isFallbackArmed());
        assertTrue(logs().contains("LE_Set_Data_Length status=0x01; continuing."));

        initSession();
        field("localLeDataLengthSupported").setBoolean(session, false);
        field("localLe2mPhySupported").setBoolean(session, true);
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, false, true);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                callbacks.hciEventReceived(new byte[]{0x0F, 0x04, 0x00, 0x01, 0x32, 0x20});
                disconnect();
            }
        };
        Exception failed = assertThrows(Exception.class,
                () -> invoke("negotiateLeLinkParameters", HANDLE));
        assertTrue(failed.getMessage().contains("Watch disconnected during LE link negotiation"));
        assertFalse(session.leConfig.isFallbackArmed());
    }

    @Test public void disabledLeLinkNegotiationPropertyPreservesCapabilitiesAndSkipsTuning() throws Exception {
        String previous = System.getProperty("watch.le.link.negotiation");
        System.setProperty("watch.le.link.negotiation", "false");
        try {
            controller.commandHandler = (opcode, cmd) -> {
                if (opcode == HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT) {
                    emitComplete(opcode, 0x00);
                } else if (opcode == HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES) {
                    callbacks.hciEventReceived(new byte[]{
                            0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                            0x20, 0x01, 0, 0, 0, 0, 0, 0});
                } else if (opcode == HciCodec.OPCODE_LE_SET_EVENT_MASK) {
                    emitComplete(opcode, 0x00);
                } else {
                    throw new AssertionError("Unexpected HCI opcode when negotiation disabled: 0x"
                            + Integer.toHexString(opcode));
                }
            };
            invoke("configureLocalLeCapabilities");
            assertTrue(field("localLe2mPhySupported").getBoolean(session));
            assertTrue(field("localLeDataLengthSupported").getBoolean(session));
            assertEquals(List.of(
                    HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT,
                    HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES,
                    HciCodec.OPCODE_LE_SET_EVENT_MASK), controller.sentOpcodes());

            controller.sentCommands.clear();
            invoke("negotiateLeLinkParameters", HANDLE);
            assertTrue(controller.sentOpcodes().isEmpty());
            assertTrue(logs().contains("LE LINK NEGOTIATION SKIPPED:"));
        } finally {
            if (previous == null) {
                System.clearProperty("watch.le.link.negotiation");
            } else {
                System.setProperty("watch.le.link.negotiation", previous);
            }
        }
    }

    @Test public void phyStatus0x3EArmsFallbackAndSkipsDataLength() throws Exception {
        field("localLeDataLengthSupported").setBoolean(session, true);
        field("localLe2mPhySupported").setBoolean(session, true);
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, true, true);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                callbacks.hciEventReceived(new byte[]{0x0F, 0x04, 0x00, 0x01, 0x32, 0x20});
                callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x3E, HANDLE, 0x00, 0x01, 0x01});
            } else {
                throw new AssertionError("Unexpected HCI opcode after PHY 0x3E: 0x"
                        + Integer.toHexString(opcode));
            }
        };

        invoke("negotiateLeLinkParameters", HANDLE);
        assertTrue(session.leConfig.isFallbackArmed());
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                HciCodec.OPCODE_LE_SET_PHY), controller.sentOpcodes());
        assertTrue(logs().contains("LE LINK NEGOTIATION DONE:"));
        assertTrue(logs().contains("fallback=0x3E"));
    }

    @Test public void disconnect0x3EDuringAllNegotiationStagesArmsFallbackAndResetsDefaults() throws Exception {
        // 1. sendOptionalCommandStatus(0x2032)
        runDisconnectFallbackCase(
                (opcode, cmd) -> {
                    if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                        disconnectWithReason(0x3E);
                    } else {
                        emitComplete(opcode, 0x00);
                    }
                },
                () -> session.leConfig.sendOptionalCommandStatus(
                        HciCodec.OPCODE_LE_SET_PHY,
                        HciCodec.buildLeSetPhyParameters(HANDLE, 0, HciCodec.LE_PHY_2M_BIT, HciCodec.LE_PHY_2M_BIT, 0),
                        HANDLE),
                true);

        // 2. awaitObservedLeEvent(PHY_UPDATE)
        runDisconnectFallbackCase(
                (opcode, cmd) -> {
                    if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                        emitStatus(opcode, 0x00);
                        emitRemoteFeatures(0x00, true, true);
                    } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                        callbacks.hciEventReceived(new byte[]{0x0F, 0x04, 0x00, 0x01, 0x32, 0x20});
                        disconnectWithReason(0x3E);
                    } else {
                        emitComplete(opcode, 0x00);
                    }
                },
                () -> invoke("negotiateLeLinkParameters", HANDLE),
                true);

        // 3. sendOptionalCommandComplete(0x2022)
        runDisconnectFallbackCase(
                (opcode, cmd) -> {
                    if (opcode == HciCodec.OPCODE_LE_SET_DATA_LENGTH) {
                        disconnectWithReason(0x3E);
                    } else {
                        emitComplete(opcode, 0x00);
                    }
                },
                () -> session.leConfig.sendOptionalCommandComplete(
                        HciCodec.OPCODE_LE_SET_DATA_LENGTH,
                        HciCodec.buildLeSetDataLengthParameters(HANDLE, 251, 2120),
                        HANDLE),
                true);

        // 4. awaitObservedLeEvent(DATA_LENGTH_CHANGE)
        runDisconnectFallbackCase(
                (opcode, cmd) -> {
                    if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                        emitStatus(opcode, 0x00);
                        emitRemoteFeatures(0x00, true, true);
                    } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                        callbacks.hciEventReceived(new byte[]{0x0F, 0x04, 0x00, 0x01, 0x32, 0x20});
                        callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x00, HANDLE, 0x00, 0x02, 0x02});
                    } else if (opcode == HciCodec.OPCODE_LE_SET_DATA_LENGTH) {
                        emitComplete(opcode, 0x00);
                        disconnectWithReason(0x3E);
                    } else {
                        emitComplete(opcode, 0x00);
                    }
                },
                () -> invoke("negotiateLeLinkParameters", HANDLE),
                true);

        // Non-0x3E disconnect (reason=0x13) must NOT arm fallback or reset controller defaults.
        runDisconnectFallbackCase(
                (opcode, cmd) -> {
                    if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                        disconnectWithReason(0x13);
                    } else {
                        emitComplete(opcode, 0x00);
                    }
                },
                () -> session.leConfig.sendOptionalCommandStatus(
                        HciCodec.OPCODE_LE_SET_PHY,
                        HciCodec.buildLeSetPhyParameters(HANDLE, 0, HciCodec.LE_PHY_2M_BIT, HciCodec.LE_PHY_2M_BIT, 0),
                        HANDLE),
                false);
    }

    @Test public void nextPacketLogsDisconnectionCompleteOnce() throws Exception {
        disconnectWithReason(0x13);
        Method nextPacket = HalTransportSession.class.getDeclaredMethod("nextPacket", long.class);
        nextPacket.setAccessible(true);
        nextPacket.invoke(session, BridgeClock.elapsedRealtime() + 500L);
        String logText = logs();
        String marker = "HCI DISCONNECTION COMPLETE:";
        int first = logText.indexOf(marker);
        assertTrue("Expected disconnection log", first >= 0);
        assertEquals("Expected single disconnection log", -1, logText.indexOf(marker, first + marker.length()));
    }

    @FunctionalInterface
    private interface ThrowingVoid {
        void run() throws Exception;
    }

    private void runDisconnectFallbackCase(
            java.util.function.BiConsumer<Integer, byte[]> handler,
            ThrowingVoid action,
            boolean expectFallback) throws Exception {
        initSession();
        field("localLeDataLengthSupported").setBoolean(session, true);
        field("localLe2mPhySupported").setBoolean(session, true);
        controller.commandHandler = handler;
        Exception error = assertThrows(Exception.class, action::run);
        assertTrue(error.getMessage(), error instanceof HostException);
        assertEquals(-1, field("connectionHandle").getInt(session));
        assertEquals(expectFallback, session.leConfig.isFallbackArmed());
        if (expectFallback) {
            int dleResetIdx = controller.sentOpcodes().indexOf(HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH);
            int phyResetIdx = controller.sentOpcodes().indexOf(HciCodec.OPCODE_LE_SET_DEFAULT_PHY);
            assertTrue("Expected 0x2024 default reset", dleResetIdx >= 0);
            assertTrue("Expected 0x2031 default reset", phyResetIdx >= 0);
            assertArrayEquals(
                    new byte[]{27, 0x00, 0x48, 0x01},
                    Arrays.copyOfRange(controller.sentCommands.get(dleResetIdx), 3, controller.sentCommands.get(dleResetIdx).length));
            assertArrayEquals(
                    new byte[]{0x00, 0x01, 0x01},
                    Arrays.copyOfRange(controller.sentCommands.get(phyResetIdx), 3, controller.sentCommands.get(phyResetIdx).length));
        } else {
            assertFalse(controller.sentOpcodes().contains(HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH));
            assertFalse(controller.sentOpcodes().contains(HciCodec.OPCODE_LE_SET_DEFAULT_PHY));
        }
    }

    private void disconnectWithReason(int reason) {
        callbacks.hciEventReceived(new byte[]{5, 4, 0, (byte) HANDLE, 0, (byte) reason});
    }

    @Test public void preClearsLegacyLeStateWithSpecCorrectLengthsBeforeScanParameters() throws Exception {
        session.localIdentity = testLocalIdentity();
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_SET_SCAN_ENABLE) {
                assertEquals(5, cmd.length); // 3-byte HCI header + 2-byte {enable, filterDup}
                assertArrayEquals(new byte[]{0x00, 0x00}, Arrays.copyOfRange(cmd, 3, cmd.length));
                emitComplete(opcode, 0x00);
            } else if (opcode == HciCodec.OPCODE_LE_SET_ADVERTISE_ENABLE) {
                assertEquals(4, cmd.length); // 3-byte HCI header + 1-byte {enable}
                assertArrayEquals(new byte[]{0x00}, Arrays.copyOfRange(cmd, 3, cmd.length));
                emitComplete(opcode, 0x0C); // already disabled -> best-effort ignored
            } else if (opcode == HciCodec.OPCODE_LE_CREATE_CONNECTION_CANCEL) {
                assertEquals(3, cmd.length);
                emitComplete(opcode, 0x0C); // no connection pending -> best-effort ignored
            } else if (opcode == HciCodec.OPCODE_LE_SET_SCAN_PARAMETERS) {
                emitComplete(opcode, 0x00);
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        session.configureLeScanParameters();
        assertFalse(session.leExtendedMode);
        assertEquals(List.of(
                HciCodec.OPCODE_LE_SET_SCAN_ENABLE,
                HciCodec.OPCODE_LE_SET_ADVERTISE_ENABLE,
                HciCodec.OPCODE_LE_CREATE_CONNECTION_CANCEL,
                HciCodec.OPCODE_LE_SET_SCAN_PARAMETERS), controller.sentOpcodes());
    }

    @Test public void recoversFromTransient0x0COnScanParametersAfterResetSettle() throws Exception {
        session.localIdentity = testLocalIdentity();
        final int[] scanParamCalls = {0};
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_SET_SCAN_PARAMETERS) {
                int attempt = ++scanParamCalls[0];
                emitComplete(opcode, attempt == 1 ? 0x0C : 0x00);
            } else if (opcode == HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES) {
                callbacks.hciEventReceived(new byte[]{
                        0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                        0x00, 0x00, 0, 0, 0, 0, 0, 0});
            } else if (opcode == HciCodec.OPCODE_LE_CREATE_CONNECTION_CANCEL) {
                emitComplete(opcode, 0x0C);
            } else {
                emitComplete(opcode, 0x00);
            }
        };

        session.configureLeScanParameters();
        assertFalse(session.leExtendedMode);
        assertEquals(2, scanParamCalls[0]);
        assertTrue(controller.sentOpcodes().contains(HciCodec.OPCODE_RESET));
        assertFalse(controller.sentOpcodes().contains(HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_PARAMETERS));
        assertTrue(logs().contains("HCI LE SET SCAN PARAMETERS PASS after HCI Reset settle."));
    }

    @Test public void fallsBackToExtendedLeModeWhenLegacyScanParametersPersistentlyReturn0x0C() throws Exception {
        session.localIdentity = testLocalIdentity();
        final List<byte[]> extendedMasks = new ArrayList<>();
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_SET_SCAN_PARAMETERS) {
                emitComplete(opcode, 0x0C);
            } else if (opcode == HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES) {
                callbacks.hciEventReceived(new byte[]{
                        0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                        0x20, 0x01, 0, 0, 0, 0, 0, 0});
            } else if (opcode == HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH) {
                callbacks.hciEventReceived(new byte[]{
                        0x0E, 0x0C, 0x01, 0x2F, 0x20, 0x00,
                        (byte) 0xFB, 0x00, (byte) 0x48, 0x08,
                        (byte) 0xFB, 0x00, (byte) 0x48, 0x08});
            } else if (opcode == HciCodec.OPCODE_LE_SET_EVENT_MASK) {
                extendedMasks.add(Arrays.copyOfRange(cmd, 3, cmd.length));
                emitComplete(opcode, 0x00);
            } else if (opcode == HciCodec.OPCODE_LE_EXTENDED_CREATE_CONNECTION) {
                assertEquals(29, cmd.length); // 3-byte header + 26-byte extended create params
                callbacks.hciEventReceived(new byte[]{
                        0x0F, 0x04, 0x00, 0x01,
                        (byte) (opcode & 0xFF), (byte) ((opcode >> 8) & 0xFF)});
            } else if (opcode == HciCodec.OPCODE_LE_SET_SCAN_ENABLE
                    || opcode == HciCodec.OPCODE_LE_SET_ADVERTISE_ENABLE
                    || opcode == HciCodec.OPCODE_LE_CREATE_CONNECTION_CANCEL) {
                emitComplete(opcode, 0x0C);
            } else {
                emitComplete(opcode, 0x00);
            }
        };

        session.configureLeScanParameters();
        assertTrue(session.leExtendedMode);
        assertTrue(logs().contains("HCI LE EXTENDED MODE ACTIVE"));
        // Last LE Event Mask must include bits 2 (0x04), 5 (0x20), 9 (0x02), 12 (0x10) alongside DLE/PHY -> 0x6F, 0x1A.
        assertArrayEquals(
                new byte[]{0x6F, 0x1A, 0, 0, 0, 0, 0, 0},
                extendedMasks.get(extendedMasks.size() - 1));
        assertTrue(controller.sentOpcodes().contains(HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_PARAMETERS));

        // Mode-aware scan enable/disable and create connection must use BT 5 extended opcodes.
        controller.sentCommands.clear();
        session.setLeScanEnabled(true);
        assertTrue(session.scanEnabled);
        session.setLeScanEnabled(false);
        assertFalse(session.scanEnabled);
        session.sendLeCreateConnection(
                new byte[]{0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2}, 1, 1);

        assertEquals(List.of(
                HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_ENABLE,
                HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_ENABLE,
                HciCodec.OPCODE_LE_EXTENDED_CREATE_CONNECTION), controller.sentOpcodes());
        assertArrayEquals(
                new byte[]{0x01, 0x00, 0x00, 0x00, 0x00, 0x00},
                Arrays.copyOfRange(controller.sentCommands.get(0), 3, controller.sentCommands.get(0).length));
        assertArrayEquals(
                new byte[]{0x00, 0x00, 0x00, 0x00, 0x00, 0x00},
                Arrays.copyOfRange(controller.sentCommands.get(1), 3, controller.sentCommands.get(1).length));

        // Cleanup must also send Extended Scan Disable when scanEnabled is active in extended mode.
        controller.sentCommands.clear();
        session.initializedByUs = true;
        session.scanEnabled = true;
        session.connectionHandle = -1;
        session.cleanup();
        assertEquals(List.of(HciCodec.OPCODE_LE_SET_EXTENDED_SCAN_ENABLE), controller.sentOpcodes());
        assertFalse(session.leExtendedMode);
    }

    @Test public void skipsLeSetPhyWhenRemoteFeaturesReportNo2mPhy() throws Exception {
        field("localLeDataLengthSupported").setBoolean(session, true);
        field("localLe2mPhySupported").setBoolean(session, true);
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, true, false);
            } else if (opcode == HciCodec.OPCODE_LE_SET_DATA_LENGTH) {
                emitComplete(opcode, 0x00);
                callbacks.hciEventReceived(new byte[]{
                        0x3E, 0x0B, 0x07, HANDLE, 0x00,
                        (byte) 251, 0x00, 0x48, 0x08, (byte) 251, 0x00, 0x48, 0x08});
            } else if (opcode == HciCodec.OPCODE_LE_READ_PHY) {
                assertArrayEquals(new byte[]{HANDLE, 0x00}, Arrays.copyOfRange(cmd, 3, cmd.length));
                emitReadPhyComplete(0x00, HANDLE, 1, 1);
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("negotiateLeLinkParameters", HANDLE);
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                HciCodec.OPCODE_LE_SET_DATA_LENGTH,
                HciCodec.OPCODE_LE_READ_PHY), controller.sentOpcodes());
        assertFalse(session.leConfig.isFallbackArmed());
        String diagnostics = (String) invoke("pairingSmpDiagnostics");
        assertTrue(diagnostics, diagnostics.contains("leRemote={observed=true,status=0x00,edl=true,phy2m=false}"));
        assertTrue(diagnostics, diagnostics.contains("leDle={observed=true,tx=251,rx=251}"));
        assertTrue(diagnostics, diagnostics.contains("leReadPhy={observed=true,tx=1,rx=1}"));
        assertTrue(logs().contains("remote peer does not advertise LE 2M PHY; skipping LE_Set_PHY."));
    }

    @Test public void retriesLeSetPhyWith1mOr2mOnStatus0x11AndFallsBackToReadPhy() throws Exception {
        // (a) MT6653 exact repro: 2M-only returns 0x11, single retry with 1M|2M succeeds.
        field("localLeDataLengthSupported").setBoolean(session, true);
        field("localLe2mPhySupported").setBoolean(session, true);
        final int[] setPhyCalls = {0};
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, true, true);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                int attempt = ++setPhyCalls[0];
                if (attempt == 1) {
                    assertArrayEquals(new byte[]{HANDLE, 0x00, 0x00, 0x02, 0x02, 0x00, 0x00},
                            Arrays.copyOfRange(cmd, 3, cmd.length));
                    emitStatus(opcode, 0x11);
                } else if (attempt == 2) {
                    assertArrayEquals(new byte[]{HANDLE, 0x00, 0x00, 0x03, 0x03, 0x00, 0x00},
                            Arrays.copyOfRange(cmd, 3, cmd.length));
                    emitStatus(opcode, 0x00);
                    callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x00, HANDLE, 0x00, 0x02, 0x02});
                } else {
                    throw new AssertionError("Expected at most 2 LE_Set_PHY attempts");
                }
            } else if (opcode == HciCodec.OPCODE_LE_SET_DATA_LENGTH) {
                emitComplete(opcode, 0x00);
                callbacks.hciEventReceived(new byte[]{
                        0x3E, 0x0B, 0x07, HANDLE, 0x00,
                        (byte) 251, 0x00, 0x48, 0x08, (byte) 251, 0x00, 0x48, 0x08});
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("negotiateLeLinkParameters", HANDLE);
        assertEquals(2, setPhyCalls[0]);
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                HciCodec.OPCODE_LE_SET_PHY,
                HciCodec.OPCODE_LE_SET_PHY,
                HciCodec.OPCODE_LE_SET_DATA_LENGTH), controller.sentOpcodes());
        String diagA = (String) invoke("pairingSmpDiagnostics");
        assertTrue(diagA, diagA.contains("lePhy={observed=true,status=0x00,tx=2,rx=2}"));
        assertTrue(logs().contains("LE_Set_PHY (2M-only) status=0x11; retrying with 1M|2M preference."));

        // (b) When 0x2016 fails (0x01) AND both 0x2032 attempts fail (0x11), leObservedHandle is still -1;
        //     0x2030 (LE_Read_PHY) must bind leObservedHandle and populate leReadPhy in diagnostics.
        initSession();
        field("localLeDataLengthSupported").setBoolean(session, false);
        field("localLe2mPhySupported").setBoolean(session, true);
        assertEquals(-1, field("leObservedHandle").getInt(session));
        setPhyCalls[0] = 0;
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                emitStatus(opcode, 0x01);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                int attempt = ++setPhyCalls[0];
                byte expectedMask = attempt == 1 ? (byte) 0x02 : (byte) 0x03;
                assertArrayEquals(new byte[]{HANDLE, 0x00, 0x00, expectedMask, expectedMask, 0x00, 0x00},
                        Arrays.copyOfRange(cmd, 3, cmd.length));
                emitStatus(opcode, 0x11);
            } else if (opcode == HciCodec.OPCODE_LE_READ_PHY) {
                emitReadPhyComplete(0x00, HANDLE, 1, 1);
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("negotiateLeLinkParameters", HANDLE);
        assertEquals(2, setPhyCalls[0]);
        assertEquals(HANDLE, field("leObservedHandle").getInt(session));
        assertFalse(session.leConfig.isFallbackArmed());
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                HciCodec.OPCODE_LE_SET_PHY,
                HciCodec.OPCODE_LE_SET_PHY,
                HciCodec.OPCODE_LE_READ_PHY), controller.sentOpcodes());
        String diagB = (String) invoke("pairingSmpDiagnostics");
        assertTrue(diagB, diagB.contains("lePhy={observed=false,status=none,tx=-1,rx=-1}"));
        assertTrue(diagB, diagB.contains("leReadPhy={observed=true,tx=1,rx=1}"));
    }

    @Test public void defersRemoteConnParamRequestAndL2capUpdateWhileHciCommandInFlight() throws Exception {
        // (a) 0x3E/0x06 arriving during 0x2016/0x2032 in-flight window must be deferred until depth==0.
        field("localLeDataLengthSupported").setBoolean(session, false);
        field("localLe2mPhySupported").setBoolean(session, true);
        byte[] remoteParamEvent = {
                0x3E, 11, 0x06, (byte) HANDLE, 0x00,
                12, 0, 24, 0, 0, 0, (byte) 0x90, 0x01
        };
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                callbacks.hciEventReceived(remoteParamEvent);
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, false, true);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                emitStatus(opcode, 0x00);
                callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x00, HANDLE, 0x00, 0x02, 0x02});
            } else if (opcode == 0x2021) {
                assertEquals("0x2021 must not be transmitted while HCI commands are in flight",
                        0, session.hciCommandInFlightDepth);
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("negotiateLeLinkParameters", HANDLE);
        assertEquals(0, session.hciCommandInFlightDepth);
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                HciCodec.OPCODE_LE_SET_PHY), controller.sentOpcodes());

        // Next nextPacket() immediately drains deferred 0x3E/0x06 and sends 0x2021.
        callbacks.hciEventReceived(new byte[]{0x13, 0x05, 0x01, (byte) HANDLE, 0x00, 0x00, 0x00});
        session.nextPacket(BridgeClock.elapsedRealtime() + 500L);
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                HciCodec.OPCODE_LE_SET_PHY,
                0x2021), controller.sentOpcodes());

        // (b) Accepted L2CAP CID 0x0005 Connection Parameter Update Request (0x12) under Mode.IOS while
        //     hciCommandInFlightDepth > 0 sends L2CAP 0x13 accept ACL immediately and defers HCI 0x2013.
        initSession();
        session.activeSelectedStrategy = dev.applewatchandroid.bridge.spi.PairingStrategyId.DIRECT_IPSEC_S3;
        Field modeField = HalTransportSession.class.getDeclaredField("configuredLinkPowerMode");
        modeField.setAccessible(true);
        modeField.set(session, WatchLinkPowerPolicy.Mode.IOS);
        session.leLinkScheduler = new WatchLinkPowerPolicy.LeScheduler(WatchLinkPowerPolicy.Mode.IOS);

        session.beginHciCommandInFlight();
        byte[] l2capConnParamReq = {0x12, 0x07, 0x08, 0x00, 12, 0, 24, 0, 0, 0, (byte) 0x90, 0x01};
        peer(BluetoothLinkMaintenance.LE_SIGNALING_CID, l2capConnParamReq);
        callbacks.hciEventReceived(new byte[]{0x13, 0x05, 0x01, (byte) HANDLE, 0x00, 0x00, 0x00});
        session.nextPacket(BridgeClock.elapsedRealtime() + 500L);

        assertEquals(1, controller.sent.size());
        HciCodec.L2capPdu acceptReply = new HciCodec.AclReassembler().accept(controller.sent.get(0));
        assertEquals(BluetoothLinkMaintenance.LE_SIGNALING_CID, acceptReply.destinationCid);
        assertArrayEquals(new byte[]{0x13, 0x07, 0x02, 0x00, 0x00, 0x00}, acceptReply.payload);
        assertTrue("HCI 0x2013 must be deferred while command is in flight",
                controller.sentOpcodes().isEmpty());
        assertTrue(session.hasDeferredLeConnUpdate());
        assertTrue(logs().contains("accepted while HCI command is in flight; deferring HCI 0x2013."));

        session.endHciCommandInFlight();
        callbacks.hciEventReceived(new byte[]{0x13, 0x05, 0x01, (byte) HANDLE, 0x00, 0x00, 0x00});
        session.nextPacket(BridgeClock.elapsedRealtime() + 500L);
        assertFalse(session.hasDeferredLeConnUpdate());
        assertEquals(List.of(0x2013), controller.sentOpcodes());
        assertArrayEquals(
                WatchLinkPowerPolicy.connectionUpdateCommand(
                        HANDLE, new WatchLinkPowerPolicy.LeParameters(12, 24, 0, 400)),
                controller.sentCommands.get(0));
    }

    @Test public void fileFlagDisablesLeLinkNegotiationAndSystemPropertyWins() throws Exception {
        String previous = System.getProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY);
        Path tmpDir = Files.createTempDirectory("le-link-flag-test-");
        try {
            System.clearProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY);
            assertTrue(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));

            Path flagFile = tmpDir.resolve(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_FILE);
            Files.write(flagFile, "off\n".getBytes(StandardCharsets.US_ASCII));
            assertFalse(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));

            Files.write(flagFile, "false".getBytes(StandardCharsets.US_ASCII));
            assertFalse(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));

            Files.write(flagFile, "DISABLED ".getBytes(StandardCharsets.US_ASCII));
            assertFalse(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));

            // System property overrides file.
            System.setProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY, "true");
            assertTrue(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));

            Files.write(flagFile, "true".getBytes(StandardCharsets.US_ASCII));
            System.setProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY, "off");
            assertFalse(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));
            System.setProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY, "disabled");
            assertFalse(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));

            // Oversized (>64 bytes) file is ignored.
            System.clearProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY);
            byte[] oversized = new byte[65];
            Arrays.fill(oversized, (byte) ' ');
            System.arraycopy("false".getBytes(StandardCharsets.US_ASCII), 0, oversized, 0, 5);
            Files.write(flagFile, oversized);
            assertTrue(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));

            // Symlinks are rejected (NOFOLLOW_LINKS).
            Files.delete(flagFile);
            Path target = tmpDir.resolve("real-flag-target");
            Files.write(target, "false".getBytes(StandardCharsets.US_ASCII));
            Files.createSymbolicLink(flagFile, target);
            assertTrue(HalLeLinkConfigurator.isLeLinkNegotiationConfiguredEnabled(tmpDir));
        } finally {
            if (previous == null) {
                System.clearProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY);
            } else {
                System.setProperty(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_PROPERTY, previous);
            }
            Files.deleteIfExists(tmpDir.resolve(HalLeLinkConfigurator.LE_LINK_NEGOTIATION_FILE));
            Files.deleteIfExists(tmpDir.resolve("real-flag-target"));
            Files.deleteIfExists(tmpDir);
        }
    }

    @Test public void sharedControllerSkipsGlobalLeWritesButKeepsReadMaxDataLength() throws Exception {
        controller.sharesController = true;
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES) {
                callbacks.hciEventReceived(new byte[]{
                        0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                        0x20, 0x01, 0, 0, 0, 0, 0, 0});
            } else if (opcode == HciCodec.OPCODE_LE_SET_EVENT_MASK) {
                emitComplete(opcode, 0x00);
            } else if (opcode == HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH) {
                callbacks.hciEventReceived(new byte[]{
                        0x0E, 0x0C, 0x01, 0x2F, 0x20, 0x00,
                        (byte) 0x80, 0x00, 0x28, 0x04,
                        (byte) 0x80, 0x00, 0x28, 0x04});
            } else if (opcode == HciCodec.OPCODE_LE_READ_REMOTE_FEATURES) {
                emitStatus(opcode, 0x00);
                emitRemoteFeatures(0x00, true, true);
            } else if (opcode == HciCodec.OPCODE_LE_SET_PHY) {
                emitStatus(opcode, 0x00);
                callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x00, HANDLE, 0x00, 0x02, 0x02});
            } else if (opcode == HciCodec.OPCODE_LE_SET_DATA_LENGTH) {
                assertArrayEquals(new byte[]{HANDLE, 0x00, (byte) 0x80, 0x00, 0x28, 0x04},
                        Arrays.copyOfRange(cmd, 3, cmd.length));
                emitComplete(opcode, 0x00);
                callbacks.hciEventReceived(new byte[]{
                        0x3E, 0x0B, 0x07, HANDLE, 0x00,
                        (byte) 0x80, 0x00, 0x28, 0x04, (byte) 0x80, 0x00, 0x28, 0x04});
            } else {
                throw new AssertionError("Unexpected shared-controller HCI opcode: 0x"
                        + Integer.toHexString(opcode));
            }
        };

        invoke("configureLocalLeCapabilities");
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES,
                HciCodec.OPCODE_LE_SET_EVENT_MASK,
                HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH), controller.sentOpcodes());
        assertEquals(128, field("preferredLeTxOctets").getInt(session));
        assertEquals(1064, field("preferredLeTxTimeUs").getInt(session));

        // resetControllerLeDefaultsAfterFallback must be a no-op on shared controllers.
        controller.sentCommands.clear();
        session.leConfig.resetControllerLeDefaultsAfterFallback();
        assertTrue(controller.sentOpcodes().isEmpty());

        // Per-handle negotiation still runs and uses the clamped 0x202F values.
        invoke("negotiateLeLinkParameters", HANDLE);
        assertEquals(List.of(
                HciCodec.OPCODE_LE_READ_REMOTE_FEATURES,
                HciCodec.OPCODE_LE_SET_PHY,
                HciCodec.OPCODE_LE_SET_DATA_LENGTH), controller.sentOpcodes());
    }

    @Test public void fallsBackToBaseLeEventMaskWhenBt40ControllerRejectsRichMask() throws Exception {
        final List<byte[]> masks = new ArrayList<>();
        controller.commandHandler = (opcode, cmd) -> {
            if (opcode == HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT) {
                emitComplete(opcode, 0x01);
            } else if (opcode == HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES) {
                callbacks.hciEventReceived(new byte[]{
                        0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                        0x00, 0x00, 0, 0, 0, 0, 0, 0});
            } else if (opcode == HciCodec.OPCODE_LE_SET_EVENT_MASK) {
                masks.add(Arrays.copyOfRange(cmd, 3, cmd.length));
                emitComplete(opcode, masks.size() == 1 ? 0x11 : 0x00);
            } else {
                throw new AssertionError("Unexpected HCI opcode: 0x" + Integer.toHexString(opcode));
            }
        };

        invoke("configureLocalLeCapabilities");
        assertFalse(field("localLeDataLengthSupported").getBoolean(session));
        assertFalse(field("localLe2mPhySupported").getBoolean(session));
        assertEquals(2, masks.size());
        assertArrayEquals(new byte[]{0x2F, 0x00, 0, 0, 0, 0, 0, 0}, masks.get(0));
        assertArrayEquals(new byte[]{0x03, 0x00, 0, 0, 0, 0, 0, 0}, masks.get(1));
        assertEquals(List.of(
                HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT,
                HciCodec.OPCODE_LE_READ_LOCAL_SUPPORTED_FEATURES,
                HciCodec.OPCODE_LE_SET_EVENT_MASK,
                HciCodec.OPCODE_LE_SET_EVENT_MASK), controller.sentOpcodes());
    }

    @Test public void awaitSmpPduLogsUnexpectedHciEventsWithoutPayloadBytes() throws Exception {
        sendRequest();
        // sendRequest() already enqueues a real NOCP (0x13) for the sent ACL packet; also verify
        // already-logged LE PHY Update Complete (0x3E/0x0C) does NOT emit SMP WAIT HCI EVENT.
        callbacks.hciEventReceived(new byte[]{0x3E, 0x06, 0x0C, 0x00, (byte) HANDLE, 0x00, 0x02, 0x02});
        // Vendor event (0xFF) with recognizable sentinel payload bytes that must NEVER appear in logs.
        callbacks.hciEventReceived(new byte[]{
                (byte) 0xFF, 0x06, (byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF, (byte) 0xCA, (byte) 0xFE});
        // LE Meta event (0x3E) with subevent 0x02 and sentinel bytes.
        callbacks.hciEventReceived(new byte[]{
                0x3E, 0x05, 0x02, (byte) 0xAA, (byte) 0xBB, (byte) 0xCC, (byte) 0xDD});
        // Unexpected Command Complete (0x0E) for opcode 0x2020 with status 0x12.
        callbacks.hciEventReceived(new byte[]{0x0E, 0x04, 0x01, 0x20, 0x20, 0x12});
        // Unexpected Command Status (0x0F) for opcode 0x2013 with status 0x0C.
        callbacks.hciEventReceived(new byte[]{0x0F, 0x04, 0x0C, 0x01, 0x13, 0x20});

        Exception timeout = assertThrows(Exception.class,
                () -> await(BluetoothSmpCodec.PAIRING_RESPONSE, 40));
        assertTrue(timeout.getMessage(), timeout.getMessage().contains("timed out after 40 ms"));
        String logText = logs();
        assertTrue(logText, logText.contains(
                "SMP WAIT HCI EVENT: phase=SMP test response code=0xFF len=8; payload bytes logged=false."));
        assertTrue(logText, logText.contains(
                "SMP WAIT HCI EVENT: phase=SMP test response code=0x3E subevent=0x02 len=7; payload bytes logged=false."));
        assertTrue(logText, logText.contains(
                "SMP WAIT HCI EVENT: phase=SMP test response code=0x0E len=6 cmd=0x2020 status=0x12; payload bytes logged=false."));
        assertTrue(logText, logText.contains(
                "SMP WAIT HCI EVENT: phase=SMP test response code=0x0F len=6 cmd=0x2013 status=0x0C; payload bytes logged=false."));
        assertFalse(logText, logText.contains("code=0x13"));
        assertFalse(logText, logText.contains("subevent=0x0C"));
        assertFalse(logText, logText.contains("DE AD"));
        assertFalse(logText, logText.contains("DEAD"));
        assertFalse(logText, logText.contains("BE EF"));
        assertFalse(logText, logText.contains("AA BB"));
        assertFalse(logText, logText.contains("AABB"));
    }

    private void emitComplete(int opcode, int status) {
        callbacks.hciEventReceived(new byte[]{
                0x0E, 0x04, 0x01,
                (byte) (opcode & 0xFF), (byte) ((opcode >> 8) & 0xFF),
                (byte) status
        });
    }

    private void emitStatus(int opcode, int status) {
        callbacks.hciEventReceived(new byte[]{
                0x0F, 0x04, (byte) status, 0x01,
                (byte) (opcode & 0xFF), (byte) ((opcode >> 8) & 0xFF)
        });
    }

    private void emitRemoteFeatures(int status, boolean edl, boolean phy2m) {
        callbacks.hciEventReceived(new byte[]{
                0x3E, 12, 0x04, (byte) status,
                (byte) HANDLE, 0x00,
                (byte) (edl ? 0x20 : 0x00),
                (byte) (phy2m ? 0x01 : 0x00),
                0, 0, 0, 0, 0, 0
        });
    }

    private void emitReadPhyComplete(int status, int handle, int txPhy, int rxPhy) {
        callbacks.hciEventReceived(new byte[]{
                0x0E, 0x08, 0x01, 0x30, 0x20, (byte) status,
                (byte) (handle & 0xFF), (byte) ((handle >> 8) & 0xFF),
                (byte) txPhy, (byte) rxPhy
        });
    }

    private static BluetoothLocalIdentity testLocalIdentity() {
        return BluetoothLocalIdentity.create(
                new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1},
                new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16});
    }

    @Test public void awaitBtClOpcodeHandlesPipeCapabilityExchangeAndRetransmits() throws Exception {
        byte[] serviceAdded = HciCodec.buildServiceAddedPdu(
                11, 0x18B3L, HciCodec.terminusLinkService());
        byte[] capExchange = new byte[]{
                (byte) 0x90, 0x08, 0x00, 0x4C, 0x00, 0x3D, 0x00, 0x30, 0x0A, (byte) 0xD2, 0x07
        };
        byte[] commonServices = HciCodec.buildCommonServicesPdu(
                11, 0x18B3L, List.of(HciCodec.TERMINUS_LINK_SERVICE_ID));
        controller.afterWrite = () -> {
            long btClCount = controller.sent.stream()
                    .filter(pkt -> pkt.length >= 9 && (pkt[6] & 0xFF) == HciCodec.BT_CL_SIGNALING_CID)
                    .count();
            if (btClCount == 1) {
                try {
                    callbacks.aclDataReceived(HciCodec.buildAclL2cap(
                            HANDLE, HciCodec.BT_CL_SIGNALING_CID, commonServices));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }
        };
        callbacks.aclDataReceived(HciCodec.buildAclL2cap(
                HANDLE, HciCodec.BT_CL_SIGNALING_CID, capExchange));
        HciCodec.BtClPdu pdu = session.awaitBtClOpcode(
                HciCodec.BT_CL_SIGNALING_CID,
                HciCodec.BT_CL_COMMON_SERVICES,
                11,
                0x18B3L,
                serviceAdded,
                2_000L);
        assertEquals(HciCodec.BT_CL_COMMON_SERVICES, pdu.opcode);
        assertEquals(List.of(HciCodec.TERMINUS_LINK_SERVICE_ID), HciCodec.parseCommonServices(pdu));
        assertTrue(logs().contains("BT_CL PIPE CAPABILITY EXCHANGE RX: len=8"));
        assertTrue(logs().contains("BT_CL POST_CAP_RETRANSMIT"));
    }

    private static final class FakeController implements BluetoothController {
        private final List<byte[]> sent = new ArrayList<>();
        private final List<byte[]> sentCommands = new ArrayList<>();
        private Callbacks callbacks;
        private boolean failWrite;
        private boolean sharesController;
        private Runnable afterWrite;
        private java.util.function.BiConsumer<Integer, byte[]> commandHandler;
        @Override public void initialize(Callbacks callbacks) { this.callbacks = callbacks; }
        @Override public boolean sharesController() { return sharesController; }
        @Override public void sendHciCommand(byte[] bytes) {
            byte[] copy = bytes.clone();
            sentCommands.add(copy);
            if (commandHandler != null && copy.length >= 3) {
                int opcode = (copy[0] & 0xFF) | ((copy[1] & 0xFF) << 8);
                commandHandler.accept(opcode, copy);
            }
        }
        private List<Integer> sentOpcodes() {
            List<Integer> opcodes = new ArrayList<>();
            for (byte[] cmd : sentCommands) {
                if (cmd.length >= 2) {
                    opcodes.add((cmd[0] & 0xFF) | ((cmd[1] & 0xFF) << 8));
                }
            }
            return opcodes;
        }
        @Override public void close() { }
        @Override public void sendAclData(byte[] bytes) throws IOException {
            if (failWrite) throw new IOException("synthetic controller write failure");
            sent.add(bytes.clone());
            callbacks.hciEventReceived(new byte[]{0x13, 5, 1, (byte) HANDLE, 0, 1, 0});
            if (afterWrite != null) afterWrite.run();
        }
        private List<L2capErtmCodec.Frame> sentTerminusFrames() {
            HciCodec.AclReassembler decoder = new HciCodec.AclReassembler();
            List<L2capErtmCodec.Frame> frames = new ArrayList<>();
            for (byte[] packet : sent) {
                HciCodec.L2capPdu pdu = decoder.accept(packet);
                if (pdu != null && pdu.destinationCid == 0x0041) {
                    frames.add(L2capErtmCodec.decode(HciCodec.TERMINUS_LOCAL_CID, pdu.payload, false));
                }
            }
            return frames;
        }
        private List<L2capErtmCodec.Frame> sentTerminusIFrames() {
            List<L2capErtmCodec.Frame> iFrames = new ArrayList<>();
            for (L2capErtmCodec.Frame frame : sentTerminusFrames()) {
                if (!frame.supervisory) iFrames.add(frame);
            }
            return iFrames;
        }
        private List<Integer> sentTerminusRrReqSeqs() {
            List<Integer> reqSeqs = new ArrayList<>();
            for (L2capErtmCodec.Frame frame : sentTerminusFrames()) {
                if (frame.supervisory && frame.supervisoryFunction == L2capErtmCodec.SUPERVISORY_RR) {
                    reqSeqs.add(frame.requestSequence);
                }
            }
            return reqSeqs;
        }
        private int smpRequests() {
            HciCodec.AclReassembler decoder = new HciCodec.AclReassembler();
            int requests = 0;
            for (byte[] packet : sent) {
                HciCodec.L2capPdu pdu = decoder.accept(packet);
                if (pdu != null && pdu.destinationCid == BluetoothSmpCodec.FIXED_CID
                        && (pdu.payload[0] & 255) == BluetoothSmpCodec.PAIRING_REQUEST) requests++;
            }
            return requests;
        }
    }
}
