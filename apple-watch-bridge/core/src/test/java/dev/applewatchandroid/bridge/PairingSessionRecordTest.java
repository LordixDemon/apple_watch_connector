package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.spi.StrategyPolicy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class PairingSessionRecordTest {

    // --- PairingSessionRecordTest ---

    @Test public void authenticatedSystemObservationSurvivesSealingWithoutChangingPairingState() {
            Fixture fixture = Fixture.create();
            List<PairingSessionRecord> records = new ArrayList<>();
            byte[] serialized = null;
            try {
                var initial = fixture.createRecord(); records.add(initial);
                assertNull(initial.observedPeerMaximum());
                assertThrows(IllegalArgumentException.class, () -> initial.withObservedPeerSystem(initial.peerIdsDeviceId(), 27, "24R365"));
                byte[] bond = fixture.bondRecord();
                PairingSessionRecord current;
                try { current = initial.withBluetoothBond(bond); } finally { BridgeTestBytes.wipe(bond); }
                records.add(current);
                current = current.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.RESPONDER); records.add(current);
                current = current.withClassDEstablished(null); records.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED); records.add(current);
                current = current.markIdsAuthenticationAccepted(); records.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY); records.add(current);
                var ready = current;
                assertThrows(IllegalArgumentException.class, () -> ready.withObservedPeerSystem(java.util.UUID.randomUUID().toString(), 27, "24R365"));
                current = current.withObservedPeerSystem(current.peerIdsDeviceId(), 27, "24R365"); records.add(current);
                serialized = current.serialize();
                current = PairingSessionRecord.parse(serialized); records.add(current);
                assertEquals(Integer.valueOf(27), current.observedPeerMaximum());
                assertEquals("24R365", current.peerBuildVersion());
                assertEquals(ready.state(), current.state());
                assertEquals(ready.localIdsDeviceUuid(), current.localIdsDeviceUuid());
                assertEquals(ready.peerIdsDeviceId(), current.peerIdsDeviceId());
                current = current.advanceTo(PairingSessionRecord.DurableState.IDS_DATA_READY); records.add(current);
                assertEquals(Integer.valueOf(27), current.observedPeerMaximum());
            } finally { records.forEach(PairingSessionRecord::destroy); fixture.destroy(); BridgeTestBytes.wipe(serialized); }
        }

    @Test
        public void withLegacyObservedPeerIdsDeviceIdPopulatesCanonicalLowercasePreservesFieldsAndEnforcesGuards() {
            Fixture fixture = Fixture.create();
            List<PairingSessionRecord> records = new ArrayList<>();
            byte[] bond = null;
            byte[] spsMetadata = null;
            byte[] remoteClassA = null;
            byte[] strategyExt = new byte[]{0x01, 0x02, 0x03, 0x04};
            byte[] serialized = null;
            AppleNetworkRelayPairingMaterial peerMat = null;
            AppleNetworkRelayInnerAddresses addresses = null;
            try (var sps = IdsSpsCompanionInfo.fromMessage(java.util.Map.of("command", 5L,
                    "sps-device-udid", IdsCredentialsAndDeviceInfoTest.UDID, "sps-phone-numbers", List.of()))) {
                spsMetadata = sps.serialize();
                bond = fixture.bondRecord();
                peerMat = AppleNetworkRelayPairingMaterial.generate(fixture.random);
                remoteClassA = peerMat.classDPublicKeysPayload();
                addresses = AppleNetworkRelayInnerAddresses.generate(fixture.random);
                String localIds = "20314253-6475-8697-a8b9-cadbecfd0e1f";
                String peerIdsUpper = "11111111-2222-4333-8444-555555555555".toUpperCase(java.util.Locale.ROOT);
                String peerIdsLower = "11111111-2222-4333-8444-555555555555";

                PairingSessionRecord bonded = PairingSessionRecord.createLegacyBonded(
                        fixture.generation,
                        PairingStrategyId.DIRECT_IPSEC_S3,
                        IdsLinkKind.DIRECT_IPSEC_OOBK,
                        bond,
                        true,
                        0,
                        new byte[8],
                        "Apple Watch",
                        "22U95",
                        "Watch6,18",
                        "00112233-4455-6677-8899-aabbccddeeff",
                        "10213243-5465-7687-98a9-bacbdcedfe0f",
                        localIds,
                        strategyExt);
                records.add(bonded);
                assertNull(bonded.peerIdsDeviceId());
                // Pre-IDS_CONTROL_READY states are rejected with IllegalStateException.
                assertThrows(IllegalStateException.class, () -> bonded.withLegacyObservedPeerIdsDeviceId(peerIdsUpper));

                byte[] localSnap = fixture.localMaterial.privateSnapshot();
                byte[] remoteId = peerMat.identityPayload();
                byte[] remoteD = peerMat.classDPublicKeysPayload();
                byte[] remoteC = peerMat.classCPublicKeysPayload();
                PairingSessionRecord classC;
                try {
                    classC = bonded.withLegacyS3ClassCEstablished(
                            localSnap, remoteId, remoteD, remoteC, remoteClassA,
                            addresses, "Apple Watch", "22U95", null);
                } finally {
                    BridgeTestBytes.wipe(localSnap);
                    BridgeTestBytes.wipe(remoteId);
                    BridgeTestBytes.wipe(remoteD);
                    BridgeTestBytes.wipe(remoteC);
                }
                records.add(classC);
                assertThrows(IllegalStateException.class, () -> classC.withLegacyObservedPeerIdsDeviceId(peerIdsUpper));

                PairingSessionRecord activated = classC.withLegacyProgress(
                        PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                        IdsLinkKind.DIRECT_IPSEC_OOBK,
                        "Watch6,18",
                        "22U95",
                        null,
                        strategyExt);
                records.add(activated);
                PairingSessionRecord withSps = activated.withPeerSpsMetadata(spsMetadata);
                records.add(withSps);
                PairingSessionRecord withDevInfo = withSps.markIdsDeviceInfoExchanged();
                records.add(withDevInfo);
                assertNull(withDevInfo.peerIdsDeviceId());
                assertTrue(withDevInfo.hasObservedSetupEvidence());
                assertTrue(withDevInfo.hasExchangedIdsDeviceInfo());

                // Invalid, zero, malformed, non-canonical, and reflected UUIDs are rejected with IllegalArgumentException.
                assertThrows(IllegalArgumentException.class, () -> withDevInfo.withLegacyObservedPeerIdsDeviceId(null));
                assertThrows(IllegalArgumentException.class, () -> withDevInfo.withLegacyObservedPeerIdsDeviceId(""));
                assertThrows(IllegalArgumentException.class, () -> withDevInfo.withLegacyObservedPeerIdsDeviceId("not-a-uuid"));
                assertThrows(IllegalArgumentException.class, () -> withDevInfo.withLegacyObservedPeerIdsDeviceId("1-2-3-4-5"));
                assertThrows(IllegalArgumentException.class,
                        () -> withDevInfo.withLegacyObservedPeerIdsDeviceId("00000000-0000-0000-0000-000000000000"));
                assertThrows(IllegalArgumentException.class, () -> withDevInfo.withLegacyObservedPeerIdsDeviceId(localIds));
                assertThrows(IllegalArgumentException.class,
                        () -> withDevInfo.withLegacyObservedPeerIdsDeviceId(localIds.toUpperCase(java.util.Locale.ROOT)));

                PairingSessionRecord updated = withDevInfo.withLegacyObservedPeerIdsDeviceId(peerIdsUpper);
                records.add(updated);
                assertEquals(peerIdsLower, updated.peerIdsDeviceId());
                assertEquals(withDevInfo.state(), updated.state());
                assertEquals(withDevInfo.transitionCounter() + 1, updated.transitionCounter());
                assertArrayEquals(spsMetadata, updated.peerSpsMetadata());
                assertArrayEquals(remoteClassA, updated.remoteClassA);
                assertTrue(updated.hasObservedSetupEvidence());
                assertTrue(updated.hasExchangedIdsDeviceInfo());
                assertArrayEquals(strategyExt, updated.strategyExtension());

                // Round-trips cleanly through AWP2 serialization.
                serialized = updated.serialize();
                PairingSessionRecord reparsed = PairingSessionRecord.parse(serialized);
                records.add(reparsed);
                assertEquals(peerIdsLower, reparsed.peerIdsDeviceId());
                assertArrayEquals(spsMetadata, reparsed.peerSpsMetadata());
                assertArrayEquals(remoteClassA, reparsed.remoteClassA);
                assertTrue(reparsed.hasObservedSetupEvidence());
                assertTrue(reparsed.hasExchangedIdsDeviceInfo());
                assertArrayEquals(strategyExt, reparsed.strategyExtension());

                // Already-populated idsDeviceId is rejected with IllegalStateException.
                assertThrows(IllegalStateException.class,
                        () -> reparsed.withLegacyObservedPeerIdsDeviceId("99999999-2222-4333-8444-555555555555"));

                // Non-legacy S4 record is rejected with IllegalStateException even at IDS_CONTROL_READY.
                PairingSessionRecord s4 = fixture.createRecord(); records.add(s4);
                s4 = s4.withBluetoothBond(bond); records.add(s4);
                s4 = s4.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.RESPONDER); records.add(s4);
                s4 = s4.withClassDEstablished(null); records.add(s4);
                s4 = s4.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED); records.add(s4);
                s4 = s4.markIdsAuthenticationAccepted(); records.add(s4);
                PairingSessionRecord s4Ready = s4.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY);
                records.add(s4Ready);
                assertThrows(IllegalStateException.class,
                        () -> s4Ready.withLegacyObservedPeerIdsDeviceId(peerIdsUpper));
            } finally {
                records.forEach(PairingSessionRecord::destroy);
                if (peerMat != null) peerMat.destroy();
                if (addresses != null) addresses.destroy();
                fixture.destroy();
                BridgeTestBytes.wipe(bond);
                BridgeTestBytes.wipe(spsMetadata);
                BridgeTestBytes.wipe(remoteClassA);
                BridgeTestBytes.wipe(strategyExt);
                BridgeTestBytes.wipe(serialized);
            }
        }

    @Test
        public void spsMetadataSurvivesRecordCopiesWithoutClaimingSetupOrActivation() {
            Fixture fixture = Fixture.create();
            List<PairingSessionRecord> records = new ArrayList<>();
            byte[] metadata = null;
            byte[] serialized = null;
            try (var sps = IdsSpsCompanionInfo.fromMessage(java.util.Map.of("command",5L,
                    "sps-device-udid",IdsCredentialsAndDeviceInfoTest.UDID,"sps-phone-numbers",List.of()))) {
                metadata = sps.serialize();
                final byte[] payload = metadata;
                PairingSessionRecord initial = fixture.createRecord(); records.add(initial);
                assertNull(initial.peerSpsMetadata());
                assertThrows(IllegalStateException.class, () -> initial.withPeerSpsMetadata(payload));
                byte[] bond = fixture.bondRecord();
                PairingSessionRecord current;
                try { current = initial.withBluetoothBond(bond); } finally { BridgeTestBytes.wipe(bond); }
                records.add(current);
                current = current.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.RESPONDER); records.add(current);
                current = current.withClassDEstablished(null); records.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED); records.add(current);
                current = current.markIdsAuthenticationAccepted(); records.add(current);
                long before = current.transitionCounter();
                current = current.withPeerSpsMetadata(metadata); records.add(current);
                assertEquals(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED, current.state());
                assertEquals(before + 1, current.transitionCounter());
                serialized = current.serialize();
                current = PairingSessionRecord.parse(serialized); records.add(current);
                assertArrayEquals(metadata,current.peerSpsMetadata());
                current = current.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY); records.add(current);
                assertArrayEquals(metadata,current.peerSpsMetadata());
                assertFalse(current.hasObservedSetupEvidence());
                assertFalse(current.isPairedCommitIntentPersisted());
                byte[] detached = current.peerSpsMetadata();
                Arrays.fill(detached,(byte)0);
                assertArrayEquals(metadata,current.peerSpsMetadata());
            } finally {
                records.forEach(PairingSessionRecord::destroy);
                fixture.destroy(); BridgeTestBytes.wipe(metadata); BridgeTestBytes.wipe(serialized);
            }
        }

    @Test
        public void roundTripsAndEnforcesTransientSecretBarriers() {
            Fixture fixture = Fixture.create();
            PairingSessionRecord initial = null;
            PairingSessionRecord parsed = null;
            PairingSessionRecord bonded = null;
            PairingSessionRecord idsAccepted = null;
            PairingSessionRecord negotiated = null;
            PairingSessionRecord established = null;
            PairingSessionRecord classCEstablished = null;
            byte[] serialized = null;
            byte[] bondedSerialized = null;
            try {
                initial = fixture.createRecord();
                assertEquals(
                        PairingSessionRecord.DurableState
                                .PAIRING_MATERIAL_PERSISTED,
                        initial.state());
                assertEquals(1, initial.transitionCounter());
                assertTrue(initial.hasPendingSmpOob());
                assertTrue(
                        initial.hasPendingIdsAuthenticationData());
                assertFalse(initial.hasBluetoothBond());
                assertNull(initial.localRole());
                assertFalse(initial.addressesConfirmed());

                serialized = initial.serialize();
                parsed = PairingSessionRecord.parse(serialized);
                assertArrayEquals(
                        fixture.generation,
                        parsed.generationUuid());
                assertEquals(
                        "00112233-4455-6677-8899-aabbccddeeff",
                        parsed.bluetoothCbUuid());
                assertEquals(
                        "10213243-5465-7687-98a9-bacbdcedfe0f",
                        parsed.nrUuid());
                assertEquals(
                        "20314253-6475-8697-a8b9-cadbecfd0e1f",
                        parsed.localIdsDeviceUuid());
                assertEquals(
                        initial.state(),
                        parsed.state());
                AppleNetworkRelayPairingMaterial restored =
                        parsed.restoreLocalMaterial();
                try {
                    assertArrayEquals(
                            fixture.localMaterial.identityPayload(),
                            restored.identityPayload());
                    assertArrayEquals(
                            fixture.localMaterial
                                    .classDPublicKeysPayload(),
                            restored.classDPublicKeysPayload());
                } finally {
                    restored.destroy();
                }

                byte[] bond = fixture.bondRecord();
                try {
                    bonded = parsed.withBluetoothBond(bond);
                } finally {
                    Arrays.fill(bond, (byte) 0);
                }
                assertEquals(
                        PairingSessionRecord.DurableState
                                .SMP_BONDED_RAW,
                        bonded.state());
                assertEquals(2, bonded.transitionCounter());
                assertTrue(bonded.hasBluetoothBond());
                assertFalse(bonded.hasPendingSmpOob());
                assertTrue(
                        bonded.hasPendingIdsAuthenticationData());

                PairingSessionRecord finalBonded = bonded;
                assertThrows(
                        IllegalStateException.class,
                        finalBonded::markIdsAuthenticationAccepted);

                negotiated =
                        bonded.withPreludeNegotiated(
                                NrLinkBluetoothPrelude
                                        .LocalRole.RESPONDER);
                assertEquals(
                        PairingSessionRecord.DurableState
                                .NETWORK_RELAY_PRELUDE_NEGOTIATED,
                        negotiated.state());
                assertEquals(
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        negotiated.localRole());
                assertTrue(negotiated.addressesConfirmed());
                AppleNetworkRelayInnerAddresses restoredAddresses =
                        negotiated.innerAddresses();
                try {
                    assertArrayEquals(
                            fixture.addresses.initiatorClassD(),
                            restoredAddresses.initiatorClassD());
                } finally {
                    restoredAddresses.destroy();
                }

                established =
                        negotiated.withClassDEstablished(null);
                assertEquals(
                        PairingSessionRecord.DurableState
                                .CLASS_D_ESTABLISHED,
                        established.state());
                assertTrue(established.addressesConfirmed());

                classCEstablished =
                        established.advanceTo(
                                PairingSessionRecord.DurableState
                                        .CLASS_C_ESTABLISHED);
                idsAccepted =
                        classCEstablished
                                .markIdsAuthenticationAccepted();
                assertTrue(
                        idsAccepted.idsAuthenticationAccepted());
                assertFalse(
                        idsAccepted
                                .hasPendingIdsAuthenticationData());
                assertNull(
                        idsAccepted
                                .pendingIdsAuthenticationData());

                bondedSerialized = idsAccepted.serialize();
                PairingSessionRecord finalParsed =
                        PairingSessionRecord.parse(
                                bondedSerialized);
                try {
                    assertEquals(
                            idsAccepted.transitionCounter(),
                            finalParsed.transitionCounter());
                    assertTrue(finalParsed.hasBluetoothBond());
                    assertTrue(
                            finalParsed.idsAuthenticationAccepted());
                    assertFalse(
                            finalParsed.hasPendingSmpOob());
                    assertFalse(
                            finalParsed
                                    .hasPendingIdsAuthenticationData());
                } finally {
                    finalParsed.destroy();
                }
            } finally {
                BridgeTestBytes.wipe(serialized);
                BridgeTestBytes.wipe(bondedSerialized);
                if (established != null) {
                    established.destroy();
                }
                if (classCEstablished != null) {
                    classCEstablished.destroy();
                }
                if (negotiated != null) {
                    negotiated.destroy();
                }
                if (idsAccepted != null) {
                    idsAccepted.destroy();
                }
                if (bonded != null) {
                    bonded.destroy();
                }
                if (parsed != null) {
                    parsed.destroy();
                }
                if (initial != null) {
                    initial.destroy();
                }
                fixture.destroy();
            }
        }

    @Test
        public void rejectsCorruptionVersionAndInvalidTransitions() {
            Fixture fixture = Fixture.create();
            PairingSessionRecord initial = null;
            byte[] serialized = null;
            try {
                initial = fixture.createRecord();
                serialized = initial.serialize();

                byte[] corrupt = serialized.clone();
                corrupt[100] ^= 1;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> PairingSessionRecord.parse(corrupt));
                BridgeTestBytes.wipe(corrupt);

                byte[] wrongVersion = serialized.clone();
                wrongVersion[5] = 3;
                rewriteDigest(wrongVersion);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> PairingSessionRecord.parse(
                                wrongVersion));
                BridgeTestBytes.wipe(wrongVersion);

                PairingSessionRecord current = initial;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> current.advanceTo(
                                PairingSessionRecord.DurableState
                                        .CLASS_D_ESTABLISHED));
                assertThrows(
                        IllegalStateException.class,
                        () -> current.withPreludeNegotiated(
                                NrLinkBluetoothPrelude
                                        .LocalRole.INITIATOR));
            } finally {
                BridgeTestBytes.wipe(serialized);
                if (initial != null) {
                    initial.destroy();
                }
                fixture.destroy();
            }
        }

    @Test
        public void separatesPreludeRoleFromAddressAuthority() {
            Fixture fixture = Fixture.create();
            PairingSessionRecord initial = null;
            PairingSessionRecord bonded = null;
            PairingSessionRecord responderPrelude = null;
            PairingSessionRecord responderClassD = null;
            PairingSessionRecord initiatorPrelude = null;
            PairingSessionRecord initiatorClassD = null;
            AppleNetworkRelayInnerAddresses swapped = null;
            try {
                initial = fixture.createRecord();
                byte[] bond = fixture.bondRecord();
                try {
                    bonded = initial.withBluetoothBond(bond);
                } finally {
                    BridgeTestBytes.wipe(bond);
                }
                swapped = fixture.addressesWithRolesSwapped();

                responderPrelude =
                        bonded.withPreludeNegotiated(
                                NrLinkBluetoothPrelude
                                        .LocalRole.RESPONDER);
                assertTrue(responderPrelude.addressesConfirmed());
                PairingSessionRecord finalResponderPrelude =
                        responderPrelude;
                AppleNetworkRelayInnerAddresses finalSwapped =
                        swapped;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> finalResponderPrelude
                                .withClassDEstablished(
                                        finalSwapped));
                responderClassD =
                        responderPrelude
                                .withClassDEstablished(null);
                assertEquals(
                        PairingSessionRecord.DurableState
                                .CLASS_D_ESTABLISHED,
                        responderClassD.state());

                initiatorPrelude =
                        bonded.withPreludeNegotiated(
                                NrLinkBluetoothPrelude
                                        .LocalRole.INITIATOR);
                assertFalse(initiatorPrelude.addressesConfirmed());
                PairingSessionRecord finalInitiatorPrelude =
                        initiatorPrelude;
                assertThrows(
                        IllegalArgumentException.class,
                        () -> finalInitiatorPrelude
                                .withClassDEstablished(null));
                initiatorClassD =
                        initiatorPrelude
                                .withClassDEstablished(swapped);
                assertTrue(initiatorClassD.addressesConfirmed());
                AppleNetworkRelayInnerAddresses restored =
                        initiatorClassD.innerAddresses();
                try {
                    assertArrayEquals(
                            swapped.initiatorClassD(),
                            restored.initiatorClassD());
                    assertArrayEquals(
                            swapped.responderClassD(),
                            restored.responderClassD());
                } finally {
                    restored.destroy();
                }
                byte[] localBefore =
                        initiatorClassD.copyConfirmedLocalAddress(true);
                byte[] remoteBefore =
                        initiatorClassD.copyConfirmedRemoteAddress(true);
                PairingSessionRecord pinned = null;
                try {
                    pinned = initiatorClassD.pinLocalRole(
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER);
                    assertEquals(
                            NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                            pinned.localRole());
                    assertEquals(
                            initiatorClassD.state(),
                            pinned.state());
                    assertArrayEquals(
                            remoteBefore,
                            pinned.copyConfirmedLocalAddress(true));
                    assertArrayEquals(
                            localBefore,
                            pinned.copyConfirmedRemoteAddress(true));
                } finally {
                    BridgeTestBytes.wipe(localBefore);
                    BridgeTestBytes.wipe(remoteBefore);
                    if (pinned != null) {
                        pinned.destroy();
                    }
                }
            } finally {
                if (swapped != null) {
                    swapped.destroy();
                }
                if (initiatorClassD != null) {
                    initiatorClassD.destroy();
                }
                if (initiatorPrelude != null) {
                    initiatorPrelude.destroy();
                }
                if (responderClassD != null) {
                    responderClassD.destroy();
                }
                if (responderPrelude != null) {
                    responderPrelude.destroy();
                }
                if (bonded != null) {
                    bonded.destroy();
                }
                if (initial != null) {
                    initial.destroy();
                }
                fixture.destroy();
            }
        }

    @Test
        public void restoresPostPreludeNormalPipeWithoutSequenceReset() {
            Fixture fixture =
                    Fixture.create();
            PairingSessionRecord initial = null;
            PairingSessionRecord bonded = null;
            NrLinkBluetoothPipeBootstrap bootstrap = null;
            NrLinkBluetoothPipeBootstrap.PreludeHandoff detached = null;
            NormalLinkPipeSession pipe = null;
            List<byte[]> initialOrdinary = null;
            byte[] localUuid = new byte[16];
            byte[] remoteUuid = new byte[16];
            remoteUuid[15] = 1;
            byte[] remotePrelude =
                    NrLinkBluetoothPrelude.encodeFreshModern(
                            remoteUuid,
                            false,
                            false);
            try {
                initial =
                        fixture.createRecord();
                byte[] bond =
                        fixture.bondRecord();
                try {
                    bonded =
                            initial.withBluetoothBond(
                                    bond);
                } finally {
                    BridgeTestBytes.wipe(
                            bond);
                }

                bootstrap =
                        NrLinkBluetoothPipeBootstrap
                                .withSessionForTest(
                                        openNormalPipe(),
                                        NrLinkBluetoothSession
                                                .withLocalUuidForTest(
                                                        localUuid));
                byte[] localFrame =
                        bootstrap.buildOutboundPreludeFrame();
                BridgeTestBytes.wipe(
                        localFrame);
                byte[] remoteFrame =
                        L2capErtmCodec.encodeInformationFrame(
                                0x0041,
                                0,
                                1,
                                remotePrelude,
                                false);
                try {
                    bootstrap.acceptInboundPreludeFrame(
                            remoteFrame);
                } finally {
                    BridgeTestBytes.wipe(
                            remoteFrame);
                }
                byte[] acknowledgement =
                        bootstrap
                                .buildRemotePreludeAcknowledgementFrame();
                BridgeTestBytes.wipe(
                        acknowledgement);
                detached =
                        bootstrap.detach();

                pipe =
                        NormalLinkPipeSession
                                .resumeFromPairingRecord(
                                        fixture.random,
                                        detached,
                                        bonded,
                                        NormalLinkLocalDeviceProfile
                                                .androidCompanion(
                                                        "OnePlus 13",
                                                        "CPH2653"));
                initialOrdinary =
                        pipe.continueAfterPrelude();
                assertEquals(
                        1,
                        initialOrdinary.size());
                L2capErtmCodec.Frame decoded =
                        L2capErtmCodec.decode(
                                0x0042,
                                initialOrdinary.get(0),
                                false);
                try {
                    assertEquals(
                            1,
                            decoded.txSequence);
                    assertEquals(
                            1,
                            decoded.requestSequence);
                    assertEquals(
                            NetworkRelayPacketCodec
                                    .TYPE_IKEV2_POINT_TO_POINT,
                            decoded.information[0] & 0xff);
                } finally {
                    BridgeTestBytes.wipe(
                            decoded.information);
                }
            } finally {
                if (initialOrdinary != null) {
                    for (byte[] frame : initialOrdinary) {
                        BridgeTestBytes.wipe(
                                frame);
                    }
                    initialOrdinary.clear();
                }
                if (pipe != null) {
                    pipe.close();
                }
                if (detached != null) {
                    detached.close();
                }
                if (bootstrap != null) {
                    bootstrap.close();
                }
                if (bonded != null) {
                    bonded.destroy();
                }
                if (initial != null) {
                    initial.destroy();
                }
                fixture.destroy();
                BridgeTestBytes.wipe(
                        localUuid);
                BridgeTestBytes.wipe(
                        remoteUuid);
                BridgeTestBytes.wipe(
                        remotePrelude);
            }
        }

    @Test
        public void destroyClosesAllSecretAccessors() {
            Fixture fixture = Fixture.create();
            PairingSessionRecord record =
                    fixture.createRecord();
            record.destroy();
            assertThrows(
                    IllegalStateException.class,
                    record::serialize);
            assertThrows(
                    IllegalStateException.class,
                    record::restoreLocalMaterial);
            fixture.destroy();
        }

    @Test
        public void deviceInfoCheckpointSurvivesStorageWithoutAdvancingSetup() {
            Fixture fixture = Fixture.create();
            List<PairingSessionRecord> records = new ArrayList<>();
            byte[] serialized = null;
            AppleNetworkRelayInnerAddresses addresses = null;
            try {
                PairingSessionRecord initial = fixture.createRecord();
                records.add(initial);
                assertFalse(initial.hasExchangedIdsDeviceInfo());
                assertThrows(IllegalStateException.class, initial::markIdsDeviceInfoExchanged);
                byte[] bond = fixture.bondRecord();
                PairingSessionRecord current;
                try { current = initial.withBluetoothBond(bond); }
                finally { BridgeTestBytes.wipe(bond); }
                records.add(current);
                current = current.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
                records.add(current);
                addresses = fixture.addressesWithRolesSwapped();
                current = current.withClassDEstablished(addresses);
                records.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED);
                records.add(current);
                current = current.markIdsAuthenticationAccepted();
                records.add(current);
                current = current.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY);
                records.add(current);
                long before = current.transitionCounter();
                current = current.markIdsDeviceInfoExchanged();
                records.add(current);
                assertEquals(PairingSessionRecord.DurableState.IDS_CONTROL_READY, current.state());
                assertEquals(before + 1, current.transitionCounter());
                assertThrows(IllegalStateException.class, current::markIdsDeviceInfoExchanged);
                serialized = current.serialize();
                current = PairingSessionRecord.parse(serialized);
                records.add(current);
                assertTrue(current.hasExchangedIdsDeviceInfo());
                assertEquals(PairingSessionRecord.DurableState.IDS_CONTROL_READY, current.state());
                current = current.advanceTo(PairingSessionRecord.DurableState.IDS_DATA_READY);
                records.add(current);
                assertTrue(current.hasExchangedIdsDeviceInfo());
                assertFalse(current.isPairedCommitIntentPersisted());
            } finally {
                records.forEach(PairingSessionRecord::destroy);
                if (addresses != null) addresses.destroy();
                fixture.destroy();
                BridgeTestBytes.wipe(serialized);
            }
        }

    @Test
        public void isPairedCommitRequiresDurableWriteAheadIntent() {
            Fixture fixture = Fixture.create();
            PairingSessionRecord initial = null;
            PairingSessionRecord bonded = null;
            PairingSessionRecord negotiated = null;
            PairingSessionRecord established = null;
            AppleNetworkRelayInnerAddresses authoritative = null;
            List<PairingSessionRecord> later = new ArrayList<>();
            try {
                initial = fixture.createRecord();
                byte[] bond = fixture.bondRecord();
                try {
                    bonded = initial.withBluetoothBond(bond);
                } finally {
                    BridgeTestBytes.wipe(bond);
                }
                negotiated =
                        bonded.withPreludeNegotiated(
                                NrLinkBluetoothPrelude
                                        .LocalRole.INITIATOR);
                assertFalse(negotiated.addressesConfirmed());
                authoritative =
                        fixture.addressesWithRolesSwapped();
                established =
                        negotiated.withClassDEstablished(
                                authoritative);
                PairingSessionRecord current =
                        established.advanceTo(
                                PairingSessionRecord.DurableState
                                        .CLASS_C_ESTABLISHED);
                later.add(current);
                current =
                        current.markIdsAuthenticationAccepted();
                later.add(current);
                for (PairingSessionRecord.DurableState state
                        : new PairingSessionRecord.DurableState[]{
                        PairingSessionRecord.DurableState
                                .IDS_CONTROL_READY,
                        PairingSessionRecord.DurableState
                                .IDS_DATA_READY,
                        PairingSessionRecord.DurableState
                                .INITIAL_PROPERTIES_RECEIVED,
                        PairingSessionRecord.DurableState
                                .READY_TO_COMMIT_IS_PAIRED}) {
                    current = current.advanceTo(state);
                    later.add(current);
                }
                PairingSessionRecord ready = current;
                assertFalse(
                        ready.isPairedCommitIntentPersisted());
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ready.advanceTo(
                                PairingSessionRecord.DurableState
                                        .IS_PAIRED_COMMITTED));
                assertThrows(
                        IllegalStateException.class,
                        () -> ready.confirmIsPairedCommit(false));
                assertThrows(
                        IllegalStateException.class,
                        () -> ready.confirmIsPairedCommit(true));
                assertThrows(
                        IllegalStateException.class,
                        () -> ready.prepareIsPairedCommit(false));
                PairingSessionRecord intent =
                        ready.prepareIsPairedCommit(true);
                later.add(intent);
                assertTrue(
                        intent.isPairedCommitIntentPersisted());
                assertEquals(
                        PairingSessionRecord.DurableState
                                .READY_TO_COMMIT_IS_PAIRED,
                        intent.state());

                byte[] serializedIntent =
                        intent.serialize();
                PairingSessionRecord restoredIntent;
                try {
                    restoredIntent =
                            PairingSessionRecord.parse(
                                    serializedIntent);
                } finally {
                    BridgeTestBytes.wipe(serializedIntent);
                }
                later.add(restoredIntent);
                assertTrue(
                        restoredIntent.isPairedCommitIntentPersisted());
                assertThrows(
                        IllegalStateException.class,
                        () -> restoredIntent
                                .clearIsPairedCommitIntentForExplicitRetry(
                                        false));

                PairingSessionRecord retryReady =
                        restoredIntent
                                .clearIsPairedCommitIntentForExplicitRetry(
                                        true);
                later.add(retryReady);
                assertFalse(
                        retryReady.isPairedCommitIntentPersisted());
                assertThrows(
                        IllegalStateException.class,
                        () -> retryReady.confirmIsPairedCommit(true));

                PairingSessionRecord committed =
                        restoredIntent.confirmIsPairedCommit(true);
                List<PairingSessionRecord> completionStates =
                        new ArrayList<>();
                try {
                    assertEquals(
                            PairingSessionRecord.DurableState
                                    .IS_PAIRED_COMMITTED,
                            committed.state());
                    assertFalse(
                            committed.isPairedCommitIntentPersisted());
                    PairingSessionRecord completion =
                            committed;
                    for (PairingSessionRecord.DurableState state
                            : new PairingSessionRecord.DurableState[]{
                            PairingSessionRecord.DurableState
                                    .ACTIVATION_CONFIRMED,
                            PairingSessionRecord.DurableState
                                    .IS_SETUP_CONFIRMED,
                            PairingSessionRecord.DurableState
                                    .PAIRED_SYNC_COMPLETE,
                            PairingSessionRecord.DurableState.SETUP_COMPLETE,
                            PairingSessionRecord.DurableState
                                    .CLOCK_VISIBLE_CONFIRMED,
                            PairingSessionRecord.DurableState
                                    .OPERATIONAL_HEALTH_CONFIRMED}) {
                        completion =
                                completion.advanceTo(
                                        state);
                        completionStates.add(
                                completion);
                    }
                    assertEquals(
                            PairingSessionRecord.DurableState
                                    .OPERATIONAL_HEALTH_CONFIRMED,
                            completion.state());
                    assertFalse(completion.hasObservedSetupEvidence());
                    PairingSessionRecord replay = completion.revalidateLegacySetupEvidence();
                    PairingSessionRecord observed = null;
                    PairingSessionRecord decoded = null;
                    byte[] serializedObserved = null;
                    try {
                        assertEquals(PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED, replay.state());
                        assertEquals(completion.transitionCounter() + 1, replay.transitionCounter());
                        assertArrayEquals(completion.bluetoothBond(), replay.bluetoothBond());
                        assertEquals(completion.localIdsDeviceUuid(), replay.localIdsDeviceUuid());
                        observed = replay.advanceObservedSetupTo(PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED);
                        assertTrue(observed.hasObservedSetupEvidence());
                        serializedObserved = observed.serialize();
                        decoded = PairingSessionRecord.parse(serializedObserved);
                        assertTrue(decoded.hasObservedSetupEvidence());
                        PairingSessionRecord terminal = decoded;
                        java.util.List<PairingSessionRecord> verifiedStates = new java.util.ArrayList<>();
                        try {
                            for (PairingSessionRecord.DurableState state : new PairingSessionRecord.DurableState[]{
                                    PairingSessionRecord.DurableState.IS_SETUP_CONFIRMED,
                                    PairingSessionRecord.DurableState.PAIRED_SYNC_COMPLETE,
                                    PairingSessionRecord.DurableState.SETUP_COMPLETE,
                                    PairingSessionRecord.DurableState.CLOCK_VISIBLE_CONFIRMED,
                                    PairingSessionRecord.DurableState.OPERATIONAL_HEALTH_CONFIRMED}) {
                                terminal = terminal.advanceObservedSetupTo(state);
                                verifiedStates.add(terminal);
                            }
                            PairingSessionRecord syncReplay = terminal.redriveInitialSyncCheckpoint();
                            try {
                                assertEquals(PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED, syncReplay.state());
                                assertTrue(syncReplay.hasObservedSetupEvidence());
                                assertArrayEquals(terminal.bluetoothBond(), syncReplay.bluetoothBond());
                                assertEquals(terminal.localIdsDeviceUuid(), syncReplay.localIdsDeviceUuid());
                                assertEquals(terminal.transitionCounter() + 1, syncReplay.transitionCounter());
                            } finally { syncReplay.destroy(); }
                        } finally {
                            for (PairingSessionRecord state : verifiedStates) state.destroy();
                        }
                        PairingSessionRecord verified = decoded;
                        assertThrows(IllegalStateException.class, verified::revalidateLegacySetupEvidence);
                    } finally {
                        replay.destroy();
                        if (observed != null) observed.destroy();
                        if (decoded != null) decoded.destroy();
                        BridgeTestBytes.wipe(serializedObserved);
                    }
                } finally {
                    for (PairingSessionRecord completion : completionStates) {
                        completion.destroy();
                    }
                    committed.destroy();
                }
            } finally {
                for (PairingSessionRecord record : later) {
                    record.destroy();
                }
                if (authoritative != null) {
                    authoritative.destroy();
                }
                if (established != null) {
                    established.destroy();
                }
                if (negotiated != null) {
                    negotiated.destroy();
                }
                if (bonded != null) {
                    bonded.destroy();
                }
                if (initial != null) {
                    initial.destroy();
                }
                fixture.destroy();
            }
        }

    private static void rewriteDigest(byte[] serialized) {
            int digestOffset = serialized.length - 32;
            byte[] digest;
            try {
                java.security.MessageDigest sha =
                        java.security.MessageDigest
                                .getInstance("SHA-256");
                sha.update(serialized, 0, digestOffset);
                digest = sha.digest();
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
            System.arraycopy(
                    digest,
                    0,
                    serialized,
                    digestOffset,
                    digest.length);
            BridgeTestBytes.wipe(digest);
        }

    private static final class Fixture {
            final SecureRandom random;
            final byte[] generation;
            final BleSecureConnectionsCrypto.LocalOobMaterial localOob;
            final AppleNetworkRelayPairingMaterial localMaterial;
            final AppleNetworkRelayInnerAddresses addresses;
            final ApplePairingNotifyPayloads.LocalBatch peerSource;
            final List<ApplePairingNotifyPayloads.PrivateNotify>
                    peerNotifies;
            final ApplePairingNotifyPayloads.PeerBatch peer;

            private Fixture(
                    SecureRandom random,
                    byte[] generation,
                    BleSecureConnectionsCrypto.LocalOobMaterial localOob,
                    AppleNetworkRelayPairingMaterial localMaterial,
                    AppleNetworkRelayInnerAddresses addresses,
                    ApplePairingNotifyPayloads.LocalBatch peerSource,
                    List<ApplePairingNotifyPayloads.PrivateNotify>
                            peerNotifies,
                    ApplePairingNotifyPayloads.PeerBatch peer) {
                this.random = random;
                this.generation = generation;
                this.localOob = localOob;
                this.localMaterial = localMaterial;
                this.addresses = addresses;
                this.peerSource = peerSource;
                this.peerNotifies = peerNotifies;
                this.peer = peer;
            }

            static Fixture create() {
                SecureRandom random = new SecureRandom();
                byte[] generation = new byte[16];
                random.nextBytes(generation);
                BleSecureConnectionsCrypto.LocalOobMaterial
                        localOob =
                        BleSecureConnectionsCrypto
                                .generateLocalOob(random);
                AppleNetworkRelayPairingMaterial localMaterial =
                        AppleNetworkRelayPairingMaterial.generate(
                                random);
                AppleNetworkRelayInnerAddresses addresses =
                        AppleNetworkRelayInnerAddresses.generate(
                                random);

                BleSecureConnectionsCrypto.LocalOobMaterial
                        peerOob =
                        BleSecureConnectionsCrypto
                                .generateLocalOob(random);
                AppleNetworkRelayPairingMaterial peerMaterial =
                        AppleNetworkRelayPairingMaterial.generate(
                                random);
                AppleNetworkRelayInnerAddresses peerAddresses =
                        AppleNetworkRelayInnerAddresses.generate(
                                random);
                ApplePairingNotifyPayloads.LocalBatch peerSource =
                        ApplePairingNotifyPayloads.createLocalBatch(
                                peerOob,
                                peerMaterial,
                                peerAddresses,
                                "Apple Watch Ultra 2",
                                "23U67",
                                "ids-device");
                List<ApplePairingNotifyPayloads.PrivateNotify> all =
                        peerSource.notifies();
                List<ApplePairingNotifyPayloads.PrivateNotify>
                        peerNotifies =
                        new ArrayList<>(all.subList(0, 10));
                for (int index = 10; index < all.size(); index++) {
                    all.get(index).destroy();
                }
                ApplePairingNotifyPayloads.PeerBatch peer =
                        ApplePairingNotifyPayloads.parsePeerBatch(
                                peerNotifies);
                peerAddresses.destroy();
                peerMaterial.destroy();
                peerOob.destroy();
                return new Fixture(
                        random,
                        generation,
                        localOob,
                        localMaterial,
                        addresses,
                        peerSource,
                        peerNotifies,
                        peer);
            }

            PairingSessionRecord createRecord() {
                return PairingSessionRecord.createPreSmp(
                        generation,
                        new byte[]{0, 1, 2, 3},
                        localOob,
                        localMaterial,
                        addresses,
                        peer,
                        "Watch7,5",
                        "n210ap",
                        "00112233-4455-6677-8899-aabbccddeeff",
                        "10213243-5465-7687-98a9-bacbdcedfe0f",
                        "20314253-6475-8697-a8b9-cadbecfd0e1f");
            }

            byte[] bondRecord() {
                return BluetoothBondSecretRecord.encode(
                        0,
                        BridgeTestBytes.sequence(1, 6),
                        1,
                        BridgeTestBytes.sequence(11, 6),
                        0,
                        BridgeTestBytes.sequence(21, 6),
                        BridgeTestBytes.sequence(31, 16),
                        BridgeTestBytes.sequence(51, 16),
                        BridgeTestBytes.sequence(71, 16),
                        16);
            }

            AppleNetworkRelayInnerAddresses
                    addressesWithRolesSwapped() {
                byte[] initiatorD = null;
                byte[] responderD = null;
                byte[] initiatorC = null;
                byte[] responderC = null;
                try {
                    initiatorD = addresses.responderClassD();
                    responderD = addresses.initiatorClassD();
                    initiatorC = addresses.responderClassC();
                    responderC = addresses.initiatorClassC();
                    return AppleNetworkRelayInnerAddresses
                            .fromAuthoritative(
                                    initiatorD,
                                    responderD,
                                    initiatorC,
                                    responderC);
                } finally {
                    BridgeTestBytes.wipe(initiatorD);
                    BridgeTestBytes.wipe(responderD);
                    BridgeTestBytes.wipe(initiatorC);
                    BridgeTestBytes.wipe(responderC);
                }
            }

            void destroy() {
                peer.destroy();
                for (ApplePairingNotifyPayloads.PrivateNotify
                        notify : peerNotifies) {
                    notify.destroy();
                }
                peerSource.destroy();
                addresses.destroy();
                localMaterial.destroy();
                localOob.destroy();
                BridgeTestBytes.wipe(generation);
            }
        }

    private static BtClNormalLinkHandoff openNormalPipe() {
            BtClNormalLinkHandoff handoff =
                    BtClNormalLinkHandoff.begin(
                            0x0b,
                            true);
            byte[] serviceAdded =
                    handoff.advertise();
            BridgeTestBytes.wipe(
                    serviceAdded);
            byte[] createChannel =
                    handoff.acceptCommonServices(
                            HciCodec.parseBtCl(
                                    0x0b,
                                    BridgeTestBytes.hex(
                                            "02 03 00 01 02 00")));
            BridgeTestBytes.wipe(
                    createChannel);
            handoff.acceptChannel(
                    HciCodec.parseBtCl(
                            0x0b,
                            BridgeTestBytes.hex(
                                    "04 05 00 00 02 00 42 00")));
            return handoff;
        }

    // --- PairingSessionRecordLegacyTest ---

    @Test
        public void legacySc0RecordRoundTripsThroughAwp2WithEdivAndRandPreserved() {
            byte[] genUuid = randomBytes16(0x41);
            byte[] ltk = randomBytes16(0x52);
            byte[] localIrk = randomBytes16(0x63);
            byte[] peerIrk = randomBytes16(0x74);
            byte[] rand = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, (byte) 0x88};
            byte[] bond = BluetoothBondSecretRecord.encode(
                    1, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1},
                    1, new byte[]{0x11, 0x12, 0x13, 0x14, 0x15, (byte) 0xC2},
                    1, new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC3},
                    ltk, localIrk, peerIrk, 16);
            byte[] ext = new byte[]{0x01, 0x02, 0x03, 0x04};
            String cbUuid = UUID.randomUUID().toString();
            String nrUuid = UUID.randomUUID().toString();
            String idsUuid = UUID.randomUUID().toString();

            PairingSessionRecord created = PairingSessionRecord.createLegacyBonded(
                    genUuid,
                    PairingStrategyId.SIMULTANEOUS_S1,
                    IdsLinkKind.IDS_BT_LINK,
                    bond,
                    false,
                    0xBEEF,
                    rand,
                    "Apple Watch (Legacy S1)",
                    "3.2.3",
                    "Watch1,1",
                    cbUuid,
                    nrUuid,
                    idsUuid,
                    ext);
            byte[] serialized = null;
            PairingSessionRecord restored = null;
            PairingSessionRecord progressed = null;
            try {
                assertEquals(PairingStrategyId.SIMULTANEOUS_S1, created.pairingStrategy());
                assertEquals(IdsLinkKind.IDS_BT_LINK, created.idsLinkKind());
                assertFalse(created.smpSecureConnections());
                assertEquals(0xBEEF, created.smpEdiv());
                assertArrayEquals(rand, created.smpRand());
                assertArrayEquals(ext, created.strategyExtension());
                assertTrue(created.isLegacyStrategy());

                serialized = created.serialize();
                restored = PairingSessionRecord.parse(serialized);
                assertEquals(PairingStrategyId.SIMULTANEOUS_S1, restored.pairingStrategy());
                assertEquals(IdsLinkKind.IDS_BT_LINK, restored.idsLinkKind());
                assertFalse(restored.smpSecureConnections());
                assertEquals(0xBEEF, restored.smpEdiv());
                assertArrayEquals(rand, restored.smpRand());
                assertArrayEquals(ext, restored.strategyExtension());
                assertArrayEquals(bond, restored.bluetoothBond());
                assertEquals("Watch1,1", restored.peerProductType());
                assertEquals("3.2.3", restored.peerBuildVersion());

                progressed = restored.withLegacyProgress(
                        PairingSessionRecord.DurableState.IDS_CONTROL_READY,
                        IdsLinkKind.IDS_BT_LINK,
                        "Watch1,2",
                        "14V753",
                        null);
                byte[] progressedBytes = progressed.serialize();
                PairingSessionRecord reparsed = PairingSessionRecord.parse(progressedBytes);
                try {
                    assertEquals(PairingSessionRecord.DurableState.IDS_CONTROL_READY, reparsed.state());
                    assertEquals(2L, reparsed.transitionCounter());
                    assertEquals(PairingStrategyId.SIMULTANEOUS_S1, reparsed.pairingStrategy());
                    assertEquals(0xBEEF, reparsed.smpEdiv());
                    assertArrayEquals(rand, reparsed.smpRand());
                    assertEquals("Watch1,2", reparsed.peerProductType());
                } finally {
                    reparsed.destroy();
                    Arrays.fill(progressedBytes, (byte) 0);
                }
            } finally {
                created.destroy();
                if (restored != null) restored.destroy();
                if (progressed != null) progressed.destroy();
                if (serialized != null) Arrays.fill(serialized, (byte) 0);
                Arrays.fill(bond, (byte) 0);
            }
        }

    @Test
        public void rejectsOversizedLegacyStrategyExtension() {
            byte[] bond = BluetoothBondSecretRecord.encode(
                    1, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1},
                    1, new byte[]{0x11, 0x12, 0x13, 0x14, 0x15, (byte) 0xC2},
                    1, new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC3},
                    randomBytes16(1), randomBytes16(2), randomBytes16(3), 16);
            assertThrows(IllegalArgumentException.class, () -> PairingSessionRecord.createLegacyBonded(
                    randomBytes16(9),
                    PairingStrategyId.SEQUENTIAL_S2,
                    IdsLinkKind.IDS_BT_LINK,
                    bond,
                    true,
                    0,
                    new byte[8],
                    "Apple Watch (Legacy S2)",
                    "5.3.9",
                    null,
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(),
                    new byte[PairingSessionRecord.MAX_STRATEGY_EXTENSION_LENGTH + 1]));
        }

    @Test
        public void legacyHelloLenientParserAcceptsWatchOs1To5WithoutOptionalTlvs3To5() {
            // Build an IDS Control Hello with ONLY TLV 0 (min), TLV 1 (max), TLV 2 (instanceId) — omitting TLVs 3, 4, 5.
            UUID instance = UUID.randomUUID();
            ByteBuffer buf = ByteBuffer.allocate(256);
            buf.put((byte) IdsControlChannelCodec.TYPE_HELLO);
            putU16String(buf, "1");
            putU16String(buf, "Watch OS");
            putU16String(buf, "3.2.3");
            putU16String(buf, "14V753");
            putU16String(buf, "Watch1,1");
            buf.putInt(2); // pairingProtocolVersion
            // TLV 0: minCompatibilityVersion
            buf.put((byte) 0).putShort((short) 4).putInt(1);
            // TLV 1: maxCompatibilityVersion
            buf.put((byte) 1).putShort((short) 4).putInt(2);
            // TLV 2: instanceId
            buf.put((byte) 2).putShort((short) 16)
                    .putLong(instance.getMostSignificantBits())
                    .putLong(instance.getLeastSignificantBits());
            byte[] payload = Arrays.copyOf(buf.array(), buf.position());

            // Strict Strategy 4 parser still rejects missing TLVs 3, 4, 5.
            assertThrows(IllegalArgumentException.class, () -> IdsControlChannelCodec.decodePayload(payload));

            // Legacy lenient parser decodes cleanly for watchOS 1-5 over IDSBTLink.
            IdsControlChannelCodec.HelloMessage hello =
                    IdsControlChannelWireCodec.decodeLegacyHelloPayload(payload);
            assertEquals("Watch OS", hello.productName);
            assertEquals("3.2.3", hello.productVersion);
            assertEquals("14V753", hello.productBuildVersion);
            assertEquals("Watch1,1", hello.model);
            assertEquals(2L, hello.pairingProtocolVersion);
            assertEquals(instance, hello.instanceId);
            assertEquals(instance, hello.deviceUniqueId);
            assertEquals(0L, hello.capabilityFlags);
            assertEquals(0, hello.serviceMinCompatibilityVersion);
        }

    @Test
        public void halHostArgumentsParsesStrategiesCsvAndLegacyAlias() {
            HalHostArguments def = HalHostArguments.parse(new String[]{"--acknowledge-target", HalHostArguments.TARGET});
            assertEquals(StrategyPolicy.PRODUCTION_DEFAULT, def.strategyPolicy);
            assertFalse(def.experimentalLegacyPairing);

            HalHostArguments alias = HalHostArguments.parse(new String[]{
                    "--acknowledge-target", HalHostArguments.TARGET, "--experimental-legacy-pairing"});
            assertEquals(StrategyPolicy.ALL_WITH_EXPERIMENTAL, alias.strategyPolicy);
            assertTrue(alias.experimentalLegacyPairing);

            HalHostArguments explicit = HalHostArguments.parse(new String[]{
                    "--acknowledge-target", HalHostArguments.TARGET, "--strategies=4,2,1"});
            assertEquals(StrategyPolicy.parseCsv("4,2,1"), explicit.strategyPolicy);
            assertTrue(explicit.experimentalLegacyPairing);

            HalHostArguments s4Only = HalHostArguments.parse(new String[]{
                    "--acknowledge-target", HalHostArguments.TARGET, "--strategies=4"});
            assertEquals(StrategyPolicy.PRODUCTION_DEFAULT, s4Only.strategyPolicy);
            assertFalse(s4Only.experimentalLegacyPairing);

            assertThrows(IllegalArgumentException.class, () -> HalHostArguments.parse(new String[]{
                    "--acknowledge-target", HalHostArguments.TARGET, "--strategies=9"}));
            assertThrows(IllegalArgumentException.class, () -> HalHostArguments.parse(new String[]{
                    "--acknowledge-target", HalHostArguments.TARGET, "--strategies=4,4"}));
        }

    @Test
        public void legacyWithProgressSetsObservedSetupEvidenceAndPersistsPeerKeys() throws Exception {
            java.security.SecureRandom rng = new java.security.SecureRandom();
            byte[] bond = BluetoothBondSecretRecord.encode(
                    1, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1},
                    1, new byte[]{0x11, 0x12, 0x13, 0x14, 0x15, (byte) 0xC2},
                    1, new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC3},
                    randomBytes16(1), randomBytes16(2), randomBytes16(3), 16);
            try (IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(rng)) {
                String peerIdsUuid = UUID.randomUUID().toString().toUpperCase();
                byte[] peerKeysExt = LegacyIdsPeerKeysCodec.encode(
                        watchId.publicClassD(), watchId.publicClassC(), watchId.publicClassA(), peerIdsUuid);
                PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                        randomBytes16(11),
                        PairingStrategyId.SEQUENTIAL_S2,
                        IdsLinkKind.IDS_BT_LINK,
                        bond,
                        true,
                        0,
                        new byte[8],
                        "Apple Watch (Legacy S2)",
                        "5.3",
                        "Watch3,4",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        null);
                PairingSessionRecord withKeys = null;
                PairingSessionRecord activated = null;
                PairingSessionRecord synced = null;
                PairingSessionRecord reparsed = null;
                byte[] serialized = null;
                try {
                    assertFalse(base.hasObservedSetupEvidence());
                    withKeys = base.withLegacyProgress(
                            PairingSessionRecord.DurableState.IDS_CONTROL_READY,
                            IdsLinkKind.IDS_BT_LINK,
                            "Watch3,4",
                            "16U569",
                            peerIdsUuid,
                            peerKeysExt);
                    assertFalse(withKeys.hasObservedSetupEvidence());
                    assertEquals(peerIdsUuid, withKeys.peerIdsDeviceId());
                    assertArrayEquals(peerKeysExt, withKeys.strategyExtension());

                    activated = withKeys.withLegacyProgress(
                            PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                            IdsLinkKind.IDS_BT_LINK,
                            "Watch3,4",
                            "16U569",
                            null,
                            null);
                    assertTrue("Legacy ACTIVATION_CONFIRMED must mark observedSetupEvidence to prevent reconnect downgrade",
                            activated.hasObservedSetupEvidence());
                    assertArrayEquals("Peer keys must survive subsequent state transitions",
                            peerKeysExt, activated.strategyExtension());

                    synced = activated.withLegacyProgress(
                            PairingSessionRecord.DurableState.PAIRED_SYNC_COMPLETE,
                            IdsLinkKind.IDS_BT_LINK,
                            "Watch3,4",
                            "16U569",
                            null,
                            null);
                    serialized = synced.serialize();
                    reparsed = PairingSessionRecord.parse(serialized);
                    assertEquals(PairingSessionRecord.DurableState.PAIRED_SYNC_COMPLETE, reparsed.state());
                    assertTrue(reparsed.hasObservedSetupEvidence());
                    assertEquals(peerIdsUuid, reparsed.peerIdsDeviceId());
                    try (LegacyIdsPeerKeysCodec.PeerKeys decoded =
                                 LegacyIdsPeerKeysCodec.decodeOrNull(reparsed.strategyExtension())) {
                        assertNotNull(decoded);
                        assertArrayEquals(watchId.publicClassD(), decoded.copyClassDPublicKey());
                    }
                } finally {
                    base.destroy();
                    if (withKeys != null) withKeys.destroy();
                    if (activated != null) activated.destroy();
                    if (synced != null) synced.destroy();
                    if (reparsed != null) reparsed.destroy();
                    if (serialized != null) Arrays.fill(serialized, (byte) 0);
                    Arrays.fill(peerKeysExt, (byte) 0);
                    Arrays.fill(bond, (byte) 0);
                }
            }
        }

    @Test
        public void legacyS3NullRemoteIdentityRoundTripsAndRestoresWithoutIdentityWhileS4FailsClosed() {
            SecureRandom rng = new SecureRandom();
            AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(rng);
            AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(rng);
            AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(rng);
            byte[] localSnapshot = localMat.privateSnapshot();
            byte[] watchD70 = watchMat.classDPublicKeysPayload();
            byte[] watchC70 = watchMat.classCPublicKeysPayload();
            byte[] bond = BluetoothBondSecretRecord.encode(
                    1, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1},
                    1, new byte[]{0x11, 0x12, 0x13, 0x14, 0x15, (byte) 0xC2},
                    1, new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC3},
                    randomBytes16(1), randomBytes16(2), randomBytes16(3), 16);
            PairingSessionRecord baseS3 = null;
            PairingSessionRecord promoted = null;
            PairingSessionRecord parsed = null;
            PairingSessionRecord baseS2 = null;
            PairingSessionRecord promotedS2 = null;
            Fixture s4Fixture = Fixture.create();
            PairingSessionRecord s4Record = null;
            byte[] serialized = null;
            try {
                assertEquals(70, watchD70.length);
                assertEquals(70, watchC70.length);
                baseS3 = PairingSessionRecord.createLegacyBonded(
                        randomBytes16(21),
                        PairingStrategyId.DIRECT_IPSEC_S3,
                        IdsLinkKind.DIRECT_IPSEC_OOBK,
                        bond,
                        true,
                        0,
                        new byte[8],
                        "Apple Watch",
                        "18U80",
                        "Watch5,4",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        null);
                promoted = baseS3.withLegacyS3ClassCEstablished(
                        localSnapshot, null, watchD70, watchC70, addresses,
                        "Apple Watch", "18U80", null);
                assertEquals(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED, promoted.state());
                assertTrue(promoted.addressesConfirmed());

                serialized = promoted.serialize();
                parsed = PairingSessionRecord.parse(serialized);
                assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, parsed.pairingStrategy());
                assertEquals(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED, parsed.state());
                assertTrue(parsed.addressesConfirmed());
                assertEquals("18U80", parsed.peerBuildVersion());

                OrdinaryIkeAuth.PeerMaterial classDOnly = parsed.restoreRemoteClassDPeerMaterial();
                OrdinaryIkeAuth.PeerMaterial both = parsed.restoreRemotePeerMaterial();
                OrdinaryIkeAuth.PeerMaterial expected = OrdinaryIkeAuth.PeerMaterial.fromPairingPayloadsOptionalIdentity(
                        null, watchD70, watchC70);
                try {
                    assertFalse(classDOnly.hasIdentity());
                    assertThrows(IllegalStateException.class, classDOnly::identityUuid);
                    assertArrayEquals(
                            expected.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_D),
                            classDOnly.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_D));

                    assertFalse(both.hasIdentity());
                    assertThrows(IllegalStateException.class, both::identityUuid);
                    assertArrayEquals(
                            expected.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_D),
                            both.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_D));
                    assertArrayEquals(
                            expected.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_C),
                            both.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_C));
                } finally {
                    classDOnly.destroy();
                    both.destroy();
                    expected.destroy();
                }

                // Strategy 4 PeerMaterial.fromPairingPayloads(null, ...) and S4/non-S3 records still fail closed.
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(null, watchD70, watchC70));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(null, watchD70));

                s4Record = s4Fixture.createRecord();
                PairingSessionRecord finalS4 = s4Record;
                assertThrows(
                        IllegalStateException.class,
                        () -> finalS4.withLegacyS3ClassCEstablished(
                                localSnapshot, null, watchD70, watchC70, addresses,
                                "Apple Watch", "22U95", null));

                baseS2 = PairingSessionRecord.createLegacyBonded(
                        randomBytes16(31),
                        PairingStrategyId.SEQUENTIAL_S2,
                        IdsLinkKind.IDS_BT_LINK,
                        bond,
                        true,
                        0,
                        new byte[8],
                        "Apple Watch",
                        "16U569",
                        "Watch3,4",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        null);
                promotedS2 = baseS2.withLegacyS3ClassCEstablished(
                        localSnapshot, null, watchD70, watchC70, addresses,
                        "Apple Watch", "16U569", null);
                PairingSessionRecord finalS2 = promotedS2;
                assertThrows(IllegalArgumentException.class, finalS2::restoreRemoteClassDPeerMaterial);
                assertThrows(IllegalArgumentException.class, finalS2::restoreRemotePeerMaterial);
            } finally {
                if (parsed != null) parsed.destroy();
                if (promoted != null) promoted.destroy();
                if (baseS3 != null) baseS3.destroy();
                if (promotedS2 != null) promotedS2.destroy();
                if (baseS2 != null) baseS2.destroy();
                if (s4Record != null) s4Record.destroy();
                s4Fixture.destroy();
                localMat.destroy();
                watchMat.destroy();
                addresses.destroy();
                BridgeTestBytes.wipe(localSnapshot);
                BridgeTestBytes.wipe(watchD70);
                BridgeTestBytes.wipe(watchC70);
                BridgeTestBytes.wipe(bond);
                BridgeTestBytes.wipe(serialized);
            }
        }

    @Test
        public void remoteClassAField49RoundTripsAndPreservesAcrossProgressAndRedrive() {
            SecureRandom rng = new SecureRandom();
            AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generateWithClassA(rng);
            AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generateWithClassA(rng);
            AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(rng);
            byte[] localSnapshot = localMat.privateSnapshot();
            byte[] watchId48 = watchMat.identityPayload();
            byte[] watchD70 = watchMat.classDPublicKeysPayload();
            byte[] watchC70 = watchMat.classCPublicKeysPayload();
            byte[] watchA64 = watchMat.classAPublicKeysLegacyPayload();
            byte[] watchA70 = new byte[AppleNetworkRelayPairingMaterial.MODERN_PUBLIC_KEYS_PAYLOAD_LENGTH];
            watchA70[0] = 1;
            watchA70[2] = 32;
            System.arraycopy(watchA64, 0, watchA70, 3, 32);
            watchA70[35] = 2;
            watchA70[37] = 32;
            System.arraycopy(watchA64, 32, watchA70, 38, 32);
            BridgeTestBytes.wipe(watchA64);
            byte[] bond = BluetoothBondSecretRecord.encode(
                    1, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1},
                    1, new byte[]{0x11, 0x12, 0x13, 0x14, 0x15, (byte) 0xC2},
                    1, new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC3},
                    randomBytes16(1), randomBytes16(2), randomBytes16(3), 16);
            byte[] invalidClassA = new byte[10];
            List<PairingSessionRecord> records = new ArrayList<>();
            byte[] serializedWithA = null;
            byte[] serializedWithoutA = null;
            try {
                PairingSessionRecord base = PairingSessionRecord.createLegacyBonded(
                        randomBytes16(41),
                        PairingStrategyId.DIRECT_IPSEC_S3,
                        IdsLinkKind.DIRECT_IPSEC_OOBK,
                        bond,
                        true,
                        0,
                        new byte[8],
                        "Apple Watch",
                        "19U512",
                        "Watch6,1",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString(),
                        null);
                records.add(base);

                // Invalid remoteClassA is rejected cleanly without mutating base.
                assertThrows(IllegalArgumentException.class, () ->
                        base.withLegacyS3ClassCEstablished(
                                localSnapshot, watchId48, watchD70, watchC70, invalidClassA,
                                addresses, "Apple Watch", "19U512", null));

                // Record without field 49 parses backward-compatibly and throws on Class-A lookup.
                PairingSessionRecord withoutA = base.withLegacyS3ClassCEstablished(
                        localSnapshot, watchId48, watchD70, watchC70, null,
                        addresses, "Apple Watch", "19U512", null);
                records.add(withoutA);
                serializedWithoutA = withoutA.serialize();
                assertFalse(hasAwp2Field(serializedWithoutA, PairingSessionRecord.FIELD_REMOTE_CLASS_A));
                PairingSessionRecord parsedWithoutA = PairingSessionRecord.parse(serializedWithoutA);
                records.add(parsedWithoutA);
                assertNull(parsedWithoutA.remoteClassA);
                OrdinaryIkeAuth.PeerMaterial peerWithoutA = parsedWithoutA.restoreRemotePeerMaterial();
                try {
                    assertThrows(IllegalArgumentException.class,
                            () -> peerWithoutA.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_A));
                } finally {
                    peerWithoutA.destroy();
                }

                // Record with field 49 round-trips through AWP2 and restores Class-A keys for DIRECT_IPSEC_S3.
                PairingSessionRecord withA = base.withLegacyS3ClassCEstablished(
                        localSnapshot, watchId48, watchD70, watchC70, watchA70,
                        addresses, "Apple Watch", "19U512", null);
                records.add(withA);
                serializedWithA = withA.serialize();
                assertTrue(hasAwp2Field(serializedWithA, PairingSessionRecord.FIELD_REMOTE_CLASS_A));
                PairingSessionRecord parsedWithA = PairingSessionRecord.parse(serializedWithA);
                records.add(parsedWithA);
                assertArrayEquals(watchA70, parsedWithA.remoteClassA);

                OrdinaryIkeAuth.PeerMaterial expectedPeer = OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(
                        watchId48, watchD70, watchC70, watchA70);
                OrdinaryIkeAuth.PeerMaterial restoredPeer = parsedWithA.restoreRemotePeerMaterial();
                try {
                    assertArrayEquals(
                            expectedPeer.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_A),
                            restoredPeer.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_A));
                } finally {
                    restoredPeer.destroy();
                    expectedPeer.destroy();
                }

                // Also verify null remoteIdentity + field 49 restores Class-A keys.
                PairingSessionRecord noIdWithA = base.withLegacyS3ClassCEstablished(
                        localSnapshot, null, watchD70, watchC70, watchA70,
                        addresses, "Apple Watch", "19U512", null);
                records.add(noIdWithA);
                OrdinaryIkeAuth.PeerMaterial restoredNoIdPeer = noIdWithA.restoreRemotePeerMaterial();
                OrdinaryIkeAuth.PeerMaterial expectedNoIdPeer =
                        OrdinaryIkeAuth.PeerMaterial.fromPairingPayloadsOptionalIdentity(
                                null, watchD70, watchC70, watchA70);
                try {
                    assertFalse(restoredNoIdPeer.hasIdentity());
                    assertArrayEquals(
                            expectedNoIdPeer.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_A),
                            restoredNoIdPeer.publicEd25519(OrdinaryIkeAuth.DataClass.CLASS_A));
                } finally {
                    restoredNoIdPeer.destroy();
                    expectedNoIdPeer.destroy();
                }

                // Preserved across withLegacyProgress, redriveInitialSyncCheckpoint, and redriveActivationCheckpoint.
                PairingSessionRecord activated = parsedWithA.withLegacyProgress(
                        PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
                        IdsLinkKind.DIRECT_IPSEC_OOBK,
                        "Watch6,1",
                        "19U512",
                        null);
                records.add(activated);
                assertArrayEquals(watchA70, activated.remoteClassA);

                PairingSessionRecord redrivenSync = activated.redriveInitialSyncCheckpoint();
                records.add(redrivenSync);
                assertArrayEquals(watchA70, redrivenSync.remoteClassA);

                PairingSessionRecord redrivenActivation = activated.redriveActivationCheckpoint();
                records.add(redrivenActivation);
                assertArrayEquals(watchA70, redrivenActivation.remoteClassA);
            } finally {
                for (PairingSessionRecord record : records) record.destroy();
                localMat.destroy();
                watchMat.destroy();
                addresses.destroy();
                BridgeTestBytes.wipe(localSnapshot);
                BridgeTestBytes.wipe(watchId48);
                BridgeTestBytes.wipe(watchD70);
                BridgeTestBytes.wipe(watchC70);
                BridgeTestBytes.wipe(watchA70);
                BridgeTestBytes.wipe(bond);
                BridgeTestBytes.wipe(invalidClassA);
                BridgeTestBytes.wipe(serializedWithA);
                BridgeTestBytes.wipe(serializedWithoutA);
            }
        }

    private static boolean hasAwp2Field(byte[] serialized, int targetType) {
            ByteBuffer buf = ByteBuffer.wrap(serialized);
            int end = serialized.length - PairingSessionRecord.DIGEST_LENGTH;
            buf.position(PairingSessionRecord.HEADER_LENGTH);
            while (buf.position() + 6 <= end) {
                int type = buf.getShort() & 0xffff;
                int len = buf.getInt();
                if (type == targetType) return true;
                buf.position(buf.position() + len);
            }
            return false;
        }

    private static void putU16String(ByteBuffer buf, String value) {
            byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            buf.putShort((short) bytes.length);
            buf.put(bytes);
        }

    private static byte[] randomBytes16(int seed) {
            byte[] out = new byte[16];
            for (int i = 0; i < 16; i++) {
                out[i] = (byte) (seed + i);
            }
            return out;
        }

    // --- PairingSessionEnvelopeTest ---

    @Test
        public void matchesDeterministicAesGcmKnownAnswerAndRoundTrips()
                throws Exception {
            byte[] plaintext = BridgeTestBytes.sequence(0x20, 96);
            SecretKeySpec key = new SecretKeySpec(
                    BridgeTestBytes.sequence(0x00, 32),
                    "AES");
            byte[] iv = BridgeTestBytes.sequence(0xa0, 12);
            byte[] encrypted =
                    PairingSessionEnvelope.encryptWithIv(
                            plaintext,
                            key,
                            iv);
            try {
                assertEquals(
                        PairingSessionEnvelope.MAGIC.length
                                + 1
                                + PairingSessionEnvelope.IV_LENGTH
                                + plaintext.length
                                + 16,
                        encrypted.length);
                assertArrayEquals(
                        BridgeTestBytes.hex("41575045020ca0a1a2a3a4a5a6a7a8a9aaab"
                                + "c6395e0e61ee24984a4cadf82b57eef1"
                                + "409d6b23a682745ba4371cbd43964b3e"
                                + "923705bceb67157a17d54e834537cdb6"
                                + "174a141b36854c2919075105f82ddbef"
                                + "d4dde70c54c082879c8b9573e3a3a2d"
                                + "5bd7ad9d7b1b4ef0d960c44e1cde733"
                                + "ebbcb15c8b8cad3623b725685b42136d34"),
                        encrypted);
                assertArrayEquals(
                        plaintext,
                        PairingSessionEnvelope.decrypt(
                                encrypted,
                                key));
            } finally {
                BridgeTestBytes.wipe(plaintext);
                BridgeTestBytes.wipe(iv);
                BridgeTestBytes.wipe(encrypted);
            }
        }

    @Test
        public void providerGeneratedIvChangesCiphertextAndTamperingFails()
                throws Exception {
            byte[] plaintext = BridgeTestBytes.sequence(1, 128);
            SecretKeySpec key = new SecretKeySpec(
                    BridgeTestBytes.sequence(9, 32),
                    "AES");
            byte[] first =
                    PairingSessionEnvelope.encrypt(
                            plaintext,
                            key,
                            new SecureRandom());
            byte[] second =
                    PairingSessionEnvelope.encrypt(
                            plaintext,
                            key,
                            new SecureRandom());
            try {
                org.junit.Assert.assertFalse(
                        Arrays.equals(first, second));
                assertEquals(
                        PairingSessionEnvelope.IV_LENGTH,
                        first[PairingSessionEnvelope.MAGIC.length]
                                & 0xff);
                assertEquals(
                        PairingSessionEnvelope.IV_LENGTH,
                        second[PairingSessionEnvelope.MAGIC.length]
                                & 0xff);
                first[first.length - 1] ^= 1;
                assertThrows(
                        Exception.class,
                        () -> PairingSessionEnvelope.decrypt(
                                first,
                                key));
            } finally {
                BridgeTestBytes.wipe(plaintext);
                BridgeTestBytes.wipe(first);
                BridgeTestBytes.wipe(second);
            }
        }

    // --- PairingReplacementBackupTest ---

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    private static final String PAIR = "79105820-c9ef-4b5c-b2aa-16938715ed30";

    private static final String SESSION = "pairing-session.v2.aesgcm", BOND = "bluetooth-bond.v1.aesgcm";

    private static final byte[] SEALED_PAIR = {1, 8, 2, 4}

    , SEALED_BOND = {9, 5, 7};

    private Path directory() throws IOException {
            Path dir = temporary.newFolder().toPath();
            Files.write(dir.resolve(SESSION), SEALED_PAIR);
            Files.write(dir.resolve(BOND), SEALED_BOND);
            return dir;
        }

    private Path archive(Path directory) throws IOException {
            try (var rows = Files.list(directory.resolve("pairing-backups"))) { return rows.findFirst().orElseThrow(); }
        }

    @Test public void replacementPreservesEncryptedRecordsAndUnrelatedIdentityFiles() throws Exception {
            Path dir = directory();
            Files.write(dir.resolve("ids-identity"), new byte[]{6});
            var backup = PairingReplacementBackup.stage(dir, PAIR, PAIR, 42);
            assertArrayEquals(SEALED_PAIR, Files.readAllBytes(dir.resolve(SESSION)));
            assertArrayEquals(SEALED_PAIR, Files.readAllBytes(archive(dir).resolve(SESSION)));
            assertArrayEquals(SEALED_BOND, Files.readAllBytes(archive(dir).resolve(BOND)));
            backup.retire();
            assertFalse(Files.exists(dir.resolve(SESSION)));
            assertFalse(Files.exists(dir.resolve(BOND)));
            assertArrayEquals(new byte[]{6}, Files.readAllBytes(dir.resolve("ids-identity")));
            backup.restoreMissing();
            assertArrayEquals(SEALED_PAIR, Files.readAllBytes(dir.resolve(SESSION)));
            assertArrayEquals(SEALED_BOND, Files.readAllBytes(dir.resolve(BOND)));
        }

    @Test public void changedRecordAbortsBeforeRemovingAnyOriginal() throws Exception {
            Path dir = directory();
            var backup = PairingReplacementBackup.stage(dir, PAIR, null, 0);
            Files.write(dir.resolve(BOND), new byte[]{3});
            assertThrows(IOException.class, backup::retire);
            assertArrayEquals(SEALED_PAIR, Files.readAllBytes(dir.resolve(SESSION)));
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(dir.resolve(BOND)));
        }

    @Test public void corruptArchiveCannotBeRestoredOrOverwriteNewRecords() throws Exception {
            Path dir = directory();
            var backup = PairingReplacementBackup.stage(dir, PAIR, PAIR, 1);
            backup.retire();
            Files.write(archive(dir).resolve(SESSION), new byte[]{0});
            assertThrows(IOException.class, backup::restoreMissing);
            assertFalse(Files.exists(dir.resolve(SESSION)));
            Files.write(dir.resolve(SESSION), new byte[]{3});
            backup.restoreMissing();
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(dir.resolve(SESSION)));
        }

    @Test public void stagingFailureAndMismatchedConfirmationPreserveOriginals() throws Exception {
            Path dir = directory();
            assertThrows(IllegalArgumentException.class, () -> PairingReplacementBackup.stage(dir, PAIR,
                    "ba670763-622e-4fab-a98a-a507f65e0b75", 0));
            Files.delete(dir.resolve(BOND));
            Files.createSymbolicLink(dir.resolve(BOND), dir.resolve(SESSION));
            assertThrows(IOException.class, () -> PairingReplacementBackup.stage(dir, PAIR, null, 0));
            assertArrayEquals(SEALED_PAIR, Files.readAllBytes(dir.resolve(SESSION)));
            assertTrue(Files.isSymbolicLink(dir.resolve(BOND)));
        }
}
