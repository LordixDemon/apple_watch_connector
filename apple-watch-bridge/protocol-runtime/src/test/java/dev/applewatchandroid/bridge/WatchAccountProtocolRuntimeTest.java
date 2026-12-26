package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/**
 * End-to-end protocol-runtime integration tests for Phase A1:
 * {@code REQUEST_WATCH_ACCOUNTS} ({@code NSSAccountsInfo} type 9/10 + {@code AKDevice}),
 * {@code REQUEST_WATCH_ANISETTE} ({@code com.apple.private.alloy.anisette} with real
 * 16-byte {@code 0x14} {@code _routingInfo >= 2^63}), waiter coalescing, Watch-initiated
 * {@code aktyp=0} resilience, zero-secret/zero-PII logging hygiene (no
 * {@code IdsCredentialsDiagnostics} on Anisette or {@code accountssync}), and TTL expiry.
 */
public final class WatchAccountProtocolRuntimeTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String CB_UUID = "22222222-3333-4444-8555-666666666666";
    private static final String NR_UUID = "33333333-4444-4555-8666-777777777777";
    private static final long HIGH_BIT_ROUTING_BITS = 0x9A8B_7C6D_5E4F_3A2BL; // 11136131312779213355

    @Test
    public void desktopCommandReaderAcceptsAccountsAndAnisetteWith60SecondTimeout() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(8);
        try {
            long before = BridgeClock.elapsedRealtime();
            UUID reqAcct = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqAcct + ":REQUEST_WATCH_ACCOUNTS", queue));
            ProtocolHost.OutboundAppMessage m1 = queue.remove();
            assertEquals(NanoSystemSettingsDiagnostics.TOPIC, m1.topic);
            assertEquals(NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST, m1.protobufType);
            assertFalse(m1.dataFrame);
            assertEquals(0, m1.payload.length);
            assertEquals(reqAcct, m1.request.id());
            assertTrue("Expected 60s timeout for accounts refresh", m1.request.deadlineMs() - before >= 55_000L);

            UUID reqAnis = UUID.randomUUID();
            assertTrue(HalCommandReader.handleDesktopCommand(
                    "DESKTOP_COMMAND_V1:" + epoch + ":" + reqAnis + ":REQUEST_WATCH_ANISETTE", queue));
            ProtocolHost.OutboundAppMessage m2 = queue.remove();
            assertEquals(IdsApplicationRoute.ANISETTE_SERVICE, m2.topic);
            assertEquals(0, m2.protobufType);
            assertTrue("REQUEST_WATCH_ANISETTE must use dataFrame=true", m2.dataFrame);
            assertEquals(0, m2.payload.length);
            assertEquals(reqAnis, m2.request.id());
            assertTrue("Expected 60s timeout for Anisette fetch", m2.request.deadlineMs() - before >= 55_000L);
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void fullIdsRoundTripAccountsCoalescingAnisette0x14ResilienceAndTtlExpiry() throws Exception {
        var outbound = new LinkedBlockingQueue<ProtocolHost.OutboundAppMessage>(16);
        FakeBluetoothController hci = new FakeBluetoothController();
        HalTransportSession session = newSession(hci, outbound, PAIR.toString());
        session.connectionHandle = 0x0040;
        session.aclCredits.configure(256);
        session.aclCredits.connected(0x0040);
        ModernIdsSessionRunner runner = session.idsSession;

        List<PairingSessionRecord> trackedRecords = new ArrayList<>();
        List<IdsModernSessionCoordinator.SessionEvent> watchReceived = new ArrayList<>();
        PrintStream savedOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();

        String secretEmail = "watch.owner.secret@icloud.test";
        String secretDsid = "9876543210";
        String secretAltDsid = "ALT-DSID-RUNTIME-SECRET";
        String secretUdid = "00008310-AABBCCDDEEFF0011";
        String secretMlb = "C02RUNTIMEMLBSECRET";
        String secretRom = "12:34:56:78:9A:BC";
        String secretMid = "RUNTIME-MID-SECRET-TOKEN==";
        String secretOtp = "RUNTIME-OTP-SECRET-TOKEN==";
        String secretAccountsSyncVal = "ACCOUNTS_SYNC_SECRET_CREDENTIAL";

        try (FullLoopback loop = FullLoopback.create()) {
            session.activePairingSessionRecord = createActivatedRecordForPair(PAIR, trackedRecords);
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            runner.activeIdsBridge = loop.phoneBridge;
            runner.clockFaceObservationEpoch = epoch;
            runner.operationalSnapshotPublished = true;
            hci.addPeer(forwardPhoneAclToWatch(session, loop, watchReceived));

            // -----------------------------------------------------------------
            // 1. REQUEST_WATCH_ACCOUNTS: 2 concurrent requests coalesce to 1 NSS type=9 TX
            // -----------------------------------------------------------------
            UUID accReq1 = UUID.randomUUID();
            UUID accReq2 = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(accReq1, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAccountsInfoCodec.COMMAND_REFRESH),
                    outbound);
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(accReq2, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAccountsInfoCodec.COMMAND_REFRESH),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> accReqs = findWatchEvents(
                    watchReceived, IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED,
                    NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_REQUEST);
            assertEquals("Concurrent account refreshes must coalesce to 1 NSS type=9 send", 1, accReqs.size());
            String accountsMsgUuid = accReqs.get(0).messageUuid;
            assertNotNull(accountsMsgUuid);

            // Unsolicited type=10 MUST be ignored (no snapshot emitted, waiters remain pending!)
            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE,
                    new byte[0], UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
            assertNull("Unsolicited type=10 must not emit BRIDGE_WATCH_ACCOUNTS_V1",
                    lastPublishedAccountsSnapshot(captured.toString(StandardCharsets.UTF_8)));

            // Valid correlated type=10 with PII account + 13-key AKDevice
            byte[] akDeviceBytes = encode13KeyAkDevice(
                    secretUdid, "PROV-RUNTIME-ID", "<Watch7,5> <watchOS;26.0;23S303>",
                    secretRom, secretMlb, "MREG3LL/A");
            ByteArrayOutputStream accResp = new ByteArrayOutputStream();
            ByteArrayOutputStream accMsg = new ByteArrayOutputStream();
            writeFieldString(accMsg, 1, "ACCT-UUID-1");
            writeFieldString(accMsg, 2, secretEmail);
            writeFieldString(accMsg, 3, secretDsid);
            writeFieldVarint(accMsg, 4, 1L);
            writeFieldString(accMsg, 5, secretAltDsid);
            writeFieldString(accMsg, 6, "com.apple.account.AppleAccount");
            writeFieldVarint(accMsg, 7, 1L);
            writeFieldVarint(accMsg, 8, 0L);
            writeFieldBytes(accResp, 1, accMsg.toByteArray());
            writeFieldBytes(accResp, 2, akDeviceBytes);

            deliverNssProtobufFromWatch(loop, session, runner,
                    NanoSystemSettingsDiagnostics.ACCOUNTS_INFO_RESPONSE,
                    accResp.toByteArray(), accountsMsgUuid);

            String outAfterAccounts = captured.toString(StandardCharsets.UTF_8);
            WatchAccountsInfoCodec.Snapshot snap1 = lastPublishedAccountsSnapshot(outAfterAccounts);
            assertNotNull("Expected BRIDGE_WATCH_ACCOUNTS_V1 on stdout", snap1);
            assertEquals(1L, snap1.revision());
            assertEquals(1, snap1.accounts().size());
            assertEquals("com.apple.account.AppleAccount", snap1.accounts().get(0).type());
            assertTrue(snap1.accounts().get(0).usernamePresent());
            assertTrue(snap1.accounts().get(0).dsidPresent());
            assertTrue(snap1.watchDevicePresent());
            assertFalse(snap1.anisettePresent());
            assertTrue(hasStatus(outAfterAccounts, accReq1, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            assertTrue(hasStatus(outAfterAccounts, accReq2, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // Verify in-memory AKDevice is populated for Phase A2
            try (WatchAccountsInfoCodec.WatchAkDevice storedDev = runner.watchAccountSession.copyWatchAkDevice()) {
                assertNotNull(storedDev);
                assertArrayEquals(secretUdid.getBytes(StandardCharsets.UTF_8), storedDev.uniqueDeviceIdentifierUtf8());
                assertArrayEquals(secretMlb.getBytes(StandardCharsets.UTF_8), storedDev.mlbSerialNumberUtf8());
                assertEquals("en_US", storedDev.localeIdentifier());
            }

            // -----------------------------------------------------------------
            // 2. REQUEST_WATCH_ANISETTE: coalescing, flags, Watch aktyp=0 resilience,
            //    accountssync diagnostics skip, and real 16-byte 0x14 _routingInfo >= 2^63
            // -----------------------------------------------------------------
            closeAll(watchReceived);
            watchReceived.clear();

            UUID anisReq1 = UUID.randomUUID();
            UUID anisReq2 = UUID.randomUUID();
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(anisReq1, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE),
                    outbound);
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(anisReq2, epoch,
                            BridgeClock.elapsedRealtime() + 60_000L, WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE),
                    outbound);
            runner.drainOutboundAppMessages(0x41);
            flushPendingNormalFrames(session);

            List<IdsModernSessionCoordinator.SessionEvent> anisReqs = findWatchEvents(
                    watchReceived, IdsModernSessionCoordinator.EventType.DATA_RECEIVED,
                    IdsApplicationRoute.ANISETTE_SERVICE, -1);
            assertEquals("Concurrent Anisette fetches must coalesce to 1 dictionary TX", 1, anisReqs.size());
            IdsModernSessionCoordinator.SessionEvent sentAnisette = anisReqs.get(0);
            assertEquals(IdsSocketPairCodec.COMMAND_DICTIONARY, sentAnisette.command);
            assertTrue("Expected FLAG_EXPECTS_PEER_RESPONSE",
                    (sentAnisette.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0);
            assertTrue("Expected FLAG_HAS_EXPIRY",
                    (sentAnisette.flags & IdsSocketPairCodec.FLAG_HAS_EXPIRY) != 0);

            byte[] sentAnisettePayload = sentAnisette.payload();
            UUID sentAkid;
            try {
                Map<?, ?> cmdMap = (Map<?, ?>) AppleBinaryPropertyList.decode(sentAnisettePayload);
                assertEquals(0L, cmdMap.get("aktyp"));
                assertEquals(1L, cmdMap.get("akcmd"));
                assertEquals(Boolean.TRUE, cmdMap.get("akarg"));
                sentAkid = UUID.fromString((String) cmdMap.get("akid"));
            } finally {
                Arrays.fill(sentAnisettePayload, (byte) 0);
            }

            // Watch-initiated aktyp=0 command on ANISETTE_SERVICE MUST NOT tear down IDS link or clobber pending!
            byte[] watchInitCmd = WatchAnisetteCodec.encodeFetchAnisetteCommand(UUID.randomUUID(), false);
            deliverDictionaryFromWatch(loop, session, runner,
                    IdsApplicationRoute.ANISETTE_SERVICE, watchInitCmd, null);

            // AccountsSync dictionary MUST skip IdsCredentialsDiagnostics!
            Map<String, Object> accountsSyncDict = new LinkedHashMap<>();
            accountsSyncDict.put("secretToken", secretAccountsSyncVal);
            deliverDictionaryFromWatch(loop, session, runner,
                    IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE,
                    AppleBinaryPropertyList.encode(accountsSyncDict), null);

            // Simulated Watch AKReplyMessage with real 16-byte 0x14 high-bit _routingInfo
            byte[] akAnisetteArchive = encodeArchivedAnisetteWith0x14(
                    secretMid, secretOtp,
                    new byte[] {0, 0, 0, 0, 0, 0, 0, 0, (byte) 0x9A, (byte) 0x8B, 0x7C, 0x6D, 0x5E, 0x4F, 0x3A, 0x2B});
            Map<String, Object> replyDict = new LinkedHashMap<>();
            replyDict.put("aktyp", 1L);
            replyDict.put("akid", UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
            replyDict.put("akrid", sentAkid.toString().toUpperCase(Locale.ROOT));
            replyDict.put("aksuc", Boolean.TRUE);
            replyDict.put("akret", akAnisetteArchive);
            deliverDictionaryFromWatch(loop, session, runner,
                    IdsApplicationRoute.ANISETTE_SERVICE,
                    AppleBinaryPropertyList.encode(replyDict),
                    sentAnisette.messageUuid);

            String outAfterAnisette = captured.toString(StandardCharsets.UTF_8);
            WatchAccountsInfoCodec.Snapshot snap2 = lastPublishedAccountsSnapshot(outAfterAnisette);
            assertNotNull(snap2);
            assertEquals(2L, snap2.revision());
            assertTrue(snap2.anisettePresent());
            assertTrue(snap2.anisetteObservedAtMs() > 0L);
            assertEquals(snap2.anisetteObservedAtMs() + WatchAccountSession.ANISETTE_TTL_MS,
                    snap2.anisetteExpiresAtMs());
            assertTrue(hasStatus(outAfterAnisette, anisReq1, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
            assertTrue(hasStatus(outAfterAnisette, anisReq2, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));

            // Exact match via WatchAccountSession.copyFreshAnisette(...)
            try (WatchAnisetteCodec.AnisetteData liveAnisette =
                         runner.watchAccountSession.copyFreshAnisette(BridgeClock.elapsedRealtime())) {
                assertNotNull(liveAnisette);
                assertArrayEquals(secretMid.getBytes(StandardCharsets.UTF_8), liveAnisette.machineIdUtf8());
                assertArrayEquals(secretOtp.getBytes(StandardCharsets.UTF_8), liveAnisette.oneTimePasswordUtf8());
                assertEquals(HIGH_BIT_ROUTING_BITS, liveAnisette.routingInfo());
                assertEquals("11136131312779213355", liveAnisette.routingInfoUnsignedString());
            }

            // -----------------------------------------------------------------
            // 3. Anisette TTL expiry via pollWatchAccount() wipes & publishes anisettePresent=false
            // -----------------------------------------------------------------
            long futureElapsed = BridgeClock.elapsedRealtime() + WatchAccountSession.ANISETTE_TTL_MS + 1_000L;
            long futureWall = System.currentTimeMillis() + WatchAccountSession.ANISETTE_TTL_MS + 1_000L;
            runner.appServices.pollWatchAccount(futureElapsed, futureWall);

            String finalOut = captured.toString(StandardCharsets.UTF_8);
            WatchAccountsInfoCodec.Snapshot snap3 = lastPublishedAccountsSnapshot(finalOut);
            assertNotNull(snap3);
            assertEquals(3L, snap3.revision());
            assertFalse(snap3.anisettePresent());
            assertEquals(0L, snap3.anisetteObservedAtMs());
            assertEquals(0L, snap3.anisetteExpiresAtMs());
            assertNull(runner.watchAccountSession.copyFreshAnisette(futureElapsed));

            // -----------------------------------------------------------------
            // 4. Zero-secret / Zero-PII & Zero-IdsCredentialsDiagnostics assertion across ALL stdout!
            // -----------------------------------------------------------------
            for (String secret : new String[] {
                    secretEmail, secretDsid, secretAltDsid, secretUdid, secretMlb, secretRom,
                    secretMid, secretOtp, "11136131312779213355", secretAccountsSyncVal, "ACCT-UUID-1"}) {
                assertFalse("Sensitive value leaked to stdout/logs: " + secret, finalOut.contains(secret));
            }
            assertFalse("IdsCredentialsDiagnostics must NOT run on anisette topic",
                    finalOut.contains("IDS DICTIONARY RX: topic=anisette"));
            assertFalse("IdsCredentialsDiagnostics must NOT describe accountssync dictionary",
                    finalOut.contains("secretToken"));

            // 5. Cleanup destroys and nulls watchAccountSession
            WatchAccountSession prevSession = runner.watchAccountSession;
            runner.cleanup();
            assertNull(runner.watchAccountSession);
            assertTrue(prevSession.isDestroyed());
        } finally {
            System.setOut(savedOut);
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            closeAll(watchReceived);
            if (session.activePairingSessionRecord != null) {
                session.activePairingSessionRecord.destroy();
                session.activePairingSessionRecord = null;
            }
            for (PairingSessionRecord rec : trackedRecords) {
                rec.destroy();
            }
            session.cleanup();
        }
    }

    // -------------------------------------------------------------------------
    // Fixture & loopback helpers
    // -------------------------------------------------------------------------

    private static byte[] encode13KeyAkDevice(
            String udid, String provId, String desc, String rom, String mlb, String model) {
        KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder();
        AppleBinaryPropertyList.Uid rootUid = b.reserve();
        AppleBinaryPropertyList.Uid localeUid = b.reserve();
        Map<String, Object> localeMap = new LinkedHashMap<>();
        localeMap.put("$class", b.addClass("NSLocale", List.of("NSLocale", "NSObject")));
        localeMap.put("NS.identifier", b.add("en_US"));
        b.set(localeUid, localeMap);

        Map<String, Object> dev = new LinkedHashMap<>();
        dev.put("$class", b.addClass("AKDevice", List.of("AKDevice", "NSObject")));
        dev.put("_uniqueDeviceIdentifier", b.add(udid));
        dev.put("_provisioningDeviceIdentifier", b.add(provId));
        dev.put("_serverFriendlyDescription", b.add(desc));
        dev.put("_ROMAddress", b.add(rom));
        dev.put("_MLBSerialNumber", b.add(mlb));
        dev.put("_modelNumber", b.add(model));
        dev.put("_color", b.add("1"));
        dev.put("_enclosureColor", b.add("2"));
        dev.put("_locale", localeUid);
        dev.put("_coverGlassColor", 1L);
        dev.put("_housingColor", 2L);
        dev.put("_backingColor", b.add(3L));
        dev.put("_linkType", b.add(2L));
        b.set(rootUid, dev);
        return b.finish(rootUid);
    }

    private static byte[] encodeArchivedAnisetteWith0x14(
            String machineId, String oneTimePassword, byte[] sixteenBytes) {
        long sentinel = 0x1122_3344_5566_7788L;
        KeyedArchiverCodec.Builder b = new KeyedArchiverCodec.Builder();
        AppleBinaryPropertyList.Uid rootUid = b.reserve();
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("$class", b.addClass("AKAnisetteData", List.of("AKAnisetteData", "NSObject")));
        obj.put("_machineID", b.add(machineId));
        obj.put("_oneTimePassword", b.add(oneTimePassword));
        obj.put("_routingInfo", b.add(Long.valueOf(sentinel)));
        b.set(rootUid, obj);
        byte[] bplist = b.finish(rootUid);

        byte[] needle = new byte[9];
        needle[0] = 0x13;
        for (int i = 0; i < 8; i++) {
            needle[1 + i] = (byte) (sentinel >>> ((7 - i) * 8));
        }
        int trailer = bplist.length - 32;
        int offsetSize = bplist[trailer + 6] & 0xff;
        int refSize = bplist[trailer + 7] & 0xff;
        int objCount = (int) readBigEndian(bplist, trailer + 8, 8);
        long topObj = readBigEndian(bplist, trailer + 16, 8);
        int offsetTableStart = (int) readBigEndian(bplist, trailer + 24, 8);
        int matchPos = -1;
        for (int i = 8; i <= offsetTableStart - needle.length; i++) {
            boolean ok = true;
            for (int j = 0; j < needle.length; j++) {
                if (bplist[i + j] != needle[j]) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                matchPos = i;
                break;
            }
        }
        assertTrue(matchPos >= 8);
        int delta = 8;
        int newOffsetTableStart = offsetTableStart + delta;
        int newOffsetSize = AppleBinaryPropertyList.bytesRequired(newOffsetTableStart);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(bplist, 0, matchPos);
        out.write(0x14);
        out.write(sixteenBytes, 0, 16);
        out.write(bplist, matchPos + 9, offsetTableStart - (matchPos + 9));
        for (int idx = 0; idx < objCount; idx++) {
            long off = readBigEndian(bplist, offsetTableStart + idx * offsetSize, offsetSize);
            if (off > matchPos) off += delta;
            writeBigEndian(out, off, newOffsetSize);
        }
        for (int i = 0; i < 6; i++) out.write(0);
        out.write(newOffsetSize);
        out.write(refSize);
        writeBigEndian(out, objCount, 8);
        writeBigEndian(out, topObj, 8);
        writeBigEndian(out, newOffsetTableStart, 8);
        return out.toByteArray();
    }

    private static long readBigEndian(byte[] buf, int off, int width) {
        long val = 0L;
        for (int i = 0; i < width; i++) val = (val << 8) | (buf[off + i] & 0xffL);
        return val;
    }

    private static void writeBigEndian(ByteArrayOutputStream out, long val, int width) {
        for (int i = width - 1; i >= 0; i--) out.write((int) (val >>> (i * 8)) & 0xff);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            out.write(((int) cur & 0x7f) | 0x80);
            cur >>>= 7;
        }
        out.write((int) cur);
    }

    private static void writeFieldVarint(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static void writeFieldBytes(ByteArrayOutputStream out, int field, byte[] value) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    private static void writeFieldString(ByteArrayOutputStream out, int field, String value) {
        writeFieldBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void closeAll(List<IdsModernSessionCoordinator.SessionEvent> events) {
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            ev.close();
        }
    }

    private static HalTransportSession newSession(
            FakeBluetoothController hci,
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            String operationalPairingId) {
        return new HalTransportSession(
                hci,
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                outbound,
                false,
                operationalPairingId);
    }

    private static FakeBluetoothController.PeerHandler forwardPhoneAclToWatch(
            HalTransportSession session,
            FullLoopback loop,
            List<IdsModernSessionCoordinator.SessionEvent> watchEvents) {
        return new FakeBluetoothController.PeerHandler() {
            @Override
            public void onAclFromCompanion(FakeBluetoothController controller, int handle, int cid, byte[] payload) {
                session.aclCredits.complete(handle, 1);
                record Frame(boolean toWatch, byte[] bytes) {}
                ArrayDeque<Frame> queue = new ArrayDeque<>();
                queue.addLast(new Frame(true, payload.clone()));
                int steps = 0;
                while (!queue.isEmpty()) {
                    if (++steps > 200) throw new AssertionError("ERTM ACK pump did not converge");
                    Frame frame = queue.removeFirst();
                    NormalLinkIdsSessionBridge receiver = frame.toWatch ? loop.watchBridge : loop.phoneBridge;
                    try (NormalLinkIdsSessionBridge.Output out = receiver.acceptErtmFrame(frame.bytes)) {
                        if (frame.toWatch) {
                            for (IdsModernSessionCoordinator.SessionEvent ev : out.idsEvents()) {
                                if (ev.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                                        || ev.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED) {
                                    watchEvents.add(ev.copy());
                                }
                            }
                        }
                        for (byte[] next : out.ertmFrames()) {
                            queue.addLast(new Frame(!frame.toWatch, next.clone()));
                        }
                    } finally {
                        Arrays.fill(frame.bytes, (byte) 0);
                    }
                }
            }
        };
    }

    private static void deliverNssProtobufFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            int protobufType,
            byte[] payload,
            String responseToUuid) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        IdsModernSessionCoordinator.MessageMetadata meta =
                watchIds.applicationMessages.nextResponseToIdentifier(responseToUuid);
        try (IdsModernSessionCoordinator.Output coordOut = watchIds.appSender.sendApplicationProtobuf(
                NanoSystemSettingsDiagnostics.TOPIC, meta, protobufType, true, payload)) {
            deliverCoordinatorOutputToPhone(loop, session, runner, coordOut, "TEST WATCH NSS RX");
        }
    }

    private static void deliverDictionaryFromWatch(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            String topic,
            byte[] payload,
            String responseToUuid) throws Exception {
        IdsModernSessionCoordinator watchIds = loop.watchBridge.ids();
        try (IdsModernSessionCoordinator.Output coordOut = responseToUuid != null
                ? watchIds.sendApplicationDictionaryResponse(topic, payload, responseToUuid)
                : watchIds.sendApplicationDictionary(topic, payload)) {
            deliverCoordinatorOutputToPhone(loop, session, runner, coordOut, "TEST WATCH DICT RX");
        }
    }

    private static void deliverCoordinatorOutputToPhone(
            FullLoopback loop,
            HalTransportSession session,
            ModernIdsSessionRunner runner,
            IdsModernSessionCoordinator.Output coordOut,
            String label) throws Exception {
        for (IdsModernSessionCoordinator.RoutedPacket pkt : coordOut.packets()) {
            byte[] ipv6 = pkt.clearIpv6Packet();
            byte[] ertmFrame = null;
            try {
                ertmFrame = loop.watchPipe.sendIpv6(pkt.dataClass, ipv6);
                if (ertmFrame != null) {
                    NormalLinkIdsSessionBridge.Output phoneOut = loop.phoneBridge.acceptErtmFrame(ertmFrame);
                    runner.outputProcessor.processModernIdsOutput(phoneOut, 0x41, label);
                }
            } finally {
                Arrays.fill(ipv6, (byte) 0);
                if (ertmFrame != null) Arrays.fill(ertmFrame, (byte) 0);
            }
        }
        flushPendingNormalFrames(session);
    }

    private static void flushPendingNormalFrames(HalTransportSession session) throws Exception {
        for (int i = 0; i < 16; i++) {
            session.normalLink.flushNormalFrameBatch();
        }
    }

    private static List<IdsModernSessionCoordinator.SessionEvent> findWatchEvents(
            List<IdsModernSessionCoordinator.SessionEvent> events,
            IdsModernSessionCoordinator.EventType type,
            String topic,
            int protobufType) {
        List<IdsModernSessionCoordinator.SessionEvent> matched = new ArrayList<>();
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (ev.type == type && topic.equals(ev.topic)
                    && (protobufType < 0 || ev.protobufType == protobufType)) {
                matched.add(ev);
            }
        }
        return matched;
    }

    private static WatchAccountsInfoCodec.Snapshot lastPublishedAccountsSnapshot(String stdout) {
        WatchAccountsInfoCodec.Snapshot latest = null;
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(WatchAccountsInfoCodec.BRIDGE_PREFIX)) {
                latest = WatchAccountsInfoCodec.decodeJson(
                        line.substring(WatchAccountsInfoCodec.BRIDGE_PREFIX.length()));
            }
        }
        return latest;
    }

    private static boolean hasStatus(String stdout, UUID requestId, BridgeCommandCodec.Stage expected) {
        for (String line : stdout.split("\\R")) {
            if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                byte[] frame = BridgeBase64.decode(
                        line.substring(BridgeCommandCodec.STATUS_PREFIX.length()), BridgeBase64.NO_WRAP);
                BridgeCommandCodec.Status status = BridgeCommandCodec.decodeStatus(frame);
                if (requestId.equals(status.id()) && expected == status.stage()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static PairingSessionRecord createActivatedRecordForPair(
            UUID pairId,
            List<PairingSessionRecord> track) {
        SecureRandom random = new SecureRandom();
        byte[] generation = ByteBuffer.allocate(16)
                .putLong(pairId.getMostSignificantBits())
                .putLong(pairId.getLeastSignificantBits())
                .array();
        byte[] bond = BluetoothBondSecretRecord.encode(
                0, new byte[] {1, 2, 3, 4, 5, 6},
                1, new byte[] {6, 5, 4, 3, 2, 1},
                0, new byte[] {1, 2, 3, 4, 5, 6},
                new byte[16], new byte[16], new byte[16], 16);
        BleSecureConnectionsCrypto.LocalOobMaterial localOob = null;
        AppleNetworkRelayPairingMaterial localMaterial = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        BleSecureConnectionsCrypto.LocalOobMaterial peerOob = null;
        AppleNetworkRelayPairingMaterial peerMaterial = null;
        AppleNetworkRelayInnerAddresses peerAddresses = null;
        ApplePairingNotifyPayloads.LocalBatch peerSource = null;
        List<ApplePairingNotifyPayloads.PrivateNotify> peerNotifies = List.of();
        ApplePairingNotifyPayloads.PeerBatch peer = null;
        try {
            localOob = BleSecureConnectionsCrypto.generateLocalOob(random);
            localMaterial = AppleNetworkRelayPairingMaterial.generate(random);
            addresses = AppleNetworkRelayInnerAddresses.generate(random);
            peerOob = BleSecureConnectionsCrypto.generateLocalOob(random);
            peerMaterial = AppleNetworkRelayPairingMaterial.generate(random);
            peerAddresses = AppleNetworkRelayInnerAddresses.generate(random);
            peerSource = ApplePairingNotifyPayloads.createLocalBatch(
                    peerOob, peerMaterial, peerAddresses,
                    "Apple Watch Ultra", "23S303", IdsRuntimeTestPair.PEER_IDS_UUID);
            List<ApplePairingNotifyPayloads.PrivateNotify> all = peerSource.notifies();
            peerNotifies = new ArrayList<>(all.subList(0, 10));
            for (int i = 10; i < all.size(); i++) {
                all.get(i).destroy();
            }
            peer = ApplePairingNotifyPayloads.parsePeerBatch(peerNotifies);

            PairingSessionRecord current = PairingSessionRecord.createPreSmp(
                    generation,
                    new byte[] {0, 1, 2, 3},
                    localOob,
                    localMaterial,
                    addresses,
                    peer,
                    "Watch7,5",
                    "n218ap",
                    CB_UUID,
                    NR_UUID,
                    IdsRuntimeTestPair.LOCAL_IDS_UUID);
            track.add(current);
            current = current.withBluetoothBond(bond);
            track.add(current);
            current = current.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.RESPONDER);
            track.add(current);
            current = current.withClassDEstablished(null);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED);
            track.add(current);
            current = current.markIdsAuthenticationAccepted();
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.IDS_CONTROL_READY);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.IDS_DATA_READY);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.INITIAL_PROPERTIES_RECEIVED);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED);
            track.add(current);
            current = current.prepareIsPairedCommit(true);
            track.add(current);
            current = current.confirmIsPairedCommit(true);
            track.add(current);
            current = current.advanceTo(PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED);
            track.add(current);
            return current;
        } finally {
            if (peer != null) peer.destroy();
            for (ApplePairingNotifyPayloads.PrivateNotify notify : peerNotifies) notify.destroy();
            if (peerSource != null) peerSource.destroy();
            if (peerAddresses != null) peerAddresses.destroy();
            if (peerMaterial != null) peerMaterial.destroy();
            if (peerOob != null) peerOob.destroy();
            if (addresses != null) addresses.destroy();
            if (localMaterial != null) localMaterial.destroy();
            if (localOob != null) localOob.destroy();
            Arrays.fill(generation, (byte) 0);
            Arrays.fill(bond, (byte) 0);
        }
    }

    private static final class FullLoopback implements AutoCloseable {
        final NormalLinkIdsSessionBridge phoneBridge;
        final NormalLinkIdsSessionBridge watchBridge;
        final NormalLinkPipeSession watchPipe;

        private FullLoopback(
                NormalLinkIdsSessionBridge phoneBridge,
                NormalLinkIdsSessionBridge watchBridge,
                NormalLinkPipeSession watchPipe) {
            this.phoneBridge = phoneBridge;
            this.watchBridge = watchBridge;
            this.watchPipe = watchPipe;
        }

        @Override
        public void close() {
            phoneBridge.close();
            watchBridge.close();
        }

        static FullLoopback create() {
            SecureRandom random = new SecureRandom();
            AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
            byte[] localD = addresses.initiatorClassD();
            byte[] remoteD = addresses.responderClassD();
            byte[] localC = addresses.initiatorClassC();
            byte[] remoteC = addresses.responderClassC();
            AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
            AppleNetworkRelayPairingMaterial peerMat = AppleNetworkRelayPairingMaterial.generate(random);
            byte[] localSnapshot = localMat.privateSnapshot();
            byte[] peerSnapshot = peerMat.privateSnapshot();
            byte[] localIdentity = localMat.identityPayload();
            byte[] localClassDPub = localMat.classDPublicKeysPayload();
            byte[] localClassCPub = localMat.classCPublicKeysPayload();
            byte[] peerIdentity = peerMat.identityPayload();
            byte[] peerClassDPub = peerMat.classDPublicKeysPayload();
            byte[] peerClassCPub = peerMat.classCPublicKeysPayload();
            byte[] localUuid = IdsRuntimeTestPair.sequence(40, 16);
            byte[] remoteUuid = IdsRuntimeTestPair.sequence(60, 16);
            byte[] localPrelude = NrLinkBluetoothPrelude.encodeFreshModern(localUuid, false, false);
            byte[] remotePrelude = NrLinkBluetoothPrelude.encodeFreshModern(remoteUuid, false, false);
            OrdinaryIkeAuth.PeerMaterial peerForInit =
                    OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(peerIdentity, peerClassDPub, peerClassCPub);
            OrdinaryIkeAuth.PeerMaterial peerForResp =
                    OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(localIdentity, localClassDPub, localClassCPub);
            NormalLinkIdsSessionBridge phone = null;
            NormalLinkIdsSessionBridge watch = null;
            try {
                OrdinaryIkeAuth.ResponderProfile initProfile = new OrdinaryIkeAuth.ResponderProfile(
                        addresses, localPrelude, "iPhone", "23C54", IdsRuntimeTestPair.LOCAL_IDS_UUID, 1, true, true);
                OrdinaryIkeAuth.ResponderProfile respProfile = new OrdinaryIkeAuth.ResponderProfile(
                        addresses, remotePrelude, "Apple Watch", "23S303", IdsRuntimeTestPair.PEER_IDS_UUID, 1, true, true);

                OrdinaryClassDSession classDInit = OrdinaryClassDSession.create(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot),
                        peerForInit.copy(), localPrelude, remotePrelude, initProfile);
                OrdinaryClassDSession classDResp = OrdinaryClassDSession.create(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot),
                        peerForResp.copy(), remotePrelude, localPrelude, respProfile);

                OrdinaryClassDSession classCInit = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot),
                        peerForInit.copy(), localPrelude, remotePrelude, initProfile);
                OrdinaryClassDSession classCResp = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot),
                        peerForResp.copy(), remotePrelude, localPrelude, respProfile);

                NormalLinkPipeSession phonePipe = new NormalLinkPipeSession(
                        new L2capErtmSession(0x40, 0x41, false),
                        NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        localPrelude, remotePrelude,
                        AppleNetworkRelayInnerAddresses.fromAuthoritative(localD, remoteD, localC, remoteC),
                        classDInit, classCInit);
                NormalLinkPipeSession watchPipe = new NormalLinkPipeSession(
                        new L2capErtmSession(0x41, 0x40, false),
                        NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        remotePrelude, localPrelude,
                        AppleNetworkRelayInnerAddresses.fromAuthoritative(localD, remoteD, localC, remoteC),
                        classDResp, classCResp);

                pumpPipes(phonePipe, watchPipe);
                assertEquals(NormalLinkPipeSession.Phase.READY, phonePipe.phase());
                assertEquals(NormalLinkPipeSession.Phase.READY, watchPipe.phase());

                IdsModernSessionCoordinator phoneIds = new IdsModernSessionCoordinator(
                        random, 100L, localD, remoteD, localC, remoteC, IdsRuntimeTestPair.LOCAL_IDS_UUID, true);
                IdsModernSessionCoordinator watchIds = new IdsModernSessionCoordinator(
                        random, 300L, remoteD, localD, remoteC, localC, IdsRuntimeTestPair.PEER_IDS_UUID, true);
                phoneIds.useProfile(CompanionProtocolProfile.IOS_26_6);
                watchIds.useProfile(CompanionProtocolProfile.IOS_26_6);

                phone = new NormalLinkIdsSessionBridge(phonePipe, phoneIds);
                watch = new NormalLinkIdsSessionBridge(watchPipe, watchIds);

                pumpErtm(phone, watch, phone.startControl());
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));
                pumpErtm(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_C_SERVICE));
                assertTrue(phoneIds.dataLanesReadyForApplication());

                FullLoopback result = new FullLoopback(phone, watch, watchPipe);
                phone = null;
                watch = null;
                return result;
            } finally {
                if (phone != null) phone.close();
                if (watch != null) watch.close();
                addresses.destroy();
                peerForInit.destroy();
                peerForResp.destroy();
                localMat.destroy();
                peerMat.destroy();
                Arrays.fill(localD, (byte) 0);
                Arrays.fill(remoteD, (byte) 0);
                Arrays.fill(localC, (byte) 0);
                Arrays.fill(remoteC, (byte) 0);
                Arrays.fill(localSnapshot, (byte) 0);
                Arrays.fill(peerSnapshot, (byte) 0);
            }
        }

        private static void pumpPipes(NormalLinkPipeSession phonePipe, NormalLinkPipeSession watchPipe) {
            record Frame(boolean toWatch, byte[] bytes) {}
            ArrayDeque<Frame> queue = new ArrayDeque<>();
            queue.addLast(new Frame(true, phonePipe.start()));
            queue.addLast(new Frame(false, watchPipe.start()));
            int steps = 0;
            while (!queue.isEmpty()) {
                if (++steps > 200) throw new AssertionError("Normal-link pipes did not reach NORMAL");
                Frame f = queue.removeFirst();
                NormalLinkPipeSession receiver = f.toWatch ? watchPipe : phonePipe;
                try (NormalLinkPipeSession.InboundResult res = receiver.acceptErtmFrame(f.bytes)) {
                    for (byte[] next : res.immediateErtmFrames()) {
                        queue.addLast(new Frame(!f.toWatch, next.clone()));
                    }
                } finally {
                    Arrays.fill(f.bytes, (byte) 0);
                }
            }
        }

        private static void pumpErtm(
                NormalLinkIdsSessionBridge phone,
                NormalLinkIdsSessionBridge watch,
                NormalLinkIdsSessionBridge.Output initial) {
            record Frame(boolean toWatch, byte[] bytes) {}
            ArrayDeque<Frame> queue = new ArrayDeque<>();
            try (initial) {
                for (byte[] f : initial.ertmFrames()) queue.addLast(new Frame(true, f.clone()));
            }
            int steps = 0;
            while (!queue.isEmpty()) {
                if (++steps > 500) throw new AssertionError("ERTM IDS loopback did not converge");
                Frame f = queue.removeFirst();
                NormalLinkIdsSessionBridge receiver = f.toWatch ? watch : phone;
                try (NormalLinkIdsSessionBridge.Output reply = receiver.acceptErtmFrame(f.bytes)) {
                    for (byte[] next : reply.ertmFrames()) {
                        queue.addLast(new Frame(!f.toWatch, next.clone()));
                    }
                } finally {
                    Arrays.fill(f.bytes, (byte) 0);
                }
            }
        }
    }
}
