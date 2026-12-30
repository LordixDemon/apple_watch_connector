package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public final class BluetoothLinkAndRouterTest {

    // --- BluetoothFixedChannelRouterTest ---

    @Test public void attDiscoveryIsAnsweredWhileTheCallerWaitsForIke() throws Exception {
            var router = new BluetoothFixedChannelRouter();
            var server = new BluetoothLinkMaintenance.AttServer(request -> new byte[]{1,request[0],1,0,10});
            List<byte[]> replies = new ArrayList<>();
            byte[] request = {0x10,1,0,(byte)255,(byte)255,0,0x28};
            for (byte[] acl : HciCodec.buildAclL2capFragments(1,4,request,5)) {
                assertTrue(router.accept(acl,1,p -> replies.add(server.accept(p.connectionHandle,p.payload))));
            }
            assertEquals(1,replies.size());
            assertArrayEquals(new byte[]{1,0x10,1,0,10},replies.get(0));
        }

    @Test public void ikeAndSmpKeepTheirOriginalAclFramingAndBytes() throws Exception {
            var router = new BluetoothFixedChannelRouter();
            for (int cid : new int[]{0x40,0x41,6,0x3a}) {
                byte[] payload = new byte[300]; Arrays.fill(payload,(byte)cid);
                var owner = new HciCodec.AclReassembler();
                HciCodec.L2capPdu received = null;
                for (byte[] acl : HciCodec.buildAclL2capFragments(1,cid,payload,251)) {
                    byte[] original = acl.clone();
                    assertFalse(router.accept(acl,1,p -> fail("Owner traffic was consumed")));
                    assertArrayEquals(original,acl);
                    received = owner.accept(acl);
                }
                assertNotNull(received);
                assertEquals(cid,received.destinationCid);
                assertArrayEquals(payload,received.payload);
            }
        }

    @Test public void fixedPayloadIsWipedAndResetDoesNotStealLaterContinuations() throws Exception {
            var router = new BluetoothFixedChannelRouter();
            List<byte[]> delivered = new ArrayList<>();
            assertTrue(router.accept(HciCodec.buildAclL2cap(1,4,new byte[]{0x1d,8,0}),1,p -> delivered.add(p.payload)));
            assertArrayEquals(new byte[3],delivered.get(0));
            var fragments = HciCodec.buildAclL2capFragments(1,4,new byte[20],8);
            assertTrue(router.accept(fragments.get(0),1,p -> fail("Premature delivery")));
            router.reset();
            assertFalse(router.accept(fragments.get(1),1,p -> fail("Orphan continuation consumed")));
            assertFalse(router.accept(HciCodec.buildAclL2cap(2,4,new byte[]{2,23,0}),1,p -> fail("Other handle consumed")));
        }

    @Test public void leSignalingAlsoWorksBeforeNormalRegistration() throws Exception {
            var router = new BluetoothFixedChannelRouter();
            List<byte[]> replies = new ArrayList<>();
            byte[] request = {0x12,7,8,0,6,0,12,0,0,0,100,0};
            assertTrue(router.accept(HciCodec.buildAclL2cap(1,5,request),1,p -> replies.addAll(BluetoothLinkMaintenance.leSignalingReplies(p.payload))));
            assertArrayEquals(new byte[]{0x13,7,2,0,1,0},replies.get(0));
        }

    @Test public void attClientResponsesPassThroughWhenClientActiveWhileServerRequestsAreAnswered() throws Exception {
            var router = new BluetoothFixedChannelRouter();
            var server = new BluetoothLinkMaintenance.AttServer(request -> new byte[]{1, request[0], 1, 0, 10});
            router.setAttClientActive(true);

            // Multi-fragment ATT Read By Group Type Response (0x11) must NOT be swallowed by fixed router.
            byte[] attClientResponse = new byte[22];
            attClientResponse[0] = 0x11;
            attClientResponse[1] = 20;
            attClientResponse[2] = 0x20;
            attClientResponse[4] = 0x24;
            var clientOwner = new HciCodec.AclReassembler();
            HciCodec.L2capPdu received = null;
            for (byte[] acl : HciCodec.buildAclL2capFragments(1, BluetoothLinkMaintenance.ATT_CID, attClientResponse, 10)) {
                assertFalse("ATT client response fragment must pass through to GattAttClient",
                        router.accept(acl, 1, p -> fail("Client response was swallowed by AttServer")));
                received = clientOwner.accept(acl);
            }
            assertNotNull(received);
            assertEquals(BluetoothLinkMaintenance.ATT_CID, received.destinationCid);
            assertArrayEquals(attClientResponse, received.payload);

            // Single-fragment ATT Exchange MTU Response (0x03) and Write Response (0x13) also pass through.
            assertFalse(router.accept(HciCodec.buildAclL2cap(1, 4, new byte[]{0x03, (byte) 185, 0x00}), 1,
                    p -> fail("MTU response swallowed")));
            assertFalse(router.accept(HciCodec.buildAclL2cap(1, 4, new byte[]{0x13}), 1,
                    p -> fail("Write response swallowed")));

            // Watch-initiated ATT Server request (0x02 Exchange MTU Request) is STILL answered concurrently!
            List<byte[]> serverReplies = new ArrayList<>();
            assertTrue(router.accept(HciCodec.buildAclL2cap(1, 4, new byte[]{0x02, (byte) 185, 0x00}), 1,
                    p -> serverReplies.add(server.accept(p.connectionHandle, p.payload))));
            assertEquals(1, serverReplies.size());
            assertArrayEquals(new byte[]{0x03, (byte) 251, 0x00}, serverReplies.get(0));

            // When client scope closes, stray late ATT responses are once again swallowed by fixed router.
            router.setAttClientActive(false);
            assertTrue(router.accept(HciCodec.buildAclL2cap(1, 4, new byte[]{0x13}), 1,
                    p -> assertNull(server.accept(p.connectionHandle, p.payload))));
        }

    // --- BluetoothLinkMaintenanceTest ---

    @Test public void indicationIsConfirmedWithoutExposingOrProcessingItsValue() throws Exception {
            var server = new BluetoothLinkMaintenance.AttServer(request -> { throw new AssertionError("not a database read"); });
            assertArrayEquals(new byte[]{0x1e}, server.accept(1, new byte[]{0x1d, 8, 0, 1, 0, (byte)255, (byte)255}));
            assertNull(server.accept(1, new byte[]{0x1b, 8, 0, 99}));
            assertNull(server.accept(1, new byte[]{0x1e}));
        }

    @Test public void lateResponsesNeverLaunchDiscoveryOrTriggerAnErrorResponseLoop() throws Exception {
            var server = new BluetoothLinkMaintenance.AttServer(request -> { throw new AssertionError("late response reached legacy code"); });
            for (int opcode : new int[]{1,3,5,7,9,11,13,15,17,19,23,25,27,30,0xd2}) {
                assertNull(server.accept(1, new byte[]{(byte)opcode, 1, 0, 0}));
            }
        }

    @Test public void mtuExchangeAndDiscoveryResponsesRespectTheNegotiatedLimit() throws Exception {
            byte[] groups = new byte[26]; groups[0] = 0x11; groups[1] = 6;
            var server = new BluetoothLinkMaintenance.AttServer(request -> groups.clone());
            byte[] request = {0x10,1,0,(byte)255,(byte)255,0,0x28};
            assertEquals(20, server.accept(1, request).length); // Three complete 6-byte entries fit in MTU23.
            assertArrayEquals(new byte[]{3,(byte)251,0}, server.accept(1, new byte[]{2,(byte)251,0}));
            assertEquals(26, server.accept(1, request).length);
            server.reset();
            assertEquals(20, server.accept(1, request).length);
            assertArrayEquals(new byte[]{1,2,0,0,4}, server.accept(1, new byte[]{2,1,0}));
        }

    @Test public void cccdWriteIsAcknowledgedOnlyAfterValidationAndIsReadable() throws Exception {
            var server = new BluetoothLinkMaintenance.AttServer(request -> { throw new AssertionError("CCCD handled locally"); });
            assertArrayEquals(new byte[]{0x13}, server.accept(1,new byte[]{0x12,9,0,2,0}));
            assertArrayEquals(new byte[]{0x0b,2,0}, server.accept(1,new byte[]{0x0a,9,0}));
            assertArrayEquals(new byte[]{1,0x12,9,0,0x13}, server.accept(1,new byte[]{0x12,9,0,3,0}));
            assertArrayEquals(new byte[]{1,0x12,8,0,3}, server.accept(1,new byte[]{0x12,8,0,1,0}));
            assertNull(server.accept(1,new byte[]{0x52,20,0,1,0}));
            assertArrayEquals(new byte[]{0x0b,1,0}, server.accept(1,new byte[]{0x0a,20,0}));
            assertArrayEquals(new byte[]{0x0b,0,0}, server.accept(2,new byte[]{0x0a,9,0}));
        }

    @Test public void malformedAndUnsupportedRequestsReceiveBoundedErrors() throws Exception {
            var server = new BluetoothLinkMaintenance.AttServer(request -> { throw new AssertionError("invalid request delegated"); });
            assertArrayEquals(new byte[]{1,4,1,0,4}, server.accept(1,new byte[]{4,1,0}));
            assertArrayEquals(new byte[]{1,8,0,0,1}, server.accept(1,new byte[]{8,0,0,3,0,3,0x28}));
            assertArrayEquals(new byte[]{1,0x16,7,0,6}, server.accept(1,new byte[]{0x16,7,0,0,0}));
            assertNull(server.accept(1,new byte[]{0x1d}));
            assertNull(server.accept(1,new byte[0]));
        }

    @Test public void leParameterRequestReceivesExplicitRejectionWithItsIdentifier() {
            byte[] request = {0x12,0x37,8,0,6,0,12,0,0,0,100,0};
            var replies = BluetoothLinkMaintenance.leSignalingReplies(request);
            assertEquals(1,replies.size());
            assertArrayEquals(new byte[]{0x13,0x37,2,0,1,0},replies.get(0));
            assertTrue(BluetoothLinkMaintenance.leSignalingReplies(replies.get(0)).isEmpty());
        }

    @Test public void signalingRepliesAndCreditsDoNotCreateRejectLoops() {
            for (int opcode : new int[]{1,7,0x13,0x15,0x16,0x18,0x1a}) {
                assertTrue(BluetoothLinkMaintenance.leSignalingReplies(new byte[]{(byte)opcode,3,0,0}).isEmpty());
            }
            var replies = BluetoothLinkMaintenance.leSignalingReplies(new byte[]{8,9,2,0,1,2,0x14,10,0,0});
            assertEquals(2,replies.size());
            assertArrayEquals(new byte[]{1,9,2,0,0,0},replies.get(0));
            assertArrayEquals(new byte[]{1,10,2,0,0,0},replies.get(1));
            assertTrue(BluetoothLinkMaintenance.leSignalingReplies(new byte[]{0x12,1,8,0}).isEmpty());
            assertTrue(BluetoothLinkMaintenance.leSignalingReplies(new byte[1025]).isEmpty());
        }

    @Test public void controllerParameterRequestIsAnsweredOnlyForTheActiveHandle() {
            byte[] event = {0x3e,11,6,0x37,0,6,0,12,0,0,0,100,0};
            assertArrayEquals(new byte[]{0x21,0x20,3,0x37,0,0x3b},
                    BluetoothLinkMaintenance.remoteParameterRequestRejection(event,0x37));
            assertNull(BluetoothLinkMaintenance.remoteParameterRequestRejection(event,0x38));
            assertNull(BluetoothLinkMaintenance.remoteParameterRequestRejection(Arrays.copyOf(event,12),0x37));
            event[2] = 5;
            assertNull(BluetoothLinkMaintenance.remoteParameterRequestRejection(event,0x37));
        }

    @Test public void remoteParameterRequestMasksReservedUpperHandleBitsInBothReplies() {
            byte[] rejectEvent = {0x3e, 11, 6, 0x37, (byte) 0xF0, 6, 0, 12, 0, 0, 0, 100, 0};
            assertArrayEquals(new byte[]{0x21, 0x20, 3, 0x37, 0x00, 0x3b},
                    BluetoothLinkMaintenance.remoteParameterRequestRejection(rejectEvent, 0x37));
            assertArrayEquals(new byte[]{0x21, 0x20, 3, 0x37, 0x00, 0x3b},
                    WatchLinkPowerPolicy.remoteParameterRequestAnswer(rejectEvent, 0x37));

            byte[] acceptEvent = {0x3e, 11, 6, 0x37, (byte) 0xF0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1};
            assertArrayEquals(
                    new byte[]{0x20, 0x20, 14, 0x37, 0x00, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1, 0, 0, 0, 0},
                    WatchLinkPowerPolicy.remoteParameterRequestAnswer(acceptEvent, 0x37));
        }
}
