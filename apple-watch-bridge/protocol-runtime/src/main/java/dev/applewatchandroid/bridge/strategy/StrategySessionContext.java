package dev.applewatchandroid.bridge.strategy;

import dev.applewatchandroid.bridge.BridgeCoreCodecs;
import dev.applewatchandroid.bridge.IdsControlChannelCrypto;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.transport.HciTransport;
import dev.applewatchandroid.bridge.transport.L2capChannelMux;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Per-connection execution context injected into {@link PairingStrategy} plugins.
 *
 * <p>Owns optional transient optical OOB key material defensively and zeroizes it on
 * {@link #close()}. Never formats secrets or addresses in {@link #toString()}.</p>
 */
public final class StrategySessionContext implements AutoCloseable {
    public static final long DEFAULT_GATT_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_SMP_RESPONSE_TIMEOUT_MS = 20_000L;
    public static final long DEFAULT_PIN_INPUT_TIMEOUT_MS = 600_000L;
    public static final long DEFAULT_BT_CL_TIMEOUT_MS = 5_000L;
    public static final long DEFAULT_POST_SMP_WINDOW_MS = 5_000L;
    public static final long DEFAULT_GATT_SETTLE_MS = 150L;
    public static final long DEFAULT_GATT_S2_PASSCODE_SETTLE_MS = 550L;
    public static final long DEFAULT_PRE_ENCRYPT_SETTLE_MS = 150L;
    public static final long DEFAULT_TERMINUS_POST_PRELUDE_WINDOW_MS = 10_000L;

    private final PairingStrategyId requestedStrategy;
    private final HciTransport transport;
    private final L2capChannelMux mux;
    private final PersistencePort persistence;
    private final UiPromptPort ui;
    private final SessionConfig config;
    private final SecureRandom random;
    private final String productType;
    private final String watchOsVersion;
    private final String localIdsDeviceUuid;
    private final String bluetoothCbUuid;
    private final String nrUuid;
    private final long gattTimeoutMs;
    private final long smpResponseTimeoutMs;
    private final long pinInputTimeoutMs;
    private final long btClTimeoutMs;
    private final long postSmpWindowMs;
    private long gattDefaultSettleMs = DEFAULT_GATT_SETTLE_MS;
    private long gattS2PasscodeSettleMs = DEFAULT_GATT_S2_PASSCODE_SETTLE_MS;
    private long preEncryptSettleMs = DEFAULT_PRE_ENCRYPT_SETTLE_MS;
    private long terminusPostPreludeWindowMs = DEFAULT_TERMINUS_POST_PRELUDE_WINDOW_MS;
    private byte[] opticalOobKey16;
    private byte[] localIdsPublicBundle;
    private final IdsControlChannelCrypto controlChannelCrypto;
    private BridgeCoreCodecs.LegacyS3NormalLinkHandoff legacyS3Handoff;
    private boolean closed;

    public StrategySessionContext(
            PairingStrategyId requestedStrategy,
            HciTransport transport,
            L2capChannelMux mux,
            PersistencePort persistence,
            UiPromptPort ui,
            SessionConfig config,
            SecureRandom random,
            byte[] opticalOobKey16,
            String productType,
            String watchOsVersion,
            String localIdsDeviceUuid,
            String bluetoothCbUuid,
            String nrUuid,
            long gattTimeoutMs,
            long smpResponseTimeoutMs,
            long pinInputTimeoutMs,
            long btClTimeoutMs,
            long postSmpWindowMs) {
        this(
                requestedStrategy,
                transport,
                mux,
                persistence,
                ui,
                config,
                random,
                opticalOobKey16,
                null,
                productType,
                watchOsVersion,
                localIdsDeviceUuid,
                bluetoothCbUuid,
                nrUuid,
                gattTimeoutMs,
                smpResponseTimeoutMs,
                pinInputTimeoutMs,
                btClTimeoutMs,
                postSmpWindowMs);
    }

    public StrategySessionContext(
            PairingStrategyId requestedStrategy,
            HciTransport transport,
            L2capChannelMux mux,
            PersistencePort persistence,
            UiPromptPort ui,
            SessionConfig config,
            SecureRandom random,
            byte[] opticalOobKey16,
            byte[] localIdsPublicBundle,
            String productType,
            String watchOsVersion,
            String localIdsDeviceUuid,
            String bluetoothCbUuid,
            String nrUuid,
            long gattTimeoutMs,
            long smpResponseTimeoutMs,
            long pinInputTimeoutMs,
            long btClTimeoutMs,
            long postSmpWindowMs) {
        this(
                requestedStrategy,
                transport,
                mux,
                persistence,
                ui,
                config,
                random,
                opticalOobKey16,
                localIdsPublicBundle,
                null,
                productType,
                watchOsVersion,
                localIdsDeviceUuid,
                bluetoothCbUuid,
                nrUuid,
                gattTimeoutMs,
                smpResponseTimeoutMs,
                pinInputTimeoutMs,
                btClTimeoutMs,
                postSmpWindowMs);
    }

    public StrategySessionContext(
            PairingStrategyId requestedStrategy,
            HciTransport transport,
            L2capChannelMux mux,
            PersistencePort persistence,
            UiPromptPort ui,
            SessionConfig config,
            SecureRandom random,
            byte[] opticalOobKey16,
            byte[] localIdsPublicBundle,
            IdsControlChannelCrypto controlChannelCrypto,
            String productType,
            String watchOsVersion,
            String localIdsDeviceUuid,
            String bluetoothCbUuid,
            String nrUuid,
            long gattTimeoutMs,
            long smpResponseTimeoutMs,
            long pinInputTimeoutMs,
            long btClTimeoutMs,
            long postSmpWindowMs) {
        this.requestedStrategy = Objects.requireNonNull(requestedStrategy, "requestedStrategy");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.mux = Objects.requireNonNull(mux, "mux");
        this.persistence = Objects.requireNonNull(persistence, "persistence");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.config = Objects.requireNonNull(config, "config");
        this.random = random == null ? new SecureRandom() : random;
        if (opticalOobKey16 != null) {
            if (opticalOobKey16.length != 16) {
                throw new IllegalArgumentException("Optical OOB key must be 16 bytes");
            }
            this.opticalOobKey16 = opticalOobKey16.clone();
        }
        if (localIdsPublicBundle != null && localIdsPublicBundle.length > 0) {
            this.localIdsPublicBundle = localIdsPublicBundle.clone();
        }
        this.controlChannelCrypto = controlChannelCrypto;
        this.productType = productType;
        this.watchOsVersion = watchOsVersion;
        this.localIdsDeviceUuid = localIdsDeviceUuid != null && !localIdsDeviceUuid.isBlank()
                ? localIdsDeviceUuid : UUID.randomUUID().toString();
        this.bluetoothCbUuid = bluetoothCbUuid != null && !bluetoothCbUuid.isBlank()
                ? bluetoothCbUuid : UUID.randomUUID().toString();
        this.nrUuid = nrUuid != null && !nrUuid.isBlank()
                ? nrUuid : UUID.randomUUID().toString();
        this.gattTimeoutMs = gattTimeoutMs > 0 ? gattTimeoutMs : DEFAULT_GATT_TIMEOUT_MS;
        this.smpResponseTimeoutMs = smpResponseTimeoutMs > 0 ? smpResponseTimeoutMs : DEFAULT_SMP_RESPONSE_TIMEOUT_MS;
        this.pinInputTimeoutMs = pinInputTimeoutMs > 0 ? pinInputTimeoutMs : DEFAULT_PIN_INPUT_TIMEOUT_MS;
        this.btClTimeoutMs = btClTimeoutMs > 0 ? btClTimeoutMs : DEFAULT_BT_CL_TIMEOUT_MS;
        this.postSmpWindowMs = postSmpWindowMs > 0 ? postSmpWindowMs : DEFAULT_POST_SMP_WINDOW_MS;
    }

    public PairingStrategyId requestedStrategy() {
        return requestedStrategy;
    }

    public HciTransport transport() {
        return transport;
    }

    public L2capChannelMux mux() {
        return mux;
    }

    public PersistencePort persistence() {
        return persistence;
    }

    public UiPromptPort ui() {
        return ui;
    }

    public SessionConfig config() {
        return config;
    }

    public SecureRandom random() {
        return random;
    }

    public boolean hasOpticalOobKey() {
        return !closed && opticalOobKey16 != null;
    }

    public byte[] copyOpticalOobKey16() {
        if (closed || opticalOobKey16 == null) {
            return null;
        }
        return opticalOobKey16.clone();
    }

    public byte[] copyLocalIdsPublicBundle() {
        if (closed || localIdsPublicBundle == null) {
            return null;
        }
        return localIdsPublicBundle.clone();
    }

    public IdsControlChannelCrypto controlChannelCrypto() {
        return closed ? null : controlChannelCrypto;
    }

    public String productType() {
        return productType;
    }

    public String watchOsVersion() {
        return watchOsVersion;
    }

    public String localIdsDeviceUuid() {
        return localIdsDeviceUuid;
    }

    public String bluetoothCbUuid() {
        return bluetoothCbUuid;
    }

    public String nrUuid() {
        return nrUuid;
    }

    public long gattTimeoutMs() {
        return gattTimeoutMs;
    }

    public long smpResponseTimeoutMs() {
        return smpResponseTimeoutMs;
    }

    public long pinInputTimeoutMs() {
        return pinInputTimeoutMs;
    }

    public long btClTimeoutMs() {
        return btClTimeoutMs;
    }

    public long postSmpWindowMs() {
        return postSmpWindowMs;
    }

    public long gattDefaultSettleMs() {
        return gattDefaultSettleMs;
    }

    public long gattS2PasscodeSettleMs() {
        return gattS2PasscodeSettleMs;
    }

    public long preEncryptSettleMs() {
        return preEncryptSettleMs;
    }

    public long terminusPostPreludeWindowMs() {
        return terminusPostPreludeWindowMs;
    }

    public StrategySessionContext withTimings(
            long gattDefaultSettleMs,
            long gattS2PasscodeSettleMs,
            long preEncryptSettleMs,
            long terminusPostPreludeWindowMs) {
        if (gattDefaultSettleMs >= 0L) {
            this.gattDefaultSettleMs = gattDefaultSettleMs;
        }
        if (gattS2PasscodeSettleMs >= 0L) {
            this.gattS2PasscodeSettleMs = gattS2PasscodeSettleMs;
        }
        if (preEncryptSettleMs >= 0L) {
            this.preEncryptSettleMs = preEncryptSettleMs;
        }
        if (terminusPostPreludeWindowMs >= 0L) {
            this.terminusPostPreludeWindowMs = terminusPostPreludeWindowMs;
        }
        return this;
    }

    public void setLegacyS3NormalLinkHandoff(BridgeCoreCodecs.LegacyS3NormalLinkHandoff handoff) {
        if (closed) {
            if (handoff != null) {
                handoff.close();
            }
            throw new IllegalStateException("StrategySessionContext is closed");
        }
        if (this.legacyS3Handoff != null && this.legacyS3Handoff != handoff) {
            this.legacyS3Handoff.close();
        }
        this.legacyS3Handoff = handoff;
    }

    public BridgeCoreCodecs.LegacyS3NormalLinkHandoff takeLegacyS3NormalLinkHandoff() {
        BridgeCoreCodecs.LegacyS3NormalLinkHandoff handoff = this.legacyS3Handoff;
        this.legacyS3Handoff = null;
        return handoff;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (legacyS3Handoff != null) {
            legacyS3Handoff.close();
            legacyS3Handoff = null;
        }
        if (opticalOobKey16 != null) {
            Arrays.fill(opticalOobKey16, (byte) 0);
            opticalOobKey16 = null;
        }
        if (localIdsPublicBundle != null) {
            Arrays.fill(localIdsPublicBundle, (byte) 0);
            localIdsPublicBundle = null;
        }
    }

    @Override
    public String toString() {
        return "StrategySessionContext[strategy=" + requestedStrategy.wireId()
                + ", hasOpticalOob=" + hasOpticalOobKey() + "]";
    }
}
