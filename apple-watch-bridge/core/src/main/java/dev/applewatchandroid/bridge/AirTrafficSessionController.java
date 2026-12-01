package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure, I/O-free opt-in AirTraffic ({@code com.apple.private.alloy.airtraffic}) session controller.
 *
 * <p>Manages per-connector {@link AirTrafficWireCodec.StreamDecoder} instances across channel
 * supersessions (when the Watch opens a second {@code SetupEncryptedChannel} after
 * {@code BeginSyncSession}), resetting stream state cleanly so partial bytes from channel #1
 * can never corrupt channel #2's varint framing.</p>
 *
 * <p>Aligned with live Watch6,1 / {@code 23U95} measurements
 * ({@code docs/WATCH61_23U95_AIRTRAFFIC_MEDIA_SYNC.md}): the Watch waits silently after
 * channel accept and FINs after ~45s unless the host speaks first, so callers may send an
 * initial {@link #createHostPing(String)} upon join.</p>
 */
final class AirTrafficSessionController implements AutoCloseable {
    @FunctionalInterface
    interface MessageHandler {
        /**
         * Returns an optional response message for an incoming AirTraffic message,
         * or {@code null} if no response should be sent.
         */
        AirTrafficWireCodec.ATMessage handle(String connectorService, AirTrafficWireCodec.ATMessage incoming);
    }

    private static final class ChannelContext implements AutoCloseable {
        final AirTrafficWireCodec.StreamDecoder decoder = new AirTrafficWireCodec.StreamDecoder();
        int generation;
        int nextMessageId = 1;
        boolean syncSessionActive;
        int lastSessionId;

        @Override
        public void close() {
            decoder.close();
        }
    }

    private final MessageHandler handler;
    private final Map<String, ChannelContext> channels = new LinkedHashMap<>();
    private int channelsJoined;
    private int channelsSuperseded;
    private int framesDecoded;
    private int framesSent;
    private int responsesReceived;
    private int errorResponsesReceived;
    private Long lastErrorCode;
    private int decodeErrors;
    private boolean closed;

    /** Creates a controller using the safe default handler (answers Ping/EndSyncSession with OK, ATError 21 otherwise). */
    AirTrafficSessionController() {
        this(defaultHandler());
    }

    AirTrafficSessionController(MessageHandler handler) {
        this.handler = handler == null ? defaultHandler() : handler;
    }

    static MessageHandler defaultHandler() {
        return (connectorService, incoming) -> {
            // Never reply to responses (prevents ping-pong loops on host-initiated Ping -> OK).
            if (!incoming.isRequest()) {
                return null;
            }
            if (incoming.isPing() || incoming.isEndSyncSession()) {
                return AirTrafficWireCodec.ATMessage.okResponse(
                        incoming.messageId,
                        incoming.sessionId,
                        null);
            }
            if (incoming.isBeginSyncSession()) {
                return AirTrafficWireCodec.ATMessage.errorResponse(
                        incoming.messageId,
                        incoming.sessionId,
                        new AirTrafficWireCodec.ATError(
                                AirTrafficWireCodec.ERROR_DOMAIN,
                                AirTrafficWireCodec.ERROR_NO_HANDLER,
                                "Media sync session handler not attached"));
            }
            return AirTrafficWireCodec.ATMessage.errorResponse(
                    incoming.messageId,
                    incoming.sessionId,
                    new AirTrafficWireCodec.ATError(
                            AirTrafficWireCodec.ERROR_DOMAIN,
                            AirTrafficWireCodec.ERROR_NO_HANDLER,
                            "Unsupported AirTraffic command"));
        };
    }

    synchronized void onChannelJoined(String connectorService) {
        if (closed || connectorService == null) return;
        ChannelContext ctx = channels.computeIfAbsent(connectorService, k -> new ChannelContext());
        ctx.decoder.reset();
        ctx.generation++;
        channelsJoined++;
    }

    /**
     * Builds a framed host-initiated {@code Ping} request ({@code {1:0, 2:id, 20:{1:"Ping"}}})
     * so the Watch receives the initial host frame instead of idling until its ~45s FIN.
     */
    synchronized byte[] createHostPing(String connectorService) {
        if (closed || connectorService == null) return null;
        ChannelContext ctx = channels.computeIfAbsent(connectorService, k -> new ChannelContext());
        int msgId = ctx.nextMessageId++;
        try (AirTrafficWireCodec.ATMessage ping = AirTrafficWireCodec.ATMessage.ping(msgId, 0)) {
            byte[] framed = AirTrafficWireCodec.encodeFramed(ping);
            framesSent++;
            return framed;
        }
    }

    synchronized void onChannelSuperseded(String connectorService) {
        if (closed || connectorService == null) return;
        ChannelContext old = channels.remove(connectorService);
        if (old != null) {
            old.close();
        }
        channelsSuperseded++;
    }

    synchronized List<byte[]> onRawBytes(String connectorService, byte[] bytes) {
        if (closed || connectorService == null || bytes == null || bytes.length == 0) {
            return Collections.emptyList();
        }
        ChannelContext ctx = channels.computeIfAbsent(connectorService, k -> new ChannelContext());
        List<AirTrafficWireCodec.ATMessage> messages;
        try {
            messages = ctx.decoder.push(bytes);
        } catch (RuntimeException malformed) {
            decodeErrors++;
            ctx.decoder.reset();
            return Collections.emptyList();
        }
        if (messages.isEmpty()) {
            return Collections.emptyList();
        }
        List<byte[]> outbound = new ArrayList<>();
        try {
            for (AirTrafficWireCodec.ATMessage msg : messages) {
                framesDecoded++;
                if (msg.isResponse()) {
                    responsesReceived++;
                    if (msg.hasError()) {
                        errorResponsesReceived++;
                        lastErrorCode = msg.error.code();
                    }
                } else if (msg.isBeginSyncSession()) {
                    ctx.syncSessionActive = true;
                    ctx.lastSessionId = msg.sessionId;
                } else if (msg.isEndSyncSession()) {
                    ctx.syncSessionActive = false;
                    ctx.lastSessionId = msg.sessionId;
                }
                AirTrafficWireCodec.ATMessage reply = handler.handle(connectorService, msg);
                if (reply != null) {
                    try {
                        outbound.add(AirTrafficWireCodec.encodeFramed(reply));
                        framesSent++;
                    } finally {
                        reply.close();
                    }
                }
            }
            return outbound;
        } finally {
            for (AirTrafficWireCodec.ATMessage msg : messages) {
                msg.close();
            }
        }
    }

    synchronized int channelsJoined() { return channelsJoined; }
    synchronized int channelsSuperseded() { return channelsSuperseded; }
    synchronized int framesDecoded() { return framesDecoded; }
    synchronized int framesSent() { return framesSent; }
    synchronized int responsesReceived() { return responsesReceived; }
    synchronized int errorResponsesReceived() { return errorResponsesReceived; }
    synchronized Long lastErrorCode() { return lastErrorCode; }
    synchronized int decodeErrors() { return decodeErrors; }

    /** Privacy-safe counts-only diagnostic summary (never logs accounts, domains, or payload bytes). */
    synchronized String summary() {
        return "activeChannels=" + channels.size()
                + " joined=" + channelsJoined
                + " superseded=" + channelsSuperseded
                + " decoded=" + framesDecoded
                + " sent=" + framesSent
                + " responses=" + responsesReceived
                + " errors=" + errorResponsesReceived
                + (lastErrorCode == null ? "" : " lastError=" + lastErrorCode)
                + " decodeErrors=" + decodeErrors
                + "; identifiers/payloads logged=false";
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        for (ChannelContext ctx : channels.values()) {
            ctx.close();
        }
        channels.clear();
    }
}
