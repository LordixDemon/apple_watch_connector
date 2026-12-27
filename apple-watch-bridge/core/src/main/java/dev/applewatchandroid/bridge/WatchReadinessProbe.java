package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.net.Socket;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/**
 * Hardcoded 4-endpoint TCP reachability probe for Autonomous Apple Pay and On-Watch App Store
 * readiness ({@code smp-device.apple.com:443}, {@code courier.push.apple.com:5223} with
 * {@code :443} fallback, {@code bag.itunes.apple.com:443}, {@code is1-ssl.mzstatic.com:443}).
 *
 * <p>Never accepts user-supplied hosts or ports, respects {@link WatchInternetRelaySession.SocksProxyConfig},
 * closes every socket immediately after TCP handshake, and completes within a strict 5-second wall
 * clock budget. Strictly Android API 33 compatible.</p>
 */
final class WatchReadinessProbe {
    static final String APPLE_PAY_HOST = "smp-device.apple.com";
    static final int APPLE_PAY_PORT = 443;
    static final String APNS_HOST = "courier.push.apple.com";
    static final int APNS_PRIMARY_PORT = 5223;
    static final int APNS_FALLBACK_PORT = 443;
    static final String APP_STORE_BAG_HOST = "bag.itunes.apple.com";
    static final int APP_STORE_BAG_PORT = 443;
    static final String APP_STORE_CDN_HOST = "is1-ssl.mzstatic.com";
    static final int APP_STORE_CDN_PORT = 443;

    static final int CONNECT_TIMEOUT_MS = 4_000;
    static final int APNS_STEP_TIMEOUT_MS = 2_000;
    static final long OVERALL_TIMEOUT_MS = 5_000L;

    record ProbeResult(
            long probedAtMs,
            boolean applePayEndpointReachable,
            boolean apnsEndpointReachable,
            boolean appStoreBagReachable,
            boolean appStoreCdnReachable,
            boolean probeViaSocksProxy,
            String lastProbeErrorCode) {
        ProbeResult {
            probedAtMs = BridgeCodecSupport.clampEpochMs(probedAtMs);
            lastProbeErrorCode = WatchWalletSyncCodec.sanitizeOptionalErrorCode(lastProbeErrorCode);
        }
    }

    private WatchReadinessProbe() {
    }

    static ProbeResult probe() {
        WatchInternetRelaySession.SocksProxyConfig socks =
                WatchInternetRelaySession.SocksProxyConfig.fromSystemProperties();
        return probe(WatchInternetRelaySession.publicDialer(socks), socks, System::currentTimeMillis);
    }

    static ProbeResult probe(
            WatchInternetRelaySession.UpstreamDialer dialer,
            WatchInternetRelaySession.SocksProxyConfig socksConfig,
            LongSupplier wallClock) {
        Objects.requireNonNull(dialer, "Missing UpstreamDialer");
        Objects.requireNonNull(wallClock, "Missing wallClock");
        WatchInternetRelaySession.SocksProxyConfig effectiveSocks =
                socksConfig != null ? socksConfig : WatchInternetRelaySession.SocksProxyConfig.DISABLED;
        boolean viaSocks = effectiveSocks.isEnabled()
                && (effectiveSocks.matchesHost(APPLE_PAY_HOST)
                        || effectiveSocks.matchesHost(APNS_HOST)
                        || effectiveSocks.matchesHost(APP_STORE_BAG_HOST)
                        || effectiveSocks.matchesHost(APP_STORE_CDN_HOST));

        ExecutorService pool = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "watch-readiness-probe");
            thread.setDaemon(true);
            return thread;
        });
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OVERALL_TIMEOUT_MS);
        try {
            Future<Boolean> applePayFuture = pool.submit(() ->
                    probeSingle(dialer, APPLE_PAY_HOST, APPLE_PAY_PORT, CONNECT_TIMEOUT_MS));
            Future<Boolean> apnsFuture = pool.submit(() ->
                    probeSingle(dialer, APNS_HOST, APNS_PRIMARY_PORT, APNS_STEP_TIMEOUT_MS)
                            || probeSingle(dialer, APNS_HOST, APNS_FALLBACK_PORT, APNS_STEP_TIMEOUT_MS));
            Future<Boolean> bagFuture = pool.submit(() ->
                    probeSingle(dialer, APP_STORE_BAG_HOST, APP_STORE_BAG_PORT, CONNECT_TIMEOUT_MS));
            Future<Boolean> cdnFuture = pool.submit(() ->
                    probeSingle(dialer, APP_STORE_CDN_HOST, APP_STORE_CDN_PORT, CONNECT_TIMEOUT_MS));

            boolean applePay = awaitBoolean(applePayFuture, deadlineNanos);
            boolean apns = awaitBoolean(apnsFuture, deadlineNanos);
            boolean bag = awaitBoolean(bagFuture, deadlineNanos);
            boolean cdn = awaitBoolean(cdnFuture, deadlineNanos);
            boolean allOk = applePay && apns && bag && cdn;
            long nowWall = Math.max(1L, wallClock.getAsLong());
            return new ProbeResult(
                    nowWall,
                    applePay,
                    apns,
                    bag,
                    cdn,
                    viaSocks,
                    allOk ? null : "PROBE_FAILED");
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean probeSingle(
            WatchInternetRelaySession.UpstreamDialer dialer,
            String host,
            int port,
            int timeoutMs) {
        try (Socket socket = dialer.connect(host, port, timeoutMs)) {
            return socket != null;
        } catch (IOException | RuntimeException unreachable) {
            return false;
        }
    }

    private static boolean awaitBoolean(Future<Boolean> future, long deadlineNanos) {
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0L) {
            future.cancel(true);
            return false;
        }
        try {
            return Boolean.TRUE.equals(future.get(remainingNanos, TimeUnit.NANOSECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return false;
        } catch (ExecutionException | TimeoutException failed) {
            future.cancel(true);
            return false;
        }
    }
}
