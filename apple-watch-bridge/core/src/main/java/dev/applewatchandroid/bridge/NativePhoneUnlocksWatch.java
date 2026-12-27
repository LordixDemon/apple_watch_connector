package dev.applewatchandroid.bridge;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Phone side of watchOS "Unlock with iPhone" ({@code sharingd SDUnlockKeyManager}) over
 * {@code com.apple.private.alloy.continuity.auth} (and Class-A key exchange over
 * {@code com.apple.private.alloy.continuity.auth.classa}).
 *
 * <p>Atomic persistence contract: {@link Output#pendingKeys()} carries staged keys without
 * mutating or closing this engine's active {@code keys}. Callers MUST persist
 * {@link Output#pendingKeys()} first, then invoke {@link #commitSavedKeys(Keys)} on success (before
 * transmitting {@link Output#messages()}) or {@link #discardPendingKeys(Keys)} on save failure.</p>
 */
final class NativePhoneUnlocksWatch implements AutoCloseable {
    static final String TOPIC = NativePairedUnlockStatus.TOPIC;
    static final String CLASS_A_TOPIC = NativeAutoUnlockEnvelope.TOPIC;
    static final int PHONE_KEY_CLASS = 9;
    static final int WATCH_KEY_CLASS = 11;
    static final String COMMAND_PREFIX = "PHONE_UNLOCKS_WATCH:";

    // Outbound (phone -> watch) protobuf types.
    static final int DISABLE = 2;
    static final int SETUP_SESSION_CREATED = 101;
    static final int SETUP_CREATE_RECORD = 102;
    static final int KEY_EXCHANGE_REQUEST = 103;
    static final int AUTH_TOKEN = 104;
    static final int CLASS_A_KEY_RESPONSE = 109;
    static final int RELOCK = 111;

    // Inbound (watch -> phone) protobuf types.
    static final int RESET = 1;
    static final int WATCH_LOCK_STATE = 1001;
    static final int SETUP_REQUEST = 1002;
    static final int CREATE_ESCROW_SECRET = 1003;
    static final int KEY_EXCHANGE_RESPONSE = 1004;
    static final int SESSION_CONFIRMATION = 1005;
    static final int CLASS_A_KEY_REQUEST = 1009;

    static final long SETUP_WINDOW_MS = 120_000L;
    static final long STEP_TIMEOUT_MS = 45_000L;
    static final int MAX_PAYLOAD = 1024;
    static final int MAX_CLASS_A_PAYLOAD = 4096;

    record Message(int type, byte[] payload) {
        void wipe() {
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
        }

        @Override
        public String toString() {
            return "PhoneUnlocksWatchMessage[type=" + type + ", valuesRedacted=true]";
        }
    }

    static String command(Message message) {
        if (message == null) {
            throw invalid();
        }
        return command(message.type(), message.payload());
    }

    static String command(int type, byte[] payload) {
        requireOutbound(type, payload);
        return COMMAND_PREFIX + type + ":" + Base64.getEncoder().encodeToString(payload);
    }

    static int commandType(String command) {
        int type = parseCommandTypeUnvalidated(command);
        byte[] payload = commandPayload(command, type);
        Arrays.fill(payload, (byte) 0);
        return type;
    }

    static byte[] commandPayload(String command) {
        int type = parseCommandTypeUnvalidated(command);
        return commandPayload(command, type);
    }

    private static int parseCommandTypeUnvalidated(String command) {
        if (command == null || !command.startsWith(COMMAND_PREFIX)) {
            throw invalid();
        }
        int colon = command.indexOf(':', COMMAND_PREFIX.length());
        if (colon <= COMMAND_PREFIX.length() || colon - COMMAND_PREFIX.length() > 3) {
            throw invalid();
        }
        String digits = command.substring(COMMAND_PREFIX.length(), colon);
        if (digits.charAt(0) == '0') {
            throw invalid();
        }
        int type = 0;
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                throw invalid();
            }
            type = type * 10 + (c - '0');
        }
        return type;
    }

    private static byte[] commandPayload(String command, int type) {
        int maxBytes = maxOutboundPayloadLength(type);
        String prefix = COMMAND_PREFIX + type + ":";
        if (!command.startsWith(prefix)) {
            throw invalid();
        }
        String encoded = command.substring(prefix.length());
        int maxEncoded = ((maxBytes + 2) / 3) * 4;
        if (encoded.isEmpty() || encoded.length() > maxEncoded) {
            throw invalid();
        }
        byte[] payload = Base64.getDecoder().decode(encoded);
        try {
            requireOutbound(type, payload);
            return payload;
        } catch (Throwable failure) {
            Arrays.fill(payload, (byte) 0);
            throw failure;
        }
    }

    private static int maxOutboundPayloadLength(int type) {
        if (type == CLASS_A_KEY_RESPONSE) {
            return MAX_CLASS_A_PAYLOAD;
        }
        if (isPlainOutboundType(type)) {
            return MAX_PAYLOAD;
        }
        throw invalid();
    }

    private static boolean isPlainOutboundType(int type) {
        return type == DISABLE
                || type == SETUP_SESSION_CREATED
                || type == SETUP_CREATE_RECORD
                || type == KEY_EXCHANGE_REQUEST
                || type == AUTH_TOKEN
                || type == RELOCK;
    }

    /** Wire topic for a validated outbound protobuf type. */
    static String topic(int type) {
        if (type == CLASS_A_KEY_RESPONSE) {
            return CLASS_A_TOPIC;
        }
        if (isPlainOutboundType(type)) {
            return TOPIC;
        }
        throw invalid();
    }

    static void requireOutbound(int type, byte[] payload) {
        if (payload == null || payload.length == 0) {
            throw invalid();
        }
        if (type == CLASS_A_KEY_RESPONSE) {
            if (payload.length > MAX_CLASS_A_PAYLOAD) {
                throw invalid();
            }
            HealthDataEventCodec.requireEncryptedDictionary(payload);
            return;
        }
        if (!isPlainOutboundType(type) || payload.length > MAX_PAYLOAD) {
            throw invalid();
        }
        Map<Integer, List<Object>> fields = AppleKeychainWire.fields(payload);
        try {
            switch (type) {
                case DISABLE, RELOCK -> {
                    if (!fields.keySet().equals(Set.of(1)) || AppleKeychainWire.number(fields, 1) != 1) {
                        throw invalid();
                    }
                }
                case SETUP_SESSION_CREATED -> {
                    if (!(fields.keySet().equals(Set.of(1, 2, 3)) || fields.keySet().equals(Set.of(1, 2, 3, 4)))
                            || AppleKeychainWire.number(fields, 1) != 1) {
                        throw invalid();
                    }
                    requireSessionId(AppleKeychainWire.number(fields, 2));
                    if (AppleKeychainWire.data(fields, 3).length != 36) {
                        throw invalid();
                    }
                    if (fields.containsKey(4)) {
                        requirePhoneRecord(AppleKeychainWire.data(fields, 4));
                    }
                }
                case SETUP_CREATE_RECORD -> {
                    if (!fields.keySet().equals(Set.of(1, 2, 4))
                            || AppleKeychainWire.number(fields, 1) != 1) {
                        throw invalid();
                    }
                    requireSessionId(AppleKeychainWire.number(fields, 2));
                    if (AppleKeychainWire.data(fields, 4).length != 68) {
                        throw invalid();
                    }
                }
                case KEY_EXCHANGE_REQUEST -> {
                    if (!fields.keySet().equals(Set.of(1, 2, 3, 4))
                            || AppleKeychainWire.number(fields, 1) != 1
                            || AppleKeychainWire.number(fields, 3) != 1) {
                        throw invalid();
                    }
                    requireSessionId(AppleKeychainWire.number(fields, 2));
                    if (AppleKeychainWire.data(fields, 4).length != 36) {
                        throw invalid();
                    }
                }
                case AUTH_TOKEN -> {
                    if (!fields.keySet().equals(Set.of(1, 2, 3))
                            || AppleKeychainWire.number(fields, 1) != 1) {
                        throw invalid();
                    }
                    requireSessionId(AppleKeychainWire.number(fields, 2));
                    if (AppleKeychainWire.data(fields, 3).length != 102) {
                        throw invalid();
                    }
                }
                default -> throw invalid();
            }
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
    }

    /**
     * Parses inbound {@link #WATCH_LOCK_STATE} ({@code 1001}) unlocked flag:
     * {@code 0} (locked), {@code 1} (unlocked), or {@code -1} (absent/malformed).
     */
    static int watchLockState(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD) {
            return -1;
        }
        Map<Integer, List<Object>> fields;
        try {
            fields = AppleKeychainWire.fields(payload);
        } catch (IllegalArgumentException malformed) {
            return -1;
        }
        try {
            long unlocked = optionalNumber(fields, 2, -1);
            return unlocked == 0 || unlocked == 1 ? (int) unlocked : -1;
        } catch (IllegalArgumentException malformed) {
            return -1;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
    }

    /**
     * Persistent key bundle ({@value #SIZE} bytes fixed binary layout):
     * {@code [1B version=1][106B phoneLtk][73B watchLtk][1B hasEscrow + 32B escrow]
     * [1B hasPrevious + 32B previous][1B hasPending + 32B pending]}.
     * Absent 32-byte slots are zero-filled.
     */
    static final class Keys implements AutoCloseable {
        static final int SIZE = 279;
        private static final byte VERSION = 1;
        private static final int OFFSET_PHONE = 1;
        private static final int OFFSET_WATCH = 107;
        private static final int OFFSET_ESCROW = 180;
        private static final int OFFSET_PREVIOUS = 213;
        private static final int OFFSET_PENDING = 246;

        private final NativeAutoUnlockLocalKey phone;
        private final byte[] watchRecord;
        private final byte[] escrow;
        private final byte[] previous;
        private final byte[] pending;
        private boolean closed;

        Keys(NativeAutoUnlockLocalKey phone, byte[] watchRecord, byte[] escrow, byte[] previous, byte[] pending) {
            if (phone == null) {
                throw invalid();
            }
            byte[] record = phone.record();
            try {
                requirePhoneRecord(record);
            } finally {
                Arrays.fill(record, (byte) 0);
            }
            requireWatchRecord(watchRecord);
            requireSecret(escrow);
            requireSecret(previous);
            requireSecret(pending);
            byte[] watchCopy = null;
            byte[] escrowCopy = null;
            byte[] previousCopy = null;
            byte[] pendingCopy = null;
            try {
                watchCopy = watchRecord.clone();
                escrowCopy = escrow == null ? null : escrow.clone();
                previousCopy = previous == null ? null : previous.clone();
                pendingCopy = pending == null ? null : pending.clone();
            } catch (Throwable failure) {
                wipeArrays(watchCopy, escrowCopy, previousCopy, pendingCopy);
                throw failure;
            }
            this.phone = phone;
            this.watchRecord = watchCopy;
            this.escrow = escrowCopy;
            this.previous = previousCopy;
            this.pending = pendingCopy;
        }

        byte[] encode() {
            requireOpen();
            byte[] local = phone.encode();
            byte[] out = null;
            boolean ok = false;
            try {
                out = new byte[SIZE];
                out[0] = VERSION;
                System.arraycopy(local, 0, out, OFFSET_PHONE, 106);
                System.arraycopy(watchRecord, 0, out, OFFSET_WATCH, 73);
                putSlot(out, OFFSET_ESCROW, escrow);
                putSlot(out, OFFSET_PREVIOUS, previous);
                putSlot(out, OFFSET_PENDING, pending);
                ok = true;
                return out;
            } finally {
                Arrays.fill(local, (byte) 0);
                if (!ok && out != null) {
                    Arrays.fill(out, (byte) 0);
                }
            }
        }

        static Keys decode(byte[] bytes) {
            if (bytes == null || bytes.length != SIZE || bytes[0] != VERSION) {
                throw invalid();
            }
            byte[] local = null;
            byte[] watch = null;
            byte[] escrow = null;
            byte[] previous = null;
            byte[] pending = null;
            NativeAutoUnlockLocalKey phone = null;
            try {
                local = Arrays.copyOfRange(bytes, OFFSET_PHONE, OFFSET_WATCH);
                watch = Arrays.copyOfRange(bytes, OFFSET_WATCH, OFFSET_ESCROW);
                escrow = readSlot(bytes, OFFSET_ESCROW);
                previous = readSlot(bytes, OFFSET_PREVIOUS);
                pending = readSlot(bytes, OFFSET_PENDING);
                phone = NativeAutoUnlockLocalKey.decode(local);
                Keys keys = new Keys(phone, watch, escrow, previous, pending);
                phone = null;
                return keys;
            } finally {
                if (phone != null) {
                    phone.close();
                }
                wipeArrays(local, watch, escrow, previous, pending);
            }
        }

        /** Same long-term identity with updated secrets; newly created key is closed on any Throwable. */
        Keys with(byte[] nextEscrow, byte[] nextPrevious, byte[] nextPending) {
            requireOpen();
            byte[] local = phone.encode();
            NativeAutoUnlockLocalKey copy = null;
            try {
                copy = NativeAutoUnlockLocalKey.decode(local);
                Keys updated = new Keys(copy, watchRecord, nextEscrow, nextPrevious, nextPending);
                copy = null;
                return updated;
            } finally {
                Arrays.fill(local, (byte) 0);
                if (copy != null) {
                    copy.close();
                }
            }
        }

        /** Distinct non-null escrow candidates to attempt, primary first. */
        List<byte[]> candidates() {
            requireOpen();
            List<byte[]> out = new ArrayList<>(3);
            try {
                for (byte[] value : new byte[][]{escrow, previous, pending}) {
                    if (value == null) {
                        continue;
                    }
                    boolean seen = false;
                    for (byte[] other : out) {
                        seen |= MessageDigest.isEqual(other, value);
                    }
                    if (!seen) {
                        out.add(value.clone());
                    }
                }
                return out;
            } catch (Throwable failure) {
                wipeList(out);
                throw failure;
            }
        }

        boolean enabled() {
            return !closed && escrow != null;
        }

        boolean hasAnySecret() {
            return !closed && (escrow != null || previous != null || pending != null);
        }

        NativeAutoUnlockLocalKey phoneKey() {
            requireOpen();
            byte[] local = phone.encode();
            try {
                return NativeAutoUnlockLocalKey.decode(local);
            } finally {
                Arrays.fill(local, (byte) 0);
            }
        }

        byte[] watchRecord() {
            requireOpen();
            return watchRecord.clone();
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException("Unlock with iPhone keys closed");
            }
        }

        private static void putSlot(byte[] out, int at, byte[] value) {
            if (value == null) {
                return;
            }
            out[at] = 1;
            System.arraycopy(value, 0, out, at + 1, 32);
        }

        private static byte[] readSlot(byte[] in, int at) {
            byte flag = in[at];
            if (flag == 0) {
                for (int i = 1; i <= 32; i++) {
                    if (in[at + i] != 0) {
                        throw invalid();
                    }
                }
                return null;
            }
            if (flag == 1) {
                return Arrays.copyOfRange(in, at + 1, at + 33);
            }
            throw invalid();
        }

        private static void requireSecret(byte[] value) {
            if (value != null && value.length != 32) {
                throw invalid();
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            phone.close();
            wipeArrays(watchRecord, escrow, previous, pending);
        }

        @Override
        public String toString() {
            return "PhoneUnlocksWatchKeys[valuesRedacted=true]";
        }
    }

    /**
     * Step result. When {@code pendingKeys} is non-null, persist it and call
     * {@link #commitSavedKeys(Keys)} before transmitting {@code messages} (or
     * {@link #discardPendingKeys(Keys)} if saving fails).
     */
    record Output(List<Message> messages, Keys pendingKeys, boolean clearKeys, String log) {
        static Output none(String log) {
            return new Output(List.of(), null, false, log);
        }
    }

    private final SecureRandom random;
    private Keys keys;
    private Keys pendingCommit;
    private boolean pendingCommitFromUnlock;
    private long setupArmedUntil;

    // Pending setup exchange.
    private long setupSession = -1;
    private long setupDeadline;
    private NativeAutoUnlockLocalKey setupPhone;
    private byte[] setupWatch;
    private NativeAutoUnlockStsSession setupSts;

    // Pending unlock exchange.
    private long unlockSession = -1;
    private long unlockDeadline;
    private NativeAutoUnlockStsSession unlockSts;
    private byte[] unlockNext;
    private byte[] unlockSecret;
    private List<byte[]> unlockCandidates = List.of();
    private int unlockTry;
    private boolean unlockAwaitingConfirmation;

    NativePhoneUnlocksWatch(Keys stored, SecureRandom random) {
        if (random == null) {
            throw invalid();
        }
        this.random = random;
        this.keys = stored;
    }

    boolean enabled() {
        return keys != null && keys.enabled();
    }

    /** Accept one Watch-initiated setup during the next window. */
    void armSetup(long nowMs) {
        setupArmedUntil = nowMs + SETUP_WINDOW_MS;
    }

    /** Cancel an armed/in-flight setup immediately (e.g. on Watch setup failure). */
    void cancelSetup() {
        setupArmedUntil = 0;
        clearSetup();
    }

    boolean setupPending(long nowMs) {
        return !enabled() && nowMs < setupArmedUntil;
    }

    /**
     * Commits {@code saved} returned in {@link Output#pendingKeys()} after durable storage
     * succeeds, replacing and closing the previous active keys.
     */
    void commitSavedKeys(Keys saved) {
        if (saved == null) {
            return;
        }
        if (saved != pendingCommit) {
            throw new IllegalArgumentException("Unrecognized pending Unlock with iPhone keys");
        }
        pendingCommit = null;
        pendingCommitFromUnlock = false;
        if (keys != null && keys != saved) {
            keys.close();
        }
        keys = saved;
        if (keys.enabled()) {
            setupArmedUntil = 0;
        }
    }

    /**
     * Discards {@code pending} returned in {@link Output#pendingKeys()} after a storage failure,
     * closing {@code pending} and leaving active {@code keys} untouched.
     */
    void discardPendingKeys(Keys pending) {
        if (pending == null) {
            return;
        }
        if (pending == pendingCommit) {
            boolean fromUnlock = pendingCommitFromUnlock;
            pendingCommit = null;
            pendingCommitFromUnlock = false;
            if (fromUnlock) {
                clearUnlockAll();
            }
        }
        if (pending != keys) {
            pending.close();
        }
    }

    /** Start one unlock attempt right after the phone itself was securely unlocked. */
    Output startUnlock(long nowMs) {
        if (!enabled()) {
            return Output.none("not set up");
        }
        if (unlockSession >= 0 && nowMs < unlockDeadline) {
            return Output.none("unlock already in flight");
        }
        clearUnlockAll();
        unlockCandidates = keys.candidates();
        if (unlockCandidates.isEmpty()) {
            return Output.none("not set up");
        }
        unlockTry = 0;
        return beginUnlock(nowMs);
    }

    private Output beginUnlock(long nowMs) {
        clearUnlockAttempt();
        unlockSecret = unlockCandidates.get(unlockTry).clone();
        unlockSession = sessionId();
        unlockDeadline = nowMs + STEP_TIMEOUT_MS;
        byte[] seed = null;
        byte[] first = null;
        try {
            seed = keys.phone.seed();
            unlockSts = new NativeAutoUnlockStsSession(
                    NativeAutoUnlockStsSession.Role.INITIATOR, seed, keys.watchRecord, random);
            first = unlockSts.start();
            byte[] payload = new AppleKeychainWire()
                    .number(1, 1)
                    .number(2, unlockSession)
                    .number(3, 1)
                    .data(4, first)
                    .bytes();
            return new Output(List.of(new Message(KEY_EXCHANGE_REQUEST, payload)), null, false, "unlock requested");
        } catch (RuntimeException failed) {
            clearUnlockAll();
            return Output.none("unlock could not start");
        } finally {
            wipeArrays(seed, first);
        }
    }

    /** Re-lock the Watch immediately. Keys are unchanged. */
    Output relock() {
        clearUnlockAll();
        if (!enabled()) {
            return Output.none("lock ignored; not set up");
        }
        return new Output(List.of(new Message(RELOCK, new byte[]{8, 1})), null, false, "lock sent");
    }

    /** Turn Unlock with iPhone off while retaining long-term keys on disk once committed. */
    Output disable() {
        setupArmedUntil = 0;
        clearSetup();
        clearUnlockAll();
        if (keys == null) {
            return new Output(List.of(new Message(DISABLE, new byte[]{8, 1})), null, true, "disable sent");
        }
        if (!keys.hasAnySecret()) {
            return new Output(List.of(new Message(DISABLE, new byte[]{8, 1})), null, false, "disable sent");
        }
        Keys identity = stagePendingCommit(keys.with(null, null, null), false);
        return new Output(List.of(new Message(DISABLE, new byte[]{8, 1})), identity, false, "disable sent");
    }

    Output receive(int type, byte[] payload, long nowMs) {
        Map<Integer, List<Object>> fields;
        try {
            fields = AppleKeychainWire.fields(payload == null ? new byte[0] : payload);
        } catch (RuntimeException malformed) {
            return Output.none("type " + type + " malformed");
        }
        try {
            return switch (type) {
                case CLASS_A_KEY_REQUEST -> classAKeyRequest(fields, nowMs);
                case SETUP_REQUEST -> setupRequest(fields, nowMs);
                case CREATE_ESCROW_SECRET -> createEscrowSecret(fields, nowMs);
                case KEY_EXCHANGE_RESPONSE -> keyExchangeResponse(fields, nowMs);
                case SESSION_CONFIRMATION -> sessionConfirmation(fields, nowMs);
                case WATCH_LOCK_STATE -> Output.none("watch reports unlocked=" + optionalNumber(fields, 2, -1));
                case RESET -> reset(fields);
                case DISABLE -> watchDisabled();
                default -> Output.none("type " + type + " ignored");
            };
        } catch (RuntimeException rejected) {
            return Output.none("type " + type + " rejected");
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
    }

    private Output classAKeyRequest(Map<Integer, List<Object>> fields, long nowMs) {
        if (nowMs >= setupArmedUntil) {
            return Output.none("key request ignored; not armed");
        }
        if (optionalNumber(fields, 1, 1) != 1) {
            return Output.none("key request ignored; version");
        }
        long session = requireSessionId(AppleKeychainWire.number(fields, 2));
        byte[] watch = AppleKeychainWire.data(fields, 3);
        requireWatchRecord(watch);
        clearSetup();
        clearUnlockAll();
        NativeAutoUnlockLocalKey phone = NativeAutoUnlockLocalKey.generate(random, PHONE_KEY_CLASS);
        Keys identity;
        try {
            identity = new Keys(phone, watch, null, null, null);
            phone = null;
        } finally {
            if (phone != null) {
                phone.close();
            }
        }
        stagePendingCommit(identity, false);
        byte[] record = identity.phone.record();
        try {
            // Field 4 (errorCode) must stay absent; watchOS fails on its presence even when 0.
            byte[] reply = new AppleKeychainWire()
                    .number(1, 1)
                    .number(2, session)
                    .data(3, record)
                    .bytes();
            return new Output(List.of(new Message(CLASS_A_KEY_RESPONSE, reply)), identity, false, "long-term keys exchanged");
        } finally {
            Arrays.fill(record, (byte) 0);
        }
    }

    private Output setupRequest(Map<Integer, List<Object>> fields, long nowMs) {
        if (nowMs >= setupArmedUntil) {
            return Output.none("setup request ignored; not armed");
        }
        if (optionalNumber(fields, 1, 1) != 1) {
            return Output.none("setup request ignored; version");
        }
        long session = requireSessionId(AppleKeychainWire.number(fields, 2));
        boolean freshKeys = fields.containsKey(3);
        if (!freshKeys && keys == null) {
            return Output.none("setup request ignored; no long-term keys");
        }
        clearSetup();
        clearUnlockAll();
        setupSession = session;
        setupDeadline = nowMs + STEP_TIMEOUT_MS;
        byte[] seed = null;
        byte[] record = null;
        byte[] first = null;
        try {
            if (freshKeys) {
                byte[] watch = AppleKeychainWire.data(fields, 3);
                requireWatchRecord(watch);
                setupWatch = watch.clone();
                setupPhone = NativeAutoUnlockLocalKey.generate(random, PHONE_KEY_CLASS);
            } else {
                setupWatch = keys.watchRecord();
                setupPhone = keys.phoneKey();
            }
            seed = setupPhone.seed();
            record = setupPhone.record();
            setupSts = new NativeAutoUnlockStsSession(
                    NativeAutoUnlockStsSession.Role.INITIATOR, seed, setupWatch, random);
            first = setupSts.start();
            var reply = new AppleKeychainWire()
                    .number(1, 1)
                    .number(2, session)
                    .data(3, first);
            if (freshKeys) {
                reply.data(4, record);
            }
            return new Output(List.of(new Message(SETUP_SESSION_CREATED, reply.bytes())), null, false, "setup session created");
        } catch (RuntimeException failure) {
            clearSetup();
            throw failure;
        } finally {
            wipeArrays(seed, record, first);
        }
    }

    private Output createEscrowSecret(Map<Integer, List<Object>> fields, long nowMs) {
        if (setupSts == null || nowMs > setupDeadline) {
            clearSetup();
            return Output.none("escrow secret ignored; no setup");
        }
        if (AppleKeychainWire.number(fields, 2) != setupSession) {
            return Output.none("escrow secret ignored; other session");
        }
        long session = setupSession;
        byte[] reply = AppleKeychainWire.data(fields, 3);
        try (var finish = setupSts.finish(reply)) {
            byte[] escrow = finish.peerSecret();
            byte[] packet = finish.packet();
            try {
                Keys next = new Keys(setupPhone, setupWatch, escrow, null, null);
                setupPhone = null; // ownership transferred to next
                stagePendingCommit(next, false);
                byte[] payload = new AppleKeychainWire()
                        .number(1, 1)
                        .number(2, session)
                        .data(4, packet)
                        .bytes();
                return new Output(List.of(new Message(SETUP_CREATE_RECORD, payload)), next, false, "setup record sent");
            } finally {
                wipeArrays(escrow, packet);
            }
        } finally {
            clearSetup();
        }
    }

    private Output keyExchangeResponse(Map<Integer, List<Object>> fields, long nowMs) {
        if (unlockSts == null || unlockAwaitingConfirmation) {
            return Output.none("key exchange ignored; no unlock");
        }
        if (nowMs > unlockDeadline) {
            clearUnlockAll();
            return Output.none("key exchange ignored; expired");
        }
        if (AppleKeychainWire.number(fields, 2) != unlockSession) {
            return Output.none("key exchange ignored; other session");
        }
        if (optionalNumber(fields, 4, 0) != 0) {
            return retryOrFail(nowMs, "watch reported key failure");
        }
        byte[] reply = AppleKeychainWire.data(fields, 3);
        try (var finish = unlockSts.finishEscrow(reply, unlockSecret)) {
            unlockSts = null;
            unlockNext = finish.peerSecret();
            unlockAwaitingConfirmation = true;
            // Persist the watch's freshly offered secret in pending before transmitting AUTH_TOKEN.
            // Keep keys.escrow as primary until sessionConfirmation confirms a fallback candidate;
            // if a non-primary, non-previous candidate (the old pending slot) is being tried, keep
            // it in the previous slot so a crash before 1005 never loses it.
            boolean tryingPrimary = MessageDigest.isEqual(keys.escrow, unlockSecret);
            boolean tryingPrevious = keys.previous != null && MessageDigest.isEqual(keys.previous, unlockSecret);
            byte[] keptPrevious = (tryingPrimary || tryingPrevious) ? keys.previous : unlockSecret;
            Keys pending = stagePendingCommit(keys.with(keys.escrow, keptPrevious, unlockNext), true);
            byte[] packet = finish.packet();
            try {
                byte[] payload = new AppleKeychainWire()
                        .number(1, 1)
                        .number(2, unlockSession)
                        .data(3, packet)
                        .bytes();
                return new Output(List.of(new Message(AUTH_TOKEN, payload)), pending, false, "auth token sent");
            } finally {
                Arrays.fill(packet, (byte) 0);
            }
        } catch (RuntimeException rejected) {
            clearUnlockAll();
            return Output.none("watch reply failed verification");
        }
    }

    private Output sessionConfirmation(Map<Integer, List<Object>> fields, long nowMs) {
        if (!unlockAwaitingConfirmation || AppleKeychainWire.number(fields, 2) != unlockSession) {
            return Output.none("confirmation ignored; other session");
        }
        if (nowMs > unlockDeadline) {
            clearUnlockAll();
            return Output.none("confirmation ignored; expired");
        }
        if (optionalNumber(fields, 3, 0) != 1) {
            return retryOrFail(nowMs, "watch refused the token");
        }
        // Only promote and persist when a fallback candidate succeeded; when the proven primary
        // escrow succeeded unchanged, skip the redundant keystore write.
        Keys promoted = null;
        if (keys != null && keys.enabled() && unlockSecret != null
                && !MessageDigest.isEqual(keys.escrow, unlockSecret)) {
            promoted = stagePendingCommit(keys.with(unlockSecret, keys.escrow, keys.pending), false);
        }
        clearUnlockAll();
        return new Output(List.of(), promoted, false, "watch unlocked");
    }

    private Output retryOrFail(long nowMs, String reason) {
        clearUnlockAttempt();
        if (++unlockTry >= unlockCandidates.size()) {
            clearUnlockAll();
            return Output.none(reason + "; giving up");
        }
        Output retry = beginUnlock(nowMs);
        return new Output(retry.messages(), null, false, reason + "; retrying with secret " + (unlockTry + 1));
    }

    private Output reset(Map<Integer, List<Object>> fields) {
        long session = optionalNumber(fields, 2, -1);
        long reason = optionalNumber(fields, 3, -1);
        if (session == unlockSession || session < 0) {
            clearUnlockAll();
        }
        if (session == setupSession || session < 0) {
            clearSetup();
        }
        return Output.none("watch reset session; reason=" + reason);
    }

    private Output watchDisabled() {
        setupArmedUntil = 0;
        clearSetup();
        clearUnlockAll();
        if (keys == null || !keys.hasAnySecret()) {
            return Output.none("watch reports Unlock with iPhone off");
        }
        Keys identity = stagePendingCommit(keys.with(null, null, null), false);
        return new Output(List.of(), identity, false, "watch turned Unlock with iPhone off");
    }

    private Keys stagePendingCommit(Keys next, boolean fromUnlock) {
        if (pendingCommit != null && pendingCommit != keys) {
            pendingCommit.close();
        }
        pendingCommit = next;
        pendingCommitFromUnlock = fromUnlock;
        return next;
    }

    private long sessionId() {
        long id;
        do {
            id = random.nextInt(Integer.MAX_VALUE);
        } while (id == 0);
        return id;
    }

    private static long requireSessionId(long session) {
        if (session < 0 || session > 0xffffffffL) {
            throw invalid();
        }
        return session;
    }

    private static long optionalNumber(Map<Integer, List<Object>> fields, int field, long fallback) {
        return fields.containsKey(field) ? AppleKeychainWire.number(fields, field) : fallback;
    }

    private static void requirePhoneRecord(byte[] record) {
        byte[] pub = NativeAutoUnlockKeyCodec.publicKey(record);
        Arrays.fill(pub, (byte) 0);
        if (record[38] != PHONE_KEY_CLASS) {
            throw invalid();
        }
    }

    private static void requireWatchRecord(byte[] record) {
        byte[] pub = NativeAutoUnlockKeyCodec.publicKey(record);
        Arrays.fill(pub, (byte) 0);
        if (record[38] != WATCH_KEY_CLASS) {
            throw invalid();
        }
    }

    private void clearSetup() {
        if (setupSts != null) {
            setupSts.close();
        }
        if (setupPhone != null) {
            setupPhone.close();
        }
        if (setupWatch != null) {
            Arrays.fill(setupWatch, (byte) 0);
        }
        setupSts = null;
        setupPhone = null;
        setupWatch = null;
        setupSession = -1;
        setupDeadline = 0;
    }

    /** Clears per-attempt state only; preserves {@code unlockCandidates} for {@link #retryOrFail}. */
    private void clearUnlockAttempt() {
        if (unlockSts != null) {
            unlockSts.close();
        }
        wipeArrays(unlockNext, unlockSecret);
        unlockSts = null;
        unlockNext = null;
        unlockSecret = null;
        unlockSession = -1;
        unlockDeadline = 0;
        unlockAwaitingConfirmation = false;
    }

    /** Clears per-attempt state AND wipes/empties every 32-byte candidate in {@code unlockCandidates}. */
    private void clearUnlockAll() {
        clearUnlockAttempt();
        wipeList(unlockCandidates);
        unlockCandidates = List.of();
        unlockTry = 0;
    }

    private static void wipeArrays(byte[]... arrays) {
        for (byte[] array : arrays) {
            if (array != null) {
                Arrays.fill(array, (byte) 0);
            }
        }
    }

    private static void wipeList(List<byte[]> values) {
        if (values == null) {
            return;
        }
        for (byte[] value : values) {
            if (value != null) {
                Arrays.fill(value, (byte) 0);
            }
        }
    }

    @Override
    public void close() {
        setupArmedUntil = 0;
        clearSetup();
        clearUnlockAll();
        if (pendingCommit != null && pendingCommit != keys) {
            pendingCommit.close();
        }
        pendingCommit = null;
        pendingCommitFromUnlock = false;
        if (keys != null) {
            keys.close();
        }
        keys = null;
    }

    @Override
    public String toString() {
        return "NativePhoneUnlocksWatch[valuesRedacted=true]";
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Unlock with iPhone state");
    }
}
