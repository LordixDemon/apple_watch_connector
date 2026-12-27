package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Shared pending-request lifecycle helper for blocking Watch auth-material fetches across
 * Android ({@code OperationalWatchService}) and Desktop ({@code DesktopAppleAccountAuthController}).
 *
 * <p>Guarantees atomic readiness + capacity gating under the caller's lock, deterministic
 * cleanup on timeout/interrupt/error/shutdown, and leak-free closing of {@link AutoCloseable}
 * secret-bearing responses. Strictly Android API 33 compatible.</p>
 */
final class WatchAuthMaterialAwaiter {
    private static final long MIN_TIMEOUT_MS = 1_000L;
    private static final long MAX_TIMEOUT_MS = 60_000L;
    private static final long MAX_DEVICE_WAIT_BUDGET_MS = 15_000L;

    private WatchAuthMaterialAwaiter() {
    }

    static long clampTimeoutMs(long requestedMs) {
        return Math.max(MIN_TIMEOUT_MS, Math.min(requestedMs, MAX_TIMEOUT_MS));
    }

    static long deviceWaitBudgetMs(long totalTimeoutMs) {
        return Math.min(MAX_DEVICE_WAIT_BUDGET_MS, Math.max(MIN_TIMEOUT_MS, totalTimeoutMs / 2L));
    }

    static <T extends AutoCloseable> T awaitResult(
            Object lock,
            Map<UUID, CompletableFuture<T>> pendingMap,
            int maxPending,
            BooleanSupplier readyUnderLock,
            UUID reqId,
            long timeoutMs,
            BooleanSupplier commandSender,
            Predicate<T> isOk,
            Function<T, String> errorCodeExtractor) throws IOException {
        CompletableFuture<T> future = new CompletableFuture<>();
        synchronized (lock) {
            if (readyUnderLock != null && !readyUnderLock.getAsBoolean()) {
                throw new IOException("WATCH_NOT_CONNECTED");
            }
            if (pendingMap.size() >= maxPending) {
                throw new IOException("ANISETTE_BUSY");
            }
            pendingMap.put(reqId, future);
        }

        T acquired = null;
        boolean handedOff = false;
        try {
            if (!commandSender.getAsBoolean()) {
                throw new IOException("WATCH_NOT_CONNECTED");
            }
            acquired = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (acquired == null) {
                throw new IOException("ANISETTE_FAILED");
            }
            if (!isOk.test(acquired)) {
                String err = errorCodeExtractor.apply(acquired);
                throw new IOException(err != null && !err.isEmpty() ? err : "ANISETTE_FAILED");
            }
            handedOff = true;
            return acquired;
        } catch (TimeoutException timeout) {
            throw new IOException("ANISETTE_TIMEOUT");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("ANISETTE_TIMEOUT");
        } catch (ExecutionException exec) {
            Throwable cause = exec.getCause();
            if (cause instanceof IOException ioe) {
                throw ioe;
            }
            throw new IOException("WATCH_ANISETTE_UNAVAILABLE");
        } finally {
            synchronized (lock) {
                pendingMap.remove(reqId, future);
            }
            if (!handedOff) {
                closeQuietly(acquired);
                future.cancel(false);
                if (future.isDone() && !future.isCompletedExceptionally()) {
                    T leftover = future.getNow(null);
                    if (leftover != null && leftover != acquired) {
                        closeQuietly(leftover);
                    }
                }
            }
        }
    }

    static <T extends AutoCloseable> void completeOrClose(
            Object lock,
            Map<UUID, CompletableFuture<T>> pendingMap,
            UUID reqId,
            T value) {
        CompletableFuture<T> pending;
        synchronized (lock) {
            pending = reqId == null ? null : pendingMap.remove(reqId);
        }
        if (pending == null || !pending.complete(value)) {
            closeQuietly(value);
        }
    }

    static <T extends AutoCloseable> void failPendingOrClose(
            Object lock,
            Map<UUID, CompletableFuture<T>> pendingMap,
            UUID reqId,
            IOException error) {
        CompletableFuture<T> pending;
        synchronized (lock) {
            pending = reqId == null ? null : pendingMap.remove(reqId);
        }
        if (pending != null) {
            failFutureOrClose(pending, error != null ? error : new IOException("ANISETTE_FAILED"));
        }
    }

    static <T extends AutoCloseable> void drainAndFailAll(
            Object lock,
            Map<UUID, CompletableFuture<T>> pendingMap,
            String reason) {
        List<CompletableFuture<T>> drained;
        synchronized (lock) {
            if (pendingMap.isEmpty()) {
                return;
            }
            drained = new ArrayList<>(pendingMap.values());
            pendingMap.clear();
        }
        failDrained(drained, reason);
    }

    static <T extends AutoCloseable> void failDrained(
            Collection<CompletableFuture<T>> drained,
            String reason) {
        if (drained == null || drained.isEmpty()) {
            return;
        }
        IOException err = new IOException(reason != null ? reason : "ANISETTE_FAILED");
        for (CompletableFuture<T> future : drained) {
            if (future != null) {
                failFutureOrClose(future, err);
            }
        }
    }

    private static <T extends AutoCloseable> void failFutureOrClose(
            CompletableFuture<T> future,
            IOException error) {
        if (!future.completeExceptionally(error)) {
            if (future.isDone() && !future.isCompletedExceptionally()) {
                closeQuietly(future.getNow(null));
            }
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Best-effort cleanup of secret-bearing responses.
        }
    }
}
