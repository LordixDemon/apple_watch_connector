package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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
}
