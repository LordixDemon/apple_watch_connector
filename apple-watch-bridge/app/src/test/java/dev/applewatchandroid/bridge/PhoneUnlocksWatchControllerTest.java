package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.PowerManager;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class PhoneUnlocksWatchControllerTest {
    private final SecureRandom random = new SecureRandom();
    private File tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("phone-unlocks-watch-test").toFile();
        AndroidWatchUnlockAgent.setLastUnlockGrantedAtElapsedMsForTest(Long.MIN_VALUE);
    }

    @After
    public void tearDown() {
        AndroidWatchUnlockAgent.setLastUnlockGrantedAtElapsedMsForTest(Long.MIN_VALUE);
        deleteRecursively(tempDir);
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    private static final class InMemoryKeyStorage implements PhoneUnlocksWatchController.KeyStorage {
        byte[] encoded;
        boolean failSave;
        int saveCount;
        int deleteCount;

        @Override
        public NativePhoneUnlocksWatch.Keys load() {
            return encoded == null ? null : NativePhoneUnlocksWatch.Keys.decode(encoded);
        }

        @Override
        public void save(NativePhoneUnlocksWatch.Keys keys) throws Exception {
            saveCount++;
            if (failSave) {
                throw new IOException("Simulated Keystore/disk failure");
            }
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
            encoded = keys.encode();
        }

        @Override
        public void delete() {
            deleteCount++;
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
                encoded = null;
            }
        }

        @Override
        public boolean hasEnabledKeys() {
            NativePhoneUnlocksWatch.Keys keys = load();
            if (keys == null) return false;
            try {
                return keys.enabled();
            } finally {
                keys.close();
            }
        }
    }

    private static final class RecordingBridge implements PhoneUnlocksWatchController.TransportBridge {
        final List<String> sentCommands = new ArrayList<>();
        boolean allowSend = true;
        IdsMessageProtectionIdentity phoneIdentity;
        byte[] peerPublicBundle;
        boolean failSeal;
        int noticeShown;
        int noticeCancelled;
        int stateNotified;

        @Override
        public boolean sendCommand(String command, UUID requestId, UUID epoch) {
            if (!allowSend) return false;
            sentCommands.add(command);
            return true;
        }

        @Override
        public byte[] sealClassA(byte[] plaintext) throws Exception {
            if (failSeal || phoneIdentity == null || peerPublicBundle == null) {
                throw new IllegalStateException("Peer Class-A key unavailable");
            }
            return phoneIdentity.encryptClassA(plaintext, peerPublicBundle, new SecureRandom());
        }

        @Override
        public void showUnlockedNotice(Context context) {
            noticeShown++;
        }

        @Override
        public void cancelUnlockedNotice(Context context) {
            noticeCancelled++;
        }

        @Override
        public void notifyStateChanged() {
            stateNotified++;
        }
    }

    private final class WatchSim implements AutoCloseable {
        final NativeAutoUnlockLocalKey key =
                NativeAutoUnlockLocalKey.generate(random, NativePhoneUnlocksWatch.WATCH_KEY_CLASS);
        byte[] phoneRecord;
        byte[] escrow;
        byte[] pendingEscrow;
        NativeAutoUnlockStsSession sts;
        long session;

        byte[] classAKeyRequest() {
            session = 777;
            byte[] rec = key.record();
            try {
                return new AppleKeychainWire().number(1, 1).number(2, session).data(3, rec).bytes();
            } finally {
                Arrays.fill(rec, (byte) 0);
            }
        }

        byte[] onClassAKeyResponse(byte[] plaintext109) {
            var fields = AppleKeychainWire.fields(plaintext109);
            try {
                assertEquals(session, AppleKeychainWire.number(fields, 2));
                phoneRecord = AppleKeychainWire.data(fields, 3).clone();
                return new AppleKeychainWire().number(1, 1).number(2, session).bytes();
            } finally {
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
        }

        byte[] onSessionCreated(byte[] payload) {
            var fields = AppleKeychainWire.fields(payload);
            try {
                assertEquals(session, AppleKeychainWire.number(fields, 2));
                if (fields.containsKey(4)) {
                    phoneRecord = AppleKeychainWire.data(fields, 4).clone();
                }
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
            var fields = AppleKeychainWire.fields(payload);
            try {
                session = AppleKeychainWire.number(fields, 2);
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
                byte[] token = sts.finishAuthentication(AppleKeychainWire.data(fields, 3), escrow);
                Arrays.fill(token, (byte) 0);
                sts.close();
                sts = null;
                return new AppleKeychainWire().number(1, 1).number(2, session).number(3, 1).bytes();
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

    private static final class Harness {
        final Context context = mock(Context.class);
        final KeyguardManager keyguard = mock(KeyguardManager.class);
        final PowerManager power = mock(PowerManager.class);
        final Handler handler = mock(Handler.class);
        final InMemorySharedPreferences prefs = new InMemorySharedPreferences();
        final InMemoryKeyStorage store = new InMemoryKeyStorage();
        final RecordingBridge bridge = new RecordingBridge();
        final AtomicBoolean connected = new AtomicBoolean(true);
        final AtomicLong now = new AtomicLong(500L); // Within first 5s after boot!
        final AtomicReference<Runnable> postedRetry = new AtomicReference<>();
        final AtomicReference<Runnable> removedRetry = new AtomicReference<>();
        final UUID pair = UUID.randomUUID();
        final UUID epoch = UUID.randomUUID();
        final OperationalSessionAccess host;

        Harness(File noBackupDir) {
            when(context.getNoBackupFilesDir()).thenReturn(noBackupDir);
            when(context.getSharedPreferences(PhoneUnlocksWatchController.PREFS, Context.MODE_PRIVATE))
                    .thenReturn(prefs);
            when(context.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
            when(context.getSystemService(PowerManager.class)).thenReturn(power);
            when(keyguard.isDeviceSecure()).thenReturn(true);
            when(keyguard.isDeviceLocked()).thenReturn(false);
            when(keyguard.isKeyguardLocked()).thenReturn(false);
            when(power.isInteractive()).thenReturn(true);

            doAnswer(inv -> {
                postedRetry.set(inv.getArgument(0));
                return true;
            }).when(handler).postDelayed(any(Runnable.class), anyLong());
            doAnswer(inv -> {
                removedRetry.set(inv.getArgument(0));
                return null;
            }).when(handler).removeCallbacks(any(Runnable.class));

            host = new OperationalSessionAccess() {
                @Override public Context context() { return context; }
                @Override public Handler handler() { return handler; }
                @Override public Executor commands() { return Runnable::run; }
                @Override public boolean stopping() { return false; }
                @Override public boolean connected() { return connected.get(); }
                @Override public UUID epoch() { return connected.get() ? epoch : null; }
                @Override public String pairing() { return pair.toString(); }
                @Override public BufferedWriter input() { return null; }
                @Override public BridgeIdentityStore identities() { return null; }
                @Override public void log(String line) { }
            };
        }
    }

    private void completeSetup(
            Harness h,
            PhoneUnlocksWatchController controller,
            WatchSim watch,
            IdsMessageProtectionIdentity watchIdentity) throws Exception {
        assertEquals("STARTED", controller.startSetup());
        assertEquals(NativePairedUnlockAction.setupPromptCommand(0), h.bridge.sentCommands.remove(0));

        // 1009 -> 109 (Class-A sealed)
        try (var e1009 = new BridgeApplicationEventCodec.Event(
                NativePhoneUnlocksWatch.CLASS_A_TOPIC,
                NativePhoneUnlocksWatch.CLASS_A_KEY_REQUEST,
                false,
                watch.classAKeyRequest())) {
            controller.receive(e1009);
        }
        assertEquals(1, h.bridge.sentCommands.size());
        String cmd109 = h.bridge.sentCommands.remove(0);
        assertEquals(NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, NativePhoneUnlocksWatch.commandType(cmd109));
        byte[] sealed109 = NativePhoneUnlocksWatch.commandPayload(cmd109);
        HealthDataEventCodec.requireEncryptedDictionary(sealed109);
        byte[] phoneClassAPublic = IdsMessageProtectionIdentity.parsePublicBundle(
                h.bridge.phoneIdentity.publicBundle()).get("A");
        byte[] plain109 = watchIdentity.decryptClassA(sealed109, phoneClassAPublic);
        byte[] keyless1002;
        try {
            keyless1002 = watch.onClassAKeyResponse(plain109);
        } finally {
            Arrays.fill(sealed109, (byte) 0);
            Arrays.fill(phoneClassAPublic, (byte) 0);
            Arrays.fill(plain109, (byte) 0);
        }

        // 1002 -> 101 -> 1003 -> 102
        try (var e1002 = new BridgeApplicationEventCodec.Event(
                NativePhoneUnlocksWatch.TOPIC, NativePhoneUnlocksWatch.SETUP_REQUEST, false, keyless1002)) {
            controller.receive(e1002);
        }
        String cmd101 = h.bridge.sentCommands.remove(0);
        assertEquals(NativePhoneUnlocksWatch.SETUP_SESSION_CREATED, NativePhoneUnlocksWatch.commandType(cmd101));
        byte[] payload101 = NativePhoneUnlocksWatch.commandPayload(cmd101);
        byte[] msg1003;
        try {
            msg1003 = watch.onSessionCreated(payload101);
        } finally {
            Arrays.fill(payload101, (byte) 0);
        }

        try (var e1003 = new BridgeApplicationEventCodec.Event(
                NativePhoneUnlocksWatch.TOPIC, NativePhoneUnlocksWatch.CREATE_ESCROW_SECRET, false, msg1003)) {
            controller.receive(e1003);
        }
        String cmd102 = h.bridge.sentCommands.remove(0);
        assertEquals(NativePhoneUnlocksWatch.SETUP_CREATE_RECORD, NativePhoneUnlocksWatch.commandType(cmd102));
        byte[] payload102 = NativePhoneUnlocksWatch.commandPayload(cmd102);
        try {
            watch.onCreateRecord(payload102);
        } finally {
            Arrays.fill(payload102, (byte) 0);
        }
        assertTrue(controller.enabled());
        assertFalse(controller.setupPending());
    }

    @Test
    public void startSetupChecksDeviceSecurityConnectionAndFailsFastOnPromptError() {
        Harness h = new Harness(tempDir);
        try (var controller = new PhoneUnlocksWatchController(
                h.host, h.pair, h.store, h.bridge, h.now::get, random)) {
            // Unsecured device must fail closed before checking connection.
            when(h.keyguard.isDeviceSecure()).thenReturn(false);
            assertEquals("INSECURE_DEVICE", controller.startSetup());
            assertTrue(h.bridge.sentCommands.isEmpty());

            // Secure device while disconnected must report NOT_CONNECTED.
            when(h.keyguard.isDeviceSecure()).thenReturn(true);
            assertEquals("NOT_CONNECTED", controller.startSetup());

            // Connected + secure arms setup and sends PAIRED_UNLOCK_SETUP_PROMPT:0.
            controller.transport(h.epoch);
            assertEquals("STARTED", controller.startSetup());
            assertTrue(controller.setupPending());
            assertEquals(List.of("PAIRED_UNLOCK_SETUP_PROMPT:0"), h.bridge.sentCommands);

            // Watch reporting 203 failure cancels setup pending immediately (no 120s wait).
            int beforeNotifies = h.bridge.stateNotified;
            controller.handleSetupPromptResult(false);
            assertFalse(controller.setupPending());
            assertEquals(beforeNotifies + 1, h.bridge.stateNotified);
        }
    }

    @Test
    public void classASealingFailureNeverCommitsKeysOrSendsUnsealed109() throws Exception {
        Harness h = new Harness(tempDir);
        h.bridge.failSeal = true; // Simulate missing Class-A peer identity.
        try (WatchSim watch = new WatchSim();
             var controller = new PhoneUnlocksWatchController(
                     h.host, h.pair, h.store, h.bridge, h.now::get, random)) {
            controller.transport(h.epoch);
            assertEquals("STARTED", controller.startSetup());
            h.bridge.sentCommands.clear();

            try (var e1009 = new BridgeApplicationEventCodec.Event(
                    NativePhoneUnlocksWatch.CLASS_A_TOPIC,
                    NativePhoneUnlocksWatch.CLASS_A_KEY_REQUEST,
                    false,
                    watch.classAKeyRequest())) {
                controller.receive(e1009);
            }
            assertEquals("Keys must NOT be persisted when Class-A sealing fails", 0, h.store.saveCount);
            assertTrue("Unsealed 109 bytes must NEVER be sent", h.bridge.sentCommands.isEmpty());
            assertFalse(controller.enabled());
        }
    }

    @Test
    public void failClosedGuardsLoopSuppressionAlreadyUnlockedAndBootWindow() throws Exception {
        Harness h = new Harness(tempDir);
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(random);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(random);
             WatchSim watch = new WatchSim();
             var controller = new PhoneUnlocksWatchController(
                     h.host, h.pair, h.store, h.bridge, h.now::get, random)) {
            h.bridge.phoneIdentity = phoneId;
            h.bridge.peerPublicBundle = IdsMessageProtectionIdentity.parsePublicBundle(watchId.publicBundle()).get("A");
            controller.transport(h.epoch);
            completeSetup(h, controller, watch, watchId);

            // Receiver registered with RECEIVER_EXPORTED once enabled.
            verify(h.context, atLeastOnce()).registerReceiver(
                    any(BroadcastReceiver.class), any(IntentFilter.class), eq(Context.RECEIVER_EXPORTED));

            // 1. Fail-closed: non-interactive screen must NOT trigger or post retries.
            when(h.power.isInteractive()).thenReturn(false);
            controller.onUserPresent();
            assertTrue(h.bridge.sentCommands.isEmpty());
            verify(h.handler, never()).postDelayed(any(Runnable.class), anyLong());

            // 2. Fail-closed: unsecured device must NOT trigger or post retries.
            when(h.power.isInteractive()).thenReturn(true);
            when(h.keyguard.isDeviceSecure()).thenReturn(false);
            controller.onUserPresent();
            assertTrue(h.bridge.sentCommands.isEmpty());
            verify(h.handler, never()).postDelayed(any(Runnable.class), anyLong());

            // 3. Watch -> Phone -> Watch 3s loop suppression.
            when(h.keyguard.isDeviceSecure()).thenReturn(true);
            h.now.set(10_500L);
            AndroidWatchUnlockAgent.setLastUnlockGrantedAtElapsedMsForTest(9_000L); // 1.5s ago
            controller.onUserPresent();
            assertTrue("Must suppress unlock within 3s of Watch-granted phone unlock",
                    h.bridge.sentCommands.isEmpty());

            // 4. Watch already-unlocked suppression (WATCH_LOCK_STATE == 1).
            h.now.set(15_000L); // > 3s after Watch grant
            byte[] unlockedState = new AppleKeychainWire().number(1, 1).number(2, 1).bytes();
            try (var eLock1 = new BridgeApplicationEventCodec.Event(
                    NativePhoneUnlocksWatch.TOPIC, NativePhoneUnlocksWatch.WATCH_LOCK_STATE, false, unlockedState)) {
                controller.receive(eLock1);
            }
            controller.onUserPresent();
            assertTrue("Must skip unlock when Watch last reported unlocked=1", h.bridge.sentCommands.isEmpty());

            // Watch reports locked (unlocked=0): clears already-unlocked state and cancels notice.
            int cancelledBefore = h.bridge.noticeCancelled;
            byte[] lockedState = new AppleKeychainWire().number(1, 1).number(2, 0).bytes();
            try (var eLock0 = new BridgeApplicationEventCodec.Event(
                    NativePhoneUnlocksWatch.TOPIC, NativePhoneUnlocksWatch.WATCH_LOCK_STATE, false, lockedState)) {
                controller.receive(eLock0);
            }
            assertEquals(cancelledBefore + 1, h.bridge.noticeCancelled);

            // 5. Keyguard still locked schedules pendingRetry, which transport(null) cancels!
            when(h.keyguard.isKeyguardLocked()).thenReturn(true);
            controller.onUserPresent();
            assertNotNull("Expected pending retry while keyguard locked", h.postedRetry.get());
            assertTrue(h.bridge.sentCommands.isEmpty());
            controller.transport(null);
            assertEquals("Disconnect must cancel pendingRetry", h.postedRetry.get(), h.removedRetry.get());

            // 6. Boot window (< 5s): fresh controller at elapsedRealtime=500ms MUST trigger first unlock!
            when(h.keyguard.isKeyguardLocked()).thenReturn(false);
            h.now.set(500L);
            AndroidWatchUnlockAgent.setLastUnlockGrantedAtElapsedMsForTest(Long.MIN_VALUE);
            controller.transport(h.epoch);
            controller.onUserPresent();
            assertEquals(1, h.bridge.sentCommands.size());
            String cmd103 = h.bridge.sentCommands.remove(0);
            assertEquals(NativePhoneUnlocksWatch.KEY_EXCHANGE_REQUEST, NativePhoneUnlocksWatch.commandType(cmd103));

            // Finish full unlock exchange (1004 -> 104 -> 1005) and verify notice + relock.
            byte[] payload103 = NativePhoneUnlocksWatch.commandPayload(cmd103);
            byte[] msg1004;
            try {
                msg1004 = watch.onKeyExchangeRequest(payload103);
            } finally {
                Arrays.fill(payload103, (byte) 0);
            }
            try (var e1004 = new BridgeApplicationEventCodec.Event(
                    NativePhoneUnlocksWatch.TOPIC, NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE, false, msg1004)) {
                controller.receive(e1004);
            }
            String cmd104 = h.bridge.sentCommands.remove(0);
            assertEquals(NativePhoneUnlocksWatch.AUTH_TOKEN, NativePhoneUnlocksWatch.commandType(cmd104));
            byte[] payload104 = NativePhoneUnlocksWatch.commandPayload(cmd104);
            byte[] msg1005;
            try {
                msg1005 = watch.onAuthToken(payload104);
            } finally {
                Arrays.fill(payload104, (byte) 0);
            }
            try (var e1005 = new BridgeApplicationEventCodec.Event(
                    NativePhoneUnlocksWatch.TOPIC, NativePhoneUnlocksWatch.SESSION_CONFIRMATION, false, msg1005)) {
                controller.receive(e1005);
            }
            assertEquals(1, h.bridge.noticeShown);

            // lockNow cancels notice and sends RELOCK (111).
            controller.lockNow();
            assertEquals(1, h.bridge.sentCommands.size());
            assertEquals(NativePhoneUnlocksWatch.RELOCK, NativePhoneUnlocksWatch.commandType(h.bridge.sentCommands.get(0)));
        }
    }

    @Test
    public void atomicSaveFailurePreservesPriorKeysAndDoesNotSendAuthToken() throws Exception {
        Harness h = new Harness(tempDir);
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(random);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(random);
             WatchSim watch = new WatchSim();
             var controller = new PhoneUnlocksWatchController(
                     h.host, h.pair, h.store, h.bridge, h.now::get, random)) {
            h.bridge.phoneIdentity = phoneId;
            h.bridge.peerPublicBundle = IdsMessageProtectionIdentity.parsePublicBundle(watchId.publicBundle()).get("A");
            controller.transport(h.epoch);
            completeSetup(h, controller, watch, watchId);

            // Start unlock (sends 103).
            h.now.set(10_000L);
            controller.onUserPresent();
            String cmd103 = h.bridge.sentCommands.remove(0);
            byte[] payload103 = NativePhoneUnlocksWatch.commandPayload(cmd103);
            byte[] msg1004;
            try {
                msg1004 = watch.onKeyExchangeRequest(payload103);
            } finally {
                Arrays.fill(payload103, (byte) 0);
            }

            // Force persistence failure when receiving 1004 (which wants to save pending escrow before 104).
            byte[] priorSnapshot = h.store.encoded.clone();
            h.store.failSave = true;
            try (var e1004 = new BridgeApplicationEventCodec.Event(
                    NativePhoneUnlocksWatch.TOPIC, NativePhoneUnlocksWatch.KEY_EXCHANGE_RESPONSE, false, msg1004)) {
                controller.receive(e1004);
            }
            assertTrue("AUTH_TOKEN (104) must NOT be sent if key save failed", h.bridge.sentCommands.isEmpty());
            assertTrue("Prior keys must remain enabled after failed save", controller.enabled());
            assertTrue(Arrays.equals(priorSnapshot, h.store.encoded));

            // After storage recovers, next unlock with prior keys still works cleanly!
            h.store.failSave = false;
            h.now.set(20_000L);
            controller.onUserPresent();
            assertEquals(1, h.bridge.sentCommands.size());
            assertEquals(NativePhoneUnlocksWatch.KEY_EXCHANGE_REQUEST,
                    NativePhoneUnlocksWatch.commandType(h.bridge.sentCommands.get(0)));
        }
    }

    @Test
    public void disconnectedDisableWorksWithoutConnectionAndWipesLocalStore() throws Exception {
        Harness h = new Harness(tempDir);
        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(random);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(random);
             WatchSim watch = new WatchSim();
             var controller = new PhoneUnlocksWatchController(
                     h.host, h.pair, h.store, h.bridge, h.now::get, random)) {
            h.bridge.phoneIdentity = phoneId;
            h.bridge.peerPublicBundle = IdsMessageProtectionIdentity.parsePublicBundle(watchId.publicBundle()).get("A");
            controller.transport(h.epoch);
            completeSetup(h, controller, watch, watchId);

            // Disconnect Watch.
            h.connected.set(false);
            controller.transport(null);
            h.bridge.sentCommands.clear();
            assertTrue("Offline status still reflects enabled keys on disk", controller.enabled());

            // Disable while disconnected -> returns STOPPED, wipes store, sends zero commands.
            assertEquals("STOPPED", controller.disable());
            assertEquals(1, h.store.deleteCount);
            assertFalse(controller.enabled());
            assertTrue("Must not send IDS DISABLE while disconnected", h.bridge.sentCommands.isEmpty());
        }
    }

    @Test
    public void forgetWipesFilesPreferencesNoticeAndActiveController() throws Exception {
        Harness h = new Harness(tempDir);
        PhoneUnlocksWatchController.setUnlockWhenWorn(h.context, true);
        assertTrue(PhoneUnlocksWatchController.unlockWhenWorn(h.context));

        File dir = new File(tempDir, "phone-unlocks-watch");
        assertTrue(dir.mkdirs());
        File base = new File(dir, h.pair + ".v1.aesgcm");
        File bak = new File(dir, h.pair + ".v1.aesgcm.bak");
        File tmp = new File(dir, h.pair + ".v1.aesgcm.tmp");
        for (File f : new File[]{base, bak, tmp}) {
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(new byte[PhoneUnlocksWatchController.Store.SEALED_SIZE]);
            }
            assertTrue(f.isFile());
        }

        try (IdsMessageProtectionIdentity phoneId = IdsMessageProtectionIdentity.generate(random);
             IdsMessageProtectionIdentity watchId = IdsMessageProtectionIdentity.generate(random);
             WatchSim watch = new WatchSim();
             var controller = new PhoneUnlocksWatchController(
                     h.host, h.pair, h.store, h.bridge, h.now::get, random)) {
            h.bridge.phoneIdentity = phoneId;
            h.bridge.peerPublicBundle = IdsMessageProtectionIdentity.parsePublicBundle(watchId.publicBundle()).get("A");
            controller.transport(h.epoch);
            completeSetup(h, controller, watch, watchId);
            assertTrue(controller.enabled());

            PhoneUnlocksWatchController.forget(h.context, h.pair);

            assertFalse(base.exists());
            assertFalse(bak.exists());
            assertFalse(tmp.exists());
            assertFalse(PhoneUnlocksWatchController.unlockWhenWorn(h.context));
            assertFalse(controller.enabled());
            assertTrue(h.store.deleteCount >= 1);
            verify(h.context, atLeastOnce()).unregisterReceiver(any(BroadcastReceiver.class));
        }
    }

    @Test
    public void androidWatchUnlockAgentChecksBothPermissionsAndWhitelistsPromptResults() {
        Context context = mock(Context.class);
        InMemorySharedPreferences prefs = new InMemorySharedPreferences();
        when(context.getSharedPreferences("watch-unlock", Context.MODE_PRIVATE)).thenReturn(prefs);

        // Prompt result strict whitelist
        assertEquals("", AndroidWatchUnlockAgent.lastPromptResult(context));
        for (String valid : new String[]{"", "ok", "credential", "connect", "failed"}) {
            AndroidWatchUnlockAgent.recordPromptResult(context, valid);
            assertEquals(valid, AndroidWatchUnlockAgent.lastPromptResult(context));
        }
        AndroidWatchUnlockAgent.recordPromptResult(context, "evil_injected_status");
        assertEquals("", AndroidWatchUnlockAgent.lastPromptResult(context));
        AndroidWatchUnlockAgent.recordPromptResult(context, "ok");
        AndroidWatchUnlockAgent.clearPromptResult(context);
        assertEquals("", AndroidWatchUnlockAgent.lastPromptResult(context));

        // androidUnlockPrivilege requires BOTH PROVIDE_TRUST_AGENT and WRITE_SECURE_SETTINGS.
        try (var agentStatic = org.mockito.Mockito.mockStatic(
                AndroidWatchUnlockAgent.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            agentStatic.when(AndroidWatchUnlockAgent::supported).thenReturn(true);

            when(context.checkSelfPermission("android.permission.PROVIDE_TRUST_AGENT"))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);
            when(context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS"))
                    .thenReturn(PackageManager.PERMISSION_DENIED);
            assertFalse(AndroidWatchUnlockAgent.hasUnlockPrivilege(context));

            when(context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS"))
                    .thenReturn(PackageManager.PERMISSION_GRANTED);
            assertTrue(AndroidWatchUnlockAgent.hasUnlockPrivilege(context));
        }
    }

    @Test
    public void sealedSizeMatchesContractFormula() {
        assertEquals(12 + NativePhoneUnlocksWatch.Keys.SIZE + 16, PhoneUnlocksWatchController.Store.SEALED_SIZE);
        assertEquals(307, PhoneUnlocksWatchController.Store.SEALED_SIZE);
    }

    @Test
    public void applyAlwaysWipesMessagePayloadsOnSuccessSaveFailureAndSealFailure() {
        Harness h = new Harness(tempDir);
        try (var controller = new PhoneUnlocksWatchController(
                h.host, h.pair, h.store, h.bridge, h.now::get, random)) {
            controller.transport(h.epoch);

            // 1. Seal failure on 109 wipes plaintext payload in finally.
            h.bridge.failSeal = true;
            byte[] plain109 = new byte[]{8, 1, 16, 42, 26, 4, 1, 2, 3, 4};
            var msg109 = new NativePhoneUnlocksWatch.Message(
                    NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE, plain109);
            assertFalse(controller.apply(new NativePhoneUnlocksWatch.Output(
                    List.of(msg109), null, false, "seal-fail")));
            assertTrue("Message payload must be zeroed on seal failure",
                    Arrays.equals(new byte[plain109.length], plain109));

            // 2. Normal send wipes message payload in finally.
            byte[] disablePayload = new byte[]{8, 1};
            var msgDisable = new NativePhoneUnlocksWatch.Message(
                    NativePhoneUnlocksWatch.DISABLE, disablePayload);
            assertTrue(controller.apply(new NativePhoneUnlocksWatch.Output(
                    List.of(msgDisable), null, false, "disable")));
            assertTrue("Message payload must be zeroed after send",
                    Arrays.equals(new byte[disablePayload.length], disablePayload));
        }
    }
}
