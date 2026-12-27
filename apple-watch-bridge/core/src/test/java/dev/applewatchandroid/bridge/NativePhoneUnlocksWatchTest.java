package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class NativePhoneUnlocksWatchTest {
    private final SecureRandom random = new SecureRandom();

    /** Software Watch peer stand-in exercising the exact sharingd SDUnlockLockManager exchange. */
    private final class FakeWatch implements AutoCloseable {
        final NativeAutoUnlockLocalKey key = NativeAutoUnlockLocalKey.generate(random, NativePhoneUnlocksWatch.WATCH_KEY_CLASS);
        byte[] phoneRecord;
        byte[] escrow;
        byte[] pendingEscrow;
        NativeAutoUnlockStsSession sts;
        long session;
        boolean rotate;
        int keyExchanges;

        byte[] classAKeyRequest() {
            session = 777;
            byte[] rec = key.record();
            try {
                return new AppleKeychainWire().number(1, 1).number(2, session).data(3, rec).bytes();
            } finally {
                Arrays.fill(rec, (byte) 0);
            }
        }

        byte[] onClassAKeyResponse(byte[] payload) {
            var fields = AppleKeychainWire.fields(payload);
            try {
                assertEquals(session, AppleKeychainWire.number(fields, 2));
                assertFalse("errorCode must be absent", fields.containsKey(4));
                phoneRecord = AppleKeychainWire.data(fields, 3).clone();
                return new AppleKeychainWire().number(1, 1).number(2, session).bytes();
            } finally {
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
        }

        byte[] setupRequest() {
            session = 1234;
            byte[] rec = key.record();
            try {
                return new AppleKeychainWire().number(1, 1).number(2, session).data(3, rec).bytes();
            } finally {
                Arrays.fill(rec, (byte) 0);
            }
        }

        byte[] onSessionCreated(byte[] payload) {
            var fields = AppleKeychainWire.fields(payload);
            try {
                assertEquals(session, AppleKeychainWire.number(fields, 2));
                if (fields.containsKey(4)) {
                    phoneRecord = AppleKeychainWire.data(fields, 4).clone();
                }
                assertNotNull(phoneRecord);
                byte[] seed = key.seed();
                try {
                    sts = new NativeAutoUnlockStsSession(
                            NativeAutoUnlockStsSession.Role.RESPONDER, seed, phoneRecord, random);
                } finally {
                    Arrays.fill(seed, (byte) 0);
                }
                pendingEscrow = new byte[32];
                random.nextBytes(pendingEscrow);
                byte[] reply = sts.respond(AppleKeychainWire.data(fields, 3), pendingEscrow);
                try {
                    return new AppleKeychainWire().number(1, 1).number(2, session).data(3, reply).bytes();
                } finally {
                    Arrays.fill(reply, (byte) 0);
                }
            } finally {
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
        }

        void onCreateRecord(byte[] payload) {
            var fields = AppleKeychainWire.fields(payload);
            try {
                assertEquals(session, AppleKeychainWire.number(fields, 2));
                sts.verifyFinal(AppleKeychainWire.data(fields, 4));
                sts.close();
                sts = null;
                escrow = pendingEscrow.clone();
                Arrays.fill(pendingEscrow, (byte) 0);
                pendingEscrow = null;
            } finally {
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
        }

        byte[] onKeyExchangeRequest(byte[] payload) {
            keyExchanges++;
            var fields = AppleKeychainWire.fields(payload);
            try {
                session = AppleKeychainWire.number(fields, 2);
                assertEquals(1L, AppleKeychainWire.number(fields, 3));
                byte[] seed = key.seed();
                try {
                    sts = new NativeAutoUnlockStsSession(
                            NativeAutoUnlockStsSession.Role.RESPONDER, seed, phoneRecord, random);
                } finally {
                    Arrays.fill(seed, (byte) 0);
                }
                pendingEscrow = new byte[32];
                random.nextBytes(pendingEscrow);
                byte[] reply = sts.respond(AppleKeychainWire.data(fields, 4), pendingEscrow);
                try {
                    return new AppleKeychainWire().number(1, 1).number(2, session).data(3, reply).bytes();
                } finally {
                    Arrays.fill(reply, (byte) 0);
                }
            } finally {
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
        }

        byte[] onAuthToken(byte[] payload) {
            var fields = AppleKeychainWire.fields(payload);
            try {
                assertEquals(session, AppleKeychainWire.number(fields, 2));
                boolean ok;
                try {
                    byte[] token = sts.finishAuthentication(AppleKeychainWire.data(fields, 3), escrow);
                    Arrays.fill(token, (byte) 0);
                    ok = true;
                    if (rotate) {
                        Arrays.fill(escrow, (byte) 0);
                        escrow = pendingEscrow.clone();
                    }
                } catch (IllegalArgumentException wrongSecret) {
                    ok = false;
                } finally {
                    sts.close();
                    sts = null;
                }
                return new AppleKeychainWire().number(1, 1).number(2, session).number(3, ok ? 1 : 0).bytes();
            } finally {
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
        }

        @Override
        public void close() {
            if (sts != null) sts.close();
            key.close();
            for (byte[] b : new byte[][]{phoneRecord, escrow, pendingEscrow}) {
                if (b != null) Arrays.fill(b, (byte) 0);
            }
        }
    }

    @Test
    public void classASetupAndPrimaryUnlockSkipRedundantConfirmationWrite() throws Exception {
        try (FakeWatch watch = new FakeWatch();
             NativePhoneUnlocksWatch phone = new NativePhoneUnlocksWatch(null, random)) {
            assertFalse(phone.enabled());
            phone.armSetup(1_000L);
            assertTrue(phone.setupPending(1_000L));

            // 1009 -> 109 (long-term key exchange)
            var out109 = phone.receive(NativePhoneUnlocksWatch.CLASS_A_KEY_REQUEST, watch.classAKeyRequest(), 2_000L);
            assertNotNull(out109.pendingKeys());
            assertFalse(phone.enabled());
            assertEquals(1, out109.messages().size());
            assertEquals(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, out109.messages().get(0).type());
            phone.commitSavedKeys(out109.pendingKeys());

            // keyless 1002 -> 101 -> 1003 -> 102
            byte[] keylessSetup = watch.onClassAKeyResponse(out109.messages().get(0).payload());
            var out101 = phone.receive(NativePhoneUnlocksWatch.SETUP_REQUEST, keylessSetup, 3_000L);
            assertNull(out101.pendingKeys());
            assertEquals(NativePhoneUnlocksWatch.SETUP_SESSION_CREATED, out101.messages().get(0).type());

            byte[] escrowMsg = watch.onSessionCreated(out101.messages().get(0).payload());
            var out102 = phone.receive(NativePhoneUnlocksWatch.CREATE_ESCROW_SECRET, escrowMsg, 4_000L);
            assertNotNull(out102.pendingKeys());
            // Atomic persistence: engine is NOT enabled until caller commits saved keys!
            assertFalse(phone.enabled());
            phone.commitSavedKeys(out102.pendingKeys());
            assertTrue(phone.enabled());
            assertFalse(phone.setupPending(4_000L));
            watch.onCreateRecord(out102.messages().get(0).payload());

            // Unlock: 103 -> 1004 -> 104 (saves pending offered secret) -> 1005 (no redundant write!)
            var out103 = phone.startUnlock(10_000L);
            assertEquals(NativePhoneUnlocksWatch.KEY_EXCHANGE_REQUEST, out103.messages().get(0).type());
            byte[] msg1004 = watch.onKeyExchangeRequest(out103.messages().get(0).payload());

            var out104 = phone.receive(NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE, msg1004, 11_000L);
            assertNotNull("1004 must persist offered pending secret before sending 104", out104.pendingKeys());
            assertEquals(NativePhoneUnlocksWatch.AUTH_TOKEN, out104.messages().get(0).type());
            phone.commitSavedKeys(out104.pendingKeys());

            byte[] msg1005 = watch.onAuthToken(out104.messages().get(0).payload());
            var outConfirm = phone.receive(NativePhoneUnlocksWatch.SESSION_CONFIRMATION, msg1005, 12_000L);
            assertEquals("watch unlocked", outConfirm.log());
            assertNull("Primary escrow confirmation must NOT trigger redundant keystore write",
                    outConfirm.pendingKeys());
            assertUnlockCandidatesCleared(phone);
        }
    }

    @Test
    public void fallbackSecretSucceedsAndPromotesAtConfirmation() throws Exception {
        try (FakeWatch watch = new FakeWatch();
             NativePhoneUnlocksWatch phone = new NativePhoneUnlocksWatch(null, random)) {
            watch.rotate = true;
            phone.armSetup(1_000L);
            var out101 = phone.receive(NativePhoneUnlocksWatch.SETUP_REQUEST, watch.setupRequest(), 2_000L);
            var out102 = phone.receive(NativePhoneUnlocksWatch.CREATE_ESCROW_SECRET,
                    watch.onSessionCreated(out101.messages().get(0).payload()), 3_000L);
            phone.commitSavedKeys(out102.pendingKeys());
            watch.onCreateRecord(out102.messages().get(0).payload());

            // Unlock #1 rotates Watch to pendingEscrow, but confirmation 1005 is lost!
            var u1 = phone.startUnlock(10_000L);
            var u1Auth = phone.receive(NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE,
                    watch.onKeyExchangeRequest(u1.messages().get(0).payload()), 11_000L);
            phone.commitSavedKeys(u1Auth.pendingKeys());
            byte[] droppedConfirm = watch.onAuthToken(u1Auth.messages().get(0).payload());
            assertNotNull(droppedConfirm);

            // Unlock #2 after timeout: Try 1 fails (old primary), Try 2 succeeds (fallback pending) and promotes!
            var u2Try1 = phone.startUnlock(70_000L);
            var u2Auth1 = phone.receive(NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE,
                    watch.onKeyExchangeRequest(u2Try1.messages().get(0).payload()), 71_000L);
            phone.commitSavedKeys(u2Auth1.pendingKeys());
            byte[] refused = watch.onAuthToken(u2Auth1.messages().get(0).payload());
            var u2Retry = phone.receive(NativePhoneUnlocksWatch.SESSION_CONFIRMATION, refused, 72_000L);
            assertEquals(1, u2Retry.messages().size());
            assertEquals(NativePhoneUnlocksWatch.KEY_EXCHANGE_REQUEST, u2Retry.messages().get(0).type());

            var u2Auth2 = phone.receive(NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE,
                    watch.onKeyExchangeRequest(u2Retry.messages().get(0).payload()), 73_000L);
            phone.commitSavedKeys(u2Auth2.pendingKeys());
            byte[] accepted = watch.onAuthToken(u2Auth2.messages().get(0).payload());
            var u2Confirm = phone.receive(NativePhoneUnlocksWatch.SESSION_CONFIRMATION, accepted, 74_000L);
            assertEquals("watch unlocked", u2Confirm.log());
            assertNotNull("Fallback candidate success must promote & persist", u2Confirm.pendingKeys());
            phone.commitSavedKeys(u2Confirm.pendingKeys());
            assertUnlockCandidatesCleared(phone);
            assertEquals(3, watch.keyExchanges);
        }
    }

    @Test
    public void expiredConfirmationIsRejectedAndWipesUnlockCandidates() throws Exception {
        try (FakeWatch watch = new FakeWatch();
             NativePhoneUnlocksWatch phone = new NativePhoneUnlocksWatch(null, random)) {
            phone.armSetup(1_000L);
            var out101 = phone.receive(NativePhoneUnlocksWatch.SETUP_REQUEST, watch.setupRequest(), 2_000L);
            var out102 = phone.receive(NativePhoneUnlocksWatch.CREATE_ESCROW_SECRET,
                    watch.onSessionCreated(out101.messages().get(0).payload()), 3_000L);
            phone.commitSavedKeys(out102.pendingKeys());
            watch.onCreateRecord(out102.messages().get(0).payload());

            var out103 = phone.startUnlock(10_000L);
            var out104 = phone.receive(NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE,
                    watch.onKeyExchangeRequest(out103.messages().get(0).payload()), 11_000L);
            phone.commitSavedKeys(out104.pendingKeys());
            byte[] confirm = watch.onAuthToken(out104.messages().get(0).payload());

            long afterDeadline = 10_000L + NativePhoneUnlocksWatch.STEP_TIMEOUT_MS + 1L;
            var expired = phone.receive(NativePhoneUnlocksWatch.SESSION_CONFIRMATION, confirm, afterDeadline);
            assertFalse("Expired confirmation must not unlock", "watch unlocked".equals(expired.log()));
            assertTrue(expired.log().contains("expired"));
            assertNull(expired.pendingKeys());
            assertUnlockCandidatesCleared(phone);
        }
    }

    @Test
    public void discardPendingKeysPreservesActiveKeysAndAbortsUnsentUnlock() throws Exception {
        try (FakeWatch watch = new FakeWatch();
             NativePhoneUnlocksWatch phone = new NativePhoneUnlocksWatch(null, random)) {
            phone.armSetup(1_000L);
            var out101 = phone.receive(NativePhoneUnlocksWatch.SETUP_REQUEST, watch.setupRequest(), 2_000L);
            var out102 = phone.receive(NativePhoneUnlocksWatch.CREATE_ESCROW_SECRET,
                    watch.onSessionCreated(out101.messages().get(0).payload()), 3_000L);
            phone.commitSavedKeys(out102.pendingKeys());
            watch.onCreateRecord(out102.messages().get(0).payload());
            assertTrue(phone.enabled());

            // Simulate storage failure on disable(): active keys stay open & enabled!
            var disableOut = phone.disable();
            assertNotNull(disableOut.pendingKeys());
            phone.discardPendingKeys(disableOut.pendingKeys());
            assertTrue("Active keys must remain enabled after discarded disable", phone.enabled());

            // Simulate storage failure on 1004: unsent unlock aborts cleanly so next startUnlock works!
            var u1 = phone.startUnlock(10_000L);
            var u1Auth = phone.receive(NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE,
                    watch.onKeyExchangeRequest(u1.messages().get(0).payload()), 11_000L);
            assertNotNull(u1Auth.pendingKeys());
            phone.discardPendingKeys(u1Auth.pendingKeys());
            assertUnlockCandidatesCleared(phone);
            assertTrue(phone.enabled());

            // Immediate retry succeeds because discarded unlock cleared in-flight state!
            var u2 = phone.startUnlock(12_000L);
            assertEquals(1, u2.messages().size());
            assertEquals(NativePhoneUnlocksWatch.KEY_EXCHANGE_REQUEST, u2.messages().get(0).type());
        }
    }

    @Test
    public void forgedKeyExchangeReplyResetRelockAndDisableWipeCandidates() throws Exception {
        try (FakeWatch watch = new FakeWatch();
             NativePhoneUnlocksWatch phone = new NativePhoneUnlocksWatch(null, random)) {
            phone.armSetup(1_000L);
            var out101 = phone.receive(NativePhoneUnlocksWatch.SETUP_REQUEST, watch.setupRequest(), 2_000L);
            var out102 = phone.receive(NativePhoneUnlocksWatch.CREATE_ESCROW_SECRET,
                    watch.onSessionCreated(out101.messages().get(0).payload()), 3_000L);
            phone.commitSavedKeys(out102.pendingKeys());
            watch.onCreateRecord(out102.messages().get(0).payload());

            // Forged signature in 1004 reply wipes candidates.
            var u1 = phone.startUnlock(10_000L);
            byte[] reply = watch.onKeyExchangeRequest(out103Payload(u1));
            reply[reply.length - 40] ^= 1;
            var forged = phone.receive(NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE, reply, 11_000L);
            assertTrue(forged.log().contains("failed verification"));
            assertUnlockCandidatesCleared(phone);

            // Reset wipes candidates.
            var u2 = phone.startUnlock(20_000L);
            assertFalse(u2.messages().isEmpty());
            phone.receive(NativePhoneUnlocksWatch.RESET, new byte[]{8, 1}, 21_000L);
            assertUnlockCandidatesCleared(phone);

            // Relock wipes candidates and emits type 111.
            phone.startUnlock(30_000L);
            var relockOut = phone.relock();
            assertEquals(NativePhoneUnlocksWatch.RELOCK, relockOut.messages().get(0).type());
            assertUnlockCandidatesCleared(phone);

            // Watch disable clears escrow once committed.
            phone.startUnlock(40_000L);
            var watchOff = phone.receive(NativePhoneUnlocksWatch.DISABLE, new byte[]{8, 1}, 41_000L);
            assertUnlockCandidatesCleared(phone);
            assertNotNull(watchOff.pendingKeys());
            phone.commitSavedKeys(watchOff.pendingKeys());
            assertFalse(phone.enabled());
        }
    }

    @Test
    public void keysBinaryLayoutIsExact279BytesVersion1WithStrictZeroPadding() {
        byte[] escrow = new byte[32];
        byte[] previous = new byte[32];
        random.nextBytes(escrow);
        random.nextBytes(previous);
        try (var phoneKey = NativeAutoUnlockLocalKey.generate(random, NativePhoneUnlocksWatch.PHONE_KEY_CLASS);
             var watchKey = NativeAutoUnlockLocalKey.generate(random, NativePhoneUnlocksWatch.WATCH_KEY_CLASS)) {
            byte[] watchRecord = watchKey.record();
            try (var keys = new NativePhoneUnlocksWatch.Keys(
                    NativeAutoUnlockLocalKey.decode(phoneKey.encode()), watchRecord, escrow, previous, null)) {
                byte[] encoded = keys.encode();
                assertEquals(279, NativePhoneUnlocksWatch.Keys.SIZE);
                assertEquals(NativePhoneUnlocksWatch.Keys.SIZE, encoded.length);
                assertEquals(1, encoded[0]);
                // Pending slot absent: flag byte 0 and all 32 trailing bytes zero-filled.
                assertEquals(0, encoded[246]);
                for (int i = 247; i < 279; i++) {
                    assertEquals(0, encoded[i]);
                }
                try (var decoded = NativePhoneUnlocksWatch.Keys.decode(encoded)) {
                    assertTrue(decoded.enabled());
                    assertArrayEquals(encoded, decoded.encode());
                }
                // Wrong version rejected.
                byte[] badVersion = encoded.clone();
                badVersion[0] = 3;
                assertThrows(IllegalArgumentException.class, () -> NativePhoneUnlocksWatch.Keys.decode(badVersion));

                // Non-zero byte in absent slot rejected.
                byte[] dirtyAbsent = encoded.clone();
                dirtyAbsent[250] = 0x55;
                assertThrows(IllegalArgumentException.class, () -> NativePhoneUnlocksWatch.Keys.decode(dirtyAbsent));

                // Keys.with rejects bad secret length without leaking.
                assertThrows(IllegalArgumentException.class, () -> keys.with(new byte[31], null, null));
            } finally {
                Arrays.fill(watchRecord, (byte) 0);
            }
        }
    }

    @Test
    public void commandValidationRoutes109UpTo4096BAndRejectsCleartextOrOversized() {
        byte[] sealedLarge = AppleBinaryPropertyList.encode(Map.of(
                "ekd", new byte[256],
                "sed", new byte[2048]));
        assertTrue(sealedLarge.length > 1024 && sealedLarge.length <= 4096);
        String cmd109 = NativePhoneUnlocksWatch.command(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, sealedLarge);
        assertTrue(OperationalCommandPolicy.isAllowed(cmd109));
        assertEquals(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, NativePhoneUnlocksWatch.commandType(cmd109));
        assertEquals(NativeAutoUnlockEnvelope.TOPIC,
                NativePhoneUnlocksWatch.topic(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE));
        assertArrayEquals(sealedLarge, NativePhoneUnlocksWatch.commandPayload(cmd109));

        // Cleartext 109 rejected!
        byte[] plain109 = new AppleKeychainWire().number(1, 1).number(2, 10).data(3, new byte[73]).bytes();
        String plainCmd109 = NativePhoneUnlocksWatch.COMMAND_PREFIX + "109:"
                + Base64.getEncoder().encodeToString(plain109);
        assertFalse(OperationalCommandPolicy.isAllowed(plainCmd109));
        assertThrows(IllegalArgumentException.class, () -> NativePhoneUnlocksWatch.commandPayload(plainCmd109));

        // Oversized > 4096B 109 rejected!
        byte[] sealedTooBig = AppleBinaryPropertyList.encode(Map.of(
                "ekd", new byte[256],
                "sed", new byte[4096]));
        assertTrue(sealedTooBig.length > 4096);
        String tooBigCmd = NativePhoneUnlocksWatch.COMMAND_PREFIX + "109:"
                + Base64.getEncoder().encodeToString(sealedTooBig);
        assertFalse(OperationalCommandPolicy.isAllowed(tooBigCmd));

        // Plain outbound types route to continuity.auth.
        String disableCmd = NativePhoneUnlocksWatch.command(NativePhoneUnlocksWatch.DISABLE, new byte[]{8, 1});
        assertTrue(OperationalCommandPolicy.isAllowed(disableCmd));
        assertEquals(NativePairedUnlockStatus.TOPIC, NativePhoneUnlocksWatch.topic(NativePhoneUnlocksWatch.DISABLE));

        String relockCmd = NativePhoneUnlocksWatch.command(NativePhoneUnlocksWatch.RELOCK, new byte[]{8, 1});
        assertTrue(OperationalCommandPolicy.isAllowed(relockCmd));

        // Inbound-only types rejected as outbound commands.
        String inboundCmd = NativePhoneUnlocksWatch.COMMAND_PREFIX + "1002:"
                + Base64.getEncoder().encodeToString(new byte[]{8, 1});
        assertFalse(OperationalCommandPolicy.isAllowed(inboundCmd));
    }

    @Test
    public void nativeAutoUnlockWireScopesTerminalAtAppAckAndAdmits1009Payload() {
        // continuity.auth: {3, 2, 101, 102, 103, 104, 111}
        for (int allowed : new int[]{3, 2, 101, 102, 103, 104, 111}) {
            assertTrue("Expected terminalAtAppAck on continuity.auth for " + allowed,
                    NativeAutoUnlockWire.terminalAtAppAck(NativePairedUnlockStatus.TOPIC, allowed));
        }
        for (int denied : new int[]{1, 4, 109, 202, 2001}) {
            assertFalse("Expected false on continuity.auth for " + denied,
                    NativeAutoUnlockWire.terminalAtAppAck(NativePairedUnlockStatus.TOPIC, denied));
        }

        // continuity.auth.classa: {2001, 109}
        assertTrue(NativeAutoUnlockWire.terminalAtAppAck(NativeAutoUnlockEnvelope.TOPIC, 2001));
        assertTrue(NativeAutoUnlockWire.terminalAtAppAck(NativeAutoUnlockEnvelope.TOPIC, 109));
        for (int denied : new int[]{2, 3, 101, 103, 202, 1009}) {
            assertFalse("Expected false on classa for " + denied,
                    NativeAutoUnlockWire.terminalAtAppAck(NativeAutoUnlockEnvelope.TOPIC, denied));
        }

        // continuity.unlock (KEY_TOPIC): {202, 103}
        assertTrue(NativeAutoUnlockWire.terminalAtAppAck(NativeAutoUnlockWire.KEY_TOPIC, 202));
        assertTrue(NativeAutoUnlockWire.terminalAtAppAck(NativeAutoUnlockWire.KEY_TOPIC, 103));
        for (int denied : new int[]{2, 3, 101, 109, 201, 203, 2001}) {
            assertFalse("Expected false on KEY_TOPIC for " + denied,
                    NativeAutoUnlockWire.terminalAtAppAck(NativeAutoUnlockWire.KEY_TOPIC, denied));
        }

        // requirePayload allows 1009 and rejects unknown type 1008.
        NativeAutoUnlockWire.requirePayload(NativePhoneUnlocksWatch.CLASS_A_KEY_REQUEST, new byte[]{8, 1});
        assertThrows(IllegalArgumentException.class,
                () -> NativeAutoUnlockWire.requirePayload(1008, new byte[]{8, 1}));
    }

    @Test
    public void stsFinishEscrowRoundTripsWithResponderAndRejectsWrongSecret() {
        try (var phoneKey = NativeAutoUnlockLocalKey.generate(random, NativePhoneUnlocksWatch.PHONE_KEY_CLASS);
             var watchKey = NativeAutoUnlockLocalKey.generate(random, NativePhoneUnlocksWatch.WATCH_KEY_CLASS)) {
            byte[] escrow = new byte[32];
            byte[] watchOffer = new byte[32];
            random.nextBytes(escrow);
            random.nextBytes(watchOffer);

            try (var initiator = new NativeAutoUnlockStsSession(
                    NativeAutoUnlockStsSession.Role.INITIATOR, phoneKey.seed(), watchKey.record(), random);
                 var responder = new NativeAutoUnlockStsSession(
                         NativeAutoUnlockStsSession.Role.RESPONDER, watchKey.seed(), phoneKey.record(), random)) {
                byte[] first = initiator.start();
                byte[] resp = responder.respond(first, watchOffer);
                try (var finish = initiator.finishEscrow(resp, escrow)) {
                    byte[] finalPacket = finish.packet();
                    assertEquals(102, finalPacket.length);
                    assertEquals(0x30, finalPacket[0] & 0xff);
                    assertEquals(0x64, finalPacket[1] & 0xff);
                    assertEquals(0x81, finalPacket[2] & 0xff);
                    assertEquals(0x40, finalPacket[3] & 0xff);
                    assertEquals(0x82, finalPacket[68] & 0xff);
                    assertEquals(0x20, finalPacket[69] & 0xff);
                    assertArrayEquals(watchOffer, finish.peerSecret());

                    byte[] token = responder.finishAuthentication(finalPacket, escrow);
                    assertEquals(64, token.length);
                    Arrays.fill(token, (byte) 0);
                }
            }

            // Wrong escrow secret rejected by responder.
            try (var initiator = new NativeAutoUnlockStsSession(
                    NativeAutoUnlockStsSession.Role.INITIATOR, phoneKey.seed(), watchKey.record(), random);
                 var responder = new NativeAutoUnlockStsSession(
                         NativeAutoUnlockStsSession.Role.RESPONDER, watchKey.seed(), phoneKey.record(), random)) {
                byte[] first = initiator.start();
                byte[] resp = responder.respond(first, watchOffer);
                byte[] wrong = escrow.clone();
                wrong[0] ^= 1;
                try (var finish = initiator.finishEscrow(resp, wrong)) {
                    assertThrows(IllegalArgumentException.class,
                            () -> responder.finishAuthentication(finish.packet(), escrow));
                }
            }

            // Invalid escrow secret length consumes initiator session.
            try (var initiator = new NativeAutoUnlockStsSession(
                    NativeAutoUnlockStsSession.Role.INITIATOR, phoneKey.seed(), watchKey.record(), random)) {
                initiator.start();
                assertThrows(IllegalArgumentException.class,
                        () -> initiator.finishEscrow(new byte[137], new byte[31]));
                assertThrows(IllegalArgumentException.class,
                        () -> initiator.finishEscrow(new byte[137], null));
            }
        }
    }

    private static byte[] out103Payload(NativePhoneUnlocksWatch.Output out) {
        return out.messages().get(0).payload();
    }

    @SuppressWarnings("unchecked")
    private static void assertUnlockCandidatesCleared(NativePhoneUnlocksWatch phone) throws Exception {
        Field f = NativePhoneUnlocksWatch.class.getDeclaredField("unlockCandidates");
        f.setAccessible(true);
        List<byte[]> candidates = (List<byte[]>) f.get(phone);
        assertTrue("unlockCandidates must be empty", candidates.isEmpty());
    }
}
