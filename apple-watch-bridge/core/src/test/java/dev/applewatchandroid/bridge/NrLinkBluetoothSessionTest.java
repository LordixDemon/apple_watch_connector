package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public final class NrLinkBluetoothSessionTest {

    // --- NrLinkBluetoothPipeBootstrapTest ---

    @Test
        public void carriesRawPreludeAsFirstErtmSdu() {
            BtClNormalLinkHandoff handoff =
                    openNormalPipe();
            byte[] localUuid = BridgeTestBytes.hex(
                    "80 00 00 00 00 00 00 00 "
                            + "00 00 00 00 00 00 00 00");
            byte[] remoteUuid = BridgeTestBytes.hex(
                    "7f ff ff ff ff ff ff ff "
                            + "ff ff ff ff ff ff ff ff");
            NrLinkBluetoothSession session =
                    NrLinkBluetoothSession
                            .withLocalUuidForTest(localUuid);
            NrLinkBluetoothPipeBootstrap bootstrap =
                    NrLinkBluetoothPipeBootstrap
                            .withSessionForTest(
                                    handoff,
                                    session);
            NrLinkBluetoothPipeBootstrap.PreludeHandoff detached = null;
            L2capErtmSession transport = null;
            try {
                byte[] outbound =
                        bootstrap.buildOutboundPreludeFrame();
                L2capErtmCodec.Frame decodedOutbound =
                        L2capErtmCodec.decode(
                                0x0042,
                                outbound,
                                false);
                assertFalse(decodedOutbound.supervisory);
                assertEquals(0, decodedOutbound.txSequence);
                assertEquals(0, decodedOutbound.requestSequence);
                assertArrayEquals(
                        NrLinkBluetoothPrelude.encodeFreshModern(
                                localUuid,
                                false,
                                false),
                        decodedOutbound.information);
                assertArrayEquals(
                        "TERMINUS".getBytes(
                                java.nio.charset.StandardCharsets.US_ASCII),
                        java.util.Arrays.copyOf(
                                decodedOutbound.information,
                                8));

                byte[] inbound =
                        L2capErtmCodec.encodeInformationFrame(
                                0x0041,
                                0,
                                1,
                                NrLinkBluetoothPrelude
                                        .encodeFreshModern(
                                                remoteUuid,
                                                true,
                                                false),
                                false);
                NrLinkBluetoothSession.Negotiated negotiated =
                        bootstrap.acceptInboundPreludeFrame(
                                inbound);
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        negotiated.localRole);
                assertEquals(1, bootstrap.nextOutboundTxSequence());
                assertEquals(
                        1,
                        bootstrap.nextExpectedRemoteTxSequence());
                assertEquals(1, bootstrap.remoteRequestSequence());
                assertTrue(
                        bootstrap.outboundPreludeAcknowledged());

                byte[] acknowledgement =
                        bootstrap
                                .buildRemotePreludeAcknowledgementFrame();
                L2capErtmCodec.Frame decodedAcknowledgement =
                        L2capErtmCodec.decode(
                                0x0042,
                                acknowledgement,
                                false);
                assertTrue(
                        decodedAcknowledgement.supervisory);
                assertEquals(
                        L2capErtmCodec.SUPERVISORY_RR,
                        decodedAcknowledgement.supervisoryFunction);
                assertEquals(
                        1,
                        decodedAcknowledgement.requestSequence);

                detached = bootstrap.detach();
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        detached.localRole());
                transport = detached.takeTransport();

                // Neither owner may close the scheduler after ownership moved.
                detached.close();
                detached = null;
                bootstrap.close();

                byte[] next =
                        transport.sendInformation(
                                new byte[] {4, 3, 2, 1});
                L2capErtmCodec.Frame decodedNext =
                        L2capErtmCodec.decode(
                                0x0042,
                                next,
                                false);
                assertEquals(
                        1,
                        decodedNext.txSequence);
                assertEquals(
                        1,
                        decodedNext.requestSequence);
            } finally {
                bootstrap.close();
                if (detached != null) {
                    detached.close();
                }
                if (transport != null) {
                    transport.close();
                }
            }
        }

    @Test
        public void allowsSimultaneousPreludeWithoutInventingAnAck() {
            BtClNormalLinkHandoff handoff =
                    openNormalPipe();
            byte[] localUuid = new byte[16];
            byte[] remoteUuid = new byte[16];
            remoteUuid[15] = 1;
            NrLinkBluetoothPipeBootstrap bootstrap =
                    NrLinkBluetoothPipeBootstrap
                            .withSessionForTest(
                                    handoff,
                                    NrLinkBluetoothSession
                                            .withLocalUuidForTest(
                                                    localUuid));
            try {
                bootstrap.buildOutboundPreludeFrame();
                bootstrap.acceptInboundPreludeFrame(
                        L2capErtmCodec.encodeInformationFrame(
                                0x0041,
                                0,
                                0,
                                NrLinkBluetoothPrelude
                                        .encodeFreshModern(
                                                remoteUuid,
                                                false,
                                                false),
                                false));
                assertFalse(
                        bootstrap.outboundPreludeAcknowledged());
                assertEquals(0, bootstrap.remoteRequestSequence());

                assertThrows(
                        IllegalStateException.class,
                        bootstrap::detach);

                byte[] acknowledgement =
                        bootstrap
                                .buildRemotePreludeAcknowledgementFrame();
                L2capErtmCodec.Frame decodedAcknowledgement =
                        L2capErtmCodec.decode(
                                0x0042,
                                acknowledgement,
                                false);
                assertEquals(
                        1,
                        decodedAcknowledgement.requestSequence);
                NrLinkBluetoothPipeBootstrap.PreludeHandoff detached =
                        bootstrap.detach();
                L2capErtmSession transport =
                        detached.takeTransport();
                try {
                    assertEquals(
                            1,
                            transport.outstandingCount());
                    assertEquals(
                            0,
                            transport.oldestOutstandingSequence());

                    byte[] firstOrdinary =
                            L2capErtmCodec.encodeInformationFrame(
                                    0x0041,
                                    1,
                                    1,
                                    new byte[] {9, 8, 7},
                                    false);
                    try (L2capErtmSession.InboundResult result =
                            transport.accept(
                                    firstOrdinary)) {
                        List<byte[]> delivered =
                                result.deliveredSdus();
                        try {
                            assertEquals(
                                    1,
                                    delivered.size());
                            assertArrayEquals(
                                    new byte[] {9, 8, 7},
                                    delivered.get(0));
                        } finally {
                            for (byte[] value : delivered) {
                                java.util.Arrays.fill(
                                        value,
                                        (byte) 0);
                            }
                        }
                    }
                    assertEquals(
                            0,
                            transport.outstandingCount());
                    assertEquals(
                            2,
                            transport.expectedRemoteTxSequence());
                } finally {
                    transport.close();
                    detached.close();
                }
            } finally {
                bootstrap.close();
            }
        }

    @Test
        public void acceptsStandalonePreludeAckBeforeRemotePrelude() {
            BtClNormalLinkHandoff handoff =
                    openNormalPipe();
            byte[] localUuid = new byte[16];
            byte[] remoteUuid = new byte[16];
            remoteUuid[15] = 1;
            NrLinkBluetoothPipeBootstrap bootstrap =
                    NrLinkBluetoothPipeBootstrap
                            .withSessionForTest(
                                    handoff,
                                    NrLinkBluetoothSession
                                            .withLocalUuidForTest(
                                                    localUuid));
            try {
                bootstrap.buildOutboundPreludeFrame();
                byte[] peerAcknowledgement =
                        L2capErtmCodec.encodeReceiverReady(
                                0x0041,
                                1,
                                false,
                                false);
                try (L2capErtmSession.InboundResult result =
                        bootstrap.acceptPeerControlFrame(
                                peerAcknowledgement)) {
                    assertTrue(
                            result.deliveredSdus().isEmpty());
                    assertTrue(
                            result.immediateOutboundFrames().isEmpty());
                }

                bootstrap.acceptInboundPreludeFrame(
                        L2capErtmCodec.encodeInformationFrame(
                                0x0041,
                                0,
                                1,
                                NrLinkBluetoothPrelude
                                        .encodeFreshModern(
                                                remoteUuid,
                                                false,
                                                false),
                                false));
                assertTrue(
                        bootstrap.outboundPreludeAcknowledged());
                bootstrap.buildRemotePreludeAcknowledgementFrame();
                NrLinkBluetoothPipeBootstrap.PreludeHandoff detached =
                        bootstrap.detach();
                detached.close();
            } finally {
                bootstrap.close();
            }
        }

    @Test
        public void rejectsSupervisoryOrSegmentedFirstFrame() {
            BtClNormalLinkHandoff handoff =
                    openNormalPipe();
            NrLinkBluetoothPipeBootstrap bootstrap =
                    NrLinkBluetoothPipeBootstrap
                            .withSessionForTest(
                                    handoff,
                                    NrLinkBluetoothSession
                                            .withLocalUuidForTest(
                                                    new byte[16]));
            try {
                bootstrap.buildOutboundPreludeFrame();
                assertThrows(
                        IllegalArgumentException.class,
                        () -> bootstrap.acceptInboundPreludeFrame(
                                L2capErtmCodec
                                        .encodeReceiverReady(
                                                0x0041,
                                                1,
                                                false,
                                                false)));
            } finally {
                bootstrap.close();
            }
        }

    @Test
        public void encodesPairedPreludeWithCustomPairingState() {
            BtClNormalLinkHandoff handoff = openNormalPipe();
            NrLinkBluetoothPipeBootstrap bootstrapState13 =
                    NrLinkBluetoothPipeBootstrap.beginPaired(
                            handoff,
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            NrLinkBluetoothPrelude.PairingState.MODERN_PAIRING_KEY_CONFIRMATION,
                            new java.security.SecureRandom());
            try {
                byte[] frame13 = bootstrapState13.buildOutboundPreludeFrame();
                L2capErtmCodec.Frame decoded = L2capErtmCodec.decode(0x0042, frame13, false);
                NrLinkBluetoothPrelude.PairingState state13 =
                        NrLinkBluetoothPrelude.PairingState.fromWireValue(decoded.information[9] & 0xff);
                assertEquals(
                        NrLinkBluetoothPrelude.PairingState.MODERN_PAIRING_KEY_CONFIRMATION,
                        state13);
            } finally {
                bootstrapState13.close();
            }

            BtClNormalLinkHandoff handoff2 = openNormalPipe();
            NrLinkBluetoothPipeBootstrap bootstrapState20 =
                    NrLinkBluetoothPipeBootstrap.beginPaired(
                            handoff2,
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING,
                            new java.security.SecureRandom());
            try {
                byte[] frame20 = bootstrapState20.buildOutboundPreludeFrame();
                L2capErtmCodec.Frame decoded = L2capErtmCodec.decode(0x0042, frame20, false);
                NrLinkBluetoothPrelude.PairingState state20 =
                        NrLinkBluetoothPrelude.PairingState.fromWireValue(decoded.information[9] & 0xff);
                assertEquals(
                        NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING,
                        state20);
            } finally {
                bootstrapState20.close();
            }
        }

    private static BtClNormalLinkHandoff openNormalPipe() {
            BtClNormalLinkHandoff handoff =
                    BtClNormalLinkHandoff.begin(0x0b, true);
            handoff.advertise();
            handoff.acceptCommonServices(
                    HciCodec.parseBtCl(
                            0x0b,
                            BridgeTestBytes.hex("02 03 00 01 02 00")));
            handoff.acceptChannel(
                    HciCodec.parseBtCl(
                            0x0b,
                            BridgeTestBytes.hex("04 05 00 00 02 00 42 00")));
            return handoff;
        }

    // --- NrLinkBluetoothPreludeTest ---

    private static final byte[] SYNTHETIC_UUID = BridgeTestBytes.hex(
                "00 01 02 03 04 05 06 07 "
                        + "08 09 0a 0b 0c 0d 0e 0f");

    @Test
        public void emitsRecoveredFreshModernKnownAnswerVector() {
            byte[] encoded = NrLinkBluetoothPrelude.encodeFreshModern(
                    SYNTHETIC_UUID,
                    false,
                    false);

            assertArrayEquals(
                    BridgeTestBytes.hex("54 45 52 4d 49 4e 55 53 "
                            + "01 0d 00 18 "
                            + "04 00 10 "
                            + "00 01 02 03 04 05 06 07 "
                            + "08 09 0a 0b 0c 0d 0e 0f "
                            + "05 00 02 00 00 "
                            + "65 67"),
                    encoded);

            NrLinkBluetoothPrelude.Parsed parsed =
                    NrLinkBluetoothPrelude.parse(encoded);
            assertEquals(1, parsed.version);
            assertEquals(
                    NrLinkBluetoothPrelude.PairingState
                            .MODERN_PAIRING_KEY_CONFIRMATION,
                    parsed.state);
            assertEquals(0, parsed.flags);
            assertArrayEquals(SYNTHETIC_UUID, parsed.uuid());
            assertFalse(parsed.companionApl());
            assertFalse(parsed.usesTls());
        }

    @Test
        public void emitsRecoveredChecksumsForAllKnownFlagCombinations() {
            int[] expected = {0x6567, 0x6566, 0x6565, 0x6564};
            for (int flags = 0; flags < expected.length; flags++) {
                byte[] encoded = NrLinkBluetoothPrelude.encode(
                        NrLinkBluetoothPrelude.PairingState
                                .MODERN_PAIRING_KEY_CONFIRMATION,
                        SYNTHETIC_UUID,
                        flags);
                assertEquals(
                        expected[flags],
                        readU16Be(encoded, encoded.length - 2));
                assertEquals(
                        flags,
                        NrLinkBluetoothPrelude.parse(encoded).flags);
            }
        }

    @Test
        public void parsesUnknownWellFormedTlvWithoutChangingRequiredFields() {
            byte[] standard = NrLinkBluetoothPrelude.encodeFreshModern(
                    SYNTHETIC_UUID,
                    true,
                    true);
            byte[] extended = new byte[standard.length + 4];
            System.arraycopy(standard, 0, extended, 0, 36);
            extended[10] = 0;
            extended[11] = 28;
            extended[36] = 9;
            extended[37] = 0;
            extended[38] = 1;
            extended[39] = 0x55;
            int checksum =
                    NrLinkBluetoothPrelude.internetChecksum(
                            extended,
                            extended.length - 2);
            extended[40] = (byte) (checksum >>> 8);
            extended[41] = (byte) checksum;

            NrLinkBluetoothPrelude.Parsed parsed =
                    NrLinkBluetoothPrelude.parse(extended);
            assertArrayEquals(SYNTHETIC_UUID, parsed.uuid());
            assertTrue(parsed.companionApl());
            assertTrue(parsed.usesTls());
        }

    @Test
        public void rejectsCorruptOrAmbiguousPreludes() {
            byte[] valid = NrLinkBluetoothPrelude.encodeFreshModern(
                    SYNTHETIC_UUID,
                    false,
                    false);

            byte[] corruptMagic = valid.clone();
            corruptMagic[0] ^= 1;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NrLinkBluetoothPrelude.parse(corruptMagic));

            byte[] corruptChecksum = valid.clone();
            corruptChecksum[20] ^= 1;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NrLinkBluetoothPrelude.parse(corruptChecksum));

            byte[] corruptLength = valid.clone();
            corruptLength[11] = 23;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NrLinkBluetoothPrelude.parse(corruptLength));

            byte[] unknownState = valid.clone();
            unknownState[9] = 99;
            rewriteChecksum(unknownState);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NrLinkBluetoothPrelude.parse(unknownState));
        }

    @Test
        public void parsesLegacyPreludeWithoutFlagsTlv() {
            byte[] legacy = new byte[33];
            byte[] magic = "TERMINUS".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            System.arraycopy(magic, 0, legacy, 0, magic.length);
            legacy[8] = 1;
            legacy[9] = 12;
            legacy[10] = 0;
            legacy[11] = 19;
            legacy[12] = 4;
            legacy[13] = 0;
            legacy[14] = 16;
            System.arraycopy(SYNTHETIC_UUID, 0, legacy, 15, 16);
            rewriteChecksum(legacy);

            NrLinkBluetoothPrelude.Parsed parsed = NrLinkBluetoothPrelude.parse(legacy);
            assertEquals(1, parsed.version);
            assertEquals(NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS, parsed.state);
            assertEquals(0, parsed.flags);
            assertArrayEquals(SYNTHETIC_UUID, parsed.uuid());

            byte[] missingUuid = new byte[19];
            System.arraycopy(magic, 0, missingUuid, 0, magic.length);
            missingUuid[8] = 1;
            missingUuid[9] = 12;
            missingUuid[10] = 0;
            missingUuid[11] = 5;
            missingUuid[12] = 5;
            missingUuid[13] = 0;
            missingUuid[14] = 2;
            rewriteChecksum(missingUuid);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NrLinkBluetoothPrelude.parse(missingUuid));
        }

    @Test
        public void electsLargerUnsignedUuidAsResponder() {
            byte[] smaller = new byte[16];
            byte[] larger = new byte[16];
            smaller[0] = 0x7f;
            larger[0] = (byte) 0x80;

            assertEquals(
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    NrLinkBluetoothPrelude.electLocalRole(
                            smaller,
                            larger));
            assertEquals(
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    NrLinkBluetoothPrelude.electLocalRole(
                            larger,
                            smaller));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NrLinkBluetoothPrelude.electLocalRole(
                            smaller,
                            smaller.clone()));
        }

    @Test
        public void implementsRecoveredDirectionalReconciliationTable() {
            NrLinkBluetoothPrelude.PairingState[] states = {
                    state(0), state(10), state(11),
                    state(12), state(13), state(20)
            };
            int[][] expected = {
                    {0, -1, 0, 0, -1, 0},
                    {-1, 10, -1, 10, -1, -1},
                    {-1, -1, 11, 11, -1, 11},
                    {-1, 10, 11, 12, -1, 12},
                    {-1, -1, 11, 12, 13, 13},
                    {-1, -1, 11, 12, -1, 20}
            };

            for (int local = 0; local < states.length; local++) {
                for (int remote = 0;
                        remote < states.length;
                        remote++) {
                    int expectedWire = expected[local][remote];
                    if (expectedWire < 0) {
                        final int localIndex = local;
                        final int remoteIndex = remote;
                        assertThrows(
                                IllegalArgumentException.class,
                                () -> NrLinkBluetoothPrelude.reconcile(
                                        states[localIndex],
                                        states[remoteIndex]));
                    } else {
                        assertEquals(
                                expectedWire,
                                NrLinkBluetoothPrelude.reconcile(
                                        states[local],
                                        states[remote])
                                        .wireValue());
                    }
                }
            }

            assertFalse(
                    NrLinkBluetoothPrelude.isBilaterallyCompatible(
                            state(13),
                            state(20)));
            assertTrue(
                    NrLinkBluetoothPrelude.isBilaterallyCompatible(
                            state(13),
                            state(13)));
        }

    @Test
        public void jointUuidHashIsOrderIndependentAndSixCharacters() {
            byte[] first = SYNTHETIC_UUID.clone();
            byte[] second = SYNTHETIC_UUID.clone();
            for (int index = 0; index < second.length; index++) {
                second[index] ^= (byte) (0xf0 + index);
            }
            String forward =
                    NrLinkBluetoothPrelude.jointUuidHash(
                            first,
                            second);
            String reverse =
                    NrLinkBluetoothPrelude.jointUuidHash(
                            second,
                            first);

            assertEquals(6, forward.length());
            assertEquals(forward, reverse);
            assertArrayEquals(SYNTHETIC_UUID, first);
        }

    private static NrLinkBluetoothPrelude.PairingState state(
                int wireValue) {
            return NrLinkBluetoothPrelude.PairingState
                    .fromWireValue(wireValue);
        }

    private static void rewriteChecksum(byte[] encoded) {
            int checksum =
                    NrLinkBluetoothPrelude.internetChecksum(
                            encoded,
                            encoded.length - 2);
            encoded[encoded.length - 2] =
                    (byte) (checksum >>> 8);
            encoded[encoded.length - 1] =
                    (byte) checksum;
        }

    private static int readU16Be(
                byte[] bytes,
                int offset) {
            return ((bytes[offset] & 0xff) << 8)
                    | (bytes[offset + 1] & 0xff);
        }

    // --- NrLinkBluetoothSessionTest ---

    @Test
        public void keepsFreshRoleElectionInsideOnePipe() {
            byte[] local = BridgeTestBytes.hex(
                    "80 00 00 00 00 00 00 00 "
                            + "00 00 00 00 00 00 00 01");
            byte[] remote = BridgeTestBytes.hex(
                    "7f ff ff ff ff ff ff ff "
                            + "ff ff ff ff ff ff ff ff");
            NrLinkBluetoothSession session =
                    NrLinkBluetoothSession
                            .withLocalUuidForTest(local);
            try {
                byte[] outbound =
                        session.outboundPrelude();
                NrLinkBluetoothPrelude.Parsed localParsed =
                        NrLinkBluetoothPrelude.parse(outbound);
                assertEquals(
                        NrLinkBluetoothPrelude.PairingState
                                .MODERN_PAIRING_KEY_CONFIRMATION,
                        localParsed.state);
                assertEquals(0, localParsed.flags);
                assertArrayEquals(local, localParsed.uuid());

                NrLinkBluetoothSession.Negotiated negotiated =
                        session.acceptRemotePrelude(
                                NrLinkBluetoothPrelude.encodeFreshModern(
                                        remote,
                                        true,
                                        false));
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        negotiated.localRole);
                assertEquals(
                        NrLinkBluetoothPrelude.PairingState
                                .MODERN_PAIRING_KEY_CONFIRMATION,
                        negotiated.usedState);
                assertEquals(
                        NrLinkBluetoothPrelude.FLAG_COMPANION_APL,
                        negotiated.remoteFlags);
                assertEquals(6, negotiated.jointUuidHash.length());
                assertEquals(
                        NrLinkBluetoothSession.Phase
                                .PRELUDE_NEGOTIATED,
                        session.phase());
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        session.localRole());
            } finally {
                session.close();
            }
            assertEquals(
                    NrLinkBluetoothSession.Phase.DESTROYED,
                    session.phase());
            assertThrows(
                    IllegalStateException.class,
                    session::outboundPrelude);
        }

    @Test
        public void preferredRoleWinsAgainstEitherPeerUuid() {
            byte[] middle = new byte[16];
            Arrays.fill(middle, (byte) 0x80);
            NrLinkBluetoothSession initiator =
                    NrLinkBluetoothSession.pairedWithPreferredRole(
                            new java.security.SecureRandom(),
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR);
            NrLinkBluetoothSession responder =
                    NrLinkBluetoothSession.pairedWithPreferredRole(
                            new java.security.SecureRandom(),
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            try {
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        initiator.acceptRemotePrelude(
                                NrLinkBluetoothPrelude.encodeFreshModern(middle, false, false))
                                .localRole);
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        responder.acceptRemotePrelude(
                                NrLinkBluetoothPrelude.encodeFreshModern(middle, false, false))
                                .localRole);
            } finally {
                initiator.close();
                responder.close();
            }
        }

    @Test
        public void reelectsOppositeRoleForAnotherPipe() {
            byte[] smaller = new byte[16];
            byte[] larger = new byte[16];
            larger[15] = 1;

            NrLinkBluetoothSession first =
                    NrLinkBluetoothSession
                            .withLocalUuidForTest(smaller);
            NrLinkBluetoothSession second =
                    NrLinkBluetoothSession
                            .withLocalUuidForTest(larger);
            try {
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        first.acceptRemotePrelude(
                                NrLinkBluetoothPrelude.encodeFreshModern(
                                        larger,
                                        false,
                                        false))
                                .localRole);
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        second.acceptRemotePrelude(
                                NrLinkBluetoothPrelude.encodeFreshModern(
                                        smaller,
                                        false,
                                        false))
                                .localRole);
            } finally {
                first.close();
                second.close();
            }
        }

    @Test
        public void rejectsNonModernOrTlsPrelude() {
            byte[] local = new byte[16];
            byte[] remote = new byte[16];
            remote[15] = 1;

            NrLinkBluetoothSession tls =
                    NrLinkBluetoothSession
                            .withLocalUuidForTest(local);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> tls.acceptRemotePrelude(
                                NrLinkBluetoothPrelude.encodeFreshModern(
                                        remote,
                                        true,
                                        true)));
            } finally {
                tls.close();
            }

            NrLinkBluetoothSession legacy =
                    NrLinkBluetoothSession
                            .withLocalUuidForTest(local);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> legacy.acceptRemotePrelude(
                                NrLinkBluetoothPrelude.encode(
                                        NrLinkBluetoothPrelude.PairingState
                                                .HAS_COMPLETED_PAIRING,
                                        remote,
                                        0)));
            } finally {
                legacy.close();
            }
        }

    @Test
        public void acceptsWatchOs27AndFutureBilateralFlagsAndRejectsTls() {
            byte[] local = new byte[16];
            byte[] remote = new byte[16];
            remote[15] = 1;

            int[] acceptedFlags = {
                    NrLinkBluetoothPrelude.FLAG_COMPANION_APL
                            | NrLinkBluetoothPrelude.FLAG_MULTIPLEXED_AS_FOR_NWSC,
                    1 << 3,
                    NrLinkBluetoothPrelude.FLAG_COMPANION_APL
                            | NrLinkBluetoothPrelude.FLAG_MULTIPLEXED_AS_FOR_NWSC
                            | (1 << 3),
                    0x8000
            };
            for (int flags : acceptedFlags) {
                NrLinkBluetoothSession session =
                        NrLinkBluetoothSession.withLocalUuidForTest(local);
                try {
                    NrLinkBluetoothSession.Negotiated negotiated =
                            session.acceptRemotePrelude(
                                    NrLinkBluetoothPrelude.encode(
                                            NrLinkBluetoothPrelude.PairingState
                                                    .MODERN_PAIRING_KEY_CONFIRMATION,
                                            remote,
                                            flags));
                    assertEquals(flags, negotiated.remoteFlags);
                    assertEquals(
                            NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                            negotiated.localRole);
                } finally {
                    session.close();
                }
            }

            int[] rejectedTlsFlags = {
                    NrLinkBluetoothPrelude.FLAG_USES_TLS,
                    NrLinkBluetoothPrelude.FLAG_USES_TLS | (1 << 3)
            };
            for (int flags : rejectedTlsFlags) {
                NrLinkBluetoothSession tls =
                        NrLinkBluetoothSession.withLocalUuidForTest(local);
                try {
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> tls.acceptRemotePrelude(
                                    NrLinkBluetoothPrelude.encode(
                                            NrLinkBluetoothPrelude.PairingState
                                                    .MODERN_PAIRING_KEY_CONFIRMATION,
                                            remote,
                                            flags)));
                } finally {
                    tls.close();
                }
            }
        }

    @Test
        public void mirrorsAppleRoleControlledUuidPrefixes() {
            NrLinkBluetoothSession initiator =
                    NrLinkBluetoothSession
                            .freshInitiatorPreferred(
                                    new SecureRandom());
            NrLinkBluetoothSession responder =
                    NrLinkBluetoothSession
                            .freshResponderPreferred(
                                    new SecureRandom());
            try {
                byte[] initiatorUuid =
                        NrLinkBluetoothPrelude
                                .parse(
                                        initiator.outboundPrelude())
                                .uuid();
                byte[] responderUuid =
                        NrLinkBluetoothPrelude
                                .parse(
                                        responder.outboundPrelude())
                                .uuid();
                assertArrayEquals(
                        new byte[8],
                        Arrays.copyOfRange(
                                initiatorUuid,
                                0,
                                8));
                byte[] expectedResponderPrefix =
                        new byte[8];
                Arrays.fill(
                        expectedResponderPrefix,
                        (byte) 0xff);
                assertArrayEquals(
                        expectedResponderPrefix,
                        Arrays.copyOfRange(
                                responderUuid,
                                0,
                                8));
                Arrays.fill(
                        initiatorUuid,
                        (byte) 0);
                Arrays.fill(
                        responderUuid,
                        (byte) 0);
                Arrays.fill(
                        expectedResponderPrefix,
                        (byte) 0);
            } finally {
                initiator.close();
                responder.close();
            }
        }
}
