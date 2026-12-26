package dev.applewatchandroid.bridge;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Base64;
import dev.applewatchandroid.bridge.WatchConnectivityPluginService.CallerIdentity;
import dev.applewatchandroid.bridge.WatchConnectivityPluginService.SlidingWindowRateLimiter;
import dev.applewatchandroid.bridge.WatchConnectivityPluginService.StagedFileResult;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Caller UID authentication, single-signer SHA-256 verification, unknown-UID rate limiting,
 * inbound staged resource path confinement, PFD streaming, and staged command persistence
 * extracted from {@link WatchConnectivityPluginService}.
 * Strictly Android API 33 compatible.
 */
final class WatchConnectivityPluginSecurity {
    private static final int COPY_BUFFER_BYTES = 64 * 1024;

    private WatchConnectivityPluginSecurity() {
    }

    static boolean isAllowedExternalUid(int sendingUid, int selfUid) {
        return sendingUid > 0 && sendingUid != selfUid;
    }

    /**
     * Authenticates a caller UID via single-package {@code getPackagesForUid} and API 33
     * {@code GET_SIGNING_CERTIFICATES} fail-closed {@code SigningInfo} (rejecting
     * {@code hasMultipleSigners()} and pinning the single current {@code apkContentsSigners[0]}).
     */
    static CallerIdentity authenticateUid(PackageManager pm, int uid) {
        if (pm == null || uid <= 0) {
            return null;
        }
        String[] packages = pm.getPackagesForUid(uid);
        if (packages == null || packages.length != 1) {
            return null;
        }
        String pkg = packages[0];
        try {
            WatchConnectivityAllowlistStore.validateAndroidPackage(pkg);
        } catch (IllegalArgumentException disallowed) {
            return null;
        }
        PackageInfo info;
        try {
            info = pm.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
        } catch (PackageManager.NameNotFoundException | RuntimeException missing) {
            return null;
        }
        if (info == null) {
            return null;
        }
        String certSha256 = extractSingleSignerSha256(info.signingInfo);
        if (certSha256 == null) {
            return null;
        }
        return new CallerIdentity(pkg, certSha256);
    }

    static String extractSingleSignerSha256(SigningInfo signingInfo) {
        if (signingInfo == null || signingInfo.hasMultipleSigners()) {
            return null;
        }
        Signature[] signers = signingInfo.getApkContentsSigners();
        if (signers == null || signers.length != 1 || signers[0] == null) {
            return null;
        }
        byte[] certBytes = signers[0].toByteArray();
        if (certBytes == null || certBytes.length == 0) {
            return null;
        }
        try {
            return DurableFileIo.computeBytesSha256Hex(certBytes);
        } finally {
            Arrays.fill(certBytes, (byte) 0);
        }
    }

    static WatchConnectivityAllowlistStore.Binding selectAuthorizedBinding(
            List<WatchConnectivityAllowlistStore.Binding> callerBindings,
            String requestedWatchAppBundleId) {
        if (callerBindings == null || callerBindings.isEmpty()) {
            return null;
        }
        if (requestedWatchAppBundleId != null && !requestedWatchAppBundleId.isEmpty()) {
            for (WatchConnectivityAllowlistStore.Binding b : callerBindings) {
                if (b.watchAppBundleId().equals(requestedWatchAppBundleId)) {
                    return b;
                }
            }
            return null;
        }
        return callerBindings.size() == 1 ? callerBindings.get(0) : null;
    }

    static CallerIdentity authenticateUidWithRateLimit(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            PackageManager pm,
            int uid,
            long nowMono) {
        if (isUnknownUidRateLimited(limiters, uid, nowMono)) {
            return null;
        }
        CallerIdentity caller = authenticateUid(pm, uid);
        if (caller == null) {
            recordUnknownUidAttempt(limiters, uid, nowMono);
            return null;
        }
        return caller;
    }

    static boolean isUnknownUidRateLimited(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            int uid,
            long nowMono) {
        SlidingWindowRateLimiter limiter;
        synchronized (limiters) {
            limiter = limiters.get(uid);
        }
        return limiter != null && limiter.isRateLimited(nowMono);
    }

    static boolean recordUnknownUidAttempt(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            int uid,
            long nowMono) {
        SlidingWindowRateLimiter limiter;
        synchronized (limiters) {
            limiter = limiters.get(uid);
            if (limiter == null) {
                if (limiters.size() >= WatchConnectivityPluginService.MAX_UNKNOWN_UID_TRACKED) {
                    Iterator<Integer> it = limiters.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                limiter = new SlidingWindowRateLimiter(
                        WatchConnectivityPluginService.UNKNOWN_UID_MAX_ATTEMPTS,
                        WatchConnectivityPluginService.UNKNOWN_UID_WINDOW_MS);
                limiters.put(uid, limiter);
            }
        }
        return limiter.tryAcquire(nowMono);
    }

    static Path resolveInboundStagedResourceFile(Path filesDir, String pairId, String stagedFilePath) {
        if (filesDir == null
                || !WatchConnectivityCodec.isCanonicalUuid(pairId)
                || !WatchConnectivityCodec.isSafeRelativeResourcePath(stagedFilePath)) {
            return null;
        }
        Path resourcesRoot = filesDir.resolve(WatchConnectivityAllowlistStore.RESOURCES_DIR_NAME);
        if (Files.isSymbolicLink(resourcesRoot)) {
            return null;
        }
        Path pairDir = resourcesRoot.resolve(pairId);
        if (!Files.exists(pairDir, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(pairDir)
                || !Files.isDirectory(pairDir, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        Path cur = pairDir;
        for (String segment : stagedFilePath.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return null;
            }
            cur = cur.resolve(segment);
            if (Files.isSymbolicLink(cur)) {
                return null;
            }
        }
        Path resolved = pairDir.resolve(stagedFilePath).normalize();
        if (!resolved.startsWith(pairDir.normalize())
                || Files.isSymbolicLink(resolved)
                || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            Path pairReal = pairDir.toRealPath();
            Path fileReal = resolved.toRealPath();
            if (!fileReal.startsWith(pairReal)
                    || fileReal.equals(pairReal)
                    || !Files.isRegularFile(fileReal, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            return fileReal;
        } catch (IOException unreadable) {
            return null;
        }
    }

    /**
     * Validates an incoming {@link ParcelFileDescriptor} via {@code Os.fstat}
     * ({@code S_ISREG}, {@code 0 <= size <= maxBytes}) and streams it in 64 KiB chunks
     * into a private {@code 0600} staged file with a TOCTOU byte counter and buffer wipe.
     */
    static StagedFileResult stageRegularFileFromPfd(
            ParcelFileDescriptor pfd,
            Path stagingDir,
            String fileToken,
            long maxBytes) throws Exception {
        if (pfd == null || stagingDir == null || !WatchConnectivityCodec.isLowercaseCanonicalUuid(fileToken)) {
            throw new IllegalArgumentException("Invalid transferFile arguments");
        }
        try (ParcelFileDescriptor owned = pfd) {
            FileDescriptor fd = owned.getFileDescriptor();
            if (fd == null || !fd.valid()) {
                throw new IllegalArgumentException("Invalid ParcelFileDescriptor");
            }
            StructStat st = Os.fstat(fd);
            if (!OsConstants.S_ISREG(st.st_mode) || st.st_size < 0L || st.st_size > maxBytes) {
                throw new IllegalArgumentException("transferFile descriptor is not a bounded regular file");
            }
            try (InputStream in = new FileInputStream(fd)) {
                return streamToStagedFile(in, stagingDir, fileToken + ".wc.bin", fileToken, maxBytes);
            }
        }
    }

    static StagedFileResult streamToStagedFile(
            InputStream in,
            Path stagingDir,
            String fileName,
            String tokenUuid,
            long maxBytes) throws IOException {
        ensurePrivateStagingDir(stagingDir);
        Path dest = stagingDir.resolve(fileName);
        Path tmp = stagingDir.resolve(fileName + ".tmp");
        DurableFileIo.deleteEntryWindowsSafe(tmp);
        DurableFileIo.createPrivateFile(tmp);
        MessageDigest digest = DurableFileIo.newSha256();
        byte[] buf = new byte[COPY_BUFFER_BYTES];
        long total = 0L;
        boolean moved = false;
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n == 0) {
                        continue;
                    }
                    total += n;
                    if (total > maxBytes) {
                        throw new IllegalArgumentException("transferFile exceeds 16 MiB limit during copy");
                    }
                    digest.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            DurableFileIo.atomicMove(tmp, dest, true);
            DurableFileIo.syncDirectory(stagingDir);
            moved = true;
            return new StagedFileResult(tokenUuid, dest, DurableFileIo.toLowerHex(digest.digest()), total);
        } finally {
            Arrays.fill(buf, (byte) 0);
            if (!moved) {
                DurableFileIo.deleteEntryWindowsSafe(tmp);
                DurableFileIo.deleteEntryWindowsSafe(dest);
            }
        }
    }

    static StagedFileResult writeStagedCommandFile(
            Path stagingDir,
            WatchConnectivityCodec.StagedCommand cmd) throws IOException {
        ensurePrivateStagingDir(stagingDir);
        String tokenUuid = UUID.randomUUID().toString();
        String fileName = tokenUuid + ".wc.json";
        byte[] utf8 = WatchConnectivityCodec.encodeStagedCommandUtf8(cmd);
        Path dest = stagingDir.resolve(fileName);
        boolean moved = false;
        try {
            String sha256 = DurableFileIo.computeBytesSha256Hex(utf8);
            DurableFileIo.writePrivateFileAtomic(stagingDir, fileName, null, utf8);
            moved = true;
            return new StagedFileResult(tokenUuid, dest, sha256, utf8.length);
        } finally {
            Arrays.fill(utf8, (byte) 0);
            if (!moved) {
                DurableFileIo.deleteEntryWindowsSafe(dest);
            }
        }
    }

    private static void ensurePrivateStagingDir(Path stagingDir) throws IOException {
        if (!Files.exists(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
            if (stagingDir.getParent() != null) {
                Files.createDirectories(stagingDir.getParent());
            }
            DurableFileIo.createPrivateDirectory(stagingDir);
        } else if (Files.isSymbolicLink(stagingDir)
                || !Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("WC staging directory is invalid");
        }
    }

    static String validateTransferFileMetadataJson(String metadataJson) {
        if (metadataJson == null || metadataJson.isEmpty()) {
            return null;
        }
        byte[] metadataUtf8 = metadataJson.getBytes(StandardCharsets.UTF_8);
        try {
            if (metadataUtf8.length > WatchConnectivityCodec.MAX_METADATA_JSON_BYTES) {
                throw new IllegalArgumentException("transferFile metadataJson exceeds 32 KiB");
            }
            Object parsedMeta = BoundedJson.decode(
                    metadataUtf8,
                    WatchConnectivityCodec.MAX_METADATA_JSON_BYTES);
            if (!(parsedMeta instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("transferFile metadataJson must be JSON object");
            }
            return metadataJson;
        } finally {
            Arrays.fill(metadataUtf8, (byte) 0);
        }
    }

    static String requireJsonPayload(Bundle data, String key, int maxBytes) {
        String json = data.getString(key);
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Missing JSON payload");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (utf8.length > maxBytes) {
                throw new IllegalArgumentException("JSON payload exceeds size limit");
            }
            Object parsed = BoundedJson.decode(utf8, maxBytes);
            if (!(parsed instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("WatchConnectivity dictionary payload must be JSON object");
            }
            return json;
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static String encodeUtf8Base64(String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        try {
            return Base64.encodeToString(utf8, Base64.NO_WRAP);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static void closeParcelFdQuietly(Bundle bundle) {
        if (bundle == null) {
            return;
        }
        try {
            bundle.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
            ParcelFileDescriptor pfd = bundle.getParcelable("fileDescriptor", ParcelFileDescriptor.class);
            if (pfd != null) {
                pfd.close();
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    static String safeRequestId(String id) {
        if (id == null || id.isEmpty() || !WatchConnectivityCodec.isSafeToken(id, 128)) {
            return null;
        }
        return id;
    }
}
