package dev.applewatchandroid.bridge;

import android.annotation.SuppressLint;
import static dev.applewatchandroid.bridge.HalTransportSession.StopRequested;
import android.hardware.bluetooth.IBluetoothHci;
import android.hardware.bluetooth.Status;
import android.os.Build;
import android.os.FileObserver;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Explicit root-side owner of the standard VINTF Bluetooth HCI HAL.
 *
 * <p>This class is launched with {@code app_process}; it is never an Android
 * component and is not started at boot. It refuses to run unless the target,
 * root UID, and disabled stock Bluetooth state all match.</p>
 */
public final class RootBluetoothHalHost extends ProtocolHost {
    private static final String HAL_INSTANCE =
            "android.hardware.bluetooth.IBluetoothHci/default";
    private static final long HAL_LOOKUP_TIMEOUT_MS = 10_000;
    RootBluetoothHalHost() {
    }

    public static void main(String[] args) {
        int exitStatus = runForCoordinator(args);
        if (exitStatus != 0) {
            System.exit(exitStatus);
        }
    }

    // DeskClock suppresses its running-timer notification while its activity is visible.
    // Watch the parent so a preferences-file replacement does not detach the observer.
    private static FileObserver observeClockPreferences() {
        var files = ProtocolPaths.files();
        var source = RootWorldClockSource.resolvePreferencesSource(files);
        if (source == null || source.getParent() == null || !source.getParent().toFile().isDirectory()) return null;
        String filename = source.getFileName().toString();
        var observer = new FileObserver(source.getParent().toFile(),
                FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String path) {
                if (filename.equals(path)) System.out.println(WorldClockSourceIpc.PREFERENCES_CHANGED);
            }
        };
        observer.startWatching();
        return observer;
    }

    static int runForCoordinator(String[] args) {
        return runForCoordinator(args, null);
    }

    /**
     * Runs the Watch protocol on {@code sharedController} (a logical port of
     * the root shared-HCI broker, Android Bluetooth left ON) or, when null, on
     * an exclusively owned AIDL/HIDL HAL with Android Bluetooth OFF.
     */
    static int runForCoordinator(String[] args, BluetoothController sharedController) {
        AtomicBoolean stopRequested = new AtomicBoolean();
        BlockingQueue<char[]> pinInputs =
                new LinkedBlockingQueue<>(1);
        BlockingQueue<Boolean> bondStoreResults =
                new LinkedBlockingQueue<>(1);
        BlockingQueue<Boolean> pairingSessionStoreResults =
                new LinkedBlockingQueue<>(1);
        BlockingQueue<byte[]> localIdentityRecords =
                new LinkedBlockingQueue<>(1);
        BlockingQueue<byte[]> localIdsPublicRecords = new LinkedBlockingQueue<>(1);
        BlockingQueue<byte[]> restoredPairingSessionRecords =
                new LinkedBlockingQueue<>(1);
        BlockingQueue<byte[]> opticalCodes = new LinkedBlockingQueue<>(1);
        BlockingQueue<OutboundAppMessage> outboundAppMessages =
                new LinkedBlockingQueue<>(32);
        HalTransportSession session = null;
        FileObserver clockObserver = null;
        Thread cleanupHook = null;
        java.io.RandomAccessFile ownershipFile = null;
        java.nio.channels.FileLock ownershipLock = null;
        boolean operationalMode = false;
        int exitStatus = 0;
        try {
            validateInvocation(args);
            NativeFacePackageAccess.installPlatformPreparer(AndroidNativeFacePackageAccess::prepare);
            SoftwareUpdateSession.installTermsFilePreparer(AndroidNativeFacePackageAccess::prepareFile);
            WatchConnectivityResourceAccess.installPlatformPreparer(AndroidNativeFacePackageAccess::prepareWcResource);
            HalHostArguments invocation = HalHostArguments.parse(args);
            setStrategyPolicy(invocation.strategyPolicy);
            if (invocation.strategyPolicy.includesExperimental()) {
                log("[EXPERIMENTAL] Pairing strategies enabled via CLI: strategies="
                        + invocation.strategyPolicy.toCsv()
                        + "; modern Strategy 4 remains highest priority.");
            }
            operationalMode = invocation.operationalPairing != null;
            if (sharedController == null) {
                ownershipFile = new java.io.RandomAccessFile(HAL_LOCK_PATH, "rw");
                ownershipLock = acquireExclusiveLease(ownershipFile);
            } else if (!operationalMode || !sharedController.sharesController()) {
                throw new HostException("Shared controller requires the saved operational pair");
            }
            boolean recoveryOnly =
                    isSmpRecoveryInvocation(args);
            HalCommandReader.start(
                    stopRequested,
                    pinInputs,
                    bondStoreResults,
                    pairingSessionStoreResults,
                    localIdentityRecords,
                    localIdsPublicRecords,
                    restoredPairingSessionRecords,
                    opticalCodes,
                    outboundAppMessages);
            log("TARGET OK: manufacturer=" + Build.MANUFACTURER
                    + " model=" + Build.MODEL
                    + " fingerprint=" + Build.FINGERPRINT);
            log("ROOT UID OK: uid=" + Process.myUid() + ".");
            BluetoothController controller;
            if (sharedController == null) {
                requireStockBluetoothOff();
                log("STOCK BLUETOOTH OFF: raw HAL ownership may begin.");
                controller = openBluetoothController();
            } else {
                log("SHARED CONTROLLER: Android Bluetooth remains enabled; physical HAL belongs to the root broker.");
                controller = sharedController;
            }
            boolean commitAuthorized =
                    isCommitAuthorized(args);
            log("ROOT HAL START: commitAuthorized=" + commitAuthorized);
            session = new HalTransportSession(
                    controller,
                    stopRequested,
                    pinInputs,
                    bondStoreResults,
                    pairingSessionStoreResults,
                    localIdentityRecords,
                    localIdsPublicRecords,
                    restoredPairingSessionRecords,
                    outboundAppMessages,
                    commitAuthorized,
                    invocation.operationalPairing);
            if (invocation.opticalPairing) {
                byte[] opticalPayload = opticalCodes.poll(10, TimeUnit.SECONDS);
                if (opticalPayload == null) throw new HostException("Optical input was not supplied");
                try { session.configureOpticalPairing(opticalPayload); }
                finally { Arrays.fill(opticalPayload, (byte) 0); }
            }
            HalTransportSession cleanupTarget = session;
            cleanupHook = new Thread(
                    cleanupTarget::cleanup,
                    "apple-watch-hal-shutdown");
            Runtime.getRuntime().addShutdownHook(cleanupHook);

            if (operationalMode) {
                try { clockObserver = observeClockPreferences(); }
                catch (RuntimeException unavailable) { log("Clock preferences observer unavailable."); }
            }
            session.initialize();
            session.runTransportHandshake(recoveryOnly);
            if (recoveryOnly) {
                log("RESULT: PASS — stale Watch SMP transaction received "
                        + "a standard Pairing Failed/Unspecified Reason "
                        + "recovery PDU; no IKE, OOB, DHKey, LTK, bond, "
                        + "or activation material was created.");
            } else if (invocation.operationalPairing != null) {
                log("RESULT: STOPPED — operational session ended; setup replay attempted=false.");
            } else if (session.legacyPairingCompleted()) {
                log("RESULT: PASS — [EXPERIMENTAL LEGACY] Apple Watch legacy pairing/reconnect milestone completed "
                        + "(SMP bond + AWP2 session record persisted; secret bytes logged=false).");
            } else if (commitAuthorized && (!session.setupCompleted())) {
                exitStatus = 2;
                log("RESULT: INCOMPLETE — transport returned before verified Watch setup and reconnect completion.");
            } else if (commitAuthorized) {
                log("RESULT: PASS — pairing IKE, bidirectional Apple private "
                        + "OOB notifies, Bluetooth LE Secure Connections "
                        + "OOB authentication, link encryption, identity "
                        + "key distribution, BT_CL normal handoff, "
                        + "Class D/Class C, IDS full-property snapshot, "
                        + "IsPaired commit, observed activation result, "
                        + "NanoRegistry Normal, PairedSync, and Carousel Clock "
                        + "barriers completed; Bluetooth and NetworkRelay "
                        + "continuity material persisted only as Android-Keystore "
                        + "AES-GCM ciphertext; secret bytes logged=false.");
            } else {
                log("RESULT: PASS — pairing IKE, bidirectional Apple private "
                        + "OOB notifies, Bluetooth LE Secure Connections "
                        + "OOB authentication, link encryption, identity "
                        + "key distribution, BT_CL normal handoff, and "
                        + "ordinary Class D/Class C, IDS and full-property "
                        + "pre-commit barriers completed; Bluetooth and "
                        + "NetworkRelay continuity material persisted only "
                        + "as Android-Keystore AES-GCM ciphertext; "
                        + "secret bytes logged=false.");
            }
        } catch (StopRequested expected) {
            if (operationalMode) {
                log("RESULT: STOPPED — owner ended operational connection; setup replay attempted=false.");
            } else if (session != null
                    && session.readyForCleanStop()) {
                log("RESULT: PASS — READY_TO_COMMIT_IS_PAIRED normal-link "
                        + "session stopped cleanly after local STOP; "
                        + "IsPaired/setup/activation commit attempted=false.");
            } else {
                exitStatus = 2;
                log("RESULT: STOPPED — local STOP requested cleanup before "
                        + "the IDS control/Class-D/Class-C barrier.");
            }
        } catch (Throwable error) {
            exitStatus = 1;
            log("RESULT: FAIL — "
                    + error.getClass().getSimpleName()
                    + ": "
                    + safeMessage(error));
        } finally {
            if (clockObserver != null) clockObserver.stopWatching();
            if (session != null) {
                session.cleanup();
            }
            if (cleanupHook != null) {
                try {
                    Runtime.getRuntime().removeShutdownHook(
                            cleanupHook);
                } catch (IllegalStateException ignored) {
                    // VM shutdown already owns the idempotent cleanup hook.
                }
            }
            byte[] pendingIdentity;
            while ((pendingIdentity =
                    localIdentityRecords.poll()) != null) {
                Arrays.fill(pendingIdentity, (byte) 0);
            }
            while ((pendingIdentity = localIdsPublicRecords.poll()) != null) {
                Arrays.fill(pendingIdentity, (byte) 0);
            }
            while ((pendingIdentity = opticalCodes.poll()) != null) Arrays.fill(pendingIdentity, (byte) 0);
            if (ownershipLock != null) {
                try { ownershipLock.close(); } catch (IOException ignored) { }
            }
            if (ownershipFile != null) {
                try { ownershipFile.close(); } catch (IOException ignored) { }
            }
        }
        return exitStatus;
    }

    static final String HAL_LOCK_PATH = "/data/local/tmp/apple-watch-bridge-hal.lock";

    /**
     * The persistent shared-HCI server holds the same lease. When Android
     * Bluetooth was turned OFF under it, exclusive mode asks it to stop (it
     * restores the vendor HAL registration) and waits for the lease.
     */
    private static java.nio.channels.FileLock acquireExclusiveLease(java.io.RandomAccessFile file)
            throws IOException, HostException, InterruptedException {
        java.nio.channels.FileLock lock = file.getChannel().tryLock();
        if (lock != null) return lock;
        // Never tear down a shared server that is still carrying Android's own Bluetooth.
        requireStockBluetoothOff();
        if (!RootSharedHciControl.requestStop()) {
            throw new HostException("Another bridge root process owns the HAL lease");
        }
        log("SHARED HCI SERVER STOP REQUESTED: exclusive HAL ownership is waiting for its lease.");
        long deadline = SystemClock.elapsedRealtime() + 45_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(250);
            lock = file.getChannel().tryLock();
            if (lock != null) return lock;
        }
        throw new HostException("Shared HCI server did not release the HAL lease");
    }

    private static void validateInvocation(String[] args) throws HostException {
        try {
            HalHostArguments.parse(args);
        } catch (IllegalArgumentException invalid) {
            throw new HostException(invalid.getMessage());
        }
        if (Process.myUid() != 0) {
            throw new HostException(
                    "Root HAL host requires uid=0; observed uid="
                            + Process.myUid());
        }
    }

    private static boolean isSmpRecoveryInvocation(
            String[] args) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            if ("--recover-stale-smp".equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCommitAuthorized(
            String[] args) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            if ("--commit-is-paired".equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private static void requireStockBluetoothOff()
            throws IOException, InterruptedException, HostException {
        java.lang.Process settings = new ProcessBuilder(
                "/system/bin/settings",
                "get",
                "global",
                "bluetooth_on")
                .redirectErrorStream(true)
                .start();
        String value;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        settings.getInputStream(),
                        StandardCharsets.UTF_8))) {
            value = reader.readLine();
        }
        int status = settings.waitFor();
        if (status != 0 || !"0".equals(value == null ? "" : value.trim())) {
            throw new HostException(
                    "Refusing HAL ownership: settings global bluetooth_on="
                            + value
                            + " exit="
                            + status);
        }
        warnIfBleScanAlwaysEnabled();
    }

    private static void warnIfBleScanAlwaysEnabled() {
        try {
            java.lang.Process settings = new ProcessBuilder(
                    "/system/bin/settings",
                    "get",
                    "global",
                    "ble_scan_always_enabled")
                    .redirectErrorStream(true)
                    .start();
            String value;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(
                            settings.getInputStream(),
                            StandardCharsets.UTF_8))) {
                value = reader.readLine();
            }
            int status = settings.waitFor();
            if (status == 0 && "1".equals(value == null ? "" : value.trim())) {
                log("HAL PRECONDITION WARNING: settings global ble_scan_always_enabled=1 "
                        + "(Android Location Bluetooth scanning is enabled); stock Bluetooth/CHRE "
                        + "may keep the controller in STATE_BLE_ON and trigger HCI 0x0C errors. "
                        + "Disable Settings -> Location -> Location services -> Bluetooth scanning "
                        + "if scan setup fails.");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
            // Diagnostic only; do not block HAL ownership if settings lookup is unavailable.
        }
    }

    private static BluetoothController openBluetoothController() throws HostException, IOException {
        if (isAidlHalDeclared()) {
            IBinder binder = waitForHalBinder();
            if (binder != null) {
                IBluetoothHci hci = IBluetoothHci.Stub.asInterface(binder);
                if (hci == null) {
                    throw new HostException("Cannot create IBluetoothHci proxy");
                }
                log("HAL BINDER FOUND (AIDL): " + HAL_INSTANCE + ".");
                return new AndroidBluetoothController(hci);
            }
        } else {
            log("AIDL Bluetooth HCI HAL is not declared; trying HIDL fallback.");
        }
        HidlBluetoothController hidl = HidlBluetoothController.openOrNull();
        if (hidl != null) {
            log("HAL BINDER FOUND (HIDL): " + HidlBluetoothController.HCI_DESCRIPTOR + "/default.");
            return hidl;
        }
        throw new HostException(
                "No Bluetooth HCI HAL found (neither AIDL "
                        + HAL_INSTANCE
                        + " nor HIDL "
                        + HidlBluetoothController.HCI_DESCRIPTOR
                        + "/default)");
    }

    @SuppressLint({
            "BlockedPrivateApi",
            "PrivateApi"
    })
    static boolean isAidlHalDeclared() {
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            Method declared = serviceManager.getDeclaredMethod("isDeclared", String.class);
            declared.setAccessible(true);
            Object result = declared.invoke(null, HAL_INSTANCE);
            return !(result instanceof Boolean) || (Boolean) result;
        } catch (Throwable ignored) {
            // Fall back to waiting for the AIDL binder directly when isDeclared is unavailable.
            return true;
        }
    }

    @SuppressLint({
            "BlockedPrivateApi",
            "PrivateApi"
    }) // Intentional root app_process bridge; guarded at runtime.
    private static IBinder waitForHalBinder() throws HostException {
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "apple-watch-hal-lookup");
            thread.setDaemon(true);
            return thread;
        });
        try {
            Future<IBinder> future = executor.submit(() -> {
                Class<?> serviceManager = Class.forName("android.os.ServiceManager");
                Method waitMethod = serviceManager.getDeclaredMethod(
                        "waitForDeclaredService",
                        String.class);
                waitMethod.setAccessible(true);
                return (IBinder) waitMethod.invoke(null, HAL_INSTANCE);
            });
            return future.get(HAL_LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException error) {
            log("AIDL Bluetooth HCI HAL lookup timed out after " + HAL_LOOKUP_TIMEOUT_MS + " ms.");
            return null;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new HostException("Interrupted while waiting for Bluetooth HCI HAL", error);
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof InvocationTargetException invocation
                    && invocation.getTargetException() != null) {
                cause = invocation.getTargetException();
            }
            log("AIDL Bluetooth HCI HAL lookup failed (" + safeMessage(cause) + "); trying HIDL fallback.");
            return null;
        } finally {
            executor.shutdownNow();
        }
    }


}
