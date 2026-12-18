package dev.applewatchandroid.bridge.transport;

import dev.applewatchandroid.bridge.BridgeClock;
import dev.applewatchandroid.bridge.BridgeCoreCodecs;
import dev.applewatchandroid.bridge.HostException;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Contract tests for {@link BtClControlPlane}: {@code BT_CL} {@code v<8} ({@code version=6})
 * short-length framing and {@code v>=8} ({@code version=11}) 2-byte-length framing, companion-
 * and Watch-initiated {@code REMOTE_SERVICES} / {@code SERVICE_ADDED} / {@code CREATE_CHANNEL},
 * {@code TIME_SYNC_REQUEST}, {@code SERVICE_REMOVED}, {@code SIGNALING_ERROR 0x05} retry, and
 * per-service FCS capability tracking.
 */
public final class BtClControlPlaneTest {

    @Test
    public void btClVersion6UsesShort1ByteLengthsAcrossHandshakeRetryTimeSyncAndOpenChannel()
            throws Exception {
        TestHciTransport transport = new TestHciTransport();
        int[] negotiatedPeerVersion = new int[]{11};
        int[] remoteServicesAttempts = new int[1];
        List<BridgeCoreCodecs.BtClFrame> txFrames = new ArrayList<>();

        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            int op = payload[0] & 0xFF;
            if (op != BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                // Verify companion actually emitted 1-byte length header (headerLength == 2) for version=6!
                assertEquals("BT_CL v<8 must encode 1-byte payload length",
                        payload[1] & 0xFF, payload.length - 2);
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(
                    negotiatedPeerVersion[0], 0L, payload);
            txFrames.add(frame);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                negotiatedPeerVersion[0] = 6;
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x06, 0x01, 0x00, 0x00, 0x00
                });
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                remoteServicesAttempts[0]++;
                if (remoteServicesAttempts[0] == 1) {
                    // 1-byte payload SIGNALING_ERROR 0x05 triggers immediate retry
                    transport.pushWatchAcl(cid, new byte[]{
                            (byte) BridgeCoreCodecs.BT_CL_SIGNALING_ERROR, 0x01, 0x05
                    });
                } else {
                    // v<8 short-length TIME_SYNC_REQUEST (2 bytes: opcode + len=0)
                    transport.pushWatchAcl(cid, new byte[]{
                            (byte) BridgeCoreCodecs.BT_CL_TIME_SYNC_REQUEST, 0x00
                    });
                    // v<8 short-length COMMON_SERVICES([0x0003])
                    transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClCommonServicesPdu(
                            6, 0x01L, List.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID)));
                }
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_CREATE_CHANNEL) {
                BridgeCoreCodecs.BtClCreateChannel cc = BridgeCoreCodecs.parseBtClCreateChannel(frame);
                transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClAcceptChannelPdu(
                        6, 0x01L, 0, cc.serviceId(), 0x0048));
            }
        });

        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            BridgeCoreCodecs.BtClVersion version = cp.exchangeVersion(1000);
            assertEquals(6, version.version());
            assertEquals(0x01L, version.features());
            assertEquals(6, cp.peerVersion());
            assertEquals(0x01L, cp.peerFeatures());

            List<Integer> common = cp.negotiateServices(
                    List.of(BridgeCoreCodecs.idsBtLinkService()), 1000);
            assertEquals(List.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID), common);
            assertEquals(2, remoteServicesAttempts[0]);
            assertTrue(txFrames.stream().anyMatch(f -> f.opcode() == BridgeCoreCodecs.BT_CL_TIME_SYNC_INFO));
            assertTrue(txFrames.stream().anyMatch(f -> f.opcode() == BridgeCoreCodecs.BT_CL_TIME_SYNC_CORRECTION));

            BtClControlPlane.OpenedChannel ch = cp.openChannel(
                    BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID,
                    BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID,
                    false,
                    1000);
            assertEquals(6, ch.peerVersion());
            assertEquals(0x01L, ch.peerFeatures());
            assertEquals(0x0048, ch.remoteCid());
            assertFalse(ch.fcs());
        }
    }

    @Test
    public void companionInitiatedNegotiationWithRetryTimeSyncAndServiceRemoved() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        int[] versionAttempts = new int[1];
        int[] remoteServiceAttempts = new int[1];
        int[] createChannelAttempts = new int[1];
        List<Integer> txOpcodes = new ArrayList<>();

        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0L, payload);
            txOpcodes.add(frame.opcode());
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                versionAttempts[0]++;
                if (versionAttempts[0] == 1) {
                    // Signaling error 0x05 triggers immediate retry
                    transport.pushWatchAcl(cid, new byte[]{
                            (byte) BridgeCoreCodecs.BT_CL_SIGNALING_ERROR, 0x02,
                            (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05
                    });
                } else {
                    transport.pushWatchAcl(cid, new byte[]{
                            (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                            0x0B, 0x21, 0x15, 0x00, 0x00
                    });
                }
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                remoteServiceAttempts[0]++;
                if (remoteServiceAttempts[0] == 1) {
                    // Send TIME_SYNC_REQUEST + SERVICE_REMOVED before answering COMMON_SERVICES
                    transport.pushWatchAcl(cid, new byte[]{
                            (byte) BridgeCoreCodecs.BT_CL_TIME_SYNC_REQUEST, 0x00, 0x00
                    });
                    transport.pushWatchAcl(cid, new byte[]{
                            (byte) BridgeCoreCodecs.BT_CL_SERVICE_REMOVED, 0x02, 0x00,
                            0x01, 0x00
                    });
                    transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClCommonServicesPdu(
                            11, 0x1521L, List.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID)));
                }
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_CREATE_CHANNEL) {
                createChannelAttempts[0]++;
                if (createChannelAttempts[0] == 1) {
                    transport.pushWatchAcl(cid, new byte[]{
                            (byte) BridgeCoreCodecs.BT_CL_SIGNALING_ERROR, 0x02,
                            (byte) BridgeCoreCodecs.BT_CL_CREATE_CHANNEL, 0x05
                    });
                } else {
                    BridgeCoreCodecs.BtClCreateChannel cc = BridgeCoreCodecs.parseBtClCreateChannel(frame);
                    transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClAcceptChannelPdu(
                            11, 0x1521L, 0, cc.serviceId(), 0x0055));
                }
            }
        });

        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane controlPlane = new BtClControlPlane(mux);
            BridgeCoreCodecs.BtClVersion version = controlPlane.exchangeVersion(1000);
            assertEquals(11, version.version());
            assertEquals(0x1521L, version.features());

            List<Integer> common = controlPlane.negotiateServices(
                    List.of(BridgeCoreCodecs.terminusLinkService(), BridgeCoreCodecs.idsBtLinkService()),
                    1500);
            assertEquals(List.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID), common);

            // Time sync (0x71 + 0x72) and remove confirmation (0x07) must have been sent
            assertTrue(txOpcodes.contains(BridgeCoreCodecs.BT_CL_TIME_SYNC_INFO));
            assertTrue(txOpcodes.contains(BridgeCoreCodecs.BT_CL_TIME_SYNC_CORRECTION));
            assertTrue(txOpcodes.contains(BridgeCoreCodecs.BT_CL_REMOVE_CONFIRMATION));

            BtClControlPlane.OpenedChannel ch = controlPlane.openChannel(
                    BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID,
                    BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID,
                    true,
                    1000);
            assertEquals(2, createChannelAttempts[0]);
            assertEquals(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID, ch.serviceId());
            assertEquals(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, ch.localCid());
            assertEquals(0x0055, ch.remoteCid());
            assertEquals(11, ch.peerVersion());
            assertEquals(0x1521L, ch.peerFeatures());
            assertTrue("Should fall back to defaultFcs when peer did not advertise service flags", ch.fcs());
        }
    }

    @Test
    public void handlesWatchInitiatedRemoteServicesServiceAddedCreateChannelAndPropagatesFcs() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        List<BridgeCoreCodecs.BtClFrame> txFrames = new ArrayList<>();

        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0L, payload);
            txFrames.add(frame);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0B, 0x21, 0x15, 0x00, 0x00
                });
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                // Watch proactively sends REMOTE_SERVICES with FCS=true (flags=0x03: ERTM|FCS) for 0x0003
                BridgeCoreCodecs.BtClService watchIdsWithFcs = new BridgeCoreCodecs.BtClService(
                        BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID,
                        1,
                        "com.apple.ids\0".getBytes(StandardCharsets.UTF_8),
                        0x03,
                        true,
                        true);
                BridgeCoreCodecs.BtClService unrelated = new BridgeCoreCodecs.BtClService(
                        0x0099,
                        1,
                        "com.apple.other\0".getBytes(StandardCharsets.UTF_8),
                        0x01,
                        true,
                        false);
                transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClRemoteServicesPdu(
                        11, 0x1521L, List.of(unrelated, watchIdsWithFcs)));
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_CREATE_CHANNEL) {
                // Watch first requests an unrelated service (must be rejected with status=5), then 0x0003
                transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClCreateChannelPdu(
                        11, 0x1521L, 0x0076, 0x0099));
                transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClCreateChannelPdu(
                        11, 0x1521L, 0x0077, BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID));
            }
        });

        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            cp.exchangeVersion(1000);

            List<Integer> common = cp.negotiateServices(
                    List.of(BridgeCoreCodecs.idsBtLinkService()),
                    1000);
            assertEquals(List.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID), common);

            // Verify companion answered Watch's REMOTE_SERVICES with COMMON_SERVICES([0x0003])
            BridgeCoreCodecs.BtClFrame commonReply = txFrames.stream()
                    .filter(f -> f.opcode() == BridgeCoreCodecs.BT_CL_COMMON_SERVICES)
                    .findFirst()
                    .orElseThrow();
            assertEquals(List.of(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID),
                    BridgeCoreCodecs.parseBtClCommonServices(commonReply));

            BtClControlPlane.OpenedChannel ch = cp.openChannel(
                    BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID,
                    BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID,
                    false, // defaultFcs=false, MUST be overridden by peer's fcs=true!
                    1000);
            assertEquals(0x0077, ch.remoteCid());
            assertTrue("Peer's negotiated fcs=true must override defaultFcs=false", ch.fcs());

            List<BridgeCoreCodecs.BtClAcceptChannel> acceptReplies = txFrames.stream()
                    .filter(f -> f.opcode() == BridgeCoreCodecs.BT_CL_ACCEPT_CHANNEL)
                    .map(BridgeCoreCodecs::parseBtClAcceptChannel)
                    .toList();
            assertEquals(2, acceptReplies.size());
            assertEquals(5, acceptReplies.get(0).status());
            assertEquals(0x0099, acceptReplies.get(0).serviceId());
            assertEquals(0, acceptReplies.get(1).status());
            assertEquals(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID, acceptReplies.get(1).serviceId());
            assertEquals(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, acceptReplies.get(1).responderLocalCid());
        }
    }

    @Test
    public void handlesWatchServiceAddedWithFcsFalseAndRetransmitsAfter800Ms() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        int[] remoteServicesCount = new int[1];

        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0B, 0x00, 0x00, 0x00, 0x00
                });
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                remoteServicesCount[0]++;
                if (remoteServicesCount[0] >= 2) {
                    // Watch sends SERVICE_ADDED with flags=0x01 (ERTM=true, FCS=false) after retransmit
                    transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClServiceAddedPdu(
                            11, 0L, BridgeCoreCodecs.terminusLinkService()));
                }
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_CREATE_CHANNEL) {
                transport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClAcceptChannelPdu(
                        11, 0L, 0, BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID, 0x0066));
            }
        });

        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux, 25L);
            cp.exchangeVersion(500);
            List<Integer> common = cp.negotiateServices(
                    List.of(BridgeCoreCodecs.terminusLinkService()),
                    250);
            assertEquals(List.of(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID), common);
            assertTrue("Must have retransmitted REMOTE_SERVICES after retransmit interval", remoteServicesCount[0] >= 2);

            BtClControlPlane.OpenedChannel ch = cp.openChannel(
                    BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID,
                    BridgeCoreCodecs.TERMINUS_LINK_LOCAL_CID,
                    true, // defaultFcs=true overridden by peer SERVICE_ADDED fcs=false!
                    500);
            assertFalse("Peer SERVICE_ADDED fcs=false must override defaultFcs=true", ch.fcs());
        }
    }

    @Test
    public void rejectsImplausiblePeerVersion() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        transport.setOutboundHandler((cid, payload, label) -> {
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        (byte) 0x7F, 0x00, 0x00, 0x00, 0x00
                });
            }
        });
        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            HostException err = assertThrows(HostException.class, () -> cp.exchangeVersion(500));
            assertTrue(err.getMessage().contains("Implausible"));
        }
    }

    @Test
    public void servicePendingSideChannelAnswersTimeSyncAndPreventsQueueOverflow() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        List<Integer> txOpcodes = new ArrayList<>();
        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(9, 0x000008A3L, payload);
            txOpcodes.add(frame.opcode());
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x09, (byte) 0xA3, 0x08, 0x00, 0x00
                });
            }
        });

        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            cp.exchangeVersion(500);
            txOpcodes.clear();

            // Simulate 20 Watch-initiated BT_CL TIME_SYNC_REQUEST frames interleaved with active
            // IDSBTLink traffic (exceeding L2capChannelMux's 16-slot fixed queue if left undrained).
            for (int i = 0; i < 20; i++) {
                transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_TIME_SYNC_REQUEST, 0x00, 0x00
                });
                transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01, 0x02});
                assertTrue(mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-acl") != null);
                cp.servicePendingSideChannel();
            }

            long infoReplies = txOpcodes.stream().filter(op -> op == BridgeCoreCodecs.BT_CL_TIME_SYNC_INFO).count();
            long corrReplies = txOpcodes.stream().filter(op -> op == BridgeCoreCodecs.BT_CL_TIME_SYNC_CORRECTION).count();
            assertEquals("Every Watch TIME_SYNC_REQUEST must receive TIME_SYNC_INFO", 20L, infoReplies);
            assertEquals("Every Watch TIME_SYNC_REQUEST must receive TIME_SYNC_CORRECTION", 20L, corrReplies);
        }
    }

    @Test
    public void serviceRemovedMarksActiveServiceRemovedAndClearsOnReAdd() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(9, 0x000008A3L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x09, (byte) 0xA3, 0x08, 0x00, 0x00
                });
            }
        });
        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            cp.exchangeVersion(500);
            assertFalse(cp.isServiceRemoved(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID));

            // Watch sends BT_CL SERVICE_REMOVED for com.apple.ids (0x0003)
            transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, new byte[]{
                    (byte) BridgeCoreCodecs.BT_CL_SERVICE_REMOVED, 0x02, 0x00, 0x03, 0x00
            });
            transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01, 0x02});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain");
            cp.servicePendingSideChannel();
            assertTrue("isServiceRemoved(0x0003) must become true after Watch SERVICE_REMOVED",
                    cp.isServiceRemoved(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID));

            // If Watch later re-advertises SERVICE_ADDED (0x0003), removed flag clears cleanly
            transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                    BridgeCoreCodecs.buildBtClServiceAddedPdu(9, 0x000008A3L, BridgeCoreCodecs.idsBtLinkService()));
            transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01, 0x03});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-readd");
            cp.servicePendingSideChannel();
            assertFalse("Re-added service must clear isServiceRemoved",
                    cp.isServiceRemoved(BridgeCoreCodecs.IDS_BT_LINK_SERVICE_ID));
        }
    }

    @Test
    public void negotiatesClinkAndLogsControlSideChannelOpcodesWithoutSecretLeaks() throws Exception {
        TestHciTransport loggingTransport = new TestHciTransport();
        loggingTransport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0x18B3L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                loggingTransport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0B, (byte) 0xB3, 0x18, 0x00, 0x00
                });
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                // Inject 0x90 control PDU right before COMMON_SERVICES
                loggingTransport.pushWatchAcl(cid, new byte[]{
                        (byte) 0x90, 0x08, 0x00, 0x4C, 0x00, 0x3D, 0x00, 0x30, 0x0A, (byte) 0xD2, 0x07
                });
                loggingTransport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClCommonServicesPdu(
                        11, 0x18B3L, List.of(
                                BridgeCoreCodecs.CLINK_SERVICE_ID,
                                BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID)));
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_CREATE_CHANNEL) {
                BridgeCoreCodecs.BtClCreateChannel cc = BridgeCoreCodecs.parseBtClCreateChannel(frame);
                int rcid = cc.serviceId() == BridgeCoreCodecs.CLINK_SERVICE_ID ? 0x0051 : 0x0052;
                loggingTransport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClAcceptChannelPdu(
                        11, 0x18B3L, 0, cc.serviceId(), rcid));
            }
        });
        try (L2capChannelMux mux = new L2capChannelMux(loggingTransport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            cp.exchangeVersion(500);
            List<Integer> common = cp.negotiateServices(
                    List.of(BridgeCoreCodecs.clinkService(), BridgeCoreCodecs.terminusLinkService()),
                    1000);
            assertEquals(List.of(BridgeCoreCodecs.CLINK_SERVICE_ID, BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID), common);
            assertTrue("Expected BT_CL CONTROL RX log for 0x90",
                    loggingTransport.joinedLogs().contains("BT_CL CONTROL RX: opcode=0x90 len=8"));
            BtClControlPlane.OpenedChannel clink = cp.openChannel(
                    BridgeCoreCodecs.CLINK_SERVICE_ID, BridgeCoreCodecs.CLINK_LOCAL_CID, false, 500);
            assertEquals(0x0051, clink.remoteCid());
            assertTrue(clink.ertm());
        }
    }

    @Test
    public void exchangesIosFeaturesAndHandlesPipeCapabilityExchangeWithoutLoop() throws Exception {
        assertEquals(0x00001533, BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES);

        // peerVersion < 8: sends 0x00001533 in VERSION_INFO, skips explicit and auto-reply 0x90.
        TestHciTransport v6Transport = new TestHciTransport();
        long[] v6SentFeatures = new long[]{-1L};
        int[] v6PipeCapTx = new int[1];
        v6Transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            int op = payload[0] & 0xFF;
            if (op == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0L, payload);
                v6SentFeatures[0] = BridgeCoreCodecs.parseBtClVersionInfo(frame).features();
                v6Transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x06, 0x01, 0x00, 0x00, 0x00
                });
            } else if (op == BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE) {
                v6PipeCapTx[0]++;
            }
        });
        try (L2capChannelMux mux = new L2capChannelMux(v6Transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            cp.enablePipeCapabilityReply(true);
            cp.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, 1000);
            assertEquals(0x00001533L, v6SentFeatures[0]);
            assertFalse(cp.sendPipeCapabilityExchange());
            assertEquals(0, v6PipeCapTx[0]);

            v6Transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, new byte[]{
                    (byte) BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE, 0x02, 0x01, 0x02
            });
            v6Transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-v6");
            cp.servicePendingSideChannel();
            assertEquals(0, v6PipeCapTx[0]);
        }

        // peerVersion >= 8: auto-replies once on inbound 0x90 (loop-free); explicit send still transmits.
        TestHciTransport v11Transport = new TestHciTransport();
        long[] v11SentFeatures = new long[]{-1L};
        int[] v11PipeCapTx = new int[1];
        v11Transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                v11SentFeatures[0] = BridgeCoreCodecs.parseBtClVersionInfo(frame).features();
                v11Transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0B, 0x33, 0x15, 0x00, 0x00
                });
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE) {
                v11PipeCapTx[0]++;
            }
        });
        try (L2capChannelMux mux = new L2capChannelMux(v11Transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            cp.enablePipeCapabilityReply(true);
            cp.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, 1000);
            assertEquals(0x00001533L, v11SentFeatures[0]);

            byte[] inboundPipeCap = new byte[]{
                    (byte) BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE, 0x04, 0x00, 0x01, 0x02, 0x03, 0x04
            };
            v11Transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, inboundPipeCap.clone());
            v11Transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-cap-1");
            cp.servicePendingSideChannel();
            assertEquals("First inbound 0x90 must trigger exactly one auto-reply", 1, v11PipeCapTx[0]);

            v11Transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, inboundPipeCap.clone());
            v11Transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x02});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-cap-2");
            cp.servicePendingSideChannel();
            assertEquals("Repeated inbound 0x90 must NOT trigger a second auto-reply", 1, v11PipeCapTx[0]);

            assertTrue("Explicit sendPipeCapabilityExchange must still send for peerVersion >= 8",
                    cp.sendPipeCapabilityExchange());
            assertEquals(2, v11PipeCapTx[0]);
        }
    }

    @Test
    public void renegotiateServiceAfterRemovalHandlesDirectConfirmAndRemoteServicesFallback() throws Exception {
        // (a) Watch answers SERVICE_ADDED directly with COMMON_SERVICES([0x0002])
        TestHciTransport directTransport = new TestHciTransport();
        int[] directServiceAdded = new int[1];
        int[] directRemoteServices = new int[1];
        directTransport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0x1533L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                directTransport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0B, 0x33, 0x15, 0x00, 0x00
                });
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_SERVICE_ADDED) {
                directServiceAdded[0]++;
                directTransport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClCommonServicesPdu(
                        11, 0x1533L, List.of(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID)));
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                directRemoteServices[0]++;
            }
        });
        try (L2capChannelMux mux = new L2capChannelMux(directTransport)) {
            BtClControlPlane cp = new BtClControlPlane(mux, 25L);
            cp.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, 500);
            directTransport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, new byte[]{
                    (byte) BridgeCoreCodecs.BT_CL_SERVICE_REMOVED, 0x02, 0x00, 0x02, 0x00
            });
            directTransport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-removed-a");
            cp.servicePendingSideChannel();
            assertTrue(cp.isServiceRemoved(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID));

            List<Integer> common = cp.renegotiateServiceAfterRemoval(BridgeCoreCodecs.terminusLinkService(), 1000L);
            assertEquals(List.of(2), common);
            assertFalse(cp.isServiceRemoved(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID));
            assertEquals(1, directServiceAdded[0]);
            assertEquals(0, directRemoteServices[0]);
        }

        // (b) Watch ignores SERVICE_ADDED -> falls back to REMOTE_SERVICES and returns [0x0002]
        TestHciTransport fallbackTransport = new TestHciTransport();
        int[] fbServiceAdded = new int[1];
        int[] fbRemoteServices = new int[1];
        fallbackTransport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0x1533L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                fallbackTransport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0B, 0x33, 0x15, 0x00, 0x00
                });
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_SERVICE_ADDED) {
                fbServiceAdded[0]++;
                // Intentionally ignored so renegotiateServiceAfterRemoval falls back to REMOTE_SERVICES.
            } else if (frame.opcode() == BridgeCoreCodecs.BT_CL_REMOTE_SERVICES) {
                fbRemoteServices[0]++;
                fallbackTransport.pushWatchAcl(cid, BridgeCoreCodecs.buildBtClCommonServicesPdu(
                        11, 0x1533L, List.of(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID)));
            }
        });
        try (L2capChannelMux mux = new L2capChannelMux(fallbackTransport)) {
            BtClControlPlane cp = new BtClControlPlane(mux, 25L);
            cp.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, 500);
            fallbackTransport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, new byte[]{
                    (byte) BridgeCoreCodecs.BT_CL_SERVICE_REMOVED, 0x02, 0x00, 0x02, 0x00
            });
            fallbackTransport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-removed-b");
            cp.servicePendingSideChannel();
            assertTrue(cp.isServiceRemoved(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID));

            List<Integer> common = cp.renegotiateServiceAfterRemoval(BridgeCoreCodecs.terminusLinkService(), 300L);
            assertEquals(List.of(2), common);
            assertFalse(cp.isServiceRemoved(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID));
            assertEquals(1, fbServiceAdded[0]);
            assertEquals(1, fbRemoteServices[0]);
        }
    }

    @Test
    public void pipeCapabilityExchangeRequiresCompletedVersionExchange() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        int[] pipeCapTx = new int[1];
        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            int op = payload[0] & 0xFF;
            if (op == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0A, 0x33, 0x15, 0x00, 0x00
                });
            } else if (op == BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE) {
                pipeCapTx[0]++;
            }
        });

        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux);
            cp.enablePipeCapabilityReply(true);

            // Before exchangeVersion: explicit send returns false and sends nothing.
            assertFalse(cp.sendPipeCapabilityExchange());
            assertTrue(transport.sentFrames().isEmpty());

            // Inbound 0x90 before exchangeVersion must NOT auto-reply or set pipeCapabilitySent.
            byte[] inboundPipeCap = new byte[]{
                    (byte) BridgeCoreCodecs.BT_CL_PIPE_CAPABILITY_EXCHANGE, 0x04, 0x00, 0x01, 0x02, 0x03, 0x04
            };
            transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, inboundPipeCap.clone());
            transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x01});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-pre-ver");
            cp.servicePendingSideChannel();
            assertEquals("Pre-version inbound 0x90 must not auto-reply", 0, pipeCapTx[0]);
            assertTrue(transport.sentFrames().isEmpty());
            assertFalse(cp.sendPipeCapabilityExchange());

            // Complete version exchange with peer v10.
            BridgeCoreCodecs.BtClVersion version =
                    cp.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, 1000L);
            assertEquals(10, version.version());
            assertEquals(0, pipeCapTx[0]);

            // First post-version inbound 0x90 auto-replies once (proving pipeCapabilitySent stayed false).
            transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, inboundPipeCap.clone());
            transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x02});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-post-ver-1");
            cp.servicePendingSideChannel();
            assertEquals("First post-version inbound 0x90 must auto-reply once", 1, pipeCapTx[0]);

            // Second post-version inbound 0x90 must NOT auto-reply again.
            transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID, inboundPipeCap.clone());
            transport.pushWatchAcl(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, new byte[]{0x03});
            mux.pollDynamicCidPdu(BridgeCoreCodecs.IDS_BT_LINK_LOCAL_CID, 50L, "drain-post-ver-2");
            cp.servicePendingSideChannel();
            assertEquals("Second post-version inbound 0x90 must not auto-reply", 1, pipeCapTx[0]);
        }
    }

    @Test
    public void renegotiateServiceAfterRemovalHonorsShortAndZeroTimeouts() throws Exception {
        TestHciTransport transport = new TestHciTransport();
        transport.setOutboundHandler((cid, payload, label) -> {
            if (cid != BridgeCoreCodecs.BT_CL_SIGNALING_CID) {
                return;
            }
            BridgeCoreCodecs.BtClFrame frame = BridgeCoreCodecs.parseBtCl(11, 0x1533L, payload);
            if (frame.opcode() == BridgeCoreCodecs.BT_CL_VERSION_INFO) {
                transport.pushWatchAcl(cid, new byte[]{
                        (byte) BridgeCoreCodecs.BT_CL_VERSION_INFO, 0x05,
                        0x0B, 0x33, 0x15, 0x00, 0x00
                });
            }
        });

        try (L2capChannelMux mux = new L2capChannelMux(transport)) {
            BtClControlPlane cp = new BtClControlPlane(mux, 50L);
            cp.exchangeVersion(BridgeCoreCodecs.APPLE_IOS_BT_CL_FEATURES, 500L);

            // (a) timeoutMs = 100 with no reply fails well below the old 500 ms floor.
            long start100 = System.nanoTime();
            assertThrows(HostException.class,
                    () -> cp.renegotiateServiceAfterRemoval(BridgeCoreCodecs.terminusLinkService(), 100L));
            long elapsed100Ms = (System.nanoTime() - start100) / 1_000_000L;
            assertTrue("Expected timeoutMs=100 to finish in < 400 ms, took " + elapsed100Ms + " ms",
                    elapsed100Ms < 400L);

            // (b) timeoutMs = 1 with pre-queued COMMON_SERVICES([2]) polls and returns [2].
            transport.pushWatchAcl(BridgeCoreCodecs.BT_CL_SIGNALING_CID,
                    BridgeCoreCodecs.buildBtClCommonServicesPdu(
                            11, 0x1533L, List.of(BridgeCoreCodecs.TERMINUS_LINK_SERVICE_ID)));
            long tick = BridgeClock.elapsedRealtime();
            while (BridgeClock.elapsedRealtime() == tick) {
                Thread.onSpinWait();
            }
            List<Integer> common = cp.renegotiateServiceAfterRemoval(BridgeCoreCodecs.terminusLinkService(), 1L);
            assertEquals(List.of(2), common);

            // (c) timeoutMs = 0 with no reply fails promptly without sleeping 500 ms.
            long start0 = System.nanoTime();
            assertThrows(HostException.class,
                    () -> cp.renegotiateServiceAfterRemoval(BridgeCoreCodecs.terminusLinkService(), 0L));
            long elapsed0Ms = (System.nanoTime() - start0) / 1_000_000L;
            assertTrue("Expected timeoutMs=0 to finish in < 200 ms, took " + elapsed0Ms + " ms",
                    elapsed0Ms < 200L);
        }
    }
}
