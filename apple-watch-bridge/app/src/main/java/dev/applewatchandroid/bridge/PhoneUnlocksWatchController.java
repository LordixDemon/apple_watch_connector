package dev.applewatchandroid.bridge;

import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.PowerManager;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.widget.RemoteViews;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Unlock with iPhone, phone side: unlocking this phone unlocks a worn, enrolled Apple Watch.
 *
 * <p>All cryptographic material stays pair-bound in Keystore-sealed backup-excluded storage and is
 * wiped in {@code finally} blocks. Outbound {@link NativePhoneUnlocksWatch#CLASS_A_KEY_RESPONSE}
 * ({@code 109}) is Class-A sealed before committing keys or sending over IDS.</p>
 */
final class PhoneUnlocksWatchController implements AutoCloseable {
    static final long MIN_RETRIGGER_MS = 5_000L;
    static final long UNLOCK_RECHECK_MS = 250L;
    static final int UNLOCK_RECHECKS = 8;
    static final long WATCH_UNLOCK_SUPPRESSION_MS = 3_000L;

    static final String PREFS = "phone-unlocks-watch";
    static final String KEY_WHEN_WORN = "unlockWhenWatchLocks";
    private static final String DIR_NAME = "phone-unlocks-watch";
    private static final String KEY_ALIAS_PREFIX = "apple-watch-bridge.phone-unlocks-watch.v1.";
    private static final String FILE_SUFFIX = ".v1.aesgcm";

    private static final Object ACTIVE_LOCK = new Object();
    private static PhoneUnlocksWatchController activeController;

    interface KeyStorage {
        NativePhoneUnlocksWatch.Keys load();
        void save(NativePhoneUnlocksWatch.Keys keys) throws Exception;
        void delete();
        boolean hasEnabledKeys();
    }

    interface TransportBridge {
        boolean sendCommand(String command, UUID requestId, UUID epoch);
        byte[] sealClassA(byte[] plaintext) throws Exception;
        void showUnlockedNotice(Context context);
        void cancelUnlockedNotice(Context context);
        void notifyStateChanged();
    }

    interface Clock {
        long elapsedRealtime();
    }

    private final OperationalSessionAccess host;
    private final UUID pair;
    private final KeyStorage store;
    private final TransportBridge bridge;
    private final Clock clock;
    private final SecureRandom random;

    private NativePhoneUnlocksWatch engine;
    private UUID epoch;
    private boolean hasTriggered;
    private long lastTrigger;
    private boolean receiverRegistered;
    private boolean storedEnabled;
    private int watchLastLockState = -1;
    private Runnable pendingRetry;
    private boolean closed;

    private final BroadcastReceiver phoneUnlocked = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                onUserPresent();
            }
        }
    };

    PhoneUnlocksWatchController(OperationalSessionAccess host, UUID pair) {
        this(host, pair, new Store(host.context(), pair), PRODUCTION_BRIDGE,
                SystemClock::elapsedRealtime, new SecureRandom());
    }

    PhoneUnlocksWatchController(
            OperationalSessionAccess host,
            UUID pair,
            KeyStorage store,
            TransportBridge bridge,
            Clock clock,
            SecureRandom random) {
        if (host == null || pair == null || store == null || bridge == null || clock == null || random == null) {
            throw new IllegalArgumentException("Missing PhoneUnlocksWatchController dependency");
        }
        this.host = host;
        this.pair = pair;
        this.store = store;
        this.bridge = bridge;
        this.clock = clock;
        this.random = random;
        this.storedEnabled = store.hasEnabledKeys();
        synchronized (ACTIVE_LOCK) {
            activeController = this;
        }
    }

    private static final TransportBridge PRODUCTION_BRIDGE = new TransportBridge() {
        @Override
        public boolean sendCommand(String command, UUID requestId, UUID epoch) {
            return OperationalWatchService.sendCommand(command, requestId, epoch);
        }

        @Override
        public byte[] sealClassA(byte[] plaintext) throws Exception {
            return OperationalWatchService.sealUnlockClassA(plaintext);
        }

        @Override
        public void showUnlockedNotice(Context context) {
            UnlockedNotice.show(context);
        }

        @Override
        public void cancelUnlockedNotice(Context context) {
            UnlockedNotice.cancel(context);
        }

        @Override
        public void notifyStateChanged() {
            CompanionBridgeService.notifyStateChanged();
        }
    };

    /** Called on (re)connect with the live modern transport epoch, and with null on disconnect. */
    synchronized void transport(UUID liveEpoch) {
        cancelPendingRetry();
        epoch = liveEpoch;
        watchLastLockState = -1;
        if (liveEpoch == null || closed) {
            if (engine != null) {
                engine.close();
                engine = null;
            }
            bridge.cancelUnlockedNotice(host.context());
            unregister();
            return;
        }
        if (engine == null) {
            NativePhoneUnlocksWatch.Keys loaded = store.load();
            storedEnabled = loaded != null && loaded.enabled();
            engine = new NativePhoneUnlocksWatch(loaded, random);
        }
        if (engine.enabled()) {
            register();
        } else {
            unregister();
        }
    }

    synchronized boolean enabled() {
        return engine != null ? engine.enabled() : storedEnabled;
    }

    synchronized boolean live() {
        return !closed && engine != null && epoch != null && host.connected() && !host.stopping();
    }

    synchronized boolean setupPending() {
        return !closed && engine != null && epoch != null && engine.setupPending(clock.elapsedRealtime());
    }

    static boolean isDeviceSecure(Context context) {
        if (context == null) return false;
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return keyguard != null && keyguard.isDeviceSecure();
    }

    /**
     * Fail-closed unlock precondition: screen on, device has a real lock screen, and keyguard is
     * completely dismissed and unlocked.
     */
    static boolean isSecureInteractiveUnlocked(Context context) {
        if (context == null) return false;
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return keyguard != null
                && power != null
                && keyguard.isDeviceSecure()
                && power.isInteractive()
                && !keyguard.isDeviceLocked()
                && !keyguard.isKeyguardLocked();
    }

    /**
     * Off (default) matches iPhone behavior: only unlocking this phone unlocks the Watch.
     * On also unlocks the Watch when it locks (placed on wrist) while this phone is already in use.
     */
    static boolean unlockWhenWorn(Context context) {
        if (context == null) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WHEN_WORN, false);
    }

    static boolean setUnlockWhenWorn(Context context, boolean value) {
        if (context == null) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_WHEN_WORN, value)
                .commit();
    }

    static boolean hasEnabledKeysOnDisk(Context context, UUID pair) {
        if (context == null || pair == null) return false;
        return new Store(context, pair).hasEnabledKeys();
    }

    /**
     * Starts Unlock-with-Phone setup: enforces device lock screen security, arms the state machine,
     * and asks watchOS to display its passcode confirmation prompt.
     */
    synchronized String startSetup() {
        if (!isDeviceSecure(host.context())) {
            log("setup refused: phone has no secure lock screen");
            return "INSECURE_DEVICE";
        }
        if (closed || engine == null || epoch == null || !host.connected() || host.stopping()) {
            log("setup refused: watch not connected");
            return "NOT_CONNECTED";
        }
        engine.armSetup(clock.elapsedRealtime());
        log("setup armed; asking the watch for its passcode");
        boolean queued = bridge.sendCommand(
                NativePairedUnlockAction.setupPromptCommand(0),
                UUID.randomUUID(),
                epoch);
        if (!queued) {
            engine.cancelSetup();
            log("setup prompt could not be queued");
            return "NOT_CONNECTED";
        }
        return "STARTED";
    }

    /** Fast-fail setup pending when watchOS reports paired-unlock prompt failure (203). */
    synchronized void handleSetupPromptResult(boolean ok) {
        if (closed || engine == null) return;
        if (!ok) {
            engine.cancelSetup();
            log("setup prompt failed on watch; cancelled setup pending");
            bridge.notifyStateChanged();
        } else {
            log("setup prompt acknowledged by watch");
        }
    }

    /**
     * Turns Unlock-with-Phone off. Always succeeds locally even when disconnected (wiping stored
     * keys, disabling the engine, cancelling any notice/retry); sends DISABLE to Watch only if
     * currently connected.
     */
    synchronized String disable() {
        cancelPendingRetry();
        bridge.cancelUnlockedNotice(host.context());
        unregister();
        watchLastLockState = -1;
        if (engine == null || epoch == null || !host.connected() || host.stopping()) {
            if (engine != null) {
                engine.close();
                engine = null;
            }
            store.delete();
            storedEnabled = false;
            log("disabled while disconnected; local keys removed");
            bridge.notifyStateChanged();
            return "STOPPED";
        }
        NativePhoneUnlocksWatch.Output out = engine.disable();
        boolean applied = apply(out);
        if (!applied) {
            // Fail closed: user explicitly turned off Unlock-with-Phone; wipe disk & engine state.
            store.delete();
            storedEnabled = false;
            engine.close();
            engine = new NativePhoneUnlocksWatch(null, random);
            byte[] disablePayload = new byte[]{8, 1};
            try {
                bridge.sendCommand(
                        NativePhoneUnlocksWatch.command(NativePhoneUnlocksWatch.DISABLE, disablePayload),
                        UUID.randomUUID(),
                        epoch);
            } catch (RuntimeException ignored) {
                // Local keys are already wiped.
            } finally {
                Arrays.fill(disablePayload, (byte) 0);
            }
            log("disabled with fallback key wipe");
        }
        bridge.notifyStateChanged();
        return "STOPPED";
    }

    /** Disables Unlock-with-Phone when OperationalWatchService is not running. */
    static void disableDisconnected(Context context) {
        if (context == null) return;
        UnlockedNotice.cancel(context);
        PhoneUnlocksWatchController current;
        synchronized (ACTIVE_LOCK) {
            current = activeController;
        }
        if (current != null) {
            current.disable();
            return;
        }
        String confirmed = context.getSharedPreferences("watch_operating_mode", Context.MODE_PRIVATE)
                .getString("owner_confirmed_pairing", null);
        UUID pairUuid = parseUuidOrNull(confirmed);
        if (pairUuid != null) {
            new Store(context, pairUuid).delete();
        } else {
            Store.deleteAllFilesAndAliases(context);
        }
    }

    /** Notification "Lock" button: immediately re-lock the Watch when connected. */
    synchronized void lockNow() {
        bridge.cancelUnlockedNotice(host.context());
        watchLastLockState = -1;
        if (closed || engine == null || epoch == null || !host.connected() || host.stopping()) {
            log("lock skipped: watch not connected");
            return;
        }
        apply(engine.relock());
    }

    synchronized void receive(BridgeApplicationEventCodec.Event event) {
        if (closed || engine == null || epoch == null || event == null || event.response) return;
        int type = event.protobufType;
        if (NativePhoneUnlocksWatch.CLASS_A_TOPIC.equals(event.topic)) {
            if (type != NativePhoneUnlocksWatch.CLASS_A_KEY_REQUEST) return;
        } else if (!NativePhoneUnlocksWatch.TOPIC.equals(event.topic)
                || (type != NativePhoneUnlocksWatch.RESET
                        && type != NativePhoneUnlocksWatch.DISABLE
                        && (type < NativePhoneUnlocksWatch.WATCH_LOCK_STATE
                                || type > NativePhoneUnlocksWatch.SESSION_CONFIRMATION))) {
            return;
        }
        byte[] payload = event.payload();
        try {
            int lockState = -1;
            if (type == NativePhoneUnlocksWatch.WATCH_LOCK_STATE) {
                lockState = NativePhoneUnlocksWatch.watchLockState(payload);
                if (lockState == 0 || lockState == 1) {
                    watchLastLockState = lockState;
                }
            }
            boolean wasEnabled = engine.enabled();
            NativePhoneUnlocksWatch.Output out = engine.receive(type, payload, clock.elapsedRealtime());
            boolean applied = apply(out);
            if (type == NativePhoneUnlocksWatch.SESSION_CONFIRMATION
                    && applied
                    && "watch unlocked".equals(out.log())) {
                watchLastLockState = 1;
                bridge.showUnlockedNotice(host.context());
            } else if (type == NativePhoneUnlocksWatch.WATCH_LOCK_STATE && lockState == 0) {
                bridge.cancelUnlockedNotice(host.context());
                if (unlockWhenWorn(host.context()) && isSecureInteractiveUnlocked(host.context())) {
                    trigger("watch locked while phone in use", false, 0);
                }
            }
            if (engine != null && wasEnabled != engine.enabled()) {
                bridge.notifyStateChanged();
            }
        } finally {
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    synchronized void onUserPresent() {
        trigger("phone unlocked", true, 0);
    }

    private void trigger(String why, boolean fromUserPresent, int attempt) {
        if (closed || engine == null || epoch == null || !engine.enabled() || !host.connected() || host.stopping()) {
            return;
        }
        Context context = host.context();
        KeyguardManager keyguard = context == null ? null : context.getSystemService(KeyguardManager.class);
        PowerManager power = context == null ? null : context.getSystemService(PowerManager.class);
        if (keyguard == null || power == null || !keyguard.isDeviceSecure()) {
            cancelPendingRetry();
            log("unlock skipped (" + why + "): phone has no secure lock screen");
            return;
        }
        if (!power.isInteractive()) {
            cancelPendingRetry();
            log("unlock skipped (" + why + "): screen not interactive");
            return;
        }
        long now = clock.elapsedRealtime();
        if (fromUserPresent) {
            long lastGranted = AndroidWatchUnlockAgent.lastUnlockGrantedAtElapsedMs();
            if (lastGranted != Long.MIN_VALUE
                    && now >= lastGranted
                    && now - lastGranted < WATCH_UNLOCK_SUPPRESSION_MS) {
                cancelPendingRetry();
                log("unlock skipped (" + why + "): phone just unlocked by watch");
                return;
            }
            if (watchLastLockState == 1) {
                cancelPendingRetry();
                log("unlock skipped (" + why + "): watch already unlocked");
                return;
            }
        }
        if (keyguard.isDeviceLocked() || keyguard.isKeyguardLocked()) {
            if (fromUserPresent && attempt < UNLOCK_RECHECKS) {
                cancelPendingRetry();
                final int nextAttempt = attempt + 1;
                Runnable retry = () -> {
                    synchronized (PhoneUnlocksWatchController.this) {
                        pendingRetry = null;
                        trigger(why, true, nextAttempt);
                    }
                };
                pendingRetry = retry;
                host.handler().postDelayed(retry, UNLOCK_RECHECK_MS);
            } else {
                log("unlock skipped (" + why + "): phone still locked");
            }
            return;
        }
        if (!isSecureInteractiveUnlocked(context)) {
            return;
        }
        if (hasTriggered && now - lastTrigger < MIN_RETRIGGER_MS) {
            log("unlock skipped (" + why + "): just tried");
            return;
        }
        hasTriggered = true;
        lastTrigger = now;
        log("unlock attempt: " + why);
        apply(engine.startUnlock(now));
    }

    synchronized boolean apply(NativePhoneUnlocksWatch.Output out) {
        if (out == null) return false;
        List<NativePhoneUnlocksWatch.Message> messages = out.messages();
        NativePhoneUnlocksWatch.Keys pending = out.pendingKeys();
        try {
            // Step 1: Validate & seal all outbound messages BEFORE persisting or committing keys.
            // If Class-A peer identity is missing or sealing fails for 109, do NOT commit keys
            // and do NOT transmit unsealed bytes.
            List<String> commands = new ArrayList<>(messages.size());
            List<Integer> types = new ArrayList<>(messages.size());
            for (NativePhoneUnlocksWatch.Message message : messages) {
                int type = message.type();
                if (type == NativePhoneUnlocksWatch.CLASS_A_KEY_RESPONSE) {
                    byte[] sealed = null;
                    try {
                        sealed = bridge.sealClassA(message.payload());
                        if (sealed == null || sealed.length == 0) {
                            throw new IllegalStateException("Class-A sealing returned empty payload");
                        }
                        commands.add(NativePhoneUnlocksWatch.command(type, sealed));
                        types.add(type);
                    } catch (Exception sealingFailed) {
                        if (pending != null && engine != null) {
                            engine.discardPendingKeys(pending);
                        }
                        log("Class-A sealing unavailable (" + sealingFailed.getClass().getSimpleName()
                                + "); keys not committed and step not sent");
                        return false;
                    } finally {
                        wipe(sealed);
                    }
                } else {
                    try {
                        commands.add(NativePhoneUnlocksWatch.command(message));
                        types.add(type);
                    } catch (RuntimeException invalid) {
                        if (pending != null && engine != null) {
                            engine.discardPendingKeys(pending);
                        }
                        log("outbound message validation failed; keys not committed and step not sent");
                        return false;
                    }
                }
            }

            // Step 2: Durable persistence MUST succeed before committing pendingKeys or sending.
            if (out.clearKeys()) {
                store.delete();
                storedEnabled = false;
            } else if (pending != null) {
                try {
                    store.save(pending);
                    if (engine != null) {
                        engine.commitSavedKeys(pending);
                        storedEnabled = engine.enabled();
                    } else {
                        pending.close();
                        storedEnabled = false;
                    }
                } catch (Exception saveFailed) {
                    if (engine != null) {
                        engine.discardPendingKeys(pending);
                    } else {
                        pending.close();
                    }
                    log("could not save keys (" + saveFailed.getClass().getSimpleName() + "); step not sent");
                    return false;
                }
            }

            // Step 3: Transmit validated/sealed outbound commands over IDS when connected.
            UUID liveEpoch = epoch;
            for (int i = 0; i < commands.size(); i++) {
                boolean queued = liveEpoch != null
                        && bridge.sendCommand(commands.get(i), UUID.randomUUID(), liveEpoch);
                if (!queued) {
                    log("type " + types.get(i) + " not queued");
                }
            }

            log(out.log());
            if (enabled()) {
                register();
            } else {
                unregister();
            }
            return true;
        } finally {
            for (NativePhoneUnlocksWatch.Message message : messages) {
                if (message != null) {
                    message.wipe();
                }
            }
        }
    }

    private void cancelPendingRetry() {
        if (pendingRetry != null) {
            host.handler().removeCallbacks(pendingRetry);
            pendingRetry = null;
        }
    }

    private void register() {
        if (receiverRegistered || closed) return;
        Context context = host.context();
        if (context == null) return;
        // ACTION_USER_PRESENT is a protected system broadcast delivered from System UI.
        context.registerReceiver(phoneUnlocked, new IntentFilter(Intent.ACTION_USER_PRESENT),
                Context.RECEIVER_EXPORTED);
        receiverRegistered = true;
    }

    private void unregister() {
        if (!receiverRegistered) return;
        try {
            Context context = host.context();
            if (context != null) {
                context.unregisterReceiver(phoneUnlocked);
            }
        } catch (IllegalArgumentException ignored) {
            // Receiver already unregistered.
        } finally {
            receiverRegistered = false;
        }
    }

    private synchronized void onForgotten() {
        cancelPendingRetry();
        watchLastLockState = -1;
        storedEnabled = false;
        if (engine != null) {
            engine.close();
            engine = null;
        }
        try {
            store.delete();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup of injected store.
        }
        bridge.cancelUnlockedNotice(host.context());
        unregister();
    }

    @Override
    public void close() {
        synchronized (ACTIVE_LOCK) {
            if (activeController == this) {
                activeController = null;
            }
        }
        synchronized (this) {
            closed = true;
            transport(null);
        }
    }

    /**
     * Permanently removes all Unlock-with-Phone key material, Keystore entry, preferences, notice,
     * and active in-memory controller state for {@code pair}.
     */
    static void forget(Context context, UUID pair) {
        if (context == null || pair == null) return;
        PhoneUnlocksWatchController matching = null;
        synchronized (ACTIVE_LOCK) {
            if (activeController != null && pair.equals(activeController.pair)) {
                matching = activeController;
            }
        }
        if (matching != null) {
            matching.onForgotten();
        }
        Store.forgetPair(context, pair);
        clearPreferences(context);
        UnlockedNotice.cancel(context);
    }

    /** Removes all Unlock-with-Phone state across pairing generation rotations. */
    static void forgetAll(Context context) {
        if (context == null) return;
        PhoneUnlocksWatchController current;
        synchronized (ACTIVE_LOCK) {
            current = activeController;
        }
        if (current != null) {
            current.onForgotten();
        }
        Store.deleteAllFilesAndAliases(context);
        clearPreferences(context);
        UnlockedNotice.cancel(context);
    }

    @SuppressLint("ApplySharedPref")
    private static void clearPreferences(Context context) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_WHEN_WORN)
                    .commit();
        } catch (RuntimeException ignored) {
            // Best-effort preference reset during unpair/generation cleanup.
        }
    }

    private static UUID parseUuidOrNull(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private void log(String line) {
        host.log("UNLOCK WATCH: " + line + "; key material logged=false.");
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** "Watch unlocked with this phone" heads-up banner with a Lock button. */
    static final class UnlockedNotice {
        static final String CHANNEL = "watch_unlocked";
        private static final String TAG = "watch-unlocked";
        static final long SHOW_MS = 10_000L;
        static final int LOCK_REQUEST_CODE = 111;

        static void show(Context context) {
            if (context == null) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL,
                    context.getString(R.string.unlocked_notice_channel),
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setSound(null, null);
            channel.enableVibration(false);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
            PendingIntent lock = PendingIntent.getService(
                    context,
                    LOCK_REQUEST_CODE,
                    new Intent(context, OperationalWatchService.class)
                            .setAction(OperationalWatchService.ACTION_LOCK_WATCH),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            RemoteViews view = new RemoteViews(context.getPackageName(), R.layout.unlocked_notice);
            view.setOnClickPendingIntent(R.id.unlocked_notice_lock, lock);
            Notification notice = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_watch_status)
                    .setContentTitle(context.getString(R.string.unlocked_notice_title))
                    .setColor(0xffff9f0a)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setAutoCancel(true)
                    .setTimeoutAfter(SHOW_MS)
                    .setStyle(new Notification.DecoratedCustomViewStyle())
                    .setCustomContentView(view)
                    .setCustomHeadsUpContentView(view)
                    .build();
            try {
                manager.notify(TAG, 1, notice);
            } catch (SecurityException ignored) {
                // Notification permission not granted.
            }
        }

        static void cancel(Context context) {
            if (context == null) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.cancel(TAG, 1);
            }
        }
    }

    /** Backup-excluded, pair-bound, Android Keystore AES-256-GCM sealed key storage. */
    static final class Store implements KeyStorage {
        static final int SEALED_SIZE = 12 + NativePhoneUnlocksWatch.Keys.SIZE + 16;
        private static final Object LOCK = new Object();

        private final File baseFile;
        private final File backupFile;
        private final File tempFile;
        private final String alias;
        private final byte[] scope;

        Store(Context context, UUID pair) {
            if (context == null || pair == null) {
                throw new IllegalArgumentException("Invalid PhoneUnlocksWatch store arguments");
            }
            File dir = new File(context.getNoBackupFilesDir(), DIR_NAME);
            baseFile = new File(dir, pair + FILE_SUFFIX);
            backupFile = new File(dir, pair + FILE_SUFFIX + ".bak");
            tempFile = new File(dir, pair + FILE_SUFFIX + ".tmp");
            alias = KEY_ALIAS_PREFIX + pair;
            scope = ("AppleWatchBridge/PhoneUnlocksWatch/v1/" + pair).getBytes(StandardCharsets.US_ASCII);
        }

        @Override
        public boolean hasEnabledKeys() {
            NativePhoneUnlocksWatch.Keys loaded = load();
            if (loaded == null) return false;
            try {
                return loaded.enabled();
            } finally {
                loaded.close();
            }
        }

        @Override
        public NativePhoneUnlocksWatch.Keys load() {
            synchronized (LOCK) {
                byte[] sealed = null;
                byte[] plain = null;
                try {
                    if (!baseFile.isFile()) {
                        return null;
                    }
                    sealed = readBounded(baseFile, SEALED_SIZE + 1);
                    if (sealed.length != SEALED_SIZE) {
                        throw new GeneralSecurityException("Invalid unlock-watch container size");
                    }
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, sealed, 0, 12));
                    cipher.updateAAD(scope);
                    plain = cipher.doFinal(sealed, 12, sealed.length - 12);
                    return NativePhoneUnlocksWatch.Keys.decode(plain);
                } catch (FileNotFoundException absent) {
                    return null;
                } catch (Exception unreadable) {
                    Log.w("WatchBridge", "UNLOCK WATCH store load unavailable; errorClass="
                            + unreadable.getClass().getSimpleName() + "; key material logged=false.");
                    return null;
                } finally {
                    wipe(sealed);
                    wipe(plain);
                }
            }
        }

        @Override
        public void save(NativePhoneUnlocksWatch.Keys keys) throws Exception {
            if (keys == null) {
                throw new IllegalArgumentException("Missing Unlock with iPhone keys");
            }
            synchronized (LOCK) {
                byte[] plain = keys.encode();
                byte[] iv = null;
                byte[] ciphertext = null;
                byte[] readback = null;
                byte[] decoded = null;
                boolean moved = false;
                try {
                    File parent = baseFile.getParentFile();
                    if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
                        throw new IOException("Unlock-watch directory unavailable");
                    }
                    chmodQuietly(parent, 0700);
                    SecretKey secretKey = key(true);
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.ENCRYPT_MODE, secretKey);
                    cipher.updateAAD(scope);
                    iv = cipher.getIV();
                    if (iv == null || iv.length != 12) {
                        throw new GeneralSecurityException("Invalid unlock-watch nonce");
                    }
                    ciphertext = cipher.doFinal(plain);
                    if (iv.length + ciphertext.length != SEALED_SIZE) {
                        throw new GeneralSecurityException("Unexpected unlock-watch container size");
                    }
                    zeroAndDelete(tempFile);
                    try (FileOutputStream output = new FileOutputStream(tempFile)) {
                        fchmodQuietly(output, 0600);
                        output.write(iv);
                        output.write(ciphertext);
                        output.flush();
                        output.getFD().sync();
                    }
                    // Readback verification before replacing any existing committed key file.
                    readback = readBounded(tempFile, SEALED_SIZE + 1);
                    if (readback.length != SEALED_SIZE) {
                        throw new GeneralSecurityException("Unlock-watch readback size mismatch");
                    }
                    Cipher verify = Cipher.getInstance("AES/GCM/NoPadding");
                    verify.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, readback, 0, 12));
                    verify.updateAAD(scope);
                    decoded = verify.doFinal(readback, 12, readback.length - 12);
                    if (!MessageDigest.isEqual(plain, decoded)) {
                        throw new GeneralSecurityException("Unlock-watch readback mismatch");
                    }
                    try {
                        Files.move(tempFile.toPath(), baseFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException fallback) {
                        Files.move(tempFile.toPath(), baseFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                    moved = true;
                    chmodQuietly(baseFile, 0600);
                    zeroAndDelete(backupFile);
                } finally {
                    if (!moved) {
                        zeroAndDelete(tempFile);
                    }
                    wipe(plain);
                    wipe(iv);
                    wipe(ciphertext);
                    wipe(readback);
                    wipe(decoded);
                }
            }
        }

        @Override
        public void delete() {
            synchronized (LOCK) {
                try {
                    deleteKeystoreAlias(alias);
                } finally {
                    zeroAndDelete(baseFile);
                    zeroAndDelete(backupFile);
                    zeroAndDelete(tempFile);
                }
            }
        }

        static void forgetPair(Context context, UUID pair) {
            new Store(context, pair).delete();
        }

        static void deleteAllFilesAndAliases(Context context) {
            synchronized (LOCK) {
                try {
                    KeyStore keystore = KeyStore.getInstance("AndroidKeyStore");
                    keystore.load(null);
                    Enumeration<String> aliases = keystore.aliases();
                    List<String> matching = new ArrayList<>();
                    while (aliases.hasMoreElements()) {
                        String entry = aliases.nextElement();
                        if (entry != null && entry.startsWith(KEY_ALIAS_PREFIX)) {
                            matching.add(entry);
                        }
                    }
                    for (String entry : matching) {
                        try {
                            keystore.deleteEntry(entry);
                        } catch (Exception ignored) {
                            // Continue cleaning remaining entries.
                        }
                    }
                } catch (Exception ignored) {
                    // Continue wiping files on disk even if Keystore is unavailable.
                } finally {
                    File noBackup = context.getNoBackupFilesDir();
                    if (noBackup != null) {
                        File dir = new File(noBackup, DIR_NAME);
                        File[] files = dir.listFiles();
                        if (files != null) {
                            for (File file : files) {
                                zeroAndDelete(file);
                            }
                        }
                    }
                }
            }
        }

        private SecretKey key(boolean create) throws Exception {
            KeyStore keystore = KeyStore.getInstance("AndroidKeyStore");
            keystore.load(null);
            if (keystore.getKey(alias, null) instanceof SecretKey existing) {
                return existing;
            }
            if (!create) {
                throw new GeneralSecurityException("Unlock-watch sealing key unavailable");
            }
            if (keystore.containsAlias(alias)) {
                throw new IllegalStateException("Unlock-watch sealing key alias already exists");
            }
            KeyGenerator generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(
                    alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build());
            return generator.generateKey();
        }

        private static void deleteKeystoreAlias(String alias) {
            try {
                KeyStore keystore = KeyStore.getInstance("AndroidKeyStore");
                keystore.load(null);
                if (keystore.containsAlias(alias)) {
                    keystore.deleteEntry(alias);
                }
            } catch (Exception ignored) {
                // Best-effort Keystore deletion; files are still wiped in finally.
            }
        }

        private static byte[] readBounded(File file, int limit) throws IOException {
            try (FileInputStream input = new FileInputStream(file)) {
                return input.readNBytes(limit);
            }
        }

        private static void zeroAndDelete(File file) {
            if (file == null || !file.exists()) return;
            try {
                if (file.isFile()) {
                    long len = file.length();
                    if (len > 0 && len <= SEALED_SIZE * 16L) {
                        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                            byte[] zeros = new byte[(int) Math.min(4096L, len)];
                            long remaining = len;
                            while (remaining > 0) {
                                int chunk = (int) Math.min(zeros.length, remaining);
                                raf.write(zeros, 0, chunk);
                                remaining -= chunk;
                            }
                        } catch (IOException ignored) {
                            // Still attempt file deletion.
                        }
                    }
                }
            } catch (SecurityException ignored) {
                // Still attempt file deletion.
            }
            file.delete();
        }

        private static void chmodQuietly(File file, int mode) {
            try {
                Os.chmod(file.getPath(), mode);
            } catch (ErrnoException | LinkageError ignored) {
                // Best-effort POSIX permission enforcement.
            }
        }

        private static void fchmodQuietly(FileOutputStream output, int mode) {
            try {
                Os.fchmod(output.getFD(), mode);
            } catch (IOException | ErrnoException | LinkageError ignored) {
                // Best-effort POSIX permission enforcement.
            }
        }
    }
}
