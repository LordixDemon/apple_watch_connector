package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Bundle;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Android `:app` unit tests for Phase M5 WatchConnectivity:
 * `WatchConnectivityAllowlistStore` persistence, `com.apple.*` rejection, max-32 bindings,
 * bounded pendingCallers (`<= 16`), `clearForPair`/`clearAll`/`clearStaging`;
 * `WatchConnectivityPluginService` UID validation, API 33 `PackageInfoFlags` single-package
 * fail-closed `SigningInfo` SHA-256 auth, binding isolation, sliding-window rate limiter,
 * and `<= 16 MiB` TOCTOU-guarded file staging; `CompanionBridgeService` frozen combined
 * `getWatchConnectivityState` JSON online & offline; and `BridgeIpcDispatcher` lifecycle.
 */
public final class WatchConnectivityBridgeAndroidTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String DEMO_WATCH_APP = "com.example.WatchApp";
    private static final String DEMO_ANDROID_PKG = "com.example.androidplugin";
    private static final String CERT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String CERT_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final long NOW_MS = 1_766_720_000_000L;

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void allowlistStorePersistsBindingsEnforcesCapsRejectsComAppleAndCleansUp() throws Exception {
        Path filesDir = temporary.newFolder("wc-allowlist-test").toPath();
        WatchConnectivityAllowlistStore.clearAll(filesDir);
        try {
            // Hard-reject com.apple.* for both watchAppBundleId and androidPackage
            assertThrows(IllegalArgumentException.class, () -> WatchConnectivityAllowlistStore.approve(
                    filesDir, PAIR, DEMO_ANDROID_PKG, CERT_A, "com.apple.NanoHealth", "Bad", NOW_MS));
            assertThrows(IllegalArgumentException.class, () -> WatchConnectivityAllowlistStore.approve(
                    filesDir, PAIR, "com.apple.androidfake", CERT_A, DEMO_WATCH_APP, "Bad", NOW_MS));

            // Pending callers ignore com.apple.* requests & deduplicate up to cap 16
            assertFalse(WatchConnectivityAllowlistStore.recordPendingCaller(
                    PAIR, DEMO_ANDROID_PKG, CERT_A, "com.apple.System", NOW_MS));
            assertFalse(WatchConnectivityAllowlistStore.recordPendingCaller(
                    PAIR, "com.apple.evil", CERT_A, DEMO_WATCH_APP, NOW_MS));
            assertTrue(WatchConnectivityAllowlistStore.recordPendingCaller(
                    PAIR, DEMO_ANDROID_PKG, CERT_A, DEMO_WATCH_APP, NOW_MS));
            assertEquals(1, WatchConnectivityAllowlistStore.pendingCallers(PAIR).size());

            // Approving removes matching caller from pendingCallers & persists 0600 store
            WatchConnectivityAllowlistStore.Binding saved = WatchConnectivityAllowlistStore.approve(
                    filesDir, PAIR, DEMO_ANDROID_PKG, CERT_A, DEMO_WATCH_APP, "My Plugin", NOW_MS);
            assertTrue(WatchConnectivityAllowlistStore.pendingCallers(PAIR).isEmpty());
            assertEquals(Set.of(DEMO_WATCH_APP), WatchConnectivityAllowlistStore.approvedWatchAppBundleIds(filesDir, PAIR));
            assertEquals(1, WatchConnectivityAllowlistStore.findBindingsForCaller(
                    filesDir, PAIR, DEMO_ANDROID_PKG, CERT_A).size());

            // Revoking removes binding
            WatchConnectivityAllowlistStore.Binding removed =
                    WatchConnectivityAllowlistStore.revoke(filesDir, PAIR, saved.bindingId());
            assertNotNull(removed);
            assertTrue(WatchConnectivityAllowlistStore.loadBindings(filesDir, PAIR).isEmpty());

            // Cap 16 pending callers
            for (int i = 0; i < 20; i++) {
                WatchConnectivityAllowlistStore.recordPendingCaller(
                        PAIR, "com.example.p" + i, CERT_B, "com.example.w" + i, NOW_MS + i);
            }
            assertEquals(16, WatchConnectivityAllowlistStore.pendingCallers(PAIR).size());

            // clearStaging preserves allowlist; clearForPair deletes pair allowlist + resources + staging
            WatchConnectivityAllowlistStore.approve(
                    filesDir, PAIR, DEMO_ANDROID_PKG, CERT_A, DEMO_WATCH_APP, "Keep", NOW_MS);
            Files.createDirectories(filesDir.resolve("wc-staging"));
            Files.write(filesDir.resolve("wc-staging/tmp.wc.json"), new byte[] {1, 2});
            WatchConnectivityAllowlistStore.clearStaging(filesDir);
            assertFalse(Files.exists(filesDir.resolve("wc-staging")));
            assertEquals(1, WatchConnectivityAllowlistStore.loadBindings(filesDir, PAIR).size());

            WatchConnectivityAllowlistStore.clearForPair(filesDir, PAIR);
            assertTrue(WatchConnectivityAllowlistStore.loadBindings(filesDir, PAIR).isEmpty());
            assertTrue(WatchConnectivityAllowlistStore.pendingCallers(PAIR).isEmpty());
        } finally {
            WatchConnectivityAllowlistStore.clearAll(filesDir);
        }
    }

    @Test
    public void pluginServiceAuthEnforcesSinglePackageFailClosedSigningInfoRateLimitAndFileCap() throws Exception {
        // UID validation rejects <=0 and self UID
        assertFalse(WatchConnectivityPluginService.isAllowedExternalUid(0, 10050));
        assertFalse(WatchConnectivityPluginService.isAllowedExternalUid(-1, 10050));
        assertFalse(WatchConnectivityPluginService.isAllowedExternalUid(10050, 10050));
        assertTrue(WatchConnectivityPluginService.isAllowedExternalUid(10099, 10050));

        // Mock PackageManager for single-package single-signer vs multi-package / multi-signer / com.apple
        PackageManager pm = mock(PackageManager.class);
        when(pm.getPackagesForUid(10100)).thenReturn(new String[] {"com.a.one", "com.b.two"});
        assertNull("Multi-package sharedUserId UID must be rejected",
                WatchConnectivityPluginService.authenticateUid(pm, 10100));

        when(pm.getPackagesForUid(10101)).thenReturn(new String[] {"com.apple.fake"});
        assertNull("com.apple.* package must be rejected",
                WatchConnectivityPluginService.authenticateUid(pm, 10101));

        byte[] certBytes = "mock-apk-signing-cert-der".getBytes(StandardCharsets.UTF_8);
        String expectedSha = sha256Hex(certBytes);

        Signature sig = mock(Signature.class);
        when(sig.toByteArray()).thenReturn(certBytes);

        SigningInfo multiSignerInfo = mock(SigningInfo.class);
        when(multiSignerInfo.hasMultipleSigners()).thenReturn(true);
        assertNull("Multi-signer APK must fail closed",
                WatchConnectivityPluginService.extractSingleSignerSha256(multiSignerInfo));

        SigningInfo singleSignerInfo = mock(SigningInfo.class);
        when(singleSignerInfo.hasMultipleSigners()).thenReturn(false);
        when(singleSignerInfo.getApkContentsSigners()).thenReturn(new Signature[] {sig});

        PackageInfo pkgInfo = new PackageInfo();
        pkgInfo.signingInfo = singleSignerInfo;
        when(pm.getPackagesForUid(10102)).thenReturn(new String[] {DEMO_ANDROID_PKG});
        when(pm.getPackageInfo(eq(DEMO_ANDROID_PKG), nullable(PackageManager.PackageInfoFlags.class)))
                .thenReturn(pkgInfo);

        WatchConnectivityPluginService.CallerIdentity id = WatchConnectivityPluginService.authenticateUid(pm, 10102);
        assertNotNull(id);
        assertEquals(DEMO_ANDROID_PKG, id.androidPackage());
        assertEquals(expectedSha, id.certSha256());

        // selectAuthorizedBinding never trusts unapproved watchAppBundleId
        WatchConnectivityAllowlistStore.Binding approved = new WatchConnectivityAllowlistStore.Binding(
                UUID.randomUUID().toString(), DEMO_WATCH_APP, "Demo", DEMO_ANDROID_PKG, expectedSha, NOW_MS);
        assertEquals(approved, WatchConnectivityPluginService.selectAuthorizedBinding(List.of(approved), null));
        assertEquals(approved, WatchConnectivityPluginService.selectAuthorizedBinding(List.of(approved), DEMO_WATCH_APP));
        assertNull(WatchConnectivityPluginService.selectAuthorizedBinding(List.of(approved), "com.other.Spoof"));

        // Sliding window rate limiter: 20 ops per 10s
        var limiter = new WatchConnectivityPluginService.SlidingWindowRateLimiter(20, 10_000L);
        for (int i = 0; i < 20; i++) {
            assertTrue("Op " + i + " should pass", limiter.tryAcquire(1_000L + i * 10L));
        }
        assertFalse("21st op inside 10s window must be rate-limited", limiter.tryAcquire(5_000L));
        assertTrue("Op after window slides must pass", limiter.tryAcquire(11_500L));

        // Streaming file staging enforces TOCTOU size limit & deletes partial on overflow
        Path stagingDir = temporary.newFolder("wc-stage-cap").toPath();
        byte[] okData = "valid-payload".getBytes(StandardCharsets.UTF_8);
        String okToken = UUID.randomUUID().toString();
        WatchConnectivityPluginService.StagedFileResult staged =
                WatchConnectivityPluginService.streamToStagedFile(
                        new ByteArrayInputStream(okData), stagingDir, okToken + ".wc.bin", okToken, 1024L);
        assertEquals(sha256Hex(okData), staged.sha256Hex());
        assertEquals(okData.length, staged.sizeBytes());
        assertTrue(Files.isRegularFile(staged.path()));

        String overToken = UUID.randomUUID().toString();
        assertThrows(IllegalArgumentException.class, () ->
                WatchConnectivityPluginService.streamToStagedFile(
                        new ByteArrayInputStream(new byte[1025]), stagingDir, overToken + ".wc.bin", overToken, 1024L));
        assertFalse("Overflowed staged file must be deleted", Files.exists(stagingDir.resolve(overToken + ".wc.bin")));
    }

    @Test
    public void companionBridgeServiceCombinedStateWorksOfflineAndOnlineAndDispatcherClearsOnDisconnect()
            throws Exception {
        Path filesDir = temporary.newFolder("wc-cbs-state").toPath();
        WatchConnectivityAllowlistStore.clearAll(filesDir);
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        try {
            WatchConnectivityAllowlistStore.Binding b = WatchConnectivityAllowlistStore.approve(
                    filesDir, PAIR, DEMO_ANDROID_PKG, CERT_A, DEMO_WATCH_APP, "Plugin A", NOW_MS);
            WatchConnectivityAllowlistStore.recordPendingCaller(
                    PAIR, "com.example.pending", CERT_B, "com.example.OtherWatch", NOW_MS);

            // 1. Offline lookup still returns saved pair bindings & pending callers (without epoch)
            CompanionBridgeService.WatchConnectivityLookup offline =
                    CompanionBridgeService.resolveWatchConnectivityForIpc(
                            null, filesDir, true, PAIR.toString(), id -> 0, NOW_MS);
            assertFalse(offline.live());
            assertNotNull(offline.utf8());
            WatchConnectivityCodec.CombinedState decodedOffline =
                    WatchConnectivityCodec.decodeCombinedStateUtf8(offline.utf8());
            assertEquals(PAIR, decodedOffline.pair());
            assertNull(decodedOffline.epoch());
            assertFalse(decodedOffline.daemonReady());
            assertEquals(1, decodedOffline.bindings().size());
            assertEquals(b.bindingId(), decodedOffline.bindings().get(0).bindingId());
            assertEquals(1, decodedOffline.pendingCallers().size());

            // 2. Live lookup merges LiveState + connectedClients
            WatchConnectivityCodec.LiveState live = new WatchConnectivityCodec.LiveState(
                    1, PAIR, EPOCH, 4L, NOW_MS, true, true,
                    List.of(DEMO_WATCH_APP), List.of("com.example.Discovered"), List.of());
            CompanionBridgeService.WatchConnectivityLookup online =
                    CompanionBridgeService.resolveWatchConnectivityForIpc(
                            live, filesDir, true, PAIR.toString(),
                            id -> b.bindingId().equals(id) ? 2 : 0, NOW_MS);
            assertTrue(online.live());
            WatchConnectivityCodec.CombinedState decodedOnline =
                    WatchConnectivityCodec.decodeCombinedStateUtf8(online.utf8());
            assertEquals(EPOCH, decodedOnline.epoch());
            assertTrue(decodedOnline.daemonReady());
            assertEquals(List.of(DEMO_WATCH_APP), decodedOnline.reachableApps());
            assertEquals(2, decodedOnline.bindings().get(0).connectedClients());

            // 3. BridgeIpcDispatcher observes state & events and clears live state on disconnect
            AtomicReference<WatchConnectivityCodec.Event> receivedEv = new AtomicReference<>();
            BridgeIpcDispatcher.OnWatchConnectivityEventListener evListener = receivedEv::set;
            dispatcher.addWatchConnectivityEventListener(evListener);
            try {
                dispatcher.updateConnectionState(true, "Apple Watch");
                dispatcher.observeWatchConnectivity(live);
                assertEquals(live, dispatcher.watchConnectivity(PAIR, EPOCH));
                WatchConnectivityCodec.Event ev = new WatchConnectivityCodec.Event(
                        1, PAIR, EPOCH, UUID.randomUUID().toString(), DEMO_WATCH_APP, "reachability",
                        null, null, null, null, null, null, null, null, Boolean.TRUE, null, NOW_MS);
                dispatcher.dispatchWatchConnectivityEvent(ev);
                assertEquals(ev, receivedEv.get());

                dispatcher.updateConnectionState(false, "Apple Watch");
                assertNull("WC live state must clear on disconnect", dispatcher.watchConnectivity(PAIR, EPOCH));
            } finally {
                dispatcher.removeWatchConnectivityEventListener(evListener);
            }
        } finally {
            dispatcher.updateConnectionState(false, "Apple Watch");
            WatchConnectivityAllowlistStore.clearAll(filesDir);
        }
    }

    @Test
    public void inboundStagedFileDeliveryFailsClosedOnMissingSymlinkedOrEscapingPaths() throws Exception {
        Path filesDir = temporary.newFolder("wc-plugin-files").toPath();
        Path outsideDir = temporary.newFolder("wc-outside").toPath();
        Path outsideSecret = outsideDir.resolve("secret.bin");
        Files.write(outsideSecret, "secret".getBytes(StandardCharsets.UTF_8));

        Path pairDir = filesDir.resolve(WatchConnectivityAllowlistStore.RESOURCES_DIR_NAME).resolve(PAIR.toString());
        Path nativeDir = pairDir.resolve("native");
        Files.createDirectories(nativeDir);

        Path validFile = nativeDir.resolve("ok.bin");
        Files.write(validFile, "ok".getBytes(StandardCharsets.UTF_8));

        // Symlinked file inside pairDir -> pointing outside pairDir
        Path symlinkOutside = nativeDir.resolve("link-out.bin");
        Files.createSymbolicLink(symlinkOutside, outsideSecret);

        // Symlinked file inside pairDir -> pointing to validFile inside pairDir (still must reject!)
        Path symlinkInside = nativeDir.resolve("link-in.bin");
        Files.createSymbolicLink(symlinkInside, validFile);

        // Symlinked intermediate directory pointing outside pairDir
        Path symlinkSubdir = pairDir.resolve("escape-dir");
        Files.createSymbolicLink(symlinkSubdir, outsideDir);

        Messenger mockMessenger = mock(Messenger.class);
        WatchConnectivityPluginService.PluginClient client = new WatchConnectivityPluginService.PluginClient(
                UUID.randomUUID().toString(),
                PAIR.toString(),
                DEMO_WATCH_APP,
                DEMO_ANDROID_PKG,
                CERT_A,
                mockMessenger,
                () -> { });
        List<WatchConnectivityPluginService.PluginClient> allClients = List.of(client);
        List<Path> deliveredFiles = new ArrayList<>();
        AtomicInteger deliveryCount = new AtomicInteger();

        // 1. Missing stagedFilePath -> drops MSG_EVENT fail-closed!
        WatchConnectivityCodec.Event missingEv = fileEvent("native/missing.bin");
        assertFalse(WatchConnectivityPluginService.dispatchWatchConnectivityEvent(
                false, missingEv, allClients, filesDir, Runnable::run,
                (c, ev, f) -> { deliveryCount.incrementAndGet(); deliveredFiles.add(f); }));
        assertEquals(0, deliveryCount.get());

        // 2. Symlink pointing outside pairDir -> drops MSG_EVENT fail-closed!
        WatchConnectivityCodec.Event symlinkOutEv = fileEvent("native/link-out.bin");
        assertFalse(WatchConnectivityPluginService.dispatchWatchConnectivityEvent(
                false, symlinkOutEv, allClients, filesDir, Runnable::run,
                (c, ev, f) -> { deliveryCount.incrementAndGet(); deliveredFiles.add(f); }));
        assertEquals(0, deliveryCount.get());

        // 3. Symlink pointing inside pairDir -> drops MSG_EVENT fail-closed!
        WatchConnectivityCodec.Event symlinkInEv = fileEvent("native/link-in.bin");
        assertFalse(WatchConnectivityPluginService.dispatchWatchConnectivityEvent(
                false, symlinkInEv, allClients, filesDir, Runnable::run,
                (c, ev, f) -> { deliveryCount.incrementAndGet(); deliveredFiles.add(f); }));
        assertEquals(0, deliveryCount.get());

        // 4. Symlinked intermediate dir escaping pairDir -> drops MSG_EVENT fail-closed!
        WatchConnectivityCodec.Event escapingSubdirEv = fileEvent("escape-dir/secret.bin");
        assertFalse(WatchConnectivityPluginService.dispatchWatchConnectivityEvent(
                false, escapingSubdirEv, allClients, filesDir, Runnable::run,
                (c, ev, f) -> { deliveryCount.incrementAndGet(); deliveredFiles.add(f); }));
        assertEquals(0, deliveryCount.get());

        // 5. Direct traversal path rejected by resolver
        assertNull(WatchConnectivityPluginService.resolveInboundStagedResourceFile(
                filesDir, PAIR.toString(), "../outside/secret.bin"));

        // 6. null filesDir with stagedFilePath != null -> drops MSG_EVENT fail-closed!
        WatchConnectivityCodec.Event validEv = fileEvent("native/ok.bin");
        assertFalse(WatchConnectivityPluginService.dispatchWatchConnectivityEvent(
                false, validEv, allClients, null, Runnable::run,
                (c, ev, f) -> { deliveryCount.incrementAndGet(); deliveredFiles.add(f); }));
        assertEquals(0, deliveryCount.get());

        // 7. Valid regular file inside pairDir -> delivers canonical real path!
        assertTrue(WatchConnectivityPluginService.dispatchWatchConnectivityEvent(
                false, validEv, allClients, filesDir, Runnable::run,
                (c, ev, f) -> { deliveryCount.incrementAndGet(); deliveredFiles.add(f); }));
        assertEquals(1, deliveryCount.get());
        assertEquals(validFile.toRealPath(), deliveredFiles.get(0));
    }

    @Test
    public void displayNameLimitIs120CharsEverywhereAndUnknownUidRateLimitRunsBeforePackageManagerIpc()
            throws Exception {
        // Fix 2: 120 chars (even multibyte Unicode = 240 UTF-8 bytes) allowed; 121 chars rejected!
        Path filesDir = temporary.newFolder("wc-display-120").toPath();
        WatchConnectivityAllowlistStore.clearAll(filesDir);
        try {
            String unicode120 = "Ж".repeat(120);
            WatchConnectivityAllowlistStore.Binding saved = WatchConnectivityAllowlistStore.approve(
                    filesDir, PAIR, DEMO_ANDROID_PKG, CERT_A, DEMO_WATCH_APP, unicode120, NOW_MS);
            assertEquals(unicode120, saved.displayName());
            assertThrows(IllegalArgumentException.class, () -> WatchConnectivityAllowlistStore.approve(
                    filesDir, PAIR, DEMO_ANDROID_PKG, CERT_A, DEMO_WATCH_APP, "a".repeat(121), NOW_MS));

            Bundle okBundle = mock(Bundle.class);
            when(okBundle.containsKey("displayName")).thenReturn(true);
            when(okBundle.getString("displayName")).thenReturn(unicode120);
            assertEquals(unicode120, CompanionBridgeService.parseWatchConnectivityDisplayName(okBundle));

            Bundle tooLongBundle = mock(Bundle.class);
            when(tooLongBundle.containsKey("displayName")).thenReturn(true);
            when(tooLongBundle.getString("displayName")).thenReturn("a".repeat(121));
            assertThrows(IllegalArgumentException.class,
                    () -> CompanionBridgeService.parseWatchConnectivityDisplayName(tooLongBundle));
        } finally {
            WatchConnectivityAllowlistStore.clearAll(filesDir);
        }

        // Fix 8a: Unknown-UID rate limit fires BEFORE PackageManager IPCs for repeat offenders!
        PackageManager pm = mock(PackageManager.class);
        when(pm.getPackagesForUid(10999)).thenReturn(new String[0]);
        Map<Integer, WatchConnectivityPluginService.SlidingWindowRateLimiter> limiters =
                Collections.synchronizedMap(new LinkedHashMap<>());
        for (int i = 0; i < 20; i++) {
            assertNull(WatchConnectivityPluginService.authenticateUidWithRateLimit(
                    limiters, pm, 10999, 5_000L + i * 10L));
        }
        verify(pm, times(WatchConnectivityPluginService.UNKNOWN_UID_MAX_ATTEMPTS)).getPackagesForUid(10999);
        assertTrue(WatchConnectivityPluginService.isUnknownUidRateLimited(limiters, 10999, 6_000L));
        assertFalse("Limiter must clear after 60s window",
                WatchConnectivityPluginService.isUnknownUidRateLimited(
                        limiters, 10999, 5_000L + WatchConnectivityPluginService.UNKNOWN_UID_WINDOW_MS + 1000L));

        // Fix 8b & 8c: closeParcelFdQuietly closes unexpected PFD & validateTransferFileMetadataJson enforces 32 KiB object
        ParcelFileDescriptor mockPfd = mock(ParcelFileDescriptor.class);
        Bundle bundleWithFd = mock(Bundle.class);
        when(bundleWithFd.getParcelable("fileDescriptor", ParcelFileDescriptor.class)).thenReturn(mockPfd);
        WatchConnectivityPluginService.closeParcelFdQuietly(bundleWithFd);
        verify(mockPfd, times(1)).close();

        assertEquals("{\"k\":1}", WatchConnectivityPluginService.validateTransferFileMetadataJson("{\"k\":1}"));
        assertNull(WatchConnectivityPluginService.validateTransferFileMetadataJson(""));
        assertThrows(IllegalArgumentException.class,
                () -> WatchConnectivityPluginService.validateTransferFileMetadataJson("[1,2,3]"));
        assertThrows(IllegalArgumentException.class,
                () -> WatchConnectivityPluginService.validateTransferFileMetadataJson(
                        "{\"a\":\"" + "x".repeat(WatchConnectivityCodec.MAX_METADATA_JSON_BYTES) + "\"}"));
    }

    private static WatchConnectivityCodec.Event fileEvent(String stagedFilePath) {
        return new WatchConnectivityCodec.Event(
                WatchConnectivityCodec.VERSION,
                PAIR,
                EPOCH,
                UUID.randomUUID().toString(),
                DEMO_WATCH_APP,
                "file",
                UUID.randomUUID().toString(),
                null,
                null,
                null,
                stagedFilePath,
                CERT_A,
                "ok.bin",
                null,
                null,
                null,
                NOW_MS);
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) {
            int v = b & 0xff;
            sb.append(Character.forDigit(v >>> 4, 16));
            sb.append(Character.forDigit(v & 0x0f, 16));
        }
        return sb.toString();
    }
}
