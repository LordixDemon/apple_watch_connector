package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class LegacyTerminusIkeCodecTest {

    @Test
    public void respondsToSaInitAndDecryptsInitiatorProtectedMessage() throws Exception {
        SecureRandom random = new SecureRandom();
        IkeV2Codec.InitiatorState initiator = IkeV2Codec.createControlSaInit(random);

        try (LegacyTerminusIkeCodec.ResponderSession responder =
                     LegacyTerminusIkeCodec.respondToSaInit(random, initiator.uikeFrame)) {
            byte[] respRelay = responder.relayResponseFrame();
            assertEquals(NetworkRelayPacketCodec.TYPE_IKEV2_POINT_TO_POINT, respRelay[0] & 0xff);
            int respIkeLen = ((respRelay[1] & 0xff) << 8) | (respRelay[2] & 0xff);
            byte[] respIke = java.util.Arrays.copyOfRange(respRelay, 3, 3 + respIkeLen);

            IkeV2SessionCrypto.ControlSaInitResponse parsedResp =
                    parseSaInitResponseForTest(respIke, initiator.initiatorSpi);
            IkeV2SessionCrypto.IkeSaKeys keys =
                    IkeV2ProtectedPacketCrypto.deriveInitialKeys(initiator, parsedResp);

            // Simulate initiator sending IKE_AUTH (msgId=1) with IDi(KEY_ID) + AUTH + NOTIFY(0xC4EB)
            byte[] idiBody = concat(new byte[]{11, 0, 0, 0}, "com.apple.test".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] authBody = concat(new byte[]{2, 0, 0, 0}, new byte[32]);
            byte[] notifyBody = new byte[]{0, 0, (byte) 0xC4, (byte) 0xEB, 1, 2, 3, 4};
            byte[] inner = concat(
                    payload(39, idiBody),
                    payload(41, authBody),
                    payload(0, notifyBody));
            List<byte[]> packets = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                    random,
                    initiator.initiatorSpi,
                    parsedResp.responderSpi,
                    keys.skEi,
                    false,
                    IkeV2SessionCrypto.EXCHANGE_IKE_AUTH,
                    1,
                    inner,
                    35,
                    1280);
            assertEquals(1, packets.size());
            byte[] authRelay = NetworkRelayPacketCodec.encodeIke(packets.get(0));
            String summary = responder.acceptProtectedInitiatorSdu(authRelay);
            assertNotNull(summary);
            assertTrue(summary, summary.contains("IDi(type=11,len=14)"));
            assertTrue(summary, summary.contains("AUTH(method=2,len=32)"));
            assertTrue(summary, summary.contains("NOTIFY(0xC4EB,proto=0,spi=0,data=4)"));
        }
    }

    @Test
    public void identifiesSmpLtkPskRespondsToIkeAuthAndInspectsEsp() throws Exception {
        SecureRandom random = new SecureRandom();
        IkeV2Codec.InitiatorState initiator = IkeV2Codec.createControlSaInit(random);
        byte[] smpLtk = new byte[16];
        random.nextBytes(smpLtk);

        try (LegacyTerminusIkeCodec.ResponderSession responder =
                     LegacyTerminusIkeCodec.respondToSaInit(random, initiator.uikeFrame);
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(smpLtk, null)) {
            byte[] respRelay = responder.relayResponseFrame();
            int respIkeLen = ((respRelay[1] & 0xff) << 8) | (respRelay[2] & 0xff);
            byte[] respIke = java.util.Arrays.copyOfRange(respRelay, 3, 3 + respIkeLen);

            IkeV2SessionCrypto.ControlSaInitResponse parsedResp =
                    parseSaInitResponseForTest(respIke, initiator.initiatorSpi);
            IkeV2SessionCrypto.IkeSaKeys keys =
                    IkeV2ProtectedPacketCrypto.deriveInitialKeys(initiator, parsedResp);

            byte[] idiBody = concat(new byte[]{11, 0, 0, 0},
                    LegacyWatchPairingCodec.TERMINUS_OOBK_KEY_ID.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] macId = IkeV2ProtectedPacketCrypto.prf(keys.skPi, idiBody);
            byte[] signedOctets = concat(initiator.ikePacket, parsedResp.responderNonce, macId);
            byte[] paddedPsk = IkeV2ProtectedPacketCrypto.prf(
                    smpLtk, "Key Pad for IKEv2".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] authMac = IkeV2ProtectedPacketCrypto.prf(paddedPsk, signedOctets);

            byte[] initChildSpi = new byte[]{0x11, 0x22, 0x33, 0x44};
            byte[] saBody = OrdinaryIkeAuthWireCodec.initiatorSaBody(initChildSpi);
            byte[] authBody = concat(new byte[]{2, 0, 0, 0}, authMac);
            byte[] inner = concat(
                    payload(41, idiBody),
                    payload(36, new byte[]{0, 0, 0x40, 0x00}),
                    payload(39, idiBody),
                    payload(41, authBody),
                    payload(41, new byte[]{0, 0, 0x40, 0x07}),
                    payload(41, new byte[]{0, 0, 0x40, 0x0a}),
                    payload(33, new byte[]{0, 0, 0x40, 0x0b}),
                    payload(44, saBody),
                    payload(45, OrdinaryIkeAuth.TRAFFIC_SELECTORS_BODY),
                    payload(41, OrdinaryIkeAuth.TRAFFIC_SELECTORS_BODY),
                    payload(0, new byte[]{0, 0, (byte) 0xc3, 0x50}));

            List<byte[]> packets = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                    random, initiator.initiatorSpi, parsedResp.responderSpi,
                    keys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, inner, 35, 1280);
            assertEquals(1, packets.size());

            LegacyTerminusIkeCodec.ProtectedSduOutcome outcome = responder.acceptProtectedInitiatorSdu(
                    random, NetworkRelayPacketCodec.encodeIke(packets.get(0)), material);
            assertNotNull(outcome);
            assertTrue(outcome.summary(), "smpLtk/rfc7296".equals(outcome.authMatchLabel()));
            assertTrue(outcome.childSaEstablished());
            assertNotNull(outcome.relayResponseFrame());

            byte[] respAuthRelay = outcome.relayResponseFrame();
            int respAuthLen = ((respAuthRelay[1] & 0xff) << 8) | (respAuthRelay[2] & 0xff);
            byte[] respAuthIke = java.util.Arrays.copyOfRange(respAuthRelay, 3, 3 + respAuthLen);
            IkeV2SessionCrypto.DecryptedIntermediatePart decResp = IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                    respAuthIke, initiator.initiatorSpi, parsedResp.responderSpi,
                    keys.skEr, true, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1);

            // Extract responder Child SPI from SA payload (type 33)
            byte[] respChildSpi = null;
            int pt = decResp.firstInnerPayload;
            int off = 0;
            while (pt != 0) {
                int np = decResp.plaintext[off] & 0xff;
                int plen = ((decResp.plaintext[off + 2] & 0xff) << 8) | (decResp.plaintext[off + 3] & 0xff);
                if (pt == 33) {
                    respChildSpi = OrdinaryIkeAuthWireCodec.parseResponderSa(
                            java.util.Arrays.copyOfRange(decResp.plaintext, off + 4, off + plen));
                }
                off += plen;
                pt = np;
            }
            assertNotNull(respChildSpi);

            OrdinaryChildSaCrypto.ChildSaKeys childKeys =
                    OrdinaryChildSaCrypto.derive(keys, initChildSpi, respChildSpi);
            OrdinaryChildSaCrypto.EspSession initEsp =
                    childKeys.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
            byte[] clearIpv6 = new byte[48];
            clearIpv6[0] = 0x60;
            clearIpv6[5] = 8; // payload len 8
            clearIpv6[6] = 17; // UDP
            clearIpv6[7] = 64;
            byte[] encryptedIpv6 = initEsp.encryptIpv6Transport(clearIpv6);
            String espDiag = responder.inspectInboundDataSdu(
                    NetworkRelayPacketCodec.encodeUncompressedIp(encryptedIpv6));
            assertNotNull(espDiag);
            assertTrue(espDiag, espDiag.contains("ESP(IIV) DECRYPTED OK"));
            assertTrue(espDiag, espDiag.contains("nextHdr=17"));
        }
    }

    @Test
    public void identifiesGenericPinOobkOpticalAndHkdf34Psks() throws Exception {
        SecureRandom random = new SecureRandom();
        byte[] smpLtk = new byte[16];
        byte[] opticalOob16 = new byte[16];
        random.nextBytes(smpLtk);
        random.nextBytes(opticalOob16);

        byte[] hkdf34 = hkdfSha256ForTest(
                smpLtk,
                LegacyWatchPairingCodec.TERMINUS_OOBK_KEY_ID.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                34);
        byte[] genericBtPinOobk = "Apple Watch Pairing Bluetooth PIN!".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

        byte[][] targetPsks = new byte[][]{genericBtPinOobk, opticalOob16};
        String[] expectedPrefixes = new String[]{
                "nrGenericBtPinOobk/",
                "opticalOob16/"
        };
        try (LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(smpLtk, opticalOob16)) {
            for (int i = 0; i < targetPsks.length; i++) {
                IkeV2Codec.InitiatorState initiator = IkeV2Codec.createControlSaInit(random);
                try (LegacyTerminusIkeCodec.ResponderSession responder =
                             LegacyTerminusIkeCodec.respondToSaInit(random, initiator.uikeFrame)) {
                    byte[] respRelay = responder.relayResponseFrame();
                    int respIkeLen = ((respRelay[1] & 0xff) << 8) | (respRelay[2] & 0xff);
                    byte[] respIke = java.util.Arrays.copyOfRange(respRelay, 3, 3 + respIkeLen);
                    IkeV2SessionCrypto.ControlSaInitResponse parsedResp =
                            parseSaInitResponseForTest(respIke, initiator.initiatorSpi);
                    IkeV2SessionCrypto.IkeSaKeys keys =
                            IkeV2ProtectedPacketCrypto.deriveInitialKeys(initiator, parsedResp);

                    byte[] idiBody = concat(new byte[]{11, 0, 0, 0},
                            LegacyWatchPairingCodec.TERMINUS_OOBK_KEY_ID.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    byte[] macId = IkeV2ProtectedPacketCrypto.prf(keys.skPi, idiBody);
                    byte[] signedOctets = concat(initiator.ikePacket, parsedResp.responderNonce, macId);
                    byte[] paddedPsk = IkeV2ProtectedPacketCrypto.prf(
                            targetPsks[i], "Key Pad for IKEv2".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    byte[] authMac = IkeV2ProtectedPacketCrypto.prf(paddedPsk, signedOctets);
                    byte[] authBody = concat(new byte[]{2, 0, 0, 0}, authMac);
                    byte[] inner = concat(
                            payload(39, idiBody),
                            payload(0, authBody));
                    List<byte[]> packets = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                            random, initiator.initiatorSpi, parsedResp.responderSpi,
                            keys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, inner, 35, 1280);
                    LegacyTerminusIkeCodec.ProtectedSduOutcome outcome = responder.acceptProtectedInitiatorSdu(
                            random, NetworkRelayPacketCodec.encodeIke(packets.get(0)), material);
                    assertNotNull("Expected outcome for index " + i, outcome);
                    assertTrue(
                            "Expected " + expectedPrefixes[i] + " but got " + outcome.authMatchLabel(),
                            outcome.authMatchLabel() != null && outcome.authMatchLabel().startsWith(expectedPrefixes[i]));
                }
            }
            // Verify HKDF-34 directly via findMatchingPsk with observed MAC
            byte[] obsId = concat(new byte[]{11, 0, 0, 0},
                    LegacyWatchPairingCodec.TERMINUS_OOBK_KEY_ID.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] fakeSaInit = new byte[]{1, 2, 3, 4};
            byte[] fakeNr = new byte[]{5, 6, 7, 8};
            byte[] fakeSkPi = new byte[64];
            byte[] macId = IkeV2ProtectedPacketCrypto.prf(fakeSkPi, obsId);
            byte[] signed = concat(fakeSaInit, fakeNr, macId);
            byte[] paddedHkdf = IkeV2ProtectedPacketCrypto.prf(
                    hkdf34, "Key Pad for IKEv2".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] obsMac = IkeV2ProtectedPacketCrypto.prf(paddedHkdf, signed);
            LegacyTerminusPskAuth.MatchOutcome hkdfOutcome = LegacyTerminusPskAuth.findMatchingPsk(
                    IkeV2ProtectedPacketCrypto::prf,
                    fakeSkPi, fakeSkPi, fakeSaInit, fakeNr, obsId, obsId, obsMac, material);
            try (LegacyTerminusPskAuth.AuthMatch match = hkdfOutcome.match()) {
                assertNotNull(match);
                assertEquals("smpLtk_hkdf256_oobk_34/rfc7296", match.label);
            }
        }
    }

    private static byte[] hkdfSha256ForTest(byte[] ikm, byte[] info, int len) throws Exception {
        javax.crypto.Mac hmac = javax.crypto.Mac.getInstance("HmacSHA256");
        hmac.init(new javax.crypto.spec.SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = hmac.doFinal(ikm);
        byte[] okm = new byte[len];
        byte[] prev = new byte[0];
        int off = 0;
        int counter = 1;
        while (off < len) {
            hmac.init(new javax.crypto.spec.SecretKeySpec(prk, "HmacSHA256"));
            hmac.update(prev);
            hmac.update(info);
            hmac.update((byte) counter++);
            prev = hmac.doFinal();
            int take = Math.min(prev.length, len - off);
            System.arraycopy(prev, 0, okm, off, take);
            off += take;
        }
        return okm;
    }

    private static IkeV2SessionCrypto.ControlSaInitResponse parseSaInitResponseForTest(
            byte[] packet, byte[] expectedInitiatorSpi) {
        IkeV2Codec.IkePacketSummary summary = IkeV2Codec.parseSaInitResponse(packet, expectedInitiatorSpi);
        byte[] nonce = null;
        byte[] x448 = null;
        int pt = packet[16] & 0xff;
        int off = 28;
        while (pt != 0) {
            int np = packet[off] & 0xff;
            int plen = ((packet[off + 2] & 0xff) << 8) | (packet[off + 3] & 0xff);
            if (pt == 34) {
                x448 = java.util.Arrays.copyOfRange(packet, off + 8, off + plen);
            } else if (pt == 40) {
                nonce = java.util.Arrays.copyOfRange(packet, off + 4, off + plen);
            }
            off += plen;
            pt = np;
        }
        return new IkeV2SessionCrypto.ControlSaInitResponse(summary.responderSpi, nonce, x448, packet);
    }

    private static byte[] payload(int next, byte[] body) {
        byte[] out = new byte[4 + body.length];
        out[0] = (byte) next;
        out[2] = (byte) ((out.length >>> 8) & 0xff);
        out[3] = (byte) (out.length & 0xff);
        System.arraycopy(body, 0, out, 4, body.length);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }

    @Test
    public void legacyS3PipeExchangesNotifiesAndEstablishesClassD() throws Exception {
        SecureRandom random = new SecureRandom();
        byte[] localUuid = new byte[16];
        random.nextBytes(localUuid);
        localUuid[0] = (byte) 0xFF;
        byte[] localPrelude = NrLinkBluetoothPrelude.encode(
                NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS,
                localUuid,
                NrLinkBluetoothPrelude.FLAG_COMPANION_APL);

        byte[] watchUuid = new byte[16];
        Arrays.fill(watchUuid, (byte) 0x55);
        watchUuid[0] = 0x11;
        byte[] watchPrelude = NrLinkBluetoothPrelude.encodeUuidOnly(
                NrLinkBluetoothPrelude.PairingState.fromWireValue(10), watchUuid);
        assertEquals(33, watchPrelude.length);

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, localPrelude, watchPrelude, "iPhone", "24A435", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {

            // 1. Pairing IKE_SA_INIT -> IKE_AUTH with "Apple Watch Pairing Bluetooth PIN!"
            IkeV2Codec.InitiatorState pairInit = IkeV2Codec.createControlSaInit(random);
            LegacyS3PipeSession.StepOutcome saOut = pipe.acceptInboundSdu(pairInit.uikeFrame, material);
            assertNotNull(saOut.relayResponseFrame);
            int pairRespLen = ((saOut.relayResponseFrame[1] & 0xff) << 8) | (saOut.relayResponseFrame[2] & 0xff);
            byte[] pairRespIke = java.util.Arrays.copyOfRange(saOut.relayResponseFrame, 3, 3 + pairRespLen);
            saOut.wipeResponse();

            IkeV2SessionCrypto.ControlSaInitResponse parsedPairResp =
                    parseSaInitResponseForTest(pairRespIke, pairInit.initiatorSpi);
            IkeV2SessionCrypto.IkeSaKeys pairKeys =
                    IkeV2ProtectedPacketCrypto.deriveInitialKeys(pairInit, parsedPairResp);

            byte[] genericOobk = "Apple Watch Pairing Bluetooth PIN!".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            byte[] idiBody = concat(new byte[]{11, 0, 0, 0},
                    LegacyWatchPairingCodec.TERMINUS_OOBK_KEY_ID.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] macId = IkeV2ProtectedPacketCrypto.prf(pairKeys.skPi, idiBody);
            byte[] signed = concat(pairInit.ikePacket, parsedPairResp.responderNonce, macId);
            byte[] paddedPsk = IkeV2ProtectedPacketCrypto.prf(
                    genericOobk, "Key Pad for IKEv2".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] authMac = IkeV2ProtectedPacketCrypto.prf(paddedPsk, signed);
            byte[] authBody = concat(new byte[]{2, 0, 0, 0}, authMac);
            byte[] inner = concat(payload(39, idiBody), payload(0, authBody));
            List<byte[]> authPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                    random, pairInit.initiatorSpi, parsedPairResp.responderSpi,
                    pairKeys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, inner, 35, 1280);

            LegacyS3PipeSession.StepOutcome authOut = pipe.acceptInboundSdu(
                    NetworkRelayPacketCodec.encodeIke(authPkts.get(0)), material);
            assertEquals("nrGenericBtPinOobk/rfc7296", authOut.authMatchLabel);
            assertNotNull(authOut.relayResponseFrame);
            int authRspLen = ((authOut.relayResponseFrame[1] & 0xff) << 8) | (authOut.relayResponseFrame[2] & 0xff);
            byte[] authRspIke = java.util.Arrays.copyOfRange(authOut.relayResponseFrame, 3, 3 + authRspLen);
            authOut.wipeResponse();

            // Decrypt companion's IKE_AUTH RSP and extract companion 0xC4AF identity + 0xC4EB Class D keys
            IkeV2SessionCrypto.DecryptedIntermediatePart decAuthRsp = IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                    authRspIke, pairInit.initiatorSpi, parsedPairResp.responderSpi,
                    pairKeys.skEr, true, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1);
            List<LegacyTerminusIkeCodec.NotifyItem> compNotifies =
                    LegacyTerminusIkeCodec.parseNotifyPayloads(decAuthRsp.firstInnerPayload, decAuthRsp.plaintext);
            byte[] compId48 = null;
            byte[] compD64 = null;
            byte[] compC64 = null;
            for (LegacyTerminusIkeCodec.NotifyItem n : compNotifies) {
                if (n.type() == LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY) compId48 = n.data().clone();
                if (n.type() == LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS) compD64 = n.data().clone();
                if (n.type() == LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS) compC64 = n.data().clone();
                n.wipe();
            }
            assertNotNull(compId48);
            assertEquals(48, compId48.length);
            assertNotNull(compD64);
            assertEquals(64, compD64.length);
            assertNotNull(compC64);

            // 2. Simulated Watch sends INFORMATIONAL id=2 with its own legacy private notifies + remote prelude
            AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
            byte[] watchId48 = watchMat.identityPayload();
            byte[] watchD64 = watchMat.classDPublicKeysLegacyPayload();
            byte[] watchC64 = watchMat.classCPublicKeysLegacyPayload();
            byte[] shortBdd9 = new byte[33];
            byte[] infoPlaintext = concat(
                    payload(41, concat(new byte[]{0, 0, (byte) 0xC4, (byte) 0xEB}, watchD64)),
                    payload(41, concat(new byte[]{0, 0, (byte) 0xC4, (byte) 0xEC}, watchC64)),
                    payload(41, concat(new byte[]{0, 0, (byte) 0xBD, (byte) 0xD9}, shortBdd9)),
                    payload(0, concat(new byte[]{0, 0, (byte) 0xC4, (byte) 0xAF}, watchId48)));
            List<byte[]> infoPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                    random, pairInit.initiatorSpi, parsedPairResp.responderSpi,
                    pairKeys.skEi, false, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2, infoPlaintext, 41, 1280);
            LegacyS3PipeSession.StepOutcome infoOut = pipe.acceptInboundSdu(
                    NetworkRelayPacketCodec.encodeIke(infoPkts.get(0)), material);
            assertTrue(infoOut.pairingKeysReady);
            assertNotNull(infoOut.relayResponseFrame);
            infoOut.wipeResponse();

            // 3. Watch starts Class D session (SA_INIT -> Ordinary IKE_AUTH msgId=1, NO intermediate)
            OrdinaryIkeAuth.PeerMaterial compPeerMat =
                    OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(compId48, compD64, compC64);
            IkeV2Codec.InitiatorState classDInit = IkeV2Codec.createControlSaInit(random);
            LegacyS3PipeSession.StepOutcome classDSaOut = pipe.acceptInboundSdu(classDInit.uikeFrame, material);
            int dSaLen = ((classDSaOut.relayResponseFrame[1] & 0xff) << 8) | (classDSaOut.relayResponseFrame[2] & 0xff);
            byte[] dSaIke = java.util.Arrays.copyOfRange(classDSaOut.relayResponseFrame, 3, 3 + dSaLen);
            classDSaOut.wipeResponse();

            IkeV2SessionCrypto.ControlSaInitResponse parsedDSa = parseSaInitResponseForTest(dSaIke, classDInit.initiatorSpi);
            IkeV2SessionCrypto.IkeSaKeys dKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(classDInit, parsedDSa);
            byte[] encId = AppleIkeEncryptedKeyId.seal(
                    java.util.Arrays.copyOfRange(compId48, 16, 48),
                    OrdinaryIkeAuth.DataClass.CLASS_D.serviceKeyId,
                    dKeys.initiatorNonce, dKeys.responderNonce,
                    dKeys.initiatorSpi, dKeys.responderSpi,
                    AppleIkeEncryptedKeyId.createPlaintext(compPeerMat.identityUuid(), random),
                    random);
            byte[] dIdi = AppleIkeEncryptedKeyId.buildIdPayloadBody(encId);
            byte[] dSigOct = AppleIkeEd25519Auth.buildSignedOctets(
                    classDInit.ikePacket, parsedDSa.responderNonce, dKeys.skPi, dIdi);
            byte[] dAuth = AppleIkeEd25519Auth.buildAuthBody(watchMat.signClassD(dSigOct));
            byte[] watchChildSpi = new byte[]{0x11, 0x22, 0x33, 0x44};
            byte[] dInner = OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                    dIdi, dAuth, watchChildSpi, OrdinaryIkeAuth.DataClass.CLASS_D);
            List<byte[]> dAuthPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                    random, dKeys.initiatorSpi, dKeys.responderSpi,
                    dKeys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                    dInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280);
            LegacyS3PipeSession.StepOutcome dAuthOut = pipe.acceptInboundSdu(
                    NetworkRelayPacketCodec.encodeIke(dAuthPkts.get(0)), material);
            assertTrue("Expected Class D established: " + dAuthOut.summary, dAuthOut.classDEstablished);
            assertNotNull(dAuthOut.relayResponseFrame);
            int dAuthLen = ((dAuthOut.relayResponseFrame[1] & 0xff) << 8) | (dAuthOut.relayResponseFrame[2] & 0xff);
            byte[] dAuthRespIke = Arrays.copyOfRange(dAuthOut.relayResponseFrame, 3, 3 + dAuthLen);
            byte[] compDChildSpi = null;
            for (OrdinaryIkeAuthWireCodec.Payload p : OrdinaryIkeAuthWireCodec.parsePayloadChain(
                    IkeV2Codec.PAYLOAD_NOTIFY,
                    IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                            dAuthRespIke, dKeys.initiatorSpi, dKeys.responderSpi,
                            dKeys.skEr, true, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1).plaintext)) {
                if (p.type == 33) {
                    compDChildSpi = OrdinaryIkeAuthWireCodec.parseResponderSa(p.body);
                    break;
                }
            }
            assertNotNull(compDChildSpi);
            dAuthOut.wipeResponse();

            // 4. Watch starts Class C session (SA_INIT -> Ordinary IKE_AUTH msgId=1)
            IkeV2Codec.InitiatorState classCInit = IkeV2Codec.createControlSaInit(random);
            LegacyS3PipeSession.StepOutcome classCSaOut = pipe.acceptInboundSdu(classCInit.uikeFrame, material);
            int cSaLen = ((classCSaOut.relayResponseFrame[1] & 0xff) << 8) | (classCSaOut.relayResponseFrame[2] & 0xff);
            byte[] cSaIke = Arrays.copyOfRange(classCSaOut.relayResponseFrame, 3, 3 + cSaLen);
            classCSaOut.wipeResponse();

            IkeV2SessionCrypto.ControlSaInitResponse parsedCSa = parseSaInitResponseForTest(cSaIke, classCInit.initiatorSpi);
            IkeV2SessionCrypto.IkeSaKeys cKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(classCInit, parsedCSa);
            byte[] cEncId = AppleIkeEncryptedKeyId.seal(
                    Arrays.copyOfRange(compId48, 16, 48),
                    OrdinaryIkeAuth.DataClass.CLASS_C.serviceKeyId,
                    cKeys.initiatorNonce, cKeys.responderNonce,
                    cKeys.initiatorSpi, cKeys.responderSpi,
                    AppleIkeEncryptedKeyId.createPlaintext(compPeerMat.identityUuid(), random),
                    random);
            byte[] cIdi = AppleIkeEncryptedKeyId.buildIdPayloadBody(cEncId);
            byte[] cSigOct = AppleIkeEd25519Auth.buildSignedOctets(
                    classCInit.ikePacket, parsedCSa.responderNonce, cKeys.skPi, cIdi);
            byte[] cAuth = AppleIkeEd25519Auth.buildAuthBody(watchMat.signClassC(cSigOct));
            byte[] watchCChildSpi = new byte[]{0x55, 0x66, 0x77, (byte) 0x88};
            byte[] cInner = OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                    cIdi, cAuth, watchCChildSpi, OrdinaryIkeAuth.DataClass.CLASS_C);
            List<byte[]> cAuthPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                    random, cKeys.initiatorSpi, cKeys.responderSpi,
                    cKeys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                    cInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280);
            LegacyS3PipeSession.StepOutcome cAuthOut = pipe.acceptInboundSdu(
                    NetworkRelayPacketCodec.encodeIke(cAuthPkts.get(0)), material);
            assertTrue("Expected Class C established: " + cAuthOut.summary, cAuthOut.classCEstablished);
            cAuthOut.wipeResponse();

            // 5. Detach into NormalLinkPipeSession & promote legacy S3 PairingSessionRecord
            L2capErtmSession companionErtm = new L2capErtmSession(0x0041, 0x0041, true);
            L2capErtmSession watchErtm = new L2capErtmSession(0x0041, 0x0041, true);
            byte[] testAddr = new byte[]{1, 2, 3, 4, 5, 6};
            byte[] testKey = new byte[16];
            Arrays.fill(testKey, (byte) 0x22);
            byte[] testBond = BluetoothBondSecretRecord.encode(
                    0, testAddr, 0, testAddr, 0, testAddr, testKey, testKey, testKey, 16);
            byte[] testGen = new byte[16];
            Arrays.fill(testGen, (byte) 0x44);
            PairingSessionRecord baseRecord = PairingSessionRecord.createLegacyBonded(
                    testGen,
                    dev.applewatchandroid.bridge.spi.PairingStrategyId.DIRECT_IPSEC_S3,
                    dev.applewatchandroid.bridge.spi.IdsLinkKind.NETWORK_RELAY_ESP,
                    testBond,
                    true, 0, new byte[8],
                    "Apple Watch", "10.6.1", "Watch5,11",
                    "00000000-0000-4000-8000-000000000001",
                    "00000000-0000-4000-8000-000000000002",
                    "00000000-0000-4000-8000-000000000003",
                    null);
            PairingSessionRecord promoted = pipe.promotePairingRecord(baseRecord);
            assertEquals(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED, promoted.state());
            assertTrue(promoted.addressesConfirmed());
            assertTrue(promoted.idsAuthenticationAccepted());

            try (NormalLinkPipeSession normalPipe = pipe.detachToNormalLinkPipe(companionErtm)) {
                assertTrue(normalPipe.registrationBarrierSatisfied());

                // Watch sends S3 post-AUTH msgId=2 (0xBDDA + 0xBDD9 notifies) over ERTM
                byte[] postInfoPlain = concat(
                        payload(41, new byte[]{0, 0, (byte) 0xBD, (byte) 0xDA, 0x01}),
                        payload(0, new byte[]{0, 0, (byte) 0xBD, (byte) 0xD9, 0x01}));
                List<byte[]> info2Pkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, dKeys.initiatorSpi, dKeys.responderSpi,
                        dKeys.skEi, false, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2, postInfoPlain, 41, 1280);
                byte[] info2Ertm = watchErtm.sendInformation(NetworkRelayPacketCodec.encodeIke(info2Pkts.get(0)));
                try (NormalLinkPipeSession.InboundResult res2 = normalPipe.acceptErtmFrame(info2Ertm)) {
                    assertFalse("Expected 57B IKE INFORMATIONAL ACK", res2.immediateErtmFrames().isEmpty());
                    for (byte[] f : res2.immediateErtmFrames()) {
                        try (L2capErtmSession.InboundResult ignored = watchErtm.accept(f)) {}
                    }
                }

                // Watch sends Class-D ESP TCP SYN inside TYPE_ENCAPSULATED_6LOWPAN (relayType=3)
                OrdinaryChildSaCrypto.ChildSaKeys watchChildD =
                        OrdinaryChildSaCrypto.derive(dKeys, watchChildSpi, compDChildSpi);
                OrdinaryChildSaCrypto.EspSession watchEspD =
                        watchChildD.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
                byte[] synPayload = new byte[20];
                synPayload[0] = (byte) 0xEE;
                synPayload[1] = (byte) 0xD0;
                synPayload[2] = (byte) (61315 >>> 8);
                synPayload[3] = (byte) 61315;
                synPayload[12] = 0x50;
                synPayload[13] = 0x02;
                byte[] clearIpv6 = Ipv6TcpPacketCodec.encode(
                        normalPipe.remoteClassD(), normalPipe.localClassD(),
                        (61000 & 0xffff), 61315, 100L, 0L, 0x02, 65535, 0, new byte[0], new byte[0]);
                byte[] espIpv6 = watchEspD.encryptIpv6Transport(clearIpv6);
                byte[] lowpanSdu = NetworkRelayPacketCodec.encodeLowpanClassC(espIpv6);
                assertEquals(NetworkRelayPacketCodec.TYPE_ENCAPSULATED_6LOWPAN, lowpanSdu[0] & 0xff);
                byte[] espErtm = watchErtm.sendInformation(lowpanSdu);
                try (NormalLinkPipeSession.InboundResult espRes = normalPipe.acceptErtmFrame(espErtm)) {
                    assertEquals(1, espRes.deliveredIp().size());
                    assertTrue(espRes.deliveredIp().get(0).protectedByEsp);
                    assertEquals(OrdinaryIkeAuth.DataClass.CLASS_D, espRes.deliveredIp().get(0).dataClass);
                    for (byte[] f : espRes.immediateErtmFrames()) {
                        try (L2capErtmSession.InboundResult ignored = watchErtm.accept(f)) {}
                    }
                }
                watchChildD.destroy();

                // 6. Post-handoff Watch initiates a replacement Class-D IKE_SA_INIT -> IKE_AUTH
                //    (mirroring Watch5,11 IKEv2Session[5] superseding IKEv2Session[3] after Class C).
                IkeV2Codec.InitiatorState classD5Init = IkeV2Codec.createControlSaInit(random);
                byte[] sa5Ertm = watchErtm.sendInformation(classD5Init.uikeFrame);
                byte[] sa5IkeResp;
                try (NormalLinkPipeSession.InboundResult sa5Res = normalPipe.acceptErtmFrame(sa5Ertm)) {
                    assertFalse("Expected IKE_SA_INIT[5] response", sa5Res.immediateErtmFrames().isEmpty());
                    byte[] extracted = null;
                    for (byte[] f : sa5Res.immediateErtmFrames()) {
                        try (L2capErtmSession.InboundResult ertmIn = watchErtm.accept(f)) {
                            if (!ertmIn.deliveredSdus().isEmpty()) {
                                byte[] sdu = ertmIn.deliveredSdus().get(0);
                                int len = ((sdu[1] & 0xff) << 8) | (sdu[2] & 0xff);
                                extracted = Arrays.copyOfRange(sdu, 3, 3 + len);
                            }
                        }
                    }
                    sa5IkeResp = extracted;
                    assertNotNull("Expected decoded IKE_SA_INIT[5] SDU", sa5IkeResp);
                }
                IkeV2SessionCrypto.ControlSaInitResponse parsedD5Sa =
                        parseSaInitResponseForTest(sa5IkeResp, classD5Init.initiatorSpi);
                IkeV2SessionCrypto.IkeSaKeys d5Keys =
                        IkeV2ProtectedPacketCrypto.deriveInitialKeys(classD5Init, parsedD5Sa);
                byte[] d5EncId = AppleIkeEncryptedKeyId.seal(
                        Arrays.copyOfRange(compId48, 16, 48),
                        OrdinaryIkeAuth.DataClass.CLASS_D.serviceKeyId,
                        d5Keys.initiatorNonce, d5Keys.responderNonce,
                        d5Keys.initiatorSpi, d5Keys.responderSpi,
                        AppleIkeEncryptedKeyId.createPlaintext(compPeerMat.identityUuid(), random),
                        random);
                byte[] d5Idi = AppleIkeEncryptedKeyId.buildIdPayloadBody(d5EncId);
                byte[] d5SigOct = AppleIkeEd25519Auth.buildSignedOctets(
                        classD5Init.ikePacket, parsedD5Sa.responderNonce, d5Keys.skPi, d5Idi);
                byte[] d5Auth = AppleIkeEd25519Auth.buildAuthBody(watchMat.signClassD(d5SigOct));
                byte[] watchD5ChildSpi = new byte[]{0x19, 0x2a, 0x3b, 0x4c};
                byte[] d5Inner = OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                        d5Idi, d5Auth, watchD5ChildSpi, OrdinaryIkeAuth.DataClass.CLASS_D);
                List<byte[]> d5AuthPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, d5Keys.initiatorSpi, d5Keys.responderSpi,
                        d5Keys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                        d5Inner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280);
                byte[] auth5Ertm = watchErtm.sendInformation(
                        NetworkRelayPacketCodec.encodeIke(d5AuthPkts.get(0)));
                byte[] auth5RespIke;
                try (NormalLinkPipeSession.InboundResult auth5Res = normalPipe.acceptErtmFrame(auth5Ertm)) {
                    assertFalse("Expected IKE_AUTH[5] response", auth5Res.immediateErtmFrames().isEmpty());
                    byte[] extracted = null;
                    for (byte[] f : auth5Res.immediateErtmFrames()) {
                        try (L2capErtmSession.InboundResult ertmIn = watchErtm.accept(f)) {
                            if (!ertmIn.deliveredSdus().isEmpty()) {
                                byte[] sdu = ertmIn.deliveredSdus().get(0);
                                int len = ((sdu[1] & 0xff) << 8) | (sdu[2] & 0xff);
                                extracted = Arrays.copyOfRange(sdu, 3, 3 + len);
                            }
                        }
                    }
                    auth5RespIke = extracted;
                    assertNotNull("Expected decoded IKE_AUTH[5] SDU", auth5RespIke);
                }
                byte[] compD5ChildSpi = null;
                for (OrdinaryIkeAuthWireCodec.Payload p : OrdinaryIkeAuthWireCodec.parsePayloadChain(
                        IkeV2Codec.PAYLOAD_NOTIFY,
                        IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                                auth5RespIke, d5Keys.initiatorSpi, d5Keys.responderSpi,
                                d5Keys.skEr, true, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1).plaintext)) {
                    if (p.type == 33) {
                        compD5ChildSpi = OrdinaryIkeAuthWireCodec.parseResponderSa(p.body);
                        break;
                    }
                }
                assertNotNull("Expected replacement Child SPI for IKEv2Session[5]", compD5ChildSpi);

                // Watch sends INFORMATIONAL id=2 and Class-D ESP over the replacement SA[5]
                List<byte[]> info5Pkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, d5Keys.initiatorSpi, d5Keys.responderSpi,
                        d5Keys.skEi, false, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                        postInfoPlain, 41, 1280);
                byte[] info5Ertm = watchErtm.sendInformation(
                        NetworkRelayPacketCodec.encodeIke(info5Pkts.get(0)));
                try (NormalLinkPipeSession.InboundResult res5 = normalPipe.acceptErtmFrame(info5Ertm)) {
                    assertFalse("Expected INFORMATIONAL id=2 ACK on replacement SA[5]",
                            res5.immediateErtmFrames().isEmpty());
                }
                List<byte[]> info5Msg3Pkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, d5Keys.initiatorSpi, d5Keys.responderSpi,
                        d5Keys.skEi, false, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3,
                        postInfoPlain, 41, 1280);
                byte[] info5Msg3Ertm = watchErtm.sendInformation(
                        NetworkRelayPacketCodec.encodeIke(info5Msg3Pkts.get(0)));
                try (NormalLinkPipeSession.InboundResult res5m3 = normalPipe.acceptErtmFrame(info5Msg3Ertm)) {
                    assertFalse("Expected INFORMATIONAL id=3 ACK on legacy S3 SA[5]",
                            res5m3.immediateErtmFrames().isEmpty());
                }
                OrdinaryChildSaCrypto.ChildSaKeys watchChildD5 =
                        OrdinaryChildSaCrypto.derive(d5Keys, watchD5ChildSpi, compD5ChildSpi);
                OrdinaryChildSaCrypto.EspSession watchEspD5 =
                        watchChildD5.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
                byte[] esp5Ipv6 = watchEspD5.encryptIpv6Transport(clearIpv6);
                byte[] esp5Ertm = watchErtm.sendInformation(
                        NetworkRelayPacketCodec.encodeLowpanClassC(esp5Ipv6));
                try (NormalLinkPipeSession.InboundResult esp5Res = normalPipe.acceptErtmFrame(esp5Ertm)) {
                    assertEquals(1, esp5Res.deliveredIp().size());
                    assertEquals(OrdinaryIkeAuth.DataClass.CLASS_D, esp5Res.deliveredIp().get(0).dataClass);
                }
                watchChildD5.destroy();
                d5Keys.destroy();
            }

            // 7. S3 paired reconnect via NormalLinkPipeSession.resumeFromPairingRecord
            //    (HAS_COMPLETED_PAIRING, 33-byte Watch prelude, Class D & Class C without IKE_INTERMEDIATE).
            PairingSessionRecord reconnectRecord = promoted;
            BtClNormalLinkHandoff btClHandoff = BtClNormalLinkHandoff.fromReconnectedChannel(
                    21, HciCodec.TERMINUS_LOCAL_CID, HciCodec.TERMINUS_LOCAL_CID, true);
            NrLinkBluetoothPipeBootstrap bootstrap = NrLinkBluetoothPipeBootstrap.beginPaired(
                    btClHandoff,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING,
                    random);
            L2capErtmSession watchReconnectErtm = new L2capErtmSession(
                    HciCodec.TERMINUS_LOCAL_CID, HciCodec.TERMINUS_LOCAL_CID, btClHandoff.fcsEnabled());
            byte[] compReconnectPreludeFrame = bootstrap.buildOutboundPreludeFrame();
            try (L2capErtmSession.InboundResult unused = watchReconnectErtm.accept(compReconnectPreludeFrame)) {}
            byte[] watchReconnectUuid = new byte[16];
            Arrays.fill(watchReconnectUuid, (byte) 0x11);
            byte[] watchReconnectPrelude33 = NrLinkBluetoothPrelude.encodeUuidOnly(
                    NrLinkBluetoothPrelude.PairingState.HAS_COMPLETED_PAIRING, watchReconnectUuid);
            NrLinkBluetoothSession.Negotiated reconnectNeg =
                    bootstrap.acceptInboundPreludeFrame(watchReconnectErtm.sendInformation(watchReconnectPrelude33));
            assertEquals(NrLinkBluetoothPrelude.LocalRole.RESPONDER, reconnectNeg.localRole);
            byte[] rrAck = bootstrap.buildRemotePreludeAcknowledgementFrame();
            try (L2capErtmSession.InboundResult unused = watchReconnectErtm.accept(rrAck)) {}

            try (NormalLinkPipeSession reconnectPipe = NormalLinkPipeSession.resumeFromPairingRecord(
                    random,
                    bootstrap.detach(),
                    reconnectRecord,
                    CompanionProtocolProfile.IOS_LEGACY_S3.normalLink(reconnectRecord.localIdsDeviceUuid()))) {
                assertTrue(reconnectPipe.continueAfterPrelude().isEmpty());
                assertFalse(reconnectPipe.registrationBarrierSatisfied());

                // Watch initiates Class D on reconnect (IKE_SA_INIT -> IKE_AUTH msgId=1, NO IKE_INTERMEDIATE)
                IkeV2Codec.InitiatorState rcDInit = IkeV2Codec.createControlSaInit(random);
                byte[] rcDSaIke = null;
                try (NormalLinkPipeSession.InboundResult res =
                        reconnectPipe.acceptErtmFrame(watchReconnectErtm.sendInformation(rcDInit.uikeFrame))) {
                    for (byte[] f : res.immediateErtmFrames()) {
                        try (L2capErtmSession.InboundResult in = watchReconnectErtm.accept(f)) {
                            if (!in.deliveredSdus().isEmpty()) {
                                byte[] sdu = in.deliveredSdus().get(0);
                                int len = ((sdu[1] & 0xff) << 8) | (sdu[2] & 0xff);
                                rcDSaIke = Arrays.copyOfRange(sdu, 3, 3 + len);
                            }
                        }
                    }
                }
                assertNotNull(rcDSaIke);
                IkeV2SessionCrypto.ControlSaInitResponse parsedRcD =
                        parseSaInitResponseForTest(rcDSaIke, rcDInit.initiatorSpi);
                IkeV2SessionCrypto.IkeSaKeys rcDKeys =
                        IkeV2ProtectedPacketCrypto.deriveInitialKeys(rcDInit, parsedRcD);
                byte[] rcDEncId = AppleIkeEncryptedKeyId.seal(
                        Arrays.copyOfRange(compId48, 16, 48),
                        OrdinaryIkeAuth.DataClass.CLASS_D.serviceKeyId,
                        rcDKeys.initiatorNonce, rcDKeys.responderNonce,
                        rcDKeys.initiatorSpi, rcDKeys.responderSpi,
                        AppleIkeEncryptedKeyId.createPlaintext(compPeerMat.identityUuid(), random),
                        random);
                byte[] rcDIdi = AppleIkeEncryptedKeyId.buildIdPayloadBody(rcDEncId);
                byte[] rcDSig = AppleIkeEd25519Auth.buildSignedOctets(
                        rcDInit.ikePacket, parsedRcD.responderNonce, rcDKeys.skPi, rcDIdi);
                byte[] rcDAuth = AppleIkeEd25519Auth.buildAuthBody(watchMat.signClassD(rcDSig));
                byte[] rcDInner = OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                        rcDIdi, rcDAuth, new byte[]{0x21, 0x22, 0x23, 0x24}, OrdinaryIkeAuth.DataClass.CLASS_D);
                List<byte[]> rcDAuthPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, rcDKeys.initiatorSpi, rcDKeys.responderSpi,
                        rcDKeys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                        rcDInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280);
                try (NormalLinkPipeSession.InboundResult res = reconnectPipe.acceptErtmFrame(
                        watchReconnectErtm.sendInformation(NetworkRelayPacketCodec.encodeIke(rcDAuthPkts.get(0))))) {
                    assertFalse(res.immediateErtmFrames().isEmpty());
                    for (byte[] f : res.immediateErtmFrames()) {
                        try (L2capErtmSession.InboundResult unused = watchReconnectErtm.accept(f)) {}
                    }
                }
                assertTrue("Expected Class D established on S3 reconnect", reconnectPipe.classDEstablished());
                assertFalse(reconnectPipe.registrationBarrierSatisfied());

                // Watch initiates Class C on reconnect -> registrationBarrierSatisfied becomes true
                IkeV2Codec.InitiatorState rcCInit = IkeV2Codec.createControlSaInit(random);
                byte[] rcCSaIke = null;
                try (NormalLinkPipeSession.InboundResult res =
                        reconnectPipe.acceptErtmFrame(watchReconnectErtm.sendInformation(rcCInit.uikeFrame))) {
                    for (byte[] f : res.immediateErtmFrames()) {
                        try (L2capErtmSession.InboundResult in = watchReconnectErtm.accept(f)) {
                            if (!in.deliveredSdus().isEmpty()) {
                                byte[] sdu = in.deliveredSdus().get(0);
                                int len = ((sdu[1] & 0xff) << 8) | (sdu[2] & 0xff);
                                rcCSaIke = Arrays.copyOfRange(sdu, 3, 3 + len);
                            }
                        }
                    }
                }
                assertNotNull(rcCSaIke);
                IkeV2SessionCrypto.ControlSaInitResponse parsedRcC =
                        parseSaInitResponseForTest(rcCSaIke, rcCInit.initiatorSpi);
                IkeV2SessionCrypto.IkeSaKeys rcCKeys =
                        IkeV2ProtectedPacketCrypto.deriveInitialKeys(rcCInit, parsedRcC);
                byte[] rcCEncId = AppleIkeEncryptedKeyId.seal(
                        Arrays.copyOfRange(compId48, 16, 48),
                        OrdinaryIkeAuth.DataClass.CLASS_C.serviceKeyId,
                        rcCKeys.initiatorNonce, rcCKeys.responderNonce,
                        rcCKeys.initiatorSpi, rcCKeys.responderSpi,
                        AppleIkeEncryptedKeyId.createPlaintext(compPeerMat.identityUuid(), random),
                        random);
                byte[] rcCIdi = AppleIkeEncryptedKeyId.buildIdPayloadBody(rcCEncId);
                byte[] rcCSig = AppleIkeEd25519Auth.buildSignedOctets(
                        rcCInit.ikePacket, parsedRcC.responderNonce, rcCKeys.skPi, rcCIdi);
                byte[] rcCAuth = AppleIkeEd25519Auth.buildAuthBody(watchMat.signClassC(rcCSig));
                byte[] rcCInner = OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                        rcCIdi, rcCAuth, new byte[]{0x31, 0x32, 0x33, 0x34}, OrdinaryIkeAuth.DataClass.CLASS_C);
                List<byte[]> rcCAuthPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, rcCKeys.initiatorSpi, rcCKeys.responderSpi,
                        rcCKeys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                        rcCInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280);
                try (NormalLinkPipeSession.InboundResult res = reconnectPipe.acceptErtmFrame(
                        watchReconnectErtm.sendInformation(NetworkRelayPacketCodec.encodeIke(rcCAuthPkts.get(0))))) {
                    assertFalse(res.immediateErtmFrames().isEmpty());
                }
                assertTrue("Expected full registration barrier on S3 reconnect", reconnectPipe.registrationBarrierSatisfied());
                rcDKeys.destroy();
                rcCKeys.destroy();
            }
            watchReconnectErtm.close();
            baseRecord.destroy();
            promoted.destroy();
            watchErtm.close();
            watchMat.destroy();
            compPeerMat.destroy();
        }
    }

    @Test
    public void legacyS3PairingNotifiesAcceptWatchOs762WithoutIdentityCapUnknownsAndRejectMalformedC4af() {
        SecureRandom random = new SecureRandom();
        byte[] localPrelude = testLocalPrelude();
        byte[] watchPrelude = testWatchPrelude();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classA64 = new byte[64];
        random.nextBytes(classA64);
        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, localPrelude, watchPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            try {
                // watchOS 7.6.2 ver=13 without 0xC4AF: 0xC4EB + 0xC4EC + 0xC4ED + 0xBDDA=13 + 0xBDDC="18U80" + 0xBEEF
                List<OrdinaryIkeAuthWireCodec.TypedBody> notifies = new ArrayList<>();
                notifies.add(notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, watchMat.classDPublicKeysLegacyPayload()));
                notifies.add(notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, watchMat.classCPublicKeysLegacyPayload()));
                notifies.add(notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_A_KEYS, classA64));
                notifies.add(notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D}));
                notifies.add(notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION, "18U80".getBytes(StandardCharsets.UTF_8)));
                notifies.add(notifyTyped(0xBEEF, new byte[]{(byte) 0xDE, (byte) 0xAD, (byte) 0xCA, (byte) 0xFE}));

                byte[] infoSdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                        OrdinaryIkeAuthWireCodec.encodePayloadChain(notifies), IkeV2Codec.PAYLOAD_NOTIFY);
                LegacyS3PipeSession.StepOutcome out = pipe.acceptInboundSdu(infoSdu, material);
                try {
                    assertNotNull(out);
                    assertTrue(out.summary, pipe.pairingKeysReady());
                    assertTrue(out.summary, out.pairingKeysReady);
                    assertTrue(out.summary, out.summary.contains("PAIRING_NOTIFIES_RX"));
                    assertTrue(out.summary, out.summary.contains("ver=13"));
                    assertTrue(out.summary, out.summary.contains("build=18U80"));
                    assertTrue(out.summary, out.summary.contains("hasId=false"));
                    assertTrue(out.summary, out.summary.contains("hasClassA=true"));
                    assertTrue(out.summary, out.summary.contains("0xBEEF(4)"));
                    assertFalse("Unknown notify bytes must not leak into summary",
                            out.summary.toLowerCase(Locale.ROOT).contains("deadcafe"));
                } finally {
                    if (out != null) out.wipeResponse();
                }

                // >16 unknown notifies (19 total) are capped at 16 with overflow count (+3 more)
                List<OrdinaryIkeAuthWireCodec.TypedBody> manyUnknowns = new ArrayList<>();
                for (int i = 0; i < 19; i++) {
                    manyUnknowns.add(notifyTyped(0xBE00 + i, new byte[]{(byte) 0xAA, (byte) i}));
                }
                byte[] manySdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3,
                        OrdinaryIkeAuthWireCodec.encodePayloadChain(manyUnknowns), IkeV2Codec.PAYLOAD_NOTIFY);
                LegacyS3PipeSession.StepOutcome manyOut = pipe.acceptInboundSdu(manySdu, material);
                try {
                    assertNotNull(manyOut);
                    assertTrue(manyOut.summary, manyOut.summary.contains("0xBE00(2)"));
                    assertTrue(manyOut.summary, manyOut.summary.contains("0xBE0F(2)"));
                    assertFalse(manyOut.summary, manyOut.summary.contains("0xBE10(2)"));
                    assertTrue(manyOut.summary, manyOut.summary.contains("(+3 more)"));
                } finally {
                    if (manyOut != null) manyOut.wipeResponse();
                }

                // Malformed 0xC4AF (47 bytes) is rejected
                List<OrdinaryIkeAuthWireCodec.TypedBody> badId = List.of(
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, watchMat.classDPublicKeysLegacyPayload()),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, new byte[47]));
                byte[] badIdSdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 4,
                        OrdinaryIkeAuthWireCodec.encodePayloadChain(badId), IkeV2Codec.PAYLOAD_NOTIFY);
                assertThrows(IllegalArgumentException.class, () -> pipe.acceptInboundSdu(badIdSdu, material));
            } finally {
                pairKeys.destroy();
            }
        } finally {
            watchMat.destroy();
            Arrays.fill(classA64, (byte) 0);
        }
    }

    @Test
    public void plainServiceIdAndOptionalSuspendNotifyContractsForLegacyS3AndStrategy4() throws Exception {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] watchD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] watchC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] watchId48 = watchMat.identityPayload();
        byte[] dummy32 = new byte[32];
        byte[] dummy16 = new byte[16];
        random.nextBytes(dummy32);
        random.nextBytes(dummy16);

        // Half-null PeerMaterial rejected
        assertThrows(IllegalArgumentException.class, () -> new OrdinaryIkeAuth.PeerMaterial(
                dummy16, null, dummy32, dummy32, null, null));
        assertThrows(IllegalArgumentException.class, () -> new OrdinaryIkeAuth.PeerMaterial(
                null, dummy32, dummy32, dummy32, null, null));

        OrdinaryIkeAuth.PeerMaterial peerNoId = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                null, watchD64, watchC64);
        OrdinaryIkeAuth.PeerMaterial peerWithId = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                watchId48, watchD64, watchC64);
        OrdinaryIkeAuth.ResponderProfile profile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                AppleNetworkRelayInnerAddresses.generate(random),
                testLocalPrelude(), "iPhone", "23G71", java.util.UUID.randomUUID().toString(),
                13, false, false);
        try {
            assertFalse(peerNoId.hasIdentity());
            assertThrows(IllegalStateException.class, peerNoId::identityUuid);
            OrdinaryIkeAuth.PeerMaterial copied = peerNoId.copy();
            try {
                assertFalse(copied.hasIdentity());
                assertThrows(IllegalStateException.class, copied::identityUuid);
            } finally {
                copied.destroy();
            }
            assertTrue(peerWithId.hasIdentity());

            IkeV2Codec.InitiatorState saInit = IkeV2Codec.createControlSaInit(random);
            try (LegacyTerminusIkeCodec.ResponderSession resp = LegacyTerminusIkeCodec.respondToSaInit(random, saInit.uikeFrame)) {
                byte[] respIke = unwrapRelayIke(resp.relayResponseFrame());
                IkeV2SessionCrypto.ControlSaInitResponse parsedResp = parseSaInitResponseForTest(respIke, saInit.initiatorSpi);
                IkeV2SessionCrypto.IkeSaKeys keys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(saInit, parsedResp);
                byte[] sa31 = buildLegacyChildSa(new byte[]{0x11, 0x22, 0x33, 0x44},
                        transform(1, 31, null), transform(5, 0, null));
                try {
                    // Plain IDi == IDr accepted on Legacy S3 for both Class D and Class C when !hasIdentity()
                    for (OrdinaryIkeAuth.DataClass dc : new OrdinaryIkeAuth.DataClass[]{
                            OrdinaryIkeAuth.DataClass.CLASS_D, OrdinaryIkeAuth.DataClass.CLASS_C}) {
                        byte[] idi = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(dc);
                        byte[] inner = buildCustomOrdinaryInner(
                                saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat, dc, idi, idi, sa31);
                        OrdinaryIkeAuth.ResponderResult res = OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                                dc, random, localMat, peerNoId, profile, saInit.ikePacket, respIke, keys,
                                OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, inner);
                        try {
                            assertEquals(OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV, res.espEncryptionId);
                        } finally {
                            res.destroy();
                        }
                    }

                    // Rejected when IDi != IDr (even with valid signature over IDi)
                    byte[] classCId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_C);
                    byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);
                    byte[] mismatchedInner = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classCId, classDId, sa31);
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerNoId, profile,
                            saInit.ikePacket, respIke, keys, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, mismatchedInner));

                    // Rejected when peerMaterial.hasIdentity() == true (HPKE mandatory once 0xC4AF was received)
                    byte[] plainDInner = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31);
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerWithId, profile,
                            saInit.ikePacket, respIke, keys, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, plainDInner));

                    // Optional 13th notify 0xC6D5 (empty 4-byte body) accepted on Legacy S3
                    byte[] withSuspend = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31,
                            notifyTyped(OrdinaryIkeAuth.NOTIFY_SUSPEND_WHEN_READY, new byte[0]));
                    OrdinaryIkeAuth.ResponderResult suspendRes = OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerNoId, profile,
                            saInit.ikePacket, respIke, keys, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, withSuspend);
                    suspendRes.destroy();

                    // Non-empty 0xC6D5 (5 bytes) rejected
                    byte[] nonEmptySuspend = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31,
                            notifyTyped(OrdinaryIkeAuth.NOTIFY_SUSPEND_WHEN_READY, new byte[]{0x01}));
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerNoId, profile,
                            saInit.ikePacket, respIke, keys, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, nonEmptySuspend));

                    // Wrong 13th notify type (0xC350) rejected
                    byte[] wrong13thNotify = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31,
                            notifyTyped(OrdinaryIkeAuth.NOTIFY_SEQUENCE_PER_TRAFFIC_CLASS, new byte[0]));
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerNoId, profile,
                            saInit.ikePacket, respIke, keys, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, wrong13thNotify));

                    // Non-notify 13th payload rejected
                    byte[] nonNotify13th = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31,
                            new OrdinaryIkeAuthWireCodec.TypedBody(43, new byte[]{1, 2, 3, 4}));
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerNoId, profile,
                            saInit.ikePacket, respIke, keys, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, nonNotify13th));

                    // 14 payloads rejected
                    byte[] fourteenPayloads = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31,
                            notifyTyped(OrdinaryIkeAuth.NOTIFY_SUSPEND_WHEN_READY, new byte[0]),
                            notifyTyped(OrdinaryIkeAuth.NOTIFY_SUSPEND_WHEN_READY, new byte[0]));
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerNoId, profile,
                            saInit.ikePacket, respIke, keys, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, fourteenPayloads));

                    // Strategy 4 rejects 13 payloads containing 0xC6D5
                    List<OrdinaryIkeAuthWireCodec.Payload> parsed13 = OrdinaryIkeAuthWireCodec.parsePayloadChain(
                            OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, withSuspend);
                    try {
                        assertThrows(IllegalArgumentException.class,
                                () -> OrdinaryIkeAuthWireCodec.validateInitiatorPayloadTypes(parsed13));
                    } finally {
                        OrdinaryIkeAuthWireCodec.destroyPayloads(parsed13);
                    }

                    // Strategy 4 authenticateAndRespond, authenticateResponder, parseAndAuthenticateRequest reject !hasIdentity()
                    byte[] initIntAuth = new byte[64];
                    byte[] respIntAuth = new byte[64];
                    random.nextBytes(initIntAuth);
                    random.nextBytes(respIntAuth);
                    byte[] s4SaInit = OrdinaryIkeSaInit.buildRequest(keys.initiatorSpi, keys.initiatorNonce, new byte[56]);
                    byte[] s4SaResp = OrdinaryIkeSaInit.buildResponse(keys.initiatorSpi, keys.responderSpi, keys.responderNonce, new byte[56]);
                    byte[] s4Plain13Pkt = IkeV2SessionCrypto.encryptProtectedPayload(
                            random, keys.initiatorSpi, keys.responderSpi, keys.skEi, false,
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 2, withSuspend,
                            OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280).get(0);
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateAndRespond(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerNoId, profile,
                            s4SaInit, s4SaResp, keys, initIntAuth, respIntAuth, s4Plain13Pkt));
                    assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateAndRespond(
                            OrdinaryIkeAuth.DataClass.CLASS_D, random, localMat, peerWithId, profile,
                            s4SaInit, s4SaResp, keys, initIntAuth, respIntAuth, s4Plain13Pkt));
                    OrdinaryIkeAuth.InitiatorRequest dummyReq = new OrdinaryIkeAuth.InitiatorRequest(
                            new byte[OrdinaryIkeAuth.REQUEST_PACKET_LENGTH],
                            new byte[OrdinaryIkeAuth.REQUEST_INNER_LENGTH],
                            new byte[]{1, 2, 3, 4});
                    try {
                        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuth.authenticateResponder(
                                OrdinaryIkeAuth.DataClass.CLASS_D, localMat, peerNoId, testWatchPrelude(),
                                s4SaInit, s4SaResp, keys, initIntAuth, respIntAuth, dummyReq, s4Plain13Pkt));
                    } finally {
                        dummyReq.destroy();
                    }
                    var parseMethod = OrdinaryIkeAuth.class.getDeclaredMethod(
                            "parseAndAuthenticateRequest",
                            OrdinaryIkeAuth.DataClass.class,
                            AppleNetworkRelayPairingMaterial.class,
                            OrdinaryIkeAuth.PeerMaterial.class,
                            byte[].class,
                            IkeV2SessionCrypto.IkeSaKeys.class,
                            byte[].class,
                            byte[].class,
                            byte[].class);
                    parseMethod.setAccessible(true);
                    byte[] s4Plain12Pkt = IkeV2SessionCrypto.encryptProtectedPayload(
                            random, keys.initiatorSpi, keys.responderSpi, keys.skEi, false,
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 2, plainDInner,
                            OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280).get(0);
                    var invEx = assertThrows(java.lang.reflect.InvocationTargetException.class,
                            () -> parseMethod.invoke(null, OrdinaryIkeAuth.DataClass.CLASS_D, localMat, peerNoId,
                                    s4SaInit, keys, initIntAuth, respIntAuth, s4Plain12Pkt));
                    assertTrue(invEx.getCause() instanceof IllegalArgumentException);

                    var authPayloadsMethod = OrdinaryIkeAuth.class.getDeclaredMethod(
                            "authenticateRequestPayloads",
                            OrdinaryIkeAuth.DataClass.class,
                            AppleNetworkRelayPairingMaterial.class,
                            OrdinaryIkeAuth.PeerMaterial.class,
                            byte[].class,
                            IkeV2SessionCrypto.IkeSaKeys.class,
                            byte[].class,
                            byte[].class,
                            long.class,
                            List.class,
                            boolean.class,
                            boolean.class);
                    authPayloadsMethod.setAccessible(true);
                    List<OrdinaryIkeAuthWireCodec.Payload> parsed12 = OrdinaryIkeAuthWireCodec.parsePayloadChain(
                            OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, plainDInner);
                    try {
                        var invEx2 = assertThrows(java.lang.reflect.InvocationTargetException.class,
                                () -> authPayloadsMethod.invoke(null, OrdinaryIkeAuth.DataClass.CLASS_D, localMat, peerNoId,
                                        s4SaInit, keys, initIntAuth, respIntAuth, 2L, parsed12, false, false));
                        assertTrue(invEx2.getCause() instanceof IllegalArgumentException);
                    } finally {
                        OrdinaryIkeAuthWireCodec.destroyPayloads(parsed12);
                    }

                    // Strategy 4 (legacyS3=false) rejects 73 B non-standard AUTH even with allowNonStandard=true.
                    byte[] localId48 = null;
                    byte[] hpkeIdi = null;
                    byte[] s4NonStdSigned = null;
                    byte[] s4NonStdSig = null;
                    byte[] s4NonStdAuthBody = null;
                    byte[] s4NonStdInner = null;
                    List<OrdinaryIkeAuthWireCodec.Payload> parsedS4NonStd12 = null;
                    try {
                        localId48 = localMat.identityPayload();
                        hpkeIdi = buildHpkeIdiForTest(random, localId48, OrdinaryIkeAuth.DataClass.CLASS_D, keys);
                        s4NonStdSigned = AppleIkeEd25519Auth.buildSignedOctets(
                                s4SaInit, keys.responderNonce, keys.skPi, hpkeIdi, initIntAuth, respIntAuth, 2L);
                        s4NonStdSig = watchMat.signClassD(s4NonStdSigned);
                        s4NonStdAuthBody = AppleIkeEd25519Auth.buildAuthBody(s4NonStdSig, true);
                        s4NonStdInner = OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                                hpkeIdi, s4NonStdAuthBody, new byte[]{0x11, 0x22, 0x33, 0x44},
                                OrdinaryIkeAuth.DataClass.CLASS_D);
                        assertEquals(OrdinaryIkeAuth.REQUEST_INNER_LENGTH - 3, s4NonStdInner.length);
                        parsedS4NonStd12 = OrdinaryIkeAuthWireCodec.parsePayloadChain(
                                OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, s4NonStdInner);
                        List<OrdinaryIkeAuthWireCodec.Payload> parsedFinal = parsedS4NonStd12;
                        var invEx3 = assertThrows(java.lang.reflect.InvocationTargetException.class,
                                () -> authPayloadsMethod.invoke(null, OrdinaryIkeAuth.DataClass.CLASS_D, localMat,
                                        peerWithId, s4SaInit, keys, initIntAuth, respIntAuth, 2L,
                                        parsedFinal, false, true));
                        assertTrue(invEx3.getCause() instanceof IllegalArgumentException);
                        assertEquals("Ed25519 AUTH body must be exactly 76 bytes",
                                invEx3.getCause().getMessage());
                    } finally {
                        if (parsedS4NonStd12 != null) {
                            OrdinaryIkeAuthWireCodec.destroyPayloads(parsedS4NonStd12);
                        }
                        if (localId48 != null) Arrays.fill(localId48, (byte) 0);
                        if (hpkeIdi != null) Arrays.fill(hpkeIdi, (byte) 0);
                        if (s4NonStdSigned != null) Arrays.fill(s4NonStdSigned, (byte) 0);
                        if (s4NonStdSig != null) Arrays.fill(s4NonStdSig, (byte) 0);
                        if (s4NonStdAuthBody != null) Arrays.fill(s4NonStdAuthBody, (byte) 0);
                        if (s4NonStdInner != null) Arrays.fill(s4NonStdInner, (byte) 0);
                    }
                } finally {
                    keys.destroy();
                }
            }
        } finally {
            profile.destroy();
            peerNoId.destroy();
            peerWithId.destroy();
            localMat.destroy();
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3ChildSaNegotiationSelectsExpectedSuitesAndRejectsMalformed() {
        byte[] spi = new byte[]{0x11, 0x22, 0x33, 0x44};
        byte[] respSpi = new byte[]{(byte) 0xA1, (byte) 0xB2, (byte) 0xC3, (byte) 0xD4};
        byte[] keyLen256 = new byte[]{(byte) 0x80, 0x0E, 0x01, 0x00};

        // [31, 28, 20(256), ESN=0] -> selects 31; responder SA is exact 28 bytes (no KEY_LENGTH)
        byte[] chachaOffer = buildLegacyChildSa(spi,
                transform(1, 31, null),
                transform(1, 28, null),
                transform(1, 20, keyLen256),
                transform(5, 0, null));
        OrdinaryIkeAuthWireCodec.SelectedChildProposal sel31 =
                OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(chachaOffer);
        try {
            assertEquals(31, sel31.encryptionId);
            assertArrayEquals(spi, sel31.childSpi);
        } finally {
            sel31.destroy();
        }
        byte[] respSa31 = OrdinaryIkeAuthWireCodec.responderSaBody(respSpi, 31);
        assertEquals(28, respSa31.length);
        assertArrayEquals(new byte[]{
                0x00, 0x00, 0x00, 0x1C, 0x01, 0x03, 0x04, 0x02,
                (byte) 0xA1, (byte) 0xB2, (byte) 0xC3, (byte) 0xD4,
                0x03, 0x00, 0x00, 0x08, 0x01, 0x00, 0x00, 0x1F,
                0x00, 0x00, 0x00, 0x08, 0x05, 0x00, 0x00, 0x00
        }, respSa31);

        // Strategy 4 parseInitiatorSa still rejects [31, 28, 20(256), ESN=0]
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.parseInitiatorSa(chachaOffer));

        // [30(256), 31, ESN=0] -> prefers 30; responder SA is exact 32 bytes (with 80 0E 01 00)
        byte[] bothOffer = buildLegacyChildSa(spi,
                transform(1, 30, keyLen256),
                transform(1, 31, null),
                transform(5, 0, null));
        OrdinaryIkeAuthWireCodec.SelectedChildProposal sel30 =
                OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(bothOffer);
        try {
            assertEquals(30, sel30.encryptionId);
            assertArrayEquals(spi, sel30.childSpi);
        } finally {
            sel30.destroy();
        }
        byte[] respSa30 = OrdinaryIkeAuthWireCodec.responderSaBody(respSpi, 30);
        assertEquals(32, respSa30.length);
        assertArrayEquals(new byte[]{
                0x00, 0x00, 0x00, 0x20, 0x01, 0x03, 0x04, 0x02,
                (byte) 0xA1, (byte) 0xB2, (byte) 0xC3, (byte) 0xD4,
                0x03, 0x00, 0x00, 0x0C, 0x01, 0x00, 0x00, 0x1E,
                (byte) 0x80, 0x0E, 0x01, 0x00,
                0x00, 0x00, 0x00, 0x08, 0x05, 0x00, 0x00, 0x00
        }, respSa30);

        // Reject unsupported & malformed proposals
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(
                buildLegacyChildSa(spi, transform(1, 28, null), transform(1, 20, keyLen256), transform(5, 0, null))));
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(
                buildLegacyChildSa(spi, transform(1, 31, keyLen256), transform(5, 0, null))));
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(
                buildLegacyChildSa(spi, transform(1, 31, null))));
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(
                buildLegacyChildSa(spi, transform(1, 31, null), transform(3, 14, null), transform(5, 0, null))));
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(
                buildLegacyChildSa(spi, transform(1, 31, null), transform(4, 31, null), transform(5, 0, null))));
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(
                buildLegacyChildSa(spi, transform(1, 31, null), transform(2, 7, null), transform(5, 0, null))));

        // Trailing bytes after SA proposal
        byte[] trailingAfter = Arrays.copyOf(chachaOffer, chachaOffer.length + 1);
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(trailingAfter));

        // Trailing byte inside proposal length
        byte[] trailingInside = Arrays.copyOf(chachaOffer, chachaOffer.length + 1);
        int innerLen = ((trailingInside[2] & 0xff) << 8) | (trailingInside[3] & 0xff);
        trailingInside[2] = (byte) (((innerLen + 1) >>> 8) & 0xff);
        trailingInside[3] = (byte) ((innerLen + 1) & 0xff);
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(trailingInside));

        // Non-sequential proposalNum (proposal 1 followed by proposal 3)
        byte[] prop1 = buildLegacyChildSa(spi, transform(1, 31, null), transform(5, 0, null));
        prop1[0] = 2; // more proposals
        byte[] prop3 = buildLegacyChildSa(spi, transform(1, 28, null), transform(5, 0, null));
        prop3[4] = 3; // invalid: expected 2
        byte[] nonSeq = concat(prop1, prop3);
        assertThrows(IllegalArgumentException.class, () -> OrdinaryIkeAuthWireCodec.selectLegacyS3InitiatorChildProposal(nonSeq));
    }

    @Test
    public void legacyS3PipeAnswersClassABuffersDeferredOrdinaryAuthAndDetachesChaCha20WithoutIdentity() throws Exception {
        SecureRandom random = new SecureRandom();
        byte[] localPrelude = testLocalPrelude();
        byte[] watchPrelude = testWatchPrelude();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generateWithClassA(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classA64 = watchMat.classAPublicKeysLegacyPayload();
        byte[] keyLen256 = new byte[]{(byte) 0x80, 0x0E, 0x01, 0x00};

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, localPrelude, watchPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            try {
                // 1. Send Class D IKE_SA_INIT + ORDINARY IKE_AUTH (plain IDi==IDr, SA 31, 0xC6D5) BEFORE PAIRING_NOTIFIES_RX
                IkeV2Codec.InitiatorState classDInit = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome dSaOut = pipe.acceptInboundSdu(classDInit.uikeFrame, material);
                byte[] dSaIke = unwrapRelayIke(dSaOut.relayResponseFrame);
                dSaOut.wipeResponse();
                IkeV2SessionCrypto.ControlSaInitResponse parsedDSa = parseSaInitResponseForTest(dSaIke, classDInit.initiatorSpi);
                IkeV2SessionCrypto.IkeSaKeys dKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(classDInit, parsedDSa);
                byte[] watchDChildSpi = new byte[]{0x11, 0x22, 0x33, 0x44};
                byte[] dSa31 = buildLegacyChildSa(watchDChildSpi,
                        transform(1, 31, null), transform(1, 28, null), transform(1, 20, keyLen256), transform(5, 0, null));
                byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);
                byte[] dInner = buildCustomOrdinaryInner(
                        classDInit.ikePacket, parsedDSa.responderNonce, dKeys.skPi, watchMat,
                        OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, dSa31,
                        notifyTyped(OrdinaryIkeAuth.NOTIFY_SUSPEND_WHEN_READY, new byte[0]));
                byte[] dAuthSdu = encryptIkeRelay(random, dKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                        dInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR);

                LegacyS3PipeSession.StepOutcome deferredOut = pipe.acceptInboundSdu(dAuthSdu, material);
                assertNotNull(deferredOut);
                assertNull("Deferred ORDINARY IKE_AUTH must not emit response yet", deferredOut.relayResponseFrame);
                assertTrue(deferredOut.summary, deferredOut.summary.contains("deferred"));
                assertFalse(pipe.pairingKeysReady());
                assertFalse(pipe.classDEstablished());

                // 2. Send PAIRING_NOTIFIES_RX without 0xC4AF (with Class-A keys)
                sendWatchPairingNotifiesNoIdentity(random, pipe, pairKeys, material, classD64, classC64);
                sendWatchClassAKeys(random, pipe, pairKeys, material, classA64);
                assertTrue(pipe.pairingKeysReady());
                assertFalse(pipe.classDEstablished());

                // 3. Drain deferred ORDINARY IKE_AUTH -> establishes Class D with encr=31
                List<LegacyS3PipeSession.StepOutcome> drained = pipe.drainDeferredOrdinaryAuth();
                assertEquals(1, drained.size());
                LegacyS3PipeSession.StepOutcome drainedD = drained.get(0);
                byte[] compDChildSpi;
                try {
                    assertNotNull(drainedD.relayResponseFrame);
                    assertTrue(drainedD.summary, drainedD.classDEstablished);
                    assertTrue(drainedD.summary, drainedD.summary.contains("encr=31"));
                    assertTrue(pipe.classDEstablished());
                    byte[] respSa = extractSaBodyFromEncryptedResponse(
                            unwrapRelayIke(drainedD.relayResponseFrame), dKeys);
                    assertEquals(28, respSa.length);
                    compDChildSpi = Arrays.copyOfRange(respSa, 8, 12);
                } finally {
                    drainedD.wipeResponse();
                }
                assertTrue(pipe.drainDeferredOrdinaryAuth().isEmpty());

                // 4. ClassA identity IKE_AUTH is now ANSWERED (19U512 retries it every
                // few seconds until the companion responds; its IDS keys stay unplumbed
                // while pending, keeping the :61315 control listener down).
                IkeV2Codec.InitiatorState classAInit = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome aSaOut = null;
                IkeV2SessionCrypto.IkeSaKeys aKeys = null;
                byte[] respAIdr = null;
                byte[] respASa = null;
                LegacyS3PipeSession.StepOutcome aOut = null;
                try {
                    aSaOut = pipe.acceptInboundSdu(classAInit.uikeFrame, material);
                    byte[] aSaIke = unwrapRelayIke(aSaOut.relayResponseFrame);
                    IkeV2SessionCrypto.ControlSaInitResponse parsedASa = parseSaInitResponseForTest(aSaIke, classAInit.initiatorSpi);
                    aKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(classAInit, parsedASa);
                    byte[] classAId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(
                            OrdinaryIkeAuth.CLASS_A_SERVICE_KEY_ID.getBytes(StandardCharsets.UTF_8));
                    byte[] watchAChildSpi = new byte[]{0x77, (byte) 0x88, (byte) 0x99, (byte) 0xaa};
                    byte[] aSa31 = buildLegacyChildSa(watchAChildSpi,
                            transform(1, 31, null), transform(5, 0, null));
                    byte[] aInner = buildCustomOrdinaryInner(
                            classAInit.ikePacket, parsedASa.responderNonce, aKeys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_A, classAId, classAId, aSa31,
                            false, false);
                    aOut = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, aKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                    aInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                            material);
                    assertNotNull(aOut);
                    assertTrue(aOut.summary, aOut.summary.contains("ORDINARY_IKE_AUTH PASS class=CLASS_A"));
                    assertNotNull(aOut.relayResponseFrame);
                    // IDr must echo the Class-A service identifier.
                    byte[] aRespIke = unwrapRelayIke(aOut.relayResponseFrame);
                    respAIdr = extractServiceIdentifierBodyFromIkeAuthResponse(aRespIke, aKeys);
                    byte[] expectedAIdr = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(
                            OrdinaryIkeAuth.CLASS_A_SERVICE_KEY_ID.getBytes(StandardCharsets.UTF_8));
                    assertArrayEquals(expectedAIdr, respAIdr);
                    // The identity SA borrows the Class-D CFG addresses and child-SA shape.
                    respASa = extractSaBodyFromEncryptedResponse(aRespIke, aKeys);
                    assertEquals(28, respASa.length);
                    // The identity SA must not replace the routed Class D/C lanes.
                    assertTrue(pipe.classDEstablished());
                    assertFalse(pipe.classCEstablished());
                } finally {
                    if (respAIdr != null) java.util.Arrays.fill(respAIdr, (byte) 0);
                    if (respASa != null) java.util.Arrays.fill(respASa, (byte) 0);
                    if (aOut != null) aOut.wipeResponse();
                    if (aSaOut != null) aSaOut.wipeResponse();
                    if (aKeys != null) aKeys.destroy();
                }

                // 5. Session remains usable: establish Class C with plain IDi==IDr and encr=31
                IkeV2Codec.InitiatorState classCInit = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome cSaOut = pipe.acceptInboundSdu(classCInit.uikeFrame, material);
                byte[] cSaIke = unwrapRelayIke(cSaOut.relayResponseFrame);
                cSaOut.wipeResponse();
                IkeV2SessionCrypto.ControlSaInitResponse parsedCSa = parseSaInitResponseForTest(cSaIke, classCInit.initiatorSpi);
                IkeV2SessionCrypto.IkeSaKeys cKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(classCInit, parsedCSa);
                byte[] watchCChildSpi = new byte[]{0x55, 0x66, 0x77, (byte) 0x88};
                byte[] cSa31 = buildLegacyChildSa(watchCChildSpi,
                        transform(1, 31, null), transform(5, 0, null));
                byte[] classCId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_C);
                byte[] cInner = buildCustomOrdinaryInner(
                        classCInit.ikePacket, parsedCSa.responderNonce, cKeys.skPi, watchMat,
                        OrdinaryIkeAuth.DataClass.CLASS_C, classCId, classCId, cSa31);
                LegacyS3PipeSession.StepOutcome cAuthOut = pipe.acceptInboundSdu(
                        encryptIkeRelay(random, cKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                cInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                        material);
                byte[] compCChildSpi;
                try {
                    assertTrue(cAuthOut.summary, cAuthOut.classCEstablished);
                    assertTrue(cAuthOut.summary, cAuthOut.summary.contains("encr=31"));
                    byte[] respSa = extractSaBodyFromEncryptedResponse(
                            unwrapRelayIke(cAuthOut.relayResponseFrame), cKeys);
                    assertEquals(28, respSa.length);
                    compCChildSpi = Arrays.copyOfRange(respSa, 8, 12);
                } finally {
                    cAuthOut.wipeResponse();
                }

                // 6. Promote record (remoteIdentity == null) and detachToNormalLinkPipe with working encr=31 SAs
                byte[] testAddr = new byte[]{1, 2, 3, 4, 5, 6};
                byte[] testKey = new byte[16];
                Arrays.fill(testKey, (byte) 0x22);
                byte[] testBond = BluetoothBondSecretRecord.encode(
                        0, testAddr, 0, testAddr, 0, testAddr, testKey, testKey, testKey, 16);
                byte[] testGen = new byte[16];
                Arrays.fill(testGen, (byte) 0x44);
                PairingSessionRecord baseRecord = PairingSessionRecord.createLegacyBonded(
                        testGen, dev.applewatchandroid.bridge.spi.PairingStrategyId.DIRECT_IPSEC_S3,
                        dev.applewatchandroid.bridge.spi.IdsLinkKind.DIRECT_IPSEC_OOBK,
                        testBond, true, 0, new byte[8], "Apple Watch", "18U80", "Watch5,4",
                        "00000000-0000-4000-8000-000000000001",
                        "00000000-0000-4000-8000-000000000002",
                        "00000000-0000-4000-8000-000000000003", null);
                PairingSessionRecord promoted = pipe.promotePairingRecord(baseRecord);
                try {
                    assertEquals(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED, promoted.state());
                    OrdinaryIkeAuth.PeerMaterial restored = promoted.restoreRemotePeerMaterial();
                    try {
                        assertFalse(restored.hasIdentity());
                    } finally {
                        restored.destroy();
                    }
                } finally {
                    baseRecord.destroy();
                    promoted.destroy();
                }

                L2capErtmSession companionErtm = new L2capErtmSession(0x0041, 0x0041, true);
                L2capErtmSession watchErtm = new L2capErtmSession(0x0041, 0x0041, true);
                OrdinaryChildSaCrypto.ChildSaKeys watchChildD = OrdinaryChildSaCrypto.derive(
                        dKeys, watchDChildSpi, compDChildSpi, OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
                OrdinaryChildSaCrypto.ChildSaKeys watchChildC = OrdinaryChildSaCrypto.derive(
                        cKeys, watchCChildSpi, compCChildSpi, OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
                OrdinaryChildSaCrypto.EspSession watchEspD =
                        watchChildD.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
                OrdinaryChildSaCrypto.EspSession watchEspC =
                        watchChildC.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
                try (NormalLinkPipeSession normalPipe = pipe.detachToNormalLinkPipe(companionErtm)) {
                    assertTrue(normalPipe.registrationBarrierSatisfied());
                    for (OrdinaryIkeAuth.DataClass dc : new OrdinaryIkeAuth.DataClass[]{
                            OrdinaryIkeAuth.DataClass.CLASS_D, OrdinaryIkeAuth.DataClass.CLASS_C}) {
                        boolean isD = dc == OrdinaryIkeAuth.DataClass.CLASS_D;
                        byte[] src = isD ? normalPipe.remoteClassD() : normalPipe.remoteClassC();
                        byte[] dst = isD ? normalPipe.localClassD() : normalPipe.localClassC();
                        OrdinaryChildSaCrypto.EspSession watchEsp = isD ? watchEspD : watchEspC;
                        byte[] clearIn = Ipv6TcpPacketCodec.encode(
                                src, dst, 61001, 61315, 1L, 0L, 0x02, 65535, 0, new byte[0], new byte[]{1, 2, 3});
                        byte[] espIn = watchEsp.encryptIpv6Transport(clearIn);
                        byte[] ertmIn = watchErtm.sendInformation(NetworkRelayPacketCodec.encodeUncompressedIp(espIn));
                        try (NormalLinkPipeSession.InboundResult res = normalPipe.acceptErtmFrame(ertmIn)) {
                            assertEquals(1, res.deliveredIp().size());
                            assertTrue(res.deliveredIp().get(0).protectedByEsp);
                            assertEquals(dc, res.deliveredIp().get(0).dataClass);
                            for (byte[] f : res.immediateErtmFrames()) {
                                try (L2capErtmSession.InboundResult ignored = watchErtm.accept(f)) {}
                            }
                        }
                        byte[] clearOut = Ipv6TcpPacketCodec.encode(
                                dst, src, 61315, 61001, 2L, 2L, 0x12, 65535, 0, new byte[0], new byte[]{4, 5, 6});
                        byte[] ertmOut = normalPipe.sendIpv6(dc, clearOut);
                        byte[] extractedEsp;
                        try (L2capErtmSession.InboundResult outIn = watchErtm.accept(ertmOut);
                             NetworkRelayPacketCodec.StreamDecoder watchRelayDecoder =
                                     new NetworkRelayPacketCodec.StreamDecoder(
                                             normalPipe.localClassD(), normalPipe.remoteClassD())) {
                            assertEquals(1, outIn.deliveredSdus().size());
                            List<NetworkRelayPacketCodec.DecodedFrame> frames =
                                    watchRelayDecoder.push(outIn.deliveredSdus().get(0));
                            assertEquals(1, frames.size());
                            assertEquals(NetworkRelayPacketCodec.DecodedFrame.Kind.IP, frames.get(0).kind);
                            extractedEsp = frames.get(0).ipPacket.clone();
                            frames.get(0).destroy();
                        }
                        assertArrayEquals(clearOut, watchEsp.decryptIpv6Transport(extractedEsp));
                    }
                } finally {
                    watchEspD.destroy();
                    watchEspC.destroy();
                    watchChildD.destroy();
                    watchChildC.destroy();
                    watchErtm.close();
                }
                dKeys.destroy();
                cKeys.destroy();
            } finally {
                pairKeys.destroy();
            }
        } finally {
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3DeferredOrdinaryAuthEvictsOldestAboveFourAndFacadeDrains() {
        SecureRandom random = new SecureRandom();
        byte[] localPrelude = testLocalPrelude();
        byte[] watchPrelude = testWatchPrelude();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);

        try {
            // Overflow > 4 SPIs evicts oldest cleanly (only newest 4 SPIs replayed)
            LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                    random, localPrelude, watchPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString());
            try (LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
                IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                List<byte[]> allSpis = new ArrayList<>();
                try {
                    for (int i = 0; i < 6; i++) {
                        IkeV2Codec.InitiatorState init = IkeV2Codec.createControlSaInit(random);
                        allSpis.add(init.initiatorSpi.clone());
                        LegacyS3PipeSession.StepOutcome saOut = pipe.acceptInboundSdu(init.uikeFrame, material);
                        byte[] saIke = unwrapRelayIke(saOut.relayResponseFrame);
                        saOut.wipeResponse();
                        IkeV2SessionCrypto.ControlSaInitResponse parsed = parseSaInitResponseForTest(saIke, init.initiatorSpi);
                        IkeV2SessionCrypto.IkeSaKeys keys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(init, parsed);
                        try {
                            byte[] sa31 = buildLegacyChildSa(new byte[]{0x10, 0x20, 0x30, (byte) (i + 1)},
                                    transform(1, 31, null), transform(5, 0, null));
                            byte[] inner = buildCustomOrdinaryInner(
                                    init.ikePacket, parsed.responderNonce, keys.skPi, watchMat,
                                    OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31);
                            LegacyS3PipeSession.StepOutcome def = pipe.acceptInboundSdu(
                                    encryptIkeRelay(random, keys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                            inner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                                    material);
                            assertNull(def.relayResponseFrame);
                        } finally {
                            keys.destroy();
                        }
                    }
                    sendWatchPairingNotifiesNoIdentity(random, pipe, pairKeys, material, classD64, classC64);
                    List<LegacyS3PipeSession.StepOutcome> drained = pipe.drainDeferredOrdinaryAuth();
                    assertEquals(4, drained.size());
                    for (int i = 0; i < 4; i++) {
                        LegacyS3PipeSession.StepOutcome out = drained.get(i);
                        try {
                            assertNotNull(out.relayResponseFrame);
                            assertArrayEquals("Expected newest SPI index " + (i + 2),
                                    allSpis.get(i + 2),
                                    Arrays.copyOfRange(out.relayResponseFrame, 3, 11));
                        } finally {
                            out.wipeResponse();
                        }
                    }
                } finally {
                    pairKeys.destroy();
                }
            } finally {
                pipe.close();
            }
            assertThrows(IllegalStateException.class, pipe::drainDeferredOrdinaryAuth);

            // Also verify BridgeCoreCodecs.LegacyS3Pipe facade drainDeferredOrdinaryAuth()
            try (BridgeCoreCodecs.LegacyS3Pipe facade = new BridgeCoreCodecs.LegacyS3Pipe(
                    random, localPrelude, watchPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString());
                 BridgeCoreCodecs.LegacyTerminusIkeResponder.OobkMaterial facadeMat =
                         new BridgeCoreCodecs.LegacyTerminusIkeResponder.OobkMaterial(null, null)) {
                IkeV2Codec.InitiatorState pairInit = IkeV2Codec.createControlSaInit(random);
                BridgeCoreCodecs.LegacyS3Pipe.StepOutcome pSa = facade.acceptInboundSdu(pairInit.uikeFrame, facadeMat);
                IkeV2SessionCrypto.ControlSaInitResponse parsedPair =
                        parseSaInitResponseForTest(unwrapRelayIke(pSa.relayResponseFrame()), pairInit.initiatorSpi);
                pSa.wipeResponse();
                IkeV2SessionCrypto.IkeSaKeys pairKeys =
                        IkeV2ProtectedPacketCrypto.deriveInitialKeys(pairInit, parsedPair);
                try {
                    BridgeCoreCodecs.LegacyS3Pipe.StepOutcome pAuth = facade.acceptInboundSdu(
                            buildGenericOobkPairAuthSdu(random, pairInit, parsedPair, pairKeys), facadeMat);
                    pAuth.wipeResponse();

                    IkeV2Codec.InitiatorState dInit = IkeV2Codec.createControlSaInit(random);
                    BridgeCoreCodecs.LegacyS3Pipe.StepOutcome dSa = facade.acceptInboundSdu(dInit.uikeFrame, facadeMat);
                    IkeV2SessionCrypto.ControlSaInitResponse parsedD =
                            parseSaInitResponseForTest(unwrapRelayIke(dSa.relayResponseFrame()), dInit.initiatorSpi);
                    dSa.wipeResponse();
                    IkeV2SessionCrypto.IkeSaKeys dKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(dInit, parsedD);
                    try {
                        byte[] sa31 = buildLegacyChildSa(new byte[]{0x41, 0x42, 0x43, 0x44},
                                transform(1, 31, null), transform(5, 0, null));
                        byte[] inner = buildCustomOrdinaryInner(
                                dInit.ikePacket, parsedD.responderNonce, dKeys.skPi, watchMat,
                                OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31);
                        assertNull(facade.acceptInboundSdu(
                                encryptIkeRelay(random, dKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                        inner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                                facadeMat).relayResponseFrame());
                    } finally {
                        dKeys.destroy();
                    }

                    byte[] infoSdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                            OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                                    notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                                    notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, classC64))),
                            IkeV2Codec.PAYLOAD_NOTIFY);
                    BridgeCoreCodecs.LegacyS3Pipe.StepOutcome infoOut = facade.acceptInboundSdu(infoSdu, facadeMat);
                    infoOut.wipeResponse();

                    List<BridgeCoreCodecs.LegacyS3Pipe.StepOutcome> drained = facade.drainDeferredOrdinaryAuth();
                    assertEquals(1, drained.size());
                    try {
                        assertNotNull(drained.get(0).relayResponseFrame());
                        assertTrue(drained.get(0).classDEstablished());
                        assertTrue(drained.get(0).summary().contains("encr=31"));
                    } finally {
                        drained.get(0).wipeResponse();
                    }
                    assertTrue(facade.drainDeferredOrdinaryAuth().isEmpty());
                } finally {
                    pairKeys.destroy();
                }
            }
        } finally {
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3SkfFragmentedDeferredOrdinaryAuthReassemblesAndDrains() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, testLocalPrelude(), testWatchPrelude(),
                "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            IkeV2SessionCrypto.IkeSaKeys dKeys = null;
            try {
                IkeV2Codec.InitiatorState dInit = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome dSa = pipe.acceptInboundSdu(dInit.uikeFrame, material);
                IkeV2SessionCrypto.ControlSaInitResponse parsedD =
                        parseSaInitResponseForTest(unwrapRelayIke(dSa.relayResponseFrame), dInit.initiatorSpi);
                dSa.wipeResponse();
                dKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(dInit, parsedD);

                byte[] sa31 = buildLegacyChildSa(new byte[]{0x11, 0x22, 0x33, 0x44},
                        transform(1, 31, null), transform(5, 0, null));
                byte[] dInner = buildCustomOrdinaryInner(
                        dInit.ikePacket, parsedD.responderNonce, dKeys.skPi, watchMat,
                        OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31);
                // SKF overhead: 28 (IKE hdr) + 4 (gen hdr) + 4 (frag fields) + 8 (IV) + 1 (pad len) + 16 (tag) = 61.
                int maxPacketSize = 61 + ((dInner.length + 1) / 2);
                List<byte[]> skfPackets = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, dKeys.initiatorSpi, dKeys.responderSpi, dKeys.skEi, false,
                        IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, dInner,
                        OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, maxPacketSize);
                assertEquals("Expected exactly 2 RFC 7383 SKF fragments", 2, skfPackets.size());
                assertEquals(53, skfPackets.get(0)[16] & 0xff);
                assertEquals(53, skfPackets.get(1)[16] & 0xff);
                assertEquals(1, ((skfPackets.get(0)[32] & 0xff) << 8) | (skfPackets.get(0)[33] & 0xff));
                assertEquals(2, ((skfPackets.get(0)[34] & 0xff) << 8) | (skfPackets.get(0)[35] & 0xff));
                assertEquals(2, ((skfPackets.get(1)[32] & 0xff) << 8) | (skfPackets.get(1)[33] & 0xff));
                assertEquals(2, ((skfPackets.get(1)[34] & 0xff) << 8) | (skfPackets.get(1)[35] & 0xff));

                // Fragment 1 awaits fragment 2 (returns null).
                LegacyS3PipeSession.StepOutcome frag1Out = pipe.acceptInboundSdu(
                        NetworkRelayPacketCodec.encodeIke(skfPackets.get(0)), material);
                assertNull("First SKF fragment must return null while awaiting fragment 2", frag1Out);
                assertFalse(pipe.classDEstablished());

                // Fragment 2 reassembles and defers cleanly before PAIRING_NOTIFIES_RX.
                LegacyS3PipeSession.StepOutcome frag2Out = pipe.acceptInboundSdu(
                        NetworkRelayPacketCodec.encodeIke(skfPackets.get(1)), material);
                assertNotNull(frag2Out);
                assertNull("Deferred reassembled SKF IKE_AUTH must not emit a response yet",
                        frag2Out.relayResponseFrame);
                assertTrue(frag2Out.summary, frag2Out.summary.contains("deferred"));
                assertFalse(pipe.pairingKeysReady());
                assertFalse(pipe.classDEstablished());

                sendWatchPairingNotifiesNoIdentity(random, pipe, pairKeys, material, classD64, classC64);
                assertTrue(pipe.pairingKeysReady());
                assertFalse(pipe.classDEstablished());

                List<LegacyS3PipeSession.StepOutcome> drained = pipe.drainDeferredOrdinaryAuth();
                assertEquals(1, drained.size());
                LegacyS3PipeSession.StepOutcome out = drained.get(0);
                try {
                    assertNotNull(out.relayResponseFrame);
                    assertTrue(out.summary, out.classDEstablished);
                    assertTrue(out.summary, out.summary.contains("encr=31"));
                    assertTrue(pipe.classDEstablished());
                } finally {
                    out.wipeResponse();
                }
                assertTrue(pipe.drainDeferredOrdinaryAuth().isEmpty());
            } finally {
                if (dKeys != null) {
                    dKeys.destroy();
                }
                pairKeys.destroy();
            }
        } finally {
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3UnauthenticatedOrUnexpectedMsgIdCannotOverwriteOrEvictDeferredAuth() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, testLocalPrelude(), testWatchPrelude(),
                "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            List<IkeV2SessionCrypto.IkeSaKeys> openedKeys = new ArrayList<>();
            List<byte[]> bufferedSpis = new ArrayList<>();
            try {
                // Buffer valid msgId=1 entries on SPI 0..3 (filling the 4-entry deferred cap).
                for (int i = 0; i < 4; i++) {
                    IkeV2Codec.InitiatorState init = IkeV2Codec.createControlSaInit(random);
                    LegacyS3PipeSession.StepOutcome saOut = pipe.acceptInboundSdu(init.uikeFrame, material);
                    IkeV2SessionCrypto.ControlSaInitResponse parsed =
                            parseSaInitResponseForTest(unwrapRelayIke(saOut.relayResponseFrame), init.initiatorSpi);
                    saOut.wipeResponse();
                    IkeV2SessionCrypto.IkeSaKeys keys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(init, parsed);
                    openedKeys.add(keys);
                    bufferedSpis.add(init.initiatorSpi.clone());

                    byte[] sa31 = buildLegacyChildSa(new byte[]{0x21, 0x22, 0x23, (byte) (i + 1)},
                            transform(1, 31, null), transform(5, 0, null));
                    byte[] inner = buildCustomOrdinaryInner(
                            init.ikePacket, parsed.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31);
                    List<byte[]> pkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                            random, keys.initiatorSpi, keys.responderSpi, keys.skEi, false,
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, inner,
                            OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280);
                    assertEquals(1, pkts.size());
                    LegacyS3PipeSession.StepOutcome def = pipe.acceptInboundSdu(
                            NetworkRelayPacketCodec.encodeIke(pkts.get(0)), material);
                    assertNotNull(def);
                    assertNull(def.relayResponseFrame);
                    assertTrue(def.summary, def.summary.contains("deferred"));

                    if (i == 0) {
                        // (i) Corrupted AEAD tag on same spiKey is rejected and does NOT overwrite.
                        byte[] tamperedIke = pkts.get(0).clone();
                        tamperedIke[tamperedIke.length - 1] ^= 0x01;
                        byte[] tamperedSdu = NetworkRelayPacketCodec.encodeIke(tamperedIke);
                        LegacyS3PipeSession.StepOutcome tamperedOut = pipe.acceptInboundSdu(tamperedSdu, material);
                        assertNotNull(tamperedOut);
                        assertNull(tamperedOut.relayResponseFrame);
                        assertTrue(tamperedOut.summary, tamperedOut.summary.contains("ORDINARY_IKE_ERR"));
                        assertTrue(tamperedOut.summary, tamperedOut.summary.contains("AEAD"));

                        // (ii) Valid encrypted IKE_AUTH with msgId=2 on same spiKey is rejected and does NOT overwrite.
                        byte[] msgId2Sdu = encryptIkeRelay(random, keys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 2,
                                new byte[]{0, 0, 0, 4}, IkeV2Codec.PAYLOAD_NOTIFY);
                        LegacyS3PipeSession.StepOutcome msgId2Out = pipe.acceptInboundSdu(msgId2Sdu, material);
                        assertNotNull(msgId2Out);
                        assertNull(msgId2Out.relayResponseFrame);
                        assertTrue(msgId2Out.summary, msgId2Out.summary.contains("unexpected msgId=2"));
                    }
                }

                // Register a 5th ordinary SPI; neither msgId=2 nor corrupted MAC may evict SPI 0.
                IkeV2Codec.InitiatorState extraInit = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome extraSa = pipe.acceptInboundSdu(extraInit.uikeFrame, material);
                IkeV2SessionCrypto.ControlSaInitResponse parsedExtra =
                        parseSaInitResponseForTest(unwrapRelayIke(extraSa.relayResponseFrame), extraInit.initiatorSpi);
                extraSa.wipeResponse();
                IkeV2SessionCrypto.IkeSaKeys extraKeys =
                        IkeV2ProtectedPacketCrypto.deriveInitialKeys(extraInit, parsedExtra);
                openedKeys.add(extraKeys);

                LegacyS3PipeSession.StepOutcome extraMsg2 = pipe.acceptInboundSdu(
                        encryptIkeRelay(random, extraKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 2,
                                new byte[]{0, 0, 0, 4}, IkeV2Codec.PAYLOAD_NOTIFY),
                        material);
                assertNotNull(extraMsg2);
                assertNull(extraMsg2.relayResponseFrame);
                assertTrue(extraMsg2.summary, extraMsg2.summary.contains("unexpected msgId=2"));

                byte[] extraValidIke = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, extraKeys.initiatorSpi, extraKeys.responderSpi, extraKeys.skEi, false,
                        IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, new byte[]{0, 0, 0, 4},
                        IkeV2Codec.PAYLOAD_NOTIFY, 1280).get(0);
                extraValidIke[extraValidIke.length - 1] ^= (byte) 0x80;
                byte[] extraBadMacSdu = NetworkRelayPacketCodec.encodeIke(extraValidIke);
                LegacyS3PipeSession.StepOutcome extraBadMacOut = pipe.acceptInboundSdu(extraBadMacSdu, material);
                assertNotNull(extraBadMacOut);
                assertNull(extraBadMacOut.relayResponseFrame);
                assertTrue(extraBadMacOut.summary, extraBadMacOut.summary.contains("ORDINARY_IKE_ERR"));
                assertTrue(extraBadMacOut.summary, extraBadMacOut.summary.contains("AEAD"));

                // Bogus non-SK plaintext IKE_AUTH header (firstPayload=35) must not defer or evict.
                byte[] bogusPlainIke = new byte[28];
                System.arraycopy(extraKeys.initiatorSpi, 0, bogusPlainIke, 0, 8);
                System.arraycopy(extraKeys.responderSpi, 0, bogusPlainIke, 8, 8);
                bogusPlainIke[16] = 35; // IDi instead of SK/SKF
                bogusPlainIke[17] = 0x20;
                bogusPlainIke[18] = 35; // IKE_AUTH
                bogusPlainIke[19] = 0x08; // initiator
                bogusPlainIke[23] = 1; // msgId=1
                bogusPlainIke[27] = 28; // length
                LegacyS3PipeSession.StepOutcome bogusOut = pipe.acceptInboundSdu(
                        NetworkRelayPacketCodec.encodeIke(bogusPlainIke), material);
                assertNotNull(bogusOut);
                assertNull(bogusOut.relayResponseFrame);
                assertFalse(bogusOut.summary, bogusOut.summary.contains("deferred"));

                sendWatchPairingNotifiesNoIdentity(random, pipe, pairKeys, material, classD64, classC64);
                List<LegacyS3PipeSession.StepOutcome> drained = pipe.drainDeferredOrdinaryAuth();
                assertEquals(4, drained.size());
                for (int i = 0; i < 4; i++) {
                    LegacyS3PipeSession.StepOutcome out = drained.get(i);
                    try {
                        assertNotNull("Buffered SPI " + i + " must still succeed: " + out.summary,
                                out.relayResponseFrame);
                        assertTrue(out.summary, out.classDEstablished);
                        assertTrue(out.summary, out.summary.contains("encr=31"));
                        assertArrayEquals(bufferedSpis.get(i),
                                Arrays.copyOfRange(out.relayResponseFrame, 3, 11));
                    } finally {
                        out.wipeResponse();
                    }
                }
            } finally {
                for (IkeV2SessionCrypto.IkeSaKeys k : openedKeys) {
                    k.destroy();
                }
                pairKeys.destroy();
            }
        } finally {
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3SessionsBySpiCapAtSixteenPreservesPairingSession() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, testLocalPrelude(), testWatchPrelude(),
                "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            List<IkeV2Codec.InitiatorState> inits = new ArrayList<>();
            List<IkeV2SessionCrypto.ControlSaInitResponse> resps = new ArrayList<>();
            List<IkeV2SessionCrypto.IkeSaKeys> keysList = new ArrayList<>();
            try {
                // 1 pairing session + 20 ordinary sessions: cap=16 evicts oldest 5 ordinary (0..4), keeps 5..19 + pairing.
                for (int i = 0; i < 20; i++) {
                    IkeV2Codec.InitiatorState init = IkeV2Codec.createControlSaInit(random);
                    LegacyS3PipeSession.StepOutcome saOut = pipe.acceptInboundSdu(init.uikeFrame, material);
                    assertNotNull(saOut);
                    assertTrue(saOut.summary, saOut.summary.contains("ORDINARY"));
                    IkeV2SessionCrypto.ControlSaInitResponse parsed =
                            parseSaInitResponseForTest(unwrapRelayIke(saOut.relayResponseFrame), init.initiatorSpi);
                    saOut.wipeResponse();
                    inits.add(init);
                    resps.add(parsed);
                    keysList.add(IkeV2ProtectedPacketCrypto.deriveInitialKeys(init, parsed));
                }

                // Oldest ordinary SPIs (0 and 4) were evicted -> unknown SPI.
                for (int evictedIdx : new int[]{0, 4}) {
                    byte[] probe = encryptIkeRelay(random, keysList.get(evictedIdx),
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, new byte[]{0, 0, 0, 4}, IkeV2Codec.PAYLOAD_NOTIFY);
                    LegacyS3PipeSession.StepOutcome out = pipe.acceptInboundSdu(probe, material);
                    assertNotNull(out);
                    assertNull(out.relayResponseFrame);
                    assertTrue("Expected unknown SPI for evicted index " + evictedIdx + ", got: " + out.summary,
                            out.summary.contains("unknown SPI"));
                }

                // Pairing session is still alive and accepts PAIRING_NOTIFIES_RX.
                sendWatchPairingNotifiesNoIdentity(random, pipe, pairKeys, material, classD64, classC64);
                assertTrue("pairingSession must remain alive after 20 ordinary IKE_SA_INITs",
                        pipe.pairingKeysReady());

                // Oldest surviving (5) and newest (19) ordinary SPIs still authenticate cleanly.
                for (int liveIdx : new int[]{5, 19}) {
                    byte[] sa31 = buildLegacyChildSa(new byte[]{0x31, 0x32, 0x33, (byte) liveIdx},
                            transform(1, 31, null), transform(5, 0, null));
                    byte[] inner = buildCustomOrdinaryInner(
                            inits.get(liveIdx).ikePacket, resps.get(liveIdx).responderNonce,
                            keysList.get(liveIdx).skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31);
                    LegacyS3PipeSession.StepOutcome out = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, keysList.get(liveIdx), IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                    inner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                            material);
                    try {
                        assertNotNull(out);
                        assertNotNull("Surviving SPI " + liveIdx + " must still work: " + out.summary,
                                out.relayResponseFrame);
                        assertTrue(out.summary, out.classDEstablished);
                    } finally {
                        out.wipeResponse();
                    }
                }
            } finally {
                for (IkeV2SessionCrypto.IkeSaKeys k : keysList) {
                    k.destroy();
                }
                pairKeys.destroy();
            }
        } finally {
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3PairingNotifiesRejectIdentityDowngradeAndMalformedDuplicateWithoutPartialCommit() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] watchId48 = watchMat.identityPayload();
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, testLocalPrelude(), testWatchPrelude(),
                "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            try {
                // 1. Establish pairing notifies WITH 48-byte 0xC4AF + build=21S651.
                byte[] initialInfo = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, classC64),
                        notifyTyped(ApplePairingNotifyPayloads.DEVICE_NAME, "Alice Watch".getBytes(StandardCharsets.UTF_8)),
                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION, "21S651".getBytes(StandardCharsets.UTF_8)),
                        notifyTyped(ApplePairingNotifyPayloads.IDS_DEVICE_ID, "WATCH-IDS-OLD".getBytes(StandardCharsets.UTF_8))));
                LegacyS3PipeSession.StepOutcome initOut = pipe.acceptInboundSdu(
                        encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                initialInfo, IkeV2Codec.PAYLOAD_NOTIFY),
                        material);
                assertNotNull(initOut);
                initOut.wipeResponse();
                assertTrue(pipe.pairingKeysReady());

                // 2. Subsequent PAIRING_NOTIFIES_RX omitting 0xC4AF with build=18U80 must be rejected without partial commit.
                byte[] downgradeInfo = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                        notifyTyped(ApplePairingNotifyPayloads.DEVICE_NAME, "Downgraded".getBytes(StandardCharsets.UTF_8)),
                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION, "18U80".getBytes(StandardCharsets.UTF_8)),
                        notifyTyped(ApplePairingNotifyPayloads.IDS_DEVICE_ID, "WATCH-IDS-NEW".getBytes(StandardCharsets.UTF_8)),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64)));
                byte[] downgradeSdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3,
                        downgradeInfo, IkeV2Codec.PAYLOAD_NOTIFY);
                IllegalArgumentException downgradeErr = assertThrows(
                        IllegalArgumentException.class, () -> pipe.acceptInboundSdu(downgradeSdu, material));
                assertTrue(downgradeErr.getMessage(),
                        downgradeErr.getMessage().contains("Cannot drop established peer identity"));

                // Plain IDi == IDr must still be rejected (HPKE remains mandatory).
                IkeV2Codec.InitiatorState dInit = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome dSa = pipe.acceptInboundSdu(dInit.uikeFrame, material);
                IkeV2SessionCrypto.ControlSaInitResponse parsedD =
                        parseSaInitResponseForTest(unwrapRelayIke(dSa.relayResponseFrame), dInit.initiatorSpi);
                dSa.wipeResponse();
                IkeV2SessionCrypto.IkeSaKeys dKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(dInit, parsedD);
                try {
                    byte[] sa31 = buildLegacyChildSa(new byte[]{0x41, 0x42, 0x43, 0x44},
                            transform(1, 31, null), transform(5, 0, null));
                    byte[] plainInner = buildCustomOrdinaryInner(
                            dInit.ikePacket, parsedD.responderNonce, dKeys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31);
                    LegacyS3PipeSession.StepOutcome plainOut = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, dKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                    plainInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                            material);
                    assertNotNull(plainOut);
                    assertNull(plainOut.relayResponseFrame);
                    assertTrue(plainOut.summary, plainOut.summary.contains("rejected"));
                    assertFalse(pipe.classDEstablished());
                } finally {
                    dKeys.destroy();
                }

                // 3. Malformed 47-byte 0xC4AF followed by valid 48-byte 0xC4AF must also be rejected without partial commit.
                byte[] maskedBadInfo = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION, "99Z99".getBytes(StandardCharsets.UTF_8)),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, new byte[47]),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64)));
                byte[] maskedBadSdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 4,
                        maskedBadInfo, IkeV2Codec.PAYLOAD_NOTIFY);
                IllegalArgumentException badLenErr = assertThrows(
                        IllegalArgumentException.class, () -> pipe.acceptInboundSdu(maskedBadSdu, material));
                assertTrue(badLenErr.getMessage(), badLenErr.getMessage().contains("48 bytes"));

                // Verify committed metadata and identity remained untouched ("21S651", "Alice Watch", "WATCH-IDS-OLD").
                PairingSessionRecord base = createLegacyS3BaseRecord();
                PairingSessionRecord promoted = pipe.promotePairingRecord(base);
                try {
                    assertEquals("21S651", promoted.peerBuildVersion());
                    assertEquals("Alice Watch", promoted.deviceName);
                    assertEquals("WATCH-IDS-OLD", promoted.peerIdsDeviceId());
                    OrdinaryIkeAuth.PeerMaterial restored = promoted.restoreRemotePeerMaterial();
                    try {
                        assertTrue(restored.hasIdentity());
                    } finally {
                        restored.destroy();
                    }
                } finally {
                    base.destroy();
                    promoted.destroy();
                }
            } finally {
                pairKeys.destroy();
            }

            // Fresh pipe: malformed 47-byte 0xC4AF followed by valid 48-byte 0xC4AF leaves pairingKeysReady() == false.
            try (LegacyS3PipeSession freshPipe = new LegacyS3PipeSession(
                    random, testLocalPrelude(), testWatchPrelude(),
                    "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                IkeV2SessionCrypto.IkeSaKeys freshPairKeys = completePairingAuth(random, freshPipe, material);
                try {
                    byte[] badThenGood = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, new byte[47]),
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64)));
                    byte[] sdu = encryptIkeRelay(random, freshPairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                            badThenGood, IkeV2Codec.PAYLOAD_NOTIFY);
                    assertThrows(IllegalArgumentException.class, () -> freshPipe.acceptInboundSdu(sdu, material));
                    assertFalse(freshPipe.pairingKeysReady());
                } finally {
                    freshPairKeys.destroy();
                }
            }
        } finally {
            watchMat.destroy();
        }
    }

    @Test
    public void durableStateWireValueHandlesNullAndEnum() {
        assertEquals(-1, BridgeCoreCodecs.durableStateWireValue(null));
        assertEquals(
                PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED.wireValue(),
                BridgeCoreCodecs.durableStateWireValue(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED));
    }

    @Test
    public void legacyS3InstallChildSaRekeysClassDAndClosesCleanly() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);
        byte[] keyLen256 = new byte[]{(byte) 0x80, 0x0E, 0x01, 0x00};

        try (LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                    random, testLocalPrelude(), testWatchPrelude(),
                    "iPhone", "23G71", java.util.UUID.randomUUID().toString());
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            IkeV2SessionCrypto.IkeSaKeys dKeys1 = null;
            IkeV2SessionCrypto.IkeSaKeys dKeys2 = null;
            OrdinaryChildSaCrypto.ChildSaKeys child1 = null;
            OrdinaryChildSaCrypto.ChildSaKeys child2 = null;
            OrdinaryChildSaCrypto.EspSession esp1 = null;
            OrdinaryChildSaCrypto.EspSession esp2 = null;
            try {
                sendWatchPairingNotifiesNoIdentity(random, pipe, pairKeys, material, classD64, classC64);

                // First Class D Child SA (AES-GCM-16-IIV, encr=30).
                IkeV2Codec.InitiatorState init1 = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome sa1 = pipe.acceptInboundSdu(init1.uikeFrame, material);
                IkeV2SessionCrypto.ControlSaInitResponse parsed1 =
                        parseSaInitResponseForTest(unwrapRelayIke(sa1.relayResponseFrame), init1.initiatorSpi);
                sa1.wipeResponse();
                dKeys1 = IkeV2ProtectedPacketCrypto.deriveInitialKeys(init1, parsed1);
                byte[] watchSpi1 = new byte[]{0x10, 0x11, 0x12, 0x13};
                byte[] inner1 = buildCustomOrdinaryInner(
                        init1.ikePacket, parsed1.responderNonce, dKeys1.skPi, watchMat,
                        OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId,
                        buildLegacyChildSa(watchSpi1, transform(1, 30, keyLen256), transform(5, 0, null)));
                LegacyS3PipeSession.StepOutcome auth1 = pipe.acceptInboundSdu(
                        encryptIkeRelay(random, dKeys1, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                inner1, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                        material);
                byte[] compSpi1;
                try {
                    assertTrue(auth1.summary, auth1.classDEstablished);
                    assertTrue(auth1.summary, auth1.summary.contains("encr=30"));
                    compSpi1 = Arrays.copyOfRange(
                            extractSaBodyFromEncryptedResponse(unwrapRelayIke(auth1.relayResponseFrame), dKeys1), 8, 12);
                } finally {
                    auth1.wipeResponse();
                }

                // Second Class D Child SA replaces classDEsp (ChaCha20-Poly1305-IIV, encr=31).
                IkeV2Codec.InitiatorState init2 = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome sa2 = pipe.acceptInboundSdu(init2.uikeFrame, material);
                IkeV2SessionCrypto.ControlSaInitResponse parsed2 =
                        parseSaInitResponseForTest(unwrapRelayIke(sa2.relayResponseFrame), init2.initiatorSpi);
                sa2.wipeResponse();
                dKeys2 = IkeV2ProtectedPacketCrypto.deriveInitialKeys(init2, parsed2);
                byte[] watchSpi2 = new byte[]{0x20, 0x21, 0x22, 0x23};
                byte[] inner2 = buildCustomOrdinaryInner(
                        init2.ikePacket, parsed2.responderNonce, dKeys2.skPi, watchMat,
                        OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId,
                        buildLegacyChildSa(watchSpi2, transform(1, 31, null), transform(5, 0, null)));
                LegacyS3PipeSession.StepOutcome auth2 = pipe.acceptInboundSdu(
                        encryptIkeRelay(random, dKeys2, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                                inner2, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR),
                        material);
                byte[] compSpi2;
                try {
                    assertTrue(auth2.summary, auth2.classDEstablished);
                    assertTrue(auth2.summary, auth2.summary.contains("encr=31"));
                    compSpi2 = Arrays.copyOfRange(
                            extractSaBodyFromEncryptedResponse(unwrapRelayIke(auth2.relayResponseFrame), dKeys2), 8, 12);
                } finally {
                    auth2.wipeResponse();
                }

                child1 = OrdinaryChildSaCrypto.derive(dKeys1, watchSpi1, compSpi1, OrdinaryChildSaCrypto.ENCR_AES_GCM_16_IIV);
                child2 = OrdinaryChildSaCrypto.derive(dKeys2, watchSpi2, compSpi2, OrdinaryChildSaCrypto.ENCR_CHACHA20_POLY1305_IIV);
                esp1 = child1.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);
                esp2 = child2.newSession(NrLinkBluetoothPrelude.LocalRole.INITIATOR);

                // Old SPI is no longer matched after rekey; new ChaCha20 SA decrypts cleanly and rejects tampered tag.
                LegacyS3PipeSession.StepOutcome oldData = pipe.acceptInboundSdu(
                        wrapKnownIpv6Esp(esp1.encrypt(new byte[]{1, 2, 3, 4}, 17, 0)), material);
                assertTrue(oldData.summary, oldData.summary.contains("unmatched ESP"));

                byte[] validEsp2 = esp2.encrypt(new byte[]{5, 6, 7, 8}, 17, 0);
                LegacyS3PipeSession.StepOutcome newData = pipe.acceptInboundSdu(wrapKnownIpv6Esp(validEsp2), material);
                assertNotNull(newData);
                assertFalse(newData.summary, newData.summary.contains("unmatched"));
                assertFalse(newData.summary, newData.summary.contains("decryptErr"));

                byte[] badEsp2 = esp2.encrypt(new byte[]{9, 10, 11, 12}, 17, 0);
                badEsp2[badEsp2.length - 1] ^= 0x01;
                LegacyS3PipeSession.StepOutcome badData = pipe.acceptInboundSdu(wrapKnownIpv6Esp(badEsp2), material);
                assertTrue(badData.summary,
                        badData.summary.contains("ESP ChaCha20-Poly1305 authentication failed"));
            } finally {
                if (esp1 != null) esp1.destroy();
                if (esp2 != null) esp2.destroy();
                if (child1 != null) child1.destroy();
                if (child2 != null) child2.destroy();
                if (dKeys1 != null) dKeys1.destroy();
                if (dKeys2 != null) dKeys2.destroy();
                pairKeys.destroy();
                pipe.close();
                pipe.close();
            }
        } finally {
            watchMat.destroy();
        }
    }

    private static PairingSessionRecord createLegacyS3BaseRecord() {
        byte[] testAddr = new byte[]{1, 2, 3, 4, 5, 6};
        byte[] testKey = new byte[16];
        Arrays.fill(testKey, (byte) 0x22);
        byte[] testBond = BluetoothBondSecretRecord.encode(
                0, testAddr, 0, testAddr, 0, testAddr, testKey, testKey, testKey, 16);
        byte[] testGen = new byte[16];
        Arrays.fill(testGen, (byte) 0x44);
        return PairingSessionRecord.createLegacyBonded(
                testGen, dev.applewatchandroid.bridge.spi.PairingStrategyId.DIRECT_IPSEC_S3,
                dev.applewatchandroid.bridge.spi.IdsLinkKind.DIRECT_IPSEC_OOBK,
                testBond, true, 0, new byte[8], "Base Watch", "18U80", "Watch5,4",
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003", null);
    }

    private static byte[] wrapKnownIpv6Esp(byte[] espPacket) {
        byte[] frame = new byte[3 + espPacket.length];
        frame[0] = (byte) NetworkRelayPacketCodec.TYPE_KNOWN_IPV6_ESP;
        frame[1] = (byte) ((espPacket.length >>> 8) & 0xff);
        frame[2] = (byte) (espPacket.length & 0xff);
        System.arraycopy(espPacket, 0, frame, 3, espPacket.length);
        return frame;
    }

    private static byte[] testLocalPrelude() {
        byte[] uuid = new byte[16];
        Arrays.fill(uuid, (byte) 0xAA);
        uuid[0] = (byte) 0xFF;
        return NrLinkBluetoothPrelude.encode(
                NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS,
                uuid, NrLinkBluetoothPrelude.FLAG_COMPANION_APL);
    }

    private static byte[] testWatchPrelude() {
        byte[] uuid = new byte[16];
        Arrays.fill(uuid, (byte) 0x55);
        uuid[0] = 0x11;
        return NrLinkBluetoothPrelude.encodeUuidOnly(NrLinkBluetoothPrelude.PairingState.fromWireValue(10), uuid);
    }

    private static byte[] unwrapRelayIke(byte[] relayFrame) {
        int len = ((relayFrame[1] & 0xff) << 8) | (relayFrame[2] & 0xff);
        return Arrays.copyOfRange(relayFrame, 3, 3 + len);
    }

    private static byte[] encryptIkeRelay(
            SecureRandom random, IkeV2SessionCrypto.IkeSaKeys keys, int exchange, int msgId,
            byte[] innerPlaintext, int firstInnerPayload) {
        List<byte[]> pkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                random, keys.initiatorSpi, keys.responderSpi, keys.skEi, false,
                exchange, msgId, innerPlaintext, firstInnerPayload, 1280);
        assertEquals(1, pkts.size());
        return NetworkRelayPacketCodec.encodeIke(pkts.get(0));
    }

    private static byte[] buildGenericOobkPairAuthSdu(
            SecureRandom random, IkeV2Codec.InitiatorState pairInit,
            IkeV2SessionCrypto.ControlSaInitResponse parsedPairResp, IkeV2SessionCrypto.IkeSaKeys pairKeys) {
        byte[] genericOobk = "Apple Watch Pairing Bluetooth PIN!".getBytes(StandardCharsets.US_ASCII);
        byte[] idiBody = concat(new byte[]{11, 0, 0, 0},
                LegacyWatchPairingCodec.TERMINUS_OOBK_KEY_ID.getBytes(StandardCharsets.US_ASCII));
        byte[] macId = IkeV2ProtectedPacketCrypto.prf(pairKeys.skPi, idiBody);
        byte[] signed = concat(pairInit.ikePacket, parsedPairResp.responderNonce, macId);
        byte[] paddedPsk = IkeV2ProtectedPacketCrypto.prf(
                genericOobk, "Key Pad for IKEv2".getBytes(StandardCharsets.US_ASCII));
        byte[] authMac = IkeV2ProtectedPacketCrypto.prf(paddedPsk, signed);
        byte[] inner = concat(payload(39, idiBody), payload(0, concat(new byte[]{2, 0, 0, 0}, authMac)));
        return encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, inner, 35);
    }

    private static IkeV2SessionCrypto.IkeSaKeys completePairingAuth(
            SecureRandom random, LegacyS3PipeSession pipe, LegacyTerminusPskAuth.Material material) {
        IkeV2Codec.InitiatorState pairInit = IkeV2Codec.createControlSaInit(random);
        LegacyS3PipeSession.StepOutcome saOut = pipe.acceptInboundSdu(pairInit.uikeFrame, material);
        byte[] saIke = unwrapRelayIke(saOut.relayResponseFrame);
        saOut.wipeResponse();
        IkeV2SessionCrypto.ControlSaInitResponse parsedResp = parseSaInitResponseForTest(saIke, pairInit.initiatorSpi);
        IkeV2SessionCrypto.IkeSaKeys keys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(pairInit, parsedResp);
        LegacyS3PipeSession.StepOutcome authOut = pipe.acceptInboundSdu(
                buildGenericOobkPairAuthSdu(random, pairInit, parsedResp, keys), material);
        assertEquals("nrGenericBtPinOobk/rfc7296", authOut.authMatchLabel);
        authOut.wipeResponse();
        return keys;
    }

    private static void sendWatchPairingNotifiesNoIdentity(
            SecureRandom random, LegacyS3PipeSession pipe, IkeV2SessionCrypto.IkeSaKeys pairKeys,
            LegacyTerminusPskAuth.Material material, byte[] classD64, byte[] classC64) {
        byte[] inner = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, classC64)));
        LegacyS3PipeSession.StepOutcome out = pipe.acceptInboundSdu(
                encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                        inner, IkeV2Codec.PAYLOAD_NOTIFY),
                material);
        assertNotNull(out);
        out.wipeResponse();
    }

    private static void sendWatchClassAKeys(
            SecureRandom random, LegacyS3PipeSession pipe, IkeV2SessionCrypto.IkeSaKeys pairKeys,
            LegacyTerminusPskAuth.Material material, byte[] classA64) {
        byte[] inner = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_A_KEYS, classA64)));
        LegacyS3PipeSession.StepOutcome out = pipe.acceptInboundSdu(
                encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3,
                        inner, IkeV2Codec.PAYLOAD_NOTIFY),
                material);
        assertNotNull(out);
        out.wipeResponse();
    }

    private static OrdinaryIkeAuthWireCodec.TypedBody notifyTyped(int type, byte[] data) {
        return new OrdinaryIkeAuthWireCodec.TypedBody(
                IkeV2Codec.PAYLOAD_NOTIFY, OrdinaryIkeAuthWireCodec.notifyBody(type, data));
    }

    private static byte[] buildCustomOrdinaryInner(
            byte[] initiatorSaInit, byte[] responderNonce, byte[] skPi,
            AppleNetworkRelayPairingMaterial signer, OrdinaryIkeAuth.DataClass signClass,
            byte[] idiBody, byte[] idrBody, byte[] saBody,
            OrdinaryIkeAuthWireCodec.TypedBody... trailingPayloads) {
        return buildCustomOrdinaryInner(
                initiatorSaInit, responderNonce, skPi, signer, signClass,
                idiBody, idrBody, saBody, false, trailingPayloads);
    }

    private static byte[] buildCustomOrdinaryInner(
            byte[] initiatorSaInit, byte[] responderNonce, byte[] skPi,
            AppleNetworkRelayPairingMaterial signer, OrdinaryIkeAuth.DataClass signClass,
            byte[] idiBody, byte[] idrBody, byte[] saBody,
            boolean nonStandardAuth,
            OrdinaryIkeAuthWireCodec.TypedBody... trailingPayloads) {
        return buildCustomOrdinaryInner(
                initiatorSaInit, responderNonce, skPi, signer, signClass,
                idiBody, idrBody, saBody, nonStandardAuth, true, trailingPayloads);
    }

    /** Variant with {@code includeConfiguration=false}: the watch's Class-A
     * identity request shape (11 payloads, no CFG). */
    private static byte[] buildCustomOrdinaryInner(
            byte[] initiatorSaInit, byte[] responderNonce, byte[] skPi,
            AppleNetworkRelayPairingMaterial signer, OrdinaryIkeAuth.DataClass signClass,
            byte[] idiBody, byte[] idrBody, byte[] saBody,
            boolean nonStandardAuth, boolean includeConfiguration,
            OrdinaryIkeAuthWireCodec.TypedBody... trailingPayloads) {
        byte[] signedOctets = null;
        byte[] sig = null;
        byte[] authBody = null;
        try {
            signedOctets = AppleIkeEd25519Auth.buildSignedOctets(initiatorSaInit, responderNonce, skPi, idiBody);
            sig = switch (signClass) {
                case CLASS_D -> signer.signClassD(signedOctets);
                case CLASS_A -> signer.signClassA(signedOctets);
                case CLASS_C -> signer.signClassC(signedOctets);
            };
            authBody = AppleIkeEd25519Auth.buildAuthBody(sig, nonStandardAuth);
            List<OrdinaryIkeAuthWireCodec.TypedBody> bodies = new ArrayList<>();
            bodies.add(new OrdinaryIkeAuthWireCodec.TypedBody(OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, idiBody));
            bodies.add(notifyTyped(OrdinaryIkeAuth.NOTIFY_INITIAL_CONTACT, new byte[0]));
            bodies.add(new OrdinaryIkeAuthWireCodec.TypedBody(OrdinaryIkeAuth.PAYLOAD_ID_RESPONDER, idrBody));
            bodies.add(new OrdinaryIkeAuthWireCodec.TypedBody(OrdinaryIkeAuth.PAYLOAD_AUTH, authBody));
            if (includeConfiguration) {
                bodies.add(new OrdinaryIkeAuthWireCodec.TypedBody(
                        OrdinaryIkeAuth.PAYLOAD_CONFIGURATION, OrdinaryIkeAuthWireCodec.configurationRequestBody()));
            }
            bodies.add(notifyTyped(OrdinaryIkeAuth.NOTIFY_USE_TRANSPORT_MODE, new byte[0]));
            bodies.add(notifyTyped(OrdinaryIkeAuth.NOTIFY_ESP_TFC_PADDING_NOT_SUPPORTED, new byte[0]));
            bodies.add(notifyTyped(OrdinaryIkeAuth.NOTIFY_NON_FIRST_FRAGMENTS_ALSO, new byte[0]));
            bodies.add(new OrdinaryIkeAuthWireCodec.TypedBody(IkeV2Codec.PAYLOAD_SA, saBody));
            bodies.add(new OrdinaryIkeAuthWireCodec.TypedBody(
                    OrdinaryIkeAuth.PAYLOAD_TRAFFIC_SELECTOR_INITIATOR, OrdinaryIkeAuth.TRAFFIC_SELECTORS_BODY));
            bodies.add(new OrdinaryIkeAuthWireCodec.TypedBody(
                    OrdinaryIkeAuth.PAYLOAD_TRAFFIC_SELECTOR_RESPONDER, OrdinaryIkeAuth.TRAFFIC_SELECTORS_BODY));
            bodies.add(notifyTyped(OrdinaryIkeAuth.NOTIFY_SEQUENCE_PER_TRAFFIC_CLASS, new byte[0]));
            bodies.addAll(Arrays.asList(trailingPayloads));
            return OrdinaryIkeAuthWireCodec.encodePayloadChain(bodies);
        } finally {
            if (signedOctets != null) Arrays.fill(signedOctets, (byte) 0);
            if (sig != null) Arrays.fill(sig, (byte) 0);
            if (authBody != null) Arrays.fill(authBody, (byte) 0);
        }
    }

    private static byte[] buildHpkeIdiForTest(
            SecureRandom random,
            byte[] recipientIdentity48,
            OrdinaryIkeAuth.DataClass dataClass,
            IkeV2SessionCrypto.IkeSaKeys keys) {
        byte[] recipientUuid = null;
        byte[] recipientPub = null;
        byte[] plaintext = null;
        byte[] sealed = null;
        try {
            recipientUuid = Arrays.copyOfRange(recipientIdentity48, 0, 16);
            recipientPub = Arrays.copyOfRange(recipientIdentity48, 16, 48);
            plaintext = AppleIkeEncryptedKeyId.createPlaintext(recipientUuid, random);
            sealed = AppleIkeEncryptedKeyId.seal(
                    recipientPub, dataClass.serviceKeyId,
                    keys.initiatorNonce, keys.responderNonce,
                    keys.initiatorSpi, keys.responderSpi,
                    plaintext, random);
            return AppleIkeEncryptedKeyId.buildIdPayloadBody(sealed);
        } finally {
            if (recipientUuid != null) Arrays.fill(recipientUuid, (byte) 0);
            if (recipientPub != null) Arrays.fill(recipientPub, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
            if (sealed != null) Arrays.fill(sealed, (byte) 0);
        }
    }

    private static byte[] extractCompanionIdentity48(LegacyS3PipeSession pipe) {
        PairingSessionRecord base = createLegacyS3BaseRecord();
        PairingSessionRecord promoted = null;
        AppleNetworkRelayPairingMaterial local = null;
        try {
            promoted = pipe.promotePairingRecord(base);
            local = promoted.restoreLocalMaterial();
            return local.identityPayload();
        } finally {
            if (local != null) local.destroy();
            if (promoted != null) promoted.destroy();
            base.destroy();
        }
    }

    private static byte[] extractCompanionPublicEd25519(
            LegacyS3PipeSession pipe, OrdinaryIkeAuth.DataClass dataClass) {
        PairingSessionRecord base = createLegacyS3BaseRecord();
        PairingSessionRecord promoted = null;
        AppleNetworkRelayPairingMaterial local = null;
        byte[] pub64 = null;
        try {
            promoted = pipe.promotePairingRecord(base);
            local = promoted.restoreLocalMaterial();
            pub64 = dataClass == OrdinaryIkeAuth.DataClass.CLASS_D
                    ? local.classDPublicKeysLegacyPayload()
                    : local.classCPublicKeysLegacyPayload();
            return Arrays.copyOfRange(pub64, 0, 32);
        } finally {
            if (pub64 != null) Arrays.fill(pub64, (byte) 0);
            if (local != null) local.destroy();
            if (promoted != null) promoted.destroy();
            base.destroy();
        }
    }

    private static byte[] extractAuthBodyFromEncryptedResponse(byte[] respIke, IkeV2SessionCrypto.IkeSaKeys keys) {
        IkeV2SessionCrypto.DecryptedIntermediatePart dec = IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                respIke, keys.initiatorSpi, keys.responderSpi, keys.skEr, true,
                IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1);
        List<OrdinaryIkeAuthWireCodec.Payload> payloads = null;
        try {
            payloads = OrdinaryIkeAuthWireCodec.parsePayloadChain(dec.firstInnerPayload, dec.plaintext);
            for (OrdinaryIkeAuthWireCodec.Payload p : payloads) {
                if (p.type == OrdinaryIkeAuth.PAYLOAD_AUTH) {
                    return p.body.clone();
                }
            }
            throw new AssertionError("Missing AUTH payload in encrypted IKE_AUTH response");
        } finally {
            if (payloads != null) OrdinaryIkeAuthWireCodec.destroyPayloads(payloads);
            Arrays.fill(dec.plaintext, (byte) 0);
        }
    }

    private static void verifyResponderAuthBody(
            byte[] companionEd25519Pub,
            byte[] respSaInitIke,
            byte[] initiatorNonce,
            byte[] skPr,
            OrdinaryIkeAuth.DataClass dataClass,
            byte[] respAuthBody,
            boolean expectNonStandard) {
        byte[] idrBody = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(dataClass);
        byte[] respSigned = AppleIkeEd25519Auth.buildSignedOctets(respSaInitIke, initiatorNonce, skPr, idrBody);
        try {
            if (expectNonStandard) {
                assertEquals(AppleIkeEd25519Auth.NON_STANDARD_AUTH_BODY_LENGTH, respAuthBody.length);
                assertArrayEquals(
                        new byte[]{0x0e, 0x00, 0x00, 0x00, 0x04, 0x01, 0x03, 0x65, 0x70},
                        Arrays.copyOfRange(respAuthBody, 0, 9));
                assertEquals(
                        AppleIkeEd25519Auth.AuthFormat.NON_STANDARD,
                        AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                companionEd25519Pub, respSigned, respAuthBody, true));
            } else {
                assertEquals(AppleIkeEd25519Auth.AUTH_BODY_LENGTH, respAuthBody.length);
                assertEquals(
                        AppleIkeEd25519Auth.AuthFormat.STANDARD,
                        AppleIkeEd25519Auth.verifyAuthBodyAndDetectFormat(
                                companionEd25519Pub, respSigned, respAuthBody, true));
            }
        } finally {
            Arrays.fill(idrBody, (byte) 0);
            Arrays.fill(respSigned, (byte) 0);
        }
    }

    private static LegacyS3PipeSession.StepOutcome sendOrdinaryAuthAttempt(
            SecureRandom random,
            LegacyS3PipeSession pipe,
            LegacyTerminusPskAuth.Material material,
            AppleNetworkRelayPairingMaterial watchMat,
            OrdinaryIkeAuth.DataClass dataClass,
            byte[] companionId48OrNull,
            boolean nonStandardAuth,
            byte[] watchChildSpi,
            boolean includeSuspendNotify,
            byte[][] outRespSaInit,
            IkeV2SessionCrypto.IkeSaKeys[] outKeys) {
        IkeV2Codec.InitiatorState init = IkeV2Codec.createControlSaInit(random);
        LegacyS3PipeSession.StepOutcome saOut = pipe.acceptInboundSdu(init.uikeFrame, material);
        byte[] saIke = null;
        byte[] idiBody = null;
        byte[] inner = null;
        byte[] sdu = null;
        IkeV2SessionCrypto.IkeSaKeys keys = null;
        boolean handedKeysOut = false;
        try {
            saIke = unwrapRelayIke(saOut.relayResponseFrame);
            saOut.wipeResponse();
            IkeV2SessionCrypto.ControlSaInitResponse parsedSa =
                    parseSaInitResponseForTest(saIke, init.initiatorSpi);
            keys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(init, parsedSa);
            byte[] idrBody = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(dataClass);
            idiBody = companionId48OrNull == null
                    ? idrBody.clone()
                    : buildHpkeIdiForTest(random, companionId48OrNull, dataClass, keys);
            byte[] keyLen256 = new byte[]{(byte) 0x80, 0x0E, 0x01, 0x00};
            byte[] sa = buildLegacyChildSa(watchChildSpi,
                    transform(1, 31, null), transform(1, 28, null), transform(1, 20, keyLen256), transform(5, 0, null));
            inner = includeSuspendNotify
                    ? buildCustomOrdinaryInner(
                            init.ikePacket, parsedSa.responderNonce, keys.skPi, watchMat,
                            dataClass, idiBody, idrBody, sa, nonStandardAuth,
                            notifyTyped(OrdinaryIkeAuth.NOTIFY_SUSPEND_WHEN_READY, new byte[0]))
                    : buildCustomOrdinaryInner(
                            init.ikePacket, parsedSa.responderNonce, keys.skPi, watchMat,
                            dataClass, idiBody, idrBody, sa, nonStandardAuth);
            sdu = encryptIkeRelay(random, keys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                    inner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR);
            LegacyS3PipeSession.StepOutcome authOut = pipe.acceptInboundSdu(sdu, material);
            if (outRespSaInit != null) outRespSaInit[0] = saIke.clone();
            if (outKeys != null) {
                outKeys[0] = keys;
                handedKeysOut = true;
            }
            return authOut;
        } finally {
            saOut.wipeResponse();
            if (idiBody != null) Arrays.fill(idiBody, (byte) 0);
            if (inner != null) Arrays.fill(inner, (byte) 0);
            if (sdu != null) Arrays.fill(sdu, (byte) 0);
            if (saIke != null) Arrays.fill(saIke, (byte) 0);
            if (!handedKeysOut && keys != null) keys.destroy();
            Arrays.fill(init.x448PrivateKey, (byte) 0);
            Arrays.fill(init.nonce, (byte) 0);
        }
    }

    @Test
    public void watchOs762NonStandardEd25519AuthRoundTripAndWireFraming() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] classA64 = new byte[64];
        random.nextBytes(classA64);
        byte[] keyLen256 = new byte[]{(byte) 0x80, 0x0E, 0x01, 0x00};

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, testLocalPrelude(), testWatchPrelude(),
                "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            IkeV2SessionCrypto.IkeSaKeys dKeys = null;
            IkeV2SessionCrypto.IkeSaKeys cKeys = null;
            IkeV2SessionCrypto.IkeSaKeys dStdKeys = null;
            byte[] compDPub = null;
            byte[] compCPub = null;
            byte[] dRespSaInit = null;
            byte[] cRespSaInit = null;
            byte[] dStdRespSaInit = null;
            try {
                byte[] info = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, classC64),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_A_KEYS, classA64),
                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D}),
                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                "18U80".getBytes(StandardCharsets.UTF_8))));
                LegacyS3PipeSession.StepOutcome infoOut = pipe.acceptInboundSdu(
                        encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                info, IkeV2Codec.PAYLOAD_NOTIFY),
                        material);
                try {
                    assertTrue(infoOut.summary, infoOut.summary.contains("ver=13"));
                    assertTrue(infoOut.summary, infoOut.summary.contains("hasId=false"));
                    assertTrue(infoOut.summary, pipe.pairingKeysReady());
                } finally {
                    infoOut.wipeResponse();
                }

                compDPub = extractCompanionPublicEd25519(pipe, OrdinaryIkeAuth.DataClass.CLASS_D);
                compCPub = extractCompanionPublicEd25519(pipe, OrdinaryIkeAuth.DataClass.CLASS_C);

                // Exact watchOS 7.6.2 wire framing check: inner=455, P46=484, ikePacket=relayLen=512, sdu=517.
                IkeV2Codec.InitiatorState dInit = IkeV2Codec.createControlSaInit(random);
                LegacyS3PipeSession.StepOutcome dSaOut = null;
                byte[] dInner = null;
                byte[] dSdu = null;
                byte[] dIkePacket = null;
                LegacyS3PipeSession.StepOutcome dAuthOut = null;
                byte[] dRespAuthBody = null;
                try {
                    dSaOut = pipe.acceptInboundSdu(dInit.uikeFrame, material);
                    try {
                        dRespSaInit = unwrapRelayIke(dSaOut.relayResponseFrame);
                    } finally {
                        dSaOut.wipeResponse();
                        dSaOut = null;
                    }
                    IkeV2SessionCrypto.ControlSaInitResponse parsedDSa =
                            parseSaInitResponseForTest(dRespSaInit, dInit.initiatorSpi);
                    dKeys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(dInit, parsedDSa);
                    byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);
                    byte[] dSa31 = buildLegacyChildSa(new byte[]{0x11, 0x22, 0x33, 0x44},
                            transform(1, 31, null), transform(1, 28, null),
                            transform(1, 20, keyLen256), transform(5, 0, null));
                    dInner = buildCustomOrdinaryInner(
                            dInit.ikePacket, parsedDSa.responderNonce, dKeys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, dSa31, true,
                            notifyTyped(OrdinaryIkeAuth.NOTIFY_SUSPEND_WHEN_READY, new byte[0]));
                    assertEquals(455, dInner.length);
                    dSdu = encryptIkeRelay(random, dKeys, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1,
                            dInner, OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR);
                    int relayLen = ((dSdu[1] & 0xff) << 8) | (dSdu[2] & 0xff);
                    dIkePacket = Arrays.copyOfRange(dSdu, 3, 3 + relayLen);
                    int p46Len = ((dIkePacket[30] & 0xff) << 8) | (dIkePacket[31] & 0xff);
                    assertEquals(512, dIkePacket.length);
                    assertEquals(512, relayLen);
                    assertEquals(484, p46Len);
                    assertEquals(517, dSdu.length);

                    dAuthOut = pipe.acceptInboundSdu(dSdu, material);
                    assertNotNull(dAuthOut.relayResponseFrame);
                    assertTrue(dAuthOut.summary, dAuthOut.classDEstablished);
                    assertTrue(dAuthOut.summary, dAuthOut.summary.contains("encr=31"));
                    assertTrue(dAuthOut.summary, dAuthOut.summary.contains("auth=nonstd"));
                    dRespAuthBody = extractAuthBodyFromEncryptedResponse(
                            unwrapRelayIke(dAuthOut.relayResponseFrame), dKeys);
                    verifyResponderAuthBody(compDPub, dRespSaInit, dKeys.initiatorNonce, dKeys.skPr,
                            OrdinaryIkeAuth.DataClass.CLASS_D, dRespAuthBody, true);
                } finally {
                    if (dSaOut != null) dSaOut.wipeResponse();
                    if (dAuthOut != null) dAuthOut.wipeResponse();
                    if (dRespAuthBody != null) Arrays.fill(dRespAuthBody, (byte) 0);
                    if (dInner != null) Arrays.fill(dInner, (byte) 0);
                    if (dSdu != null) Arrays.fill(dSdu, (byte) 0);
                    if (dIkePacket != null) Arrays.fill(dIkePacket, (byte) 0);
                    Arrays.fill(dInit.x448PrivateKey, (byte) 0);
                    Arrays.fill(dInit.nonce, (byte) 0);
                }

                // Class C symmetric 73 B non-standard round-trip.
                byte[][] cRespHolder = new byte[1][];
                IkeV2SessionCrypto.IkeSaKeys[] cKeysHolder = new IkeV2SessionCrypto.IkeSaKeys[1];
                LegacyS3PipeSession.StepOutcome cAuthOut = sendOrdinaryAuthAttempt(
                        random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_C,
                        null, true, new byte[]{0x55, 0x66, 0x77, (byte) 0x88}, true,
                        cRespHolder, cKeysHolder);
                cRespSaInit = cRespHolder[0];
                cKeys = cKeysHolder[0];
                byte[] cRespAuthBody = null;
                try {
                    assertNotNull(cAuthOut.relayResponseFrame);
                    assertTrue(cAuthOut.summary, cAuthOut.classCEstablished);
                    assertTrue(cAuthOut.summary, cAuthOut.summary.contains("encr=31"));
                    assertTrue(cAuthOut.summary, cAuthOut.summary.contains("auth=nonstd"));
                    cRespAuthBody = extractAuthBodyFromEncryptedResponse(
                            unwrapRelayIke(cAuthOut.relayResponseFrame), cKeys);
                    verifyResponderAuthBody(compCPub, cRespSaInit, cKeys.initiatorNonce, cKeys.skPr,
                            OrdinaryIkeAuth.DataClass.CLASS_C, cRespAuthBody, true);
                } finally {
                    cAuthOut.wipeResponse();
                    if (cRespAuthBody != null) Arrays.fill(cRespAuthBody, (byte) 0);
                }

                // ver=13 still accepts standard 76 B AUTH and replies with standard 76 B AUTH.
                byte[][] dStdRespHolder = new byte[1][];
                IkeV2SessionCrypto.IkeSaKeys[] dStdKeysHolder = new IkeV2SessionCrypto.IkeSaKeys[1];
                LegacyS3PipeSession.StepOutcome dStdOut = sendOrdinaryAuthAttempt(
                        random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                        null, false, new byte[]{0x21, 0x22, 0x23, 0x24}, true,
                        dStdRespHolder, dStdKeysHolder);
                dStdRespSaInit = dStdRespHolder[0];
                dStdKeys = dStdKeysHolder[0];
                byte[] dStdRespAuthBody = null;
                try {
                    assertNotNull(dStdOut.relayResponseFrame);
                    assertTrue(dStdOut.summary, dStdOut.classDEstablished);
                    assertTrue(dStdOut.summary, dStdOut.summary.contains("auth=std"));
                    dStdRespAuthBody = extractAuthBodyFromEncryptedResponse(
                            unwrapRelayIke(dStdOut.relayResponseFrame), dStdKeys);
                    verifyResponderAuthBody(compDPub, dStdRespSaInit, dStdKeys.initiatorNonce, dStdKeys.skPr,
                            OrdinaryIkeAuth.DataClass.CLASS_D, dStdRespAuthBody, false);
                } finally {
                    dStdOut.wipeResponse();
                    if (dStdRespAuthBody != null) Arrays.fill(dStdRespAuthBody, (byte) 0);
                }
            } finally {
                if (compDPub != null) Arrays.fill(compDPub, (byte) 0);
                if (compCPub != null) Arrays.fill(compCPub, (byte) 0);
                if (dRespSaInit != null) Arrays.fill(dRespSaInit, (byte) 0);
                if (cRespSaInit != null) Arrays.fill(cRespSaInit, (byte) 0);
                if (dStdRespSaInit != null) Arrays.fill(dStdRespSaInit, (byte) 0);
                if (dKeys != null) dKeys.destroy();
                if (cKeys != null) cKeys.destroy();
                if (dStdKeys != null) dStdKeys.destroy();
                pairKeys.destroy();
            }
        } finally {
            Arrays.fill(classD64, (byte) 0);
            Arrays.fill(classC64, (byte) 0);
            Arrays.fill(classA64, (byte) 0);
            watchMat.destroy();
        }
    }

    @Test
    public void watchOs762DeferredNonStandardEd25519AuthDrainsAfterPairingNotifies() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();

        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, testLocalPrelude(), testWatchPrelude(),
                "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            byte[][] dRespHolder = new byte[1][];
            IkeV2SessionCrypto.IkeSaKeys[] dKeysHolder = new IkeV2SessionCrypto.IkeSaKeys[1];
            byte[] compDPub = null;
            byte[] dRespAuthBody = null;
            try {
                LegacyS3PipeSession.StepOutcome deferred = sendOrdinaryAuthAttempt(
                        random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                        null, true, new byte[]{0x31, 0x32, 0x33, 0x34}, true,
                        dRespHolder, dKeysHolder);
                try {
                    assertNull(deferred.relayResponseFrame);
                    assertTrue(deferred.summary, deferred.summary.contains("deferred"));
                    assertFalse(pipe.classDEstablished());
                } finally {
                    deferred.wipeResponse();
                }

                byte[] info = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, classC64),
                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D}),
                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                "18U80".getBytes(StandardCharsets.UTF_8))));
                LegacyS3PipeSession.StepOutcome infoOut = pipe.acceptInboundSdu(
                        encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                info, IkeV2Codec.PAYLOAD_NOTIFY),
                        material);
                infoOut.wipeResponse();

                compDPub = extractCompanionPublicEd25519(pipe, OrdinaryIkeAuth.DataClass.CLASS_D);
                List<LegacyS3PipeSession.StepOutcome> drained = pipe.drainDeferredOrdinaryAuth();
                assertEquals(1, drained.size());
                LegacyS3PipeSession.StepOutcome drainedD = drained.get(0);
                try {
                    assertNotNull(drainedD.relayResponseFrame);
                    assertTrue(drainedD.summary, drainedD.classDEstablished);
                    assertTrue(drainedD.summary, drainedD.summary.contains("auth=nonstd"));
                    dRespAuthBody = extractAuthBodyFromEncryptedResponse(
                            unwrapRelayIke(drainedD.relayResponseFrame), dKeysHolder[0]);
                    verifyResponderAuthBody(compDPub, dRespHolder[0], dKeysHolder[0].initiatorNonce,
                            dKeysHolder[0].skPr, OrdinaryIkeAuth.DataClass.CLASS_D, dRespAuthBody, true);
                } finally {
                    drainedD.wipeResponse();
                }
            } finally {
                if (compDPub != null) Arrays.fill(compDPub, (byte) 0);
                if (dRespAuthBody != null) Arrays.fill(dRespAuthBody, (byte) 0);
                if (dRespHolder[0] != null) Arrays.fill(dRespHolder[0], (byte) 0);
                if (dKeysHolder[0] != null) dKeysHolder[0].destroy();
                pairKeys.destroy();
            }
        } finally {
            Arrays.fill(classD64, (byte) 0);
            Arrays.fill(classC64, (byte) 0);
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3TerminusVersionBoundaryAndDowngradeGuards() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] watchId48 = watchMat.identityPayload();
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();

        try (LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            // 1. ver=19 with 0xC4AF + HPKE IDi accepts 73 B non-standard AUTH (watchOS 8-9 shape).
            try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                    random, testLocalPrelude(), testWatchPrelude(),
                    "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                byte[] compId48 = null;
                byte[] compDPub = null;
                byte[] respAuth = null;
                byte[][] respHolder = new byte[1][];
                IkeV2SessionCrypto.IkeSaKeys[] keysHolder = new IkeV2SessionCrypto.IkeSaKeys[1];
                try {
                    byte[] info = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_C_KEYS, classC64),
                            notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x13})));
                    LegacyS3PipeSession.StepOutcome infoOut = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                    info, IkeV2Codec.PAYLOAD_NOTIFY),
                            material);
                    infoOut.wipeResponse();
                    compId48 = extractCompanionIdentity48(pipe);
                    compDPub = extractCompanionPublicEd25519(pipe, OrdinaryIkeAuth.DataClass.CLASS_D);
                    LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                            random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                            compId48, true, new byte[]{0x10, 0x01, 0x02, 0x03}, true, respHolder, keysHolder);
                    try {
                        assertTrue(authOut.summary, authOut.classDEstablished);
                        assertTrue(authOut.summary, authOut.summary.contains("auth=nonstd"));
                        respAuth = extractAuthBodyFromEncryptedResponse(
                                unwrapRelayIke(authOut.relayResponseFrame), keysHolder[0]);
                        verifyResponderAuthBody(compDPub, respHolder[0], keysHolder[0].initiatorNonce,
                                keysHolder[0].skPr, OrdinaryIkeAuth.DataClass.CLASS_D, respAuth, true);
                    } finally {
                        authOut.wipeResponse();
                    }
                } finally {
                    if (compId48 != null) Arrays.fill(compId48, (byte) 0);
                    if (compDPub != null) Arrays.fill(compDPub, (byte) 0);
                    if (respAuth != null) Arrays.fill(respAuth, (byte) 0);
                    if (respHolder[0] != null) Arrays.fill(respHolder[0], (byte) 0);
                    if (keysHolder[0] != null) keysHolder[0].destroy();
                    pairKeys.destroy();
                }
            }

            // 2. ver=13 with 0xC4AF in the same batch + HPKE IDi accepts 73 B; failed 0xC4AF drop does NOT commit ver=20.
            try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                    random, testLocalPrelude(), testWatchPrelude(),
                    "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                byte[] compId48 = null;
                try {
                    byte[] info = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                            notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D})));
                    LegacyS3PipeSession.StepOutcome infoOut = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                    info, IkeV2Codec.PAYLOAD_NOTIFY),
                            material);
                    infoOut.wipeResponse();

                    // Attempted upgrade to ver=20 while dropping 0xC4AF must fail without committing ver=20.
                    byte[] dropWith20 = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                            notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14}),
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64)));
                    byte[] dropSdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 3,
                            dropWith20, IkeV2Codec.PAYLOAD_NOTIFY);
                    IllegalArgumentException dropErr = assertThrows(
                            IllegalArgumentException.class, () -> pipe.acceptInboundSdu(dropSdu, material));
                    assertTrue(dropErr.getMessage(),
                            dropErr.getMessage().contains("Cannot drop established peer identity"));

                    compId48 = extractCompanionIdentity48(pipe);
                    LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                            random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                            compId48, true, new byte[]{0x10, 0x04, 0x05, 0x06}, true, null, null);
                    try {
                        assertTrue(authOut.summary, authOut.classDEstablished);
                        assertTrue(authOut.summary, authOut.summary.contains("auth=nonstd"));
                    } finally {
                        authOut.wipeResponse();
                    }
                } finally {
                    if (compId48 != null) Arrays.fill(compId48, (byte) 0);
                    pairKeys.destroy();
                }
            }

            // 3. ver=20 WITHOUT 0xC4AF rejects 73 B even with plain IDi == IDr.
            try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                    random, testLocalPrelude(), testWatchPrelude(),
                    "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                try {
                    byte[] info = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                            notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14})));
                    LegacyS3PipeSession.StepOutcome infoOut = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                    info, IkeV2Codec.PAYLOAD_NOTIFY),
                            material);
                    infoOut.wipeResponse();
                    LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                            random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                            null, true, new byte[]{0x10, 0x07, 0x08, 0x09}, true, null, null);
                    try {
                        assertNull(authOut.relayResponseFrame);
                        assertTrue(authOut.summary,
                                authOut.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                        assertFalse(pipe.classDEstablished());
                    } finally {
                        authOut.wipeResponse();
                    }
                } finally {
                    pairKeys.destroy();
                }
            }

            // 4. ver=20 WITH 0xC4AF rejects 73 B, rejects ver=13 / ver=0 / [13,20] / [0,20] without partial commit,
            //    and stays strict after a subsequent batch omitting 0xBDDA with updated 0xBDDB.
            try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                    random, testLocalPrelude(), testWatchPrelude(),
                    "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                byte[] compId48 = null;
                try {
                    byte[] init20 = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                            notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                            notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14}),
                            notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                    "21S651".getBytes(StandardCharsets.UTF_8))));
                    LegacyS3PipeSession.StepOutcome initOut = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                    init20, IkeV2Codec.PAYLOAD_NOTIFY),
                            material);
                    initOut.wipeResponse();

                    compId48 = extractCompanionIdentity48(pipe);
                    LegacyS3PipeSession.StepOutcome rejectInit = sendOrdinaryAuthAttempt(
                            random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                            compId48, true, new byte[]{0x10, 0x0A, 0x0B, 0x0C}, true, null, null);
                    try {
                        assertTrue(rejectInit.summary,
                                rejectInit.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                    } finally {
                        rejectInit.wipeResponse();
                    }

                    List<List<OrdinaryIkeAuthWireCodec.TypedBody>> badBatches = List.of(
                            List.of(
                                    notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                            "18U80".getBytes(StandardCharsets.UTF_8)),
                                    notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D}),
                                    notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64)),
                            List.of(
                                    notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                            "18U80".getBytes(StandardCharsets.UTF_8)),
                                    notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x00})),
                            List.of(
                                    notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                            "18U80".getBytes(StandardCharsets.UTF_8)),
                                    notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D}),
                                    notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14})),
                            List.of(
                                    notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                            "18U80".getBytes(StandardCharsets.UTF_8)),
                                    notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x00}),
                                    notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14})));
                    int msgId = 3;
                    for (List<OrdinaryIkeAuthWireCodec.TypedBody> batch : badBatches) {
                        byte[] sdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                                msgId++, OrdinaryIkeAuthWireCodec.encodePayloadChain(batch), IkeV2Codec.PAYLOAD_NOTIFY);
                        IllegalArgumentException err = assertThrows(
                                IllegalArgumentException.class, () -> pipe.acceptInboundSdu(sdu, material));
                        assertTrue(err.getMessage(),
                                err.getMessage().contains("Cannot downgrade established Terminus version from 20 to "));
                    }

                    // Metadata remained "21S651" and 73 B stays rejected.
                    PairingSessionRecord base = createLegacyS3BaseRecord();
                    PairingSessionRecord promoted = null;
                    try {
                        promoted = pipe.promotePairingRecord(base);
                        assertEquals("21S651", promoted.peerBuildVersion());
                    } finally {
                        if (promoted != null) promoted.destroy();
                        base.destroy();
                    }

                    byte[] nameOnly = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                            notifyTyped(ApplePairingNotifyPayloads.DEVICE_NAME,
                                    "Renamed Watch".getBytes(StandardCharsets.UTF_8))));
                    LegacyS3PipeSession.StepOutcome nameOut = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                                    msgId, nameOnly, IkeV2Codec.PAYLOAD_NOTIFY),
                            material);
                    nameOut.wipeResponse();

                    LegacyS3PipeSession.StepOutcome stillStrict = sendOrdinaryAuthAttempt(
                            random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                            compId48, true, new byte[]{0x10, 0x0D, 0x0E, 0x0F}, true, null, null);
                    try {
                        assertTrue(stillStrict.summary,
                                stillStrict.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                    } finally {
                        stillStrict.wipeResponse();
                    }
                } finally {
                    if (compId48 != null) Arrays.fill(compId48, (byte) 0);
                    pairKeys.destroy();
                }
            }

            // 5. Fresh pipe in-batch [20, 13] and [20, 0] rejected with pairingKeysReady() == false.
            for (byte[] secondVer : new byte[][]{{0x00, 0x0D}, {0x00, 0x00}}) {
                try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                        random, testLocalPrelude(), testWatchPrelude(),
                        "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                    IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                    try {
                        byte[] batch = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                                notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14}),
                                notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, secondVer)));
                        byte[] sdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                batch, IkeV2Codec.PAYLOAD_NOTIFY);
                        IllegalArgumentException err = assertThrows(
                                IllegalArgumentException.class, () -> pipe.acceptInboundSdu(sdu, material));
                        assertEquals("Cannot downgrade Terminus version within pairing notifies", err.getMessage());
                        assertFalse(pipe.pairingKeysReady());
                    } finally {
                        pairKeys.destroy();
                    }
                }
            }

            // 6. Post-identity strict downgrade: batch 1 with 0xC4AF (without 0xBDDA, or with 0xBDDA=0)
            //    rejects batch 2 0xBDDA=13, 0, [13,20], and [0,20] without partial commit and stays strict 76 B.
            for (boolean includeZeroVer : new boolean[]{false, true}) {
                try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                        random, testLocalPrelude(), testWatchPrelude(),
                        "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                    IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                    byte[] compId48 = null;
                    try {
                        List<OrdinaryIkeAuthWireCodec.TypedBody> batch1 = new ArrayList<>(List.of(
                                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                                notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                        "21S651".getBytes(StandardCharsets.UTF_8))));
                        if (includeZeroVer) {
                            batch1.add(notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION,
                                    new byte[]{0x00, 0x00}));
                        }
                        LegacyS3PipeSession.StepOutcome out1 = pipe.acceptInboundSdu(
                                encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                        OrdinaryIkeAuthWireCodec.encodePayloadChain(batch1), IkeV2Codec.PAYLOAD_NOTIFY),
                                material);
                        try {
                            assertTrue(out1.summary,
                                    out1.summary.contains(includeZeroVer ? "ver=0" : "ver=-1"));
                        } finally {
                            out1.wipeResponse();
                        }

                        compId48 = extractCompanionIdentity48(pipe);
                        LegacyS3PipeSession.StepOutcome preReject = sendOrdinaryAuthAttempt(
                                random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                                compId48, true, new byte[]{0x20, 0x00, 0x01, 0x02}, true, null, null);
                        try {
                            assertTrue(preReject.summary,
                                    preReject.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                        } finally {
                            preReject.wipeResponse();
                        }

                        List<List<OrdinaryIkeAuthWireCodec.TypedBody>> batch2Cases = List.of(
                                List.of(
                                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                                "18U80".getBytes(StandardCharsets.UTF_8)),
                                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D})),
                                List.of(
                                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                                "18U80".getBytes(StandardCharsets.UTF_8)),
                                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x00})),
                                List.of(
                                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                                "18U80".getBytes(StandardCharsets.UTF_8)),
                                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x0D}),
                                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14})),
                                List.of(
                                        notifyTyped(ApplePairingNotifyPayloads.BUILD_VERSION,
                                                "18U80".getBytes(StandardCharsets.UTF_8)),
                                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x00}),
                                        notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, new byte[]{0x00, 0x14})));
                        int msgId2 = 3;
                        for (List<OrdinaryIkeAuthWireCodec.TypedBody> batch2 : batch2Cases) {
                            byte[] sdu2 = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL,
                                    msgId2++, OrdinaryIkeAuthWireCodec.encodePayloadChain(batch2),
                                    IkeV2Codec.PAYLOAD_NOTIFY);
                            IllegalArgumentException downErr = assertThrows(
                                    IllegalArgumentException.class, () -> pipe.acceptInboundSdu(sdu2, material));
                            assertTrue(downErr.getMessage(),
                                    downErr.getMessage().contains("Cannot downgrade Terminus version to "));
                            assertTrue(downErr.getMessage(),
                                    downErr.getMessage().contains("after peer identity (0xC4AF) was established"));
                        }

                        PairingSessionRecord base = createLegacyS3BaseRecord();
                        PairingSessionRecord promoted = null;
                        try {
                            promoted = pipe.promotePairingRecord(base);
                            assertEquals("21S651", promoted.peerBuildVersion());
                        } finally {
                            if (promoted != null) promoted.destroy();
                            base.destroy();
                        }

                        LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                                random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                                compId48, true, new byte[]{0x20, 0x01, 0x02, 0x03}, true, null, null);
                        try {
                            assertTrue(authOut.summary,
                                    authOut.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                        } finally {
                            authOut.wipeResponse();
                        }
                    } finally {
                        if (compId48 != null) Arrays.fill(compId48, (byte) 0);
                        pairKeys.destroy();
                    }
                }
            }

            // 7. Malformed 0xBDDA lengths (0, 1, and 4 bytes) log in unknownNotifies without leaking bytes
            //    and keep 0xC4AF session strictly at 76 B, including overflow capping (+1 more).
            for (byte[] badVer : new byte[][]{{}, {0x0D}, {0x00, 0x01, 0x00, 0x14}}) {
                try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                        random, testLocalPrelude(), testWatchPrelude(),
                        "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                    IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                    byte[] compId48 = null;
                    try {
                        byte[] info = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48),
                                notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64),
                                notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, badVer)));
                        LegacyS3PipeSession.StepOutcome out = pipe.acceptInboundSdu(
                                encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                        info, IkeV2Codec.PAYLOAD_NOTIFY),
                                material);
                        try {
                            assertTrue(out.summary, out.summary.contains("ver=-1"));
                            assertTrue(out.summary, out.summary.contains("0xBDDA(" + badVer.length + ")"));
                            assertFalse(out.summary, out.summary.toLowerCase(Locale.ROOT).contains("00010014"));
                        } finally {
                            out.wipeResponse();
                        }
                        compId48 = extractCompanionIdentity48(pipe);
                        LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                                random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                                compId48, true, new byte[]{0x30, 0x01, 0x02, 0x03}, true, null, null);
                        try {
                            assertTrue(authOut.summary,
                                    authOut.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                        } finally {
                            authOut.wipeResponse();
                        }
                    } finally {
                        if (compId48 != null) Arrays.fill(compId48, (byte) 0);
                        pairKeys.destroy();
                    }
                }
            }

            try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                    random, testLocalPrelude(), testWatchPrelude(),
                    "iPhone", "23G71", java.util.UUID.randomUUID().toString())) {
                IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
                byte[] compId48 = null;
                try {
                    List<OrdinaryIkeAuthWireCodec.TypedBody> overflowBatch = new ArrayList<>();
                    overflowBatch.add(notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_IDENTITY, watchId48));
                    overflowBatch.add(notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, classD64));
                    byte[] badFour = new byte[]{0x00, 0x01, 0x00, 0x14};
                    for (int i = 0; i < 17; i++) {
                        overflowBatch.add(notifyTyped(ApplePairingNotifyPayloads.TERMINUS_VERSION, badFour));
                    }
                    LegacyS3PipeSession.StepOutcome out = pipe.acceptInboundSdu(
                            encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 2,
                                    OrdinaryIkeAuthWireCodec.encodePayloadChain(overflowBatch),
                                    IkeV2Codec.PAYLOAD_NOTIFY),
                            material);
                    try {
                        assertTrue(out.summary, out.summary.contains("ver=-1"));
                        assertTrue(out.summary, out.summary.contains("0xBDDA(4)"));
                        assertTrue(out.summary, out.summary.contains("(+1 more)"));
                        assertFalse(out.summary, out.summary.toLowerCase(Locale.ROOT).contains("00010014"));
                    } finally {
                        out.wipeResponse();
                    }
                    compId48 = extractCompanionIdentity48(pipe);
                    LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                            random, pipe, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                            compId48, true, new byte[]{0x30, 0x04, 0x05, 0x06}, true, null, null);
                    try {
                        assertTrue(authOut.summary,
                                authOut.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                    } finally {
                        authOut.wipeResponse();
                    }
                } finally {
                    if (compId48 != null) Arrays.fill(compId48, (byte) 0);
                    pairKeys.destroy();
                }
            }
        } finally {
            Arrays.fill(watchId48, (byte) 0);
            Arrays.fill(classD64, (byte) 0);
            Arrays.fill(classC64, (byte) 0);
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3ReconnectAndFailClosedStrategy4NonStandardAuth() throws Exception {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] watchId48 = watchMat.identityPayload();
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] localPrelude = testLocalPrelude();
        byte[] watchPrelude = testWatchPrelude();

        try (LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            // 1. Reconnect WITHOUT identity (ver=13) accepts 73 B non-standard AUTH and replies 73 B.
            AppleNetworkRelayPairingMaterial localNoId = AppleNetworkRelayPairingMaterial.generate(random);
            byte[] compNoIdPub64 = localNoId.classDPublicKeysLegacyPayload();
            byte[] compNoIdPub = Arrays.copyOfRange(compNoIdPub64, 0, 32);
            OrdinaryIkeAuth.PeerMaterial peerNoId = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                    null, classD64, classC64);
            AppleNetworkRelayInnerAddresses addrsNoId = AppleNetworkRelayInnerAddresses.generate(random);
            OrdinaryIkeAuth.ResponderProfile profileNoId = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addrsNoId, localPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString(),
                    13, true, true);
            byte[][] respHolder1 = new byte[1][];
            IkeV2SessionCrypto.IkeSaKeys[] keysHolder1 = new IkeV2SessionCrypto.IkeSaKeys[1];
            byte[] respAuth1 = null;
            try (LegacyS3PipeSession reconnectNoId = LegacyS3PipeSession.forReconnect(
                    random, localPrelude, watchPrelude, localNoId, peerNoId, addrsNoId, profileNoId)) {
                LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                        random, reconnectNoId, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                        null, true, new byte[]{0x41, 0x42, 0x43, 0x44}, true, respHolder1, keysHolder1);
                try {
                    assertTrue(authOut.summary, authOut.classDEstablished);
                    assertTrue(authOut.summary, authOut.summary.contains("auth=nonstd"));
                    respAuth1 = extractAuthBodyFromEncryptedResponse(
                            unwrapRelayIke(authOut.relayResponseFrame), keysHolder1[0]);
                    verifyResponderAuthBody(compNoIdPub, respHolder1[0], keysHolder1[0].initiatorNonce,
                            keysHolder1[0].skPr, OrdinaryIkeAuth.DataClass.CLASS_D, respAuth1, true);
                } finally {
                    authOut.wipeResponse();
                }
            } finally {
                if (respAuth1 != null) Arrays.fill(respAuth1, (byte) 0);
                if (respHolder1[0] != null) Arrays.fill(respHolder1[0], (byte) 0);
                if (keysHolder1[0] != null) keysHolder1[0].destroy();
                Arrays.fill(compNoIdPub64, (byte) 0);
                Arrays.fill(compNoIdPub, (byte) 0);
            }

            // 2. Reconnect WITH identity rejects 73 B non-standard AUTH (distinct owned instances per pipe).
            AppleNetworkRelayPairingMaterial localWithId = AppleNetworkRelayPairingMaterial.generate(random);
            byte[] localId48 = localWithId.identityPayload();
            OrdinaryIkeAuth.PeerMaterial peerWithId = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                    watchId48, classD64, classC64);
            AppleNetworkRelayInnerAddresses addrsWithId = AppleNetworkRelayInnerAddresses.generate(random);
            OrdinaryIkeAuth.ResponderProfile profileWithId = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addrsWithId, localPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString(),
                    13, true, true);
            try (LegacyS3PipeSession reconnectWithId = LegacyS3PipeSession.forReconnect(
                    random, localPrelude, watchPrelude, localWithId, peerWithId, addrsWithId, profileWithId)) {
                LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                        random, reconnectWithId, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_D,
                        localId48, true, new byte[]{0x45, 0x46, 0x47, 0x48}, true, null, null);
                try {
                    assertNull(authOut.relayResponseFrame);
                    assertTrue(authOut.summary,
                            authOut.summary.contains("Ed25519 AUTH body must be exactly 76 bytes"));
                    assertFalse(reconnectWithId.classDEstablished());
                } finally {
                    authOut.wipeResponse();
                }
            } finally {
                Arrays.fill(localId48, (byte) 0);
            }

            // 3. 10-arg authenticateDecryptedLegacyS3Request defaults fail-closed (rejects 73 B even when !hasIdentity()).
            AppleNetworkRelayPairingMaterial localS4 = AppleNetworkRelayPairingMaterial.generate(random);
            byte[] localS4Id48 = localS4.identityPayload();
            OrdinaryIkeAuth.PeerMaterial peerNoId2 = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                    null, classD64, classC64);
            OrdinaryIkeAuth.PeerMaterial peerWithId2 = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                    watchId48, classD64, classC64);
            AppleNetworkRelayInnerAddresses addrsS4 = AppleNetworkRelayInnerAddresses.generate(random);
            OrdinaryIkeAuth.ResponderProfile profileS4 = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addrsS4, localPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString(),
                    13, false, false);
            IkeV2Codec.InitiatorState saInit = IkeV2Codec.createControlSaInit(random);
            try (LegacyTerminusIkeCodec.ResponderSession resp =
                         LegacyTerminusIkeCodec.respondToSaInit(random, saInit.uikeFrame)) {
                byte[] respIke = null;
                IkeV2SessionCrypto.IkeSaKeys keys = null;
                byte[] legacyNonStdInner = null;
                byte[] s4HpkeIdi = null;
                byte[] s4NonStdSigned = null;
                byte[] s4NonStdSig = null;
                byte[] s4NonStdAuthBody = null;
                byte[] s4NonStdInner = null;
                byte[] s4NonStdReqPkt = null;
                byte[] respSigned = null;
                byte[] respSig = null;
                byte[] respNonStdAuth = null;
                byte[] respPlain = null;
                byte[] respNonStdPkt = null;
                OrdinaryIkeAuth.InitiatorRequest dummyReq = null;
                try {
                    respIke = unwrapRelayIke(resp.relayResponseFrame());
                    IkeV2SessionCrypto.ControlSaInitResponse parsedResp =
                            parseSaInitResponseForTest(respIke, saInit.initiatorSpi);
                    keys = IkeV2ProtectedPacketCrypto.deriveInitialKeys(saInit, parsedResp);
                    byte[] classDId = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);
                    byte[] sa31 = buildLegacyChildSa(new byte[]{0x11, 0x22, 0x33, 0x44},
                            transform(1, 31, null), transform(5, 0, null));
                    legacyNonStdInner = buildCustomOrdinaryInner(
                            saInit.ikePacket, parsedResp.responderNonce, keys.skPi, watchMat,
                            OrdinaryIkeAuth.DataClass.CLASS_D, classDId, classDId, sa31, true);
                    byte[] initIntAuth = new byte[64];
                    byte[] respIntAuth = new byte[64];
                    random.nextBytes(initIntAuth);
                    random.nextBytes(respIntAuth);
                    byte[] s4InitPub = new byte[56];
                    byte[] s4RespPub = new byte[56];
                    Arrays.fill(s4InitPub, (byte) 0x41);
                    Arrays.fill(s4RespPub, (byte) 0x71);
                    byte[] s4SaInit = OrdinaryIkeSaInit.buildRequest(keys.initiatorSpi, keys.initiatorNonce, s4InitPub);
                    byte[] s4SaResp = OrdinaryIkeSaInit.buildResponse(
                            keys.initiatorSpi, keys.responderSpi, keys.responderNonce, s4RespPub);
                    s4HpkeIdi = buildHpkeIdiForTest(random, localS4Id48, OrdinaryIkeAuth.DataClass.CLASS_D, keys);
                    s4NonStdSigned = AppleIkeEd25519Auth.buildSignedOctets(
                            s4SaInit, keys.responderNonce, keys.skPi, s4HpkeIdi, initIntAuth, respIntAuth, 2L);
                    s4NonStdSig = watchMat.signClassD(s4NonStdSigned);
                    s4NonStdAuthBody = AppleIkeEd25519Auth.buildAuthBody(s4NonStdSig, true);
                    s4NonStdInner = OrdinaryIkeAuthWireCodec.buildInitiatorPlaintext(
                            s4HpkeIdi, s4NonStdAuthBody, new byte[]{0x11, 0x22, 0x33, 0x44},
                            OrdinaryIkeAuth.DataClass.CLASS_D);
                    s4NonStdReqPkt = IkeV2SessionCrypto.encryptProtectedPayload(
                            random, keys.initiatorSpi, keys.responderSpi, keys.skEi, false,
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 2, s4NonStdInner,
                            OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, 1280).get(0);
                    byte[] respIdr = OrdinaryIkeAuthWireCodec.serviceIdentifierBody(OrdinaryIkeAuth.DataClass.CLASS_D);
                    respSigned = AppleIkeEd25519Auth.buildSignedOctets(
                            s4SaResp, keys.initiatorNonce, keys.skPr, respIdr, initIntAuth, respIntAuth, 2L);
                    respSig = watchMat.signClassD(respSigned);
                    respNonStdAuth = AppleIkeEd25519Auth.buildAuthBody(respSig, true);
                    respPlain = OrdinaryIkeAuthWireCodec.buildResponderPlaintext(
                            respIdr, respNonStdAuth, new byte[]{0x55, 0x66, 0x77, (byte) 0x88},
                            profileS4, OrdinaryIkeAuth.DataClass.CLASS_D);
                    respNonStdPkt = IkeV2SessionCrypto.encryptProtectedPayload(
                            random, keys.initiatorSpi, keys.responderSpi, keys.skEr, true,
                            IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 2, respPlain,
                            IkeV2Codec.PAYLOAD_NOTIFY, 1280).get(0);
                    dummyReq = new OrdinaryIkeAuth.InitiatorRequest(
                            new byte[OrdinaryIkeAuth.REQUEST_PACKET_LENGTH],
                            new byte[OrdinaryIkeAuth.REQUEST_INNER_LENGTH],
                            new byte[]{1, 2, 3, 4});

                    final byte[] respIkeFinal = respIke;
                    final IkeV2SessionCrypto.IkeSaKeys keysFinal = keys;
                    final byte[] legacyNonStdInnerFinal = legacyNonStdInner;
                    final byte[] s4NonStdReqPktFinal = s4NonStdReqPkt;
                    final byte[] respNonStdPktFinal = respNonStdPkt;
                    final OrdinaryIkeAuth.InitiatorRequest dummyReqFinal = dummyReq;

                    IllegalArgumentException tenArgErr = assertThrows(
                            IllegalArgumentException.class,
                            () -> OrdinaryIkeAuth.authenticateDecryptedLegacyS3Request(
                                    OrdinaryIkeAuth.DataClass.CLASS_D, random, localS4, peerNoId2, profileS4,
                                    saInit.ikePacket, respIkeFinal, keysFinal,
                                    OrdinaryIkeAuth.PAYLOAD_ID_INITIATOR, legacyNonStdInnerFinal));
                    assertEquals("Ed25519 AUTH body must be exactly 76 bytes", tenArgErr.getMessage());

                    IllegalArgumentException s4AuthAndRespErr = assertThrows(
                            IllegalArgumentException.class,
                            () -> OrdinaryIkeAuth.authenticateAndRespond(
                                    OrdinaryIkeAuth.DataClass.CLASS_D, random, localS4, peerWithId2, profileS4,
                                    s4SaInit, s4SaResp, keysFinal, initIntAuth, respIntAuth, s4NonStdReqPktFinal));
                    assertEquals("Ordinary IKE_AUTH request length is invalid", s4AuthAndRespErr.getMessage());

                    var parseMethod = OrdinaryIkeAuth.class.getDeclaredMethod(
                            "parseAndAuthenticateRequest",
                            OrdinaryIkeAuth.DataClass.class,
                            AppleNetworkRelayPairingMaterial.class,
                            OrdinaryIkeAuth.PeerMaterial.class,
                            byte[].class,
                            IkeV2SessionCrypto.IkeSaKeys.class,
                            byte[].class,
                            byte[].class,
                            byte[].class);
                    parseMethod.setAccessible(true);
                    var parseInv = assertThrows(
                            java.lang.reflect.InvocationTargetException.class,
                            () -> parseMethod.invoke(null, OrdinaryIkeAuth.DataClass.CLASS_D, localS4, peerWithId2,
                                    s4SaInit, keysFinal, initIntAuth, respIntAuth, s4NonStdReqPktFinal));
                    assertTrue(parseInv.getCause() instanceof IllegalArgumentException);
                    assertEquals("Ordinary IKE_AUTH request length is invalid",
                            parseInv.getCause().getMessage());

                    IllegalArgumentException s4RespErr = assertThrows(
                            IllegalArgumentException.class,
                            () -> OrdinaryIkeAuth.authenticateResponder(
                                    OrdinaryIkeAuth.DataClass.CLASS_D, localS4, peerWithId2, localPrelude,
                                    s4SaInit, s4SaResp, keysFinal, initIntAuth, respIntAuth,
                                    dummyReqFinal, respNonStdPktFinal));
                    assertEquals("Ed25519 AUTH body must be exactly 76 bytes", s4RespErr.getMessage());
                } finally {
                    if (dummyReq != null) dummyReq.destroy();
                    if (legacyNonStdInner != null) Arrays.fill(legacyNonStdInner, (byte) 0);
                    if (s4HpkeIdi != null) Arrays.fill(s4HpkeIdi, (byte) 0);
                    if (s4NonStdSigned != null) Arrays.fill(s4NonStdSigned, (byte) 0);
                    if (s4NonStdSig != null) Arrays.fill(s4NonStdSig, (byte) 0);
                    if (s4NonStdAuthBody != null) Arrays.fill(s4NonStdAuthBody, (byte) 0);
                    if (s4NonStdInner != null) Arrays.fill(s4NonStdInner, (byte) 0);
                    if (s4NonStdReqPkt != null) Arrays.fill(s4NonStdReqPkt, (byte) 0);
                    if (respSigned != null) Arrays.fill(respSigned, (byte) 0);
                    if (respSig != null) Arrays.fill(respSig, (byte) 0);
                    if (respNonStdAuth != null) Arrays.fill(respNonStdAuth, (byte) 0);
                    if (respPlain != null) Arrays.fill(respPlain, (byte) 0);
                    if (respNonStdPkt != null) Arrays.fill(respNonStdPkt, (byte) 0);
                    if (respIke != null) Arrays.fill(respIke, (byte) 0);
                    if (keys != null) keys.destroy();
                }
            } finally {
                Arrays.fill(saInit.x448PrivateKey, (byte) 0);
                Arrays.fill(saInit.nonce, (byte) 0);
                Arrays.fill(localS4Id48, (byte) 0);
                profileS4.destroy();
                addrsS4.destroy();
                peerNoId2.destroy();
                peerWithId2.destroy();
                localS4.destroy();
            }
        } finally {
            Arrays.fill(watchId48, (byte) 0);
            Arrays.fill(classD64, (byte) 0);
            Arrays.fill(classC64, (byte) 0);
            watchMat.destroy();
        }
    }

    @Test
    public void legacyS3ReconnectFromPreClassASnapshotIgnoresOptionalClassA() throws Exception {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchMat = AppleNetworkRelayPairingMaterial.generateWithClassA(random);
        byte[] watchId48 = watchMat.identityPayload();
        byte[] classD64 = watchMat.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchMat.classCPublicKeysLegacyPayload();
        byte[] localPrelude = testLocalPrelude();
        byte[] watchPrelude = testWatchPrelude();

        try (LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            // Snapshot persisted before Class-A existed (336 bytes) has no Class-A keys.
            AppleNetworkRelayPairingMaterial localOld =
                    AppleNetworkRelayPairingMaterial.generate(random);
            try {
                assertFalse(localOld.hasClassA());
                OrdinaryIkeAuth.PeerMaterial peer = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(
                        watchId48, classD64, classC64);
                AppleNetworkRelayInnerAddresses addrs = AppleNetworkRelayInnerAddresses.generate(random);
                OrdinaryIkeAuth.ResponderProfile profile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                        addrs, localPrelude, "iPhone", "23G71", java.util.UUID.randomUUID().toString(),
                        13, true, true);
                try (LegacyS3PipeSession reconnect = LegacyS3PipeSession.forReconnect(
                        random, localPrelude, watchPrelude, localOld, peer, addrs, profile)) {
                    LegacyS3PipeSession.StepOutcome authOut = sendOrdinaryAuthAttempt(
                            random, reconnect, material, watchMat, OrdinaryIkeAuth.DataClass.CLASS_A,
                            null, true, new byte[]{0x51, 0x52, 0x53, 0x54}, true, null, null);
                    try {
                        assertNull(authOut.relayResponseFrame);
                        assertTrue(authOut.summary,
                                authOut.summary.contains("ignoring optional ClassA session"));
                        assertFalse(reconnect.classDEstablished());
                    } finally {
                        authOut.wipeResponse();
                    }
                } finally {
                    addrs.destroy();
                    peer.destroy();
                    profile.destroy();
                }
            } finally {
                localOld.destroy();
            }
        } finally {
            Arrays.fill(watchId48, (byte) 0);
            Arrays.fill(classD64, (byte) 0);
            Arrays.fill(classC64, (byte) 0);
            watchMat.destroy();
        }
    }

    private static byte[] transform(int type, int id, byte[] attrs) {
        int attrLen = attrs == null ? 0 : attrs.length;
        int len = 8 + attrLen;
        byte[] out = new byte[len];
        out[2] = (byte) ((len >>> 8) & 0xff);
        out[3] = (byte) (len & 0xff);
        out[4] = (byte) type;
        out[6] = (byte) ((id >>> 8) & 0xff);
        out[7] = (byte) (id & 0xff);
        if (attrs != null) {
            System.arraycopy(attrs, 0, out, 8, attrLen);
        }
        return out;
    }

    private static byte[] buildLegacyChildSa(byte[] spi, byte[]... transforms) {
        int transformsLen = 0;
        for (byte[] t : transforms) {
            transformsLen += t.length;
        }
        int proposalLen = 8 + spi.length + transformsLen;
        ByteArrayOutputStream out = new ByteArrayOutputStream(proposalLen);
        out.write(0);
        out.write(0);
        out.write((proposalLen >>> 8) & 0xff);
        out.write(proposalLen & 0xff);
        out.write(1);
        out.write(3);
        out.write(spi.length);
        out.write(transforms.length);
        out.writeBytes(spi);
        for (int i = 0; i < transforms.length; i++) {
            byte[] copy = transforms[i].clone();
            copy[0] = (byte) (i < transforms.length - 1 ? 3 : 0);
            out.writeBytes(copy);
        }
        return out.toByteArray();
    }

    private static byte[] extractSaBodyFromEncryptedResponse(byte[] respIke, IkeV2SessionCrypto.IkeSaKeys keys) {
        IkeV2SessionCrypto.DecryptedIntermediatePart dec = IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                respIke, keys.initiatorSpi, keys.responderSpi, keys.skEr, true,
                IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1);
        for (OrdinaryIkeAuthWireCodec.Payload p : OrdinaryIkeAuthWireCodec.parsePayloadChain(
                dec.firstInnerPayload, dec.plaintext)) {
            if (p.type == IkeV2Codec.PAYLOAD_SA) {
                return p.body.clone();
            }
        }
        throw new AssertionError("Missing SA payload in encrypted IKE_AUTH response");
    }

    private static byte[] extractServiceIdentifierBodyFromIkeAuthResponse(byte[] respIke, IkeV2SessionCrypto.IkeSaKeys keys) {
        IkeV2SessionCrypto.DecryptedIntermediatePart dec = IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                respIke, keys.initiatorSpi, keys.responderSpi, keys.skEr, true,
                IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1);
        for (OrdinaryIkeAuthWireCodec.Payload p : OrdinaryIkeAuthWireCodec.parsePayloadChain(
                dec.firstInnerPayload, dec.plaintext)) {
            if (p.type == OrdinaryIkeAuth.PAYLOAD_ID_RESPONDER) {
                return p.body.clone();
            }
        }
        throw new AssertionError("Missing IDr payload in encrypted IKE_AUTH response");
    }

    @Test
    public void aeadTransformPreservesRoundTripAndFailureExceptionContract() throws Exception {
        SecureRandom random = new SecureRandom();
        IkeV2Codec.InitiatorState initiator = IkeV2Codec.createControlSaInit(random);
        try (LegacyTerminusIkeCodec.ResponderSession responder =
                     LegacyTerminusIkeCodec.respondToSaInit(random, initiator.uikeFrame)) {
            byte[] respRelay = responder.relayResponseFrame();
            int respIkeLen = ((respRelay[1] & 0xff) << 8) | (respRelay[2] & 0xff);
            byte[] respIke = Arrays.copyOfRange(respRelay, 3, 3 + respIkeLen);
            IkeV2SessionCrypto.ControlSaInitResponse parsedResp =
                    parseSaInitResponseForTest(respIke, initiator.initiatorSpi);
            IkeV2SessionCrypto.IkeSaKeys keys =
                    IkeV2ProtectedPacketCrypto.deriveInitialKeys(initiator, parsedResp);
            IkeV2SessionCrypto.DecryptedIntermediatePart decResp = null;
            try {
                // Encrypt path via responder (AEAD transform encrypt=true) and verify peer decrypt.
                byte[] notifyBody = new byte[]{0, 0, (byte) 0xC4, (byte) 0xEB, 1, 2, 3, 4};
                byte[] inner = payload(0, notifyBody);
                byte[] respEncRelay = responder.encryptProtectedResponderRelaySdu(
                        random, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 1, 41, inner);
                int encLen = ((respEncRelay[1] & 0xff) << 8) | (respEncRelay[2] & 0xff);
                byte[] encIke = Arrays.copyOfRange(respEncRelay, 3, 3 + encLen);
                decResp = IkeV2ProtectedPacketCrypto.decryptProtectedPacket(
                        encIke, initiator.initiatorSpi, parsedResp.responderSpi,
                        keys.skEr, true, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 1);
                assertEquals(41, decResp.firstInnerPayload);
                assertArrayEquals(inner, decResp.plaintext);

                // Decrypt path via responder (valid).
                List<byte[]> initPkts = IkeV2ProtectedPacketCrypto.encryptProtectedPayload(
                        random, initiator.initiatorSpi, parsedResp.responderSpi,
                        keys.skEi, false, IkeV2SessionCrypto.EXCHANGE_IKE_AUTH, 1, inner, 41, 1280);
                assertEquals(1, initPkts.size());
                byte[] validRelay = NetworkRelayPacketCodec.encodeIke(initPkts.get(0));
                LegacyTerminusIkeCodec.DecryptedPacket dec = responder.decryptProtectedInitiatorPacket(validRelay);
                assertNotNull(dec);
                try {
                    assertEquals(41, dec.firstInnerPayload());
                    assertArrayEquals(inner, dec.plaintext());
                } finally {
                    dec.wipe();
                }

                // Decrypt path via responder (tampered AEAD tag) must still throw IllegalArgumentException.
                byte[] tamperedIke = initPkts.get(0).clone();
                tamperedIke[tamperedIke.length - 1] ^= 0x01;
                byte[] tamperedRelay = NetworkRelayPacketCodec.encodeIke(tamperedIke);
                IllegalArgumentException failure = assertThrows(
                        IllegalArgumentException.class,
                        () -> responder.decryptProtectedInitiatorPacket(tamperedRelay));
                assertTrue("Unexpected AEAD failure message: " + failure.getMessage(),
                        failure.getMessage().startsWith("IKE AEAD transform failed:"));
            } finally {
                if (decResp != null) {
                    Arrays.fill(decResp.plaintext, (byte) 0);
                }
                keys.destroy();
            }
        } finally {
            Arrays.fill(initiator.x448PrivateKey, (byte) 0);
            Arrays.fill(initiator.nonce, (byte) 0);
        }
    }

    @Test
    public void ordinaryIkeAuthRejectsClassAInitiatorRequest() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
        AppleNetworkRelayPairingMaterial peerMatSource = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] peerId48 = peerMatSource.identityPayload();
        byte[] peerD70 = peerMatSource.classDPublicKeysPayload();
        byte[] peerC70 = peerMatSource.classCPublicKeysPayload();
        OrdinaryIkeAuth.PeerMaterial peerMat =
                OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(peerId48, peerD70, peerC70);
        IkeV2SessionCrypto.IkeSaKeys keys = new IkeV2SessionCrypto.IkeSaKeys(
                new byte[64], new byte[36], new byte[36], new byte[64], new byte[64],
                new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, new byte[]{9, 10, 11, 12, 13, 14, 15, 16},
                new byte[32], new byte[32]);
        try {
            assertThrows(IllegalArgumentException.class, () ->
                    OrdinaryIkeAuth.createInitiatorRequest(
                            OrdinaryIkeAuth.DataClass.CLASS_A,
                            random,
                            localMat,
                            peerMat,
                            new byte[120],
                            keys,
                            new byte[64],
                            new byte[64]));
        } finally {
            keys.destroy();
            peerMat.destroy();
            Arrays.fill(peerId48, (byte) 0);
            Arrays.fill(peerD70, (byte) 0);
            Arrays.fill(peerC70, (byte) 0);
            peerMatSource.destroy();
            localMat.destroy();
        }
    }

    @Test
    public void linkDirectorEnableIsIdempotentAndFailedReplaceDoesNotBumpGeneration() throws Exception {
        SecureRandom random = new SecureRandom();
        byte[] localPrelude = testLocalPrelude();
        byte[] watchPrelude = testWatchPrelude();
        AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
        AppleNetworkRelayPairingMaterial peerSrc = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] peerD64 = peerSrc.classDPublicKeysLegacyPayload();
        byte[] peerC64 = peerSrc.classCPublicKeysLegacyPayload();
        OrdinaryIkeAuth.PeerMaterial peerMat =
                OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(null, peerD64, peerC64);
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        OrdinaryIkeAuth.ResponderProfile profile = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                addresses, localPrelude, "iPhone", "23G71",
                java.util.UUID.randomUUID().toString(), 13, true, true);
        IkeV2SessionCrypto.IkeSaKeys initialKeys = new IkeV2SessionCrypto.IkeSaKeys(
                new byte[64], new byte[36], new byte[36], new byte[64], new byte[64],
                new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, new byte[]{11, 12, 13, 14, 15, 16, 17, 18},
                new byte[32], new byte[32]);
        IkeV2SessionCrypto.IkeSaKeys replacementKeys = new IkeV2SessionCrypto.IkeSaKeys(
                new byte[64], new byte[36], new byte[36], new byte[64], new byte[64],
                new byte[]{21, 22, 23, 24, 25, 26, 27, 28}, new byte[]{31, 32, 33, 34, 35, 36, 37, 38},
                new byte[32], new byte[32]);
        List<String> logged = new ArrayList<>();
        boolean replacedOwned = false;
        try (OrdinaryClassDSession session = OrdinaryClassDSession.createPreEstablishedLegacyS3(
                OrdinaryIkeAuth.DataClass.CLASS_D,
                random,
                NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                localMat,
                peerMat,
                localPrelude,
                watchPrelude,
                profile,
                initialKeys,
                new byte[]{1, 2, 3, 4},
                new byte[]{5, 6, 7, 8},
                addresses,
                2)) {
            session.enableLinkDirectorAnnouncements(100L, logged::add);
            assertTrue(session.linkDirectorAnnouncementsArmed());
            // Re-enable before polling with fresh seed and null logger preserves running state & logger.
            session.enableLinkDirectorAnnouncements(999L, null);
            OrdinaryClassDSession.Outbound first = session.pollLinkDirectorAnnouncement(1_000L);
            assertNotNull(first);
            assertFalse(logged.isEmpty());
            int logCountBefore = logged.size();
            // Re-enable after polling with fresh seed and null logger stays idempotent.
            session.enableLinkDirectorAnnouncements(12345L, null);
            assertNull(session.pollLinkDirectorAnnouncement(2_000L));
            assertNotNull(session.pollLinkDirectorAnnouncement(12_000L));
            assertTrue(logged.size() > logCountBefore);

            // Failed replaceLegacyS3Sa (invalid Child SPI) must NOT increment legacySaReplacementGeneration.
            int genBefore = session.legacySaReplacementGeneration();
            assertThrows(IllegalArgumentException.class, () ->
                    session.replaceLegacyS3Sa(
                            replacementKeys,
                            new byte[]{1, 2}, // invalid length != 4
                            new byte[]{5, 6, 7, 8}));
            assertEquals(genBefore, session.legacySaReplacementGeneration());
        } finally {
            if (!replacedOwned) replacementKeys.destroy();
            Arrays.fill(peerD64, (byte) 0);
            Arrays.fill(peerC64, (byte) 0);
            peerSrc.destroy();
        }
    }

    @Test
    public void legacyS3PipeRollsBackFailedBatchWithoutCorruptingPriorClassA() throws Exception {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayPairingMaterial watchA1 = AppleNetworkRelayPairingMaterial.generateWithClassA(random);
        AppleNetworkRelayPairingMaterial watchA2 = AppleNetworkRelayPairingMaterial.generateWithClassA(random);
        byte[] classD64 = watchA1.classDPublicKeysLegacyPayload();
        byte[] classC64 = watchA1.classCPublicKeysLegacyPayload();
        byte[] classA1_64 = watchA1.classAPublicKeysLegacyPayload();
        byte[] classA2_64 = watchA2.classAPublicKeysLegacyPayload();
        byte[] invalidClassD64 = new byte[63]; // wrong length fails fromLegacyPairingPayloads
        try (LegacyS3PipeSession pipe = new LegacyS3PipeSession(
                random, testLocalPrelude(), testWatchPrelude(),
                "iPhone", "23G71", java.util.UUID.randomUUID().toString());
             LegacyTerminusPskAuth.Material material = new LegacyTerminusPskAuth.Material(null, null)) {
            IkeV2SessionCrypto.IkeSaKeys pairKeys = completePairingAuth(random, pipe, material);
            try {
                // Batch 1 establishes valid D/C/A1.
                sendWatchPairingNotifiesNoIdentity(random, pipe, pairKeys, material, classD64, classC64);
                sendWatchClassAKeys(random, pipe, pairKeys, material, classA1_64);
                assertTrue(pipe.pairingKeysReady());

                // Batch 2 carries invalid D alongside A2 -> fails inside fromLegacyPairingPayloads.
                byte[] badBatch = OrdinaryIkeAuthWireCodec.encodePayloadChain(List.of(
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_D_KEYS, invalidClassD64),
                        notifyTyped(LegacyWatchPairingCodec.LEGACY_NOTIFY_CLASS_A_KEYS, classA2_64)));
                byte[] badSdu = encryptIkeRelay(random, pairKeys, IkeV2SessionCrypto.EXCHANGE_INFORMATIONAL, 4,
                        badBatch, IkeV2Codec.PAYLOAD_NOTIFY);
                assertThrows(IllegalArgumentException.class, () -> pipe.acceptInboundSdu(badSdu, material));

                // Prior remoteClassA64 must still equal A1 (not A2) and peerMaterial must stay intact.
                var field = LegacyS3PipeSession.class.getDeclaredField("remoteClassA64");
                field.setAccessible(true);
                byte[] storedA = (byte[]) field.get(pipe);
                assertArrayEquals(classA1_64, storedA);
                assertTrue(pipe.pairingKeysReady());
            } finally {
                pairKeys.destroy();
            }
        } finally {
            Arrays.fill(classD64, (byte) 0);
            Arrays.fill(classC64, (byte) 0);
            Arrays.fill(classA1_64, (byte) 0);
            Arrays.fill(classA2_64, (byte) 0);
            watchA1.destroy();
            watchA2.destroy();
        }
    }
}
