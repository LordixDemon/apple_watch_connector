package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.Objects;

/**
 * Public asynchronous Albert HTTPS activation proxy facade for legacy S1/S2/S3
 * {@link IdsUtunSession} pairing sessions.
 *
 * <p>Wraps the verified {@link MobileActivationHttpProxy}, {@link ActivationProxyWorker},
 * {@link ActivationChallengeCodec}, and {@link ActivationResponseCanonicalizer} so
 * {@code protocol-runtime} legacy strategies can proxy Watch {@code ProxyActivation}
 * requests without blocking the Bluetooth ERTM receive loop and without leaking
 * package-private core codecs across packages.</p>
 */
public final class LegacyActivationProxy implements AutoCloseable {
    private final ActivationProxyWorker worker;
    private boolean closed;

    public LegacyActivationProxy() {
        this(new MobileActivationHttpProxy());
    }

    LegacyActivationProxy(MobileActivationHttpProxy proxy) {
        this.worker = new ActivationProxyWorker(Objects.requireNonNull(proxy, "proxy"));
    }

    /** Starts an asynchronous Albert HTTPS exchange for the given Watch archived request. */
    public synchronized void start(
            long generation,
            int attempt,
            IdsUtunSession.ActivationLeg leg,
            byte[] archivedRequest) {
        requireOpen();
        Objects.requireNonNull(leg, "leg");
        MobileActivationHttpProxy.RequestKind kind = leg == IdsUtunSession.ActivationLeg.ACTIVATION
                ? MobileActivationHttpProxy.RequestKind.ACTIVATION
                : MobileActivationHttpProxy.RequestKind.SESSION;
        worker.start(generation, attempt, kind, archivedRequest);
    }

    public synchronized boolean isBusy() {
        return !closed && worker.busy();
    }

    /** Polls for a completed Albert HTTPS result; returns {@code null} while idle or in flight. */
    public synchronized CompletedResult poll() {
        if (closed) {
            return null;
        }
        ActivationProxyWorker.Result raw = worker.poll();
        if (raw == null) {
            return null;
        }
        try (raw) {
            IdsUtunSession.ActivationLeg leg = raw.kind == MobileActivationHttpProxy.RequestKind.ACTIVATION
                    ? IdsUtunSession.ActivationLeg.ACTIVATION
                    : IdsUtunSession.ActivationLeg.SESSION;
            if (raw.failure != null) {
                String msg = raw.failure.getMessage();
                return new CompletedResult(
                        raw.generation,
                        raw.attempt,
                        leg,
                        0,
                        null,
                        null,
                        false,
                        msg != null && !msg.isBlank() ? msg : raw.failure.getClass().getSimpleName(),
                        null);
            }
            MobileActivationHttpProxy.ProxyResponse response = raw.takeResponse();
            try {
                byte[] body = response.body();
                try {
                    if (leg == IdsUtunSession.ActivationLeg.ACTIVATION
                            && ActivationChallengeCodec.isChallengePage(body)) {
                        return new CompletedResult(
                                raw.generation,
                                raw.attempt,
                                leg,
                                response.statusCode(),
                                body,
                                null,
                                true,
                                null,
                                "buddyml-challenge");
                    }
                    byte[] deliveryBody = body;
                    String canonicalNote = null;
                    if (leg == IdsUtunSession.ActivationLeg.ACTIVATION) {
                        try {
                            ActivationResponseCanonicalizer.Result transformed =
                                    ActivationResponseCanonicalizer.maybeTransform(body);
                            if (transformed.changed()) {
                                deliveryBody = transformed.body();
                                canonicalNote = "canonicalized:" + transformed.variant();
                            } else {
                                canonicalNote = transformed.note();
                            }
                        } catch (Exception ignored) {
                            canonicalNote = "canonicalize-skipped";
                        }
                    }
                    byte[] archivedHeaders = response.archivedHeaders();
                    try {
                        return new CompletedResult(
                                raw.generation,
                                raw.attempt,
                                leg,
                                response.statusCode(),
                                deliveryBody,
                                archivedHeaders,
                                false,
                                null,
                                canonicalNote);
                    } finally {
                        Arrays.fill(archivedHeaders, (byte) 0);
                        if (deliveryBody != body) {
                            Arrays.fill(deliveryBody, (byte) 0);
                        }
                    }
                } finally {
                    Arrays.fill(body, (byte) 0);
                }
            } finally {
                response.destroy();
            }
        }
    }

    /** Canonicalizes a resolved Activation Lock buddyml activation body if needed. */
    public static byte[] canonicalizeActivationBody(byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            return rawBody;
        }
        try {
            ActivationResponseCanonicalizer.Result transformed =
                    ActivationResponseCanonicalizer.maybeTransform(rawBody);
            return transformed.changed() ? transformed.body() : rawBody.clone();
        } catch (Exception ignored) {
            return rawBody.clone();
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("LegacyActivationProxy is closed");
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        worker.close();
    }

    public static final class CompletedResult implements AutoCloseable {
        private final long generation;
        private final int attempt;
        private final IdsUtunSession.ActivationLeg leg;
        private final int statusCode;
        private byte[] body;
        private byte[] archivedHeaders;
        private final boolean challengePage;
        private final String failureMessage;
        private final String note;
        private boolean closed;

        private CompletedResult(
                long generation,
                int attempt,
                IdsUtunSession.ActivationLeg leg,
                int statusCode,
                byte[] body,
                byte[] archivedHeaders,
                boolean challengePage,
                String failureMessage,
                String note) {
            this.generation = generation;
            this.attempt = attempt;
            this.leg = leg;
            this.statusCode = statusCode;
            this.body = body == null ? null : body.clone();
            this.archivedHeaders = archivedHeaders == null ? null : archivedHeaders.clone();
            this.challengePage = challengePage;
            this.failureMessage = failureMessage;
            this.note = note;
        }

        public long generation() {
            return generation;
        }

        public int attempt() {
            return attempt;
        }

        public IdsUtunSession.ActivationLeg leg() {
            return leg;
        }

        public int statusCode() {
            return statusCode;
        }

        public boolean isSuccess() {
            return failureMessage == null && !challengePage && body != null && archivedHeaders != null;
        }

        public boolean isChallengePage() {
            return challengePage;
        }

        public String failureMessage() {
            return failureMessage;
        }

        public String note() {
            return note;
        }

        public byte[] copyBody() {
            if (closed || body == null) {
                return null;
            }
            return body.clone();
        }

        public byte[] copyArchivedHeaders() {
            if (closed || archivedHeaders == null) {
                return null;
            }
            return archivedHeaders.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (body != null) {
                Arrays.fill(body, (byte) 0);
                body = null;
            }
            if (archivedHeaders != null) {
                Arrays.fill(archivedHeaders, (byte) 0);
                archivedHeaders = null;
            }
        }
    }
}
