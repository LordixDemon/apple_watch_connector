package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Lazy pull-mode outbound {@code COMMAND_RESOURCE_TRANSFER (0x16)} sender.
 *
 * <p>Reuses a single {@link IdsApplicationMessageAllocator.ResourceTransferAllocation}
 * {@code (sequence, messageUuid)} across {@code 0x01} header, {@code 0x00}/{@code BE56}
 * continuation chunks ({@code 4000} bytes each), {@code 0x02} resume seek, and
 * {@code 0x03} cancel control frames. Applies gzip ({@link IdsSocketPairCodec#FLAG_COMPRESSED})
 * only when compressed bytes are strictly smaller than raw bytes.</p>
 */
final class IdsResourceTransferSender implements AutoCloseable {
    static final int CHUNK_SIZE = 4000;
    static final long MAX_FILE_BYTES = 16L * 1024L * 1024L;
    static final int TYPE_DATA_CHUNK = 0x00;
    static final int TYPE_FIRST_MESSAGE = 0x01;
    static final int TYPE_RESUME = 0x02;
    static final int TYPE_CANCEL = 0x03;

    static final int CANCEL_REASON_MISSING_HEADER = 1;
    static final int CANCEL_REASON_OPEN_ERROR = 2;
    static final int CANCEL_REASON_WRITE_OR_CANCEL = 3;
    static final int CANCEL_REASON_INSUFFICIENT_SPACE = 4;
    static final int CANCEL_REASON_DUPLICATE_UUID = 6;

    static final class OutboundFrame implements AutoCloseable {
        final String topic;
        final long sequence;
        final String messageUuid;
        final int flagsWithoutTopic;
        final boolean finalChunk;
        final long bytesSentAfterFrame;
        final long totalBytes;
        private byte[] payload;
        private boolean closed;

        OutboundFrame(
                String topic,
                long sequence,
                String messageUuid,
                int flagsWithoutTopic,
                byte[] payload,
                boolean finalChunk,
                long bytesSentAfterFrame,
                long totalBytes) {
            this.topic = topic;
            this.sequence = sequence;
            this.messageUuid = messageUuid;
            this.flagsWithoutTopic = flagsWithoutTopic;
            this.payload = payload.clone();
            this.finalChunk = finalChunk;
            this.bytesSentAfterFrame = bytesSentAfterFrame;
            this.totalBytes = totalBytes;
        }

        byte[] payload() {
            if (closed) {
                throw new IllegalStateException("Resource outbound frame is closed");
            }
            return payload.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Arrays.fill(payload, (byte) 0);
            payload = new byte[0];
        }
    }

    private final String topic;
    private final long sequence;
    private final String messageUuid;
    private final String wireFileName;
    private final Map<String, Object> metadata;
    private final Long expiryAbsoluteSeconds;
    private final boolean wantsAppAck;
    private final long totalBytes;
    private FileChannel fileChannel;
    private byte[] memoryBytes;
    private boolean firstSent;
    private long bytesSent;
    private boolean cancelled;
    private boolean closed;

    private IdsResourceTransferSender(
            String topic,
            IdsApplicationMessageAllocator.ResourceTransferAllocation allocation,
            String wireFileName,
            Map<String, Object> metadata,
            Long expiryAbsoluteSeconds,
            boolean wantsAppAck,
            long totalBytes,
            FileChannel fileChannel,
            byte[] memoryBytes) {
        if (topic == null || topic.isEmpty() || allocation == null) {
            throw new IllegalArgumentException("Resource transfer sender parameters are incomplete");
        }
        String sanitizedName = sanitizeWireFileName(wireFileName);
        if (totalBytes < 0L || (totalBytes >>> 56) != 0L) {
            throw new IllegalArgumentException("Resource transfer size out of bounds");
        }
        this.topic = topic;
        this.sequence = allocation.sequence;
        this.messageUuid = allocation.messageUuid;
        this.wireFileName = sanitizedName;
        this.metadata = metadata == null ? null : copyMetadata(metadata);
        this.expiryAbsoluteSeconds = expiryAbsoluteSeconds;
        this.wantsAppAck = wantsAppAck;
        this.totalBytes = totalBytes;
        this.fileChannel = fileChannel;
        this.memoryBytes = memoryBytes;
    }

    static IdsResourceTransferSender openFile(
            String topic,
            IdsApplicationMessageAllocator.ResourceTransferAllocation allocation,
            Path file,
            String wireFileName,
            Map<String, Object> metadata,
            Long expiryAbsoluteSeconds,
            long maxFileBytes) throws IOException {
        if (file == null || maxFileBytes < 0L || maxFileBytes > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("Invalid file transfer parameters");
        }
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Resource transfer source is not a regular file");
        }
        FileChannel channel = FileChannel.open(file, StandardOpenOption.READ);
        boolean transferred = false;
        try {
            long size = channel.size();
            if (size < 0L || size > maxFileBytes || (size >>> 56) != 0L) {
                throw new IllegalArgumentException("Resource transfer file exceeds maximum size");
            }
            IdsResourceTransferSender sender = new IdsResourceTransferSender(
                    topic,
                    allocation,
                    wireFileName,
                    metadata,
                    expiryAbsoluteSeconds,
                    true,
                    size,
                    channel,
                    null);
            transferred = true;
            return sender;
        } finally {
            if (!transferred) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    static IdsResourceTransferSender fromBytes(
            String topic,
            IdsApplicationMessageAllocator.ResourceTransferAllocation allocation,
            byte[] data,
            String wireFileName,
            Map<String, Object> metadata,
            Long expiryAbsoluteSeconds) {
        if (data == null || data.length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("Invalid in-memory resource transfer payload");
        }
        return new IdsResourceTransferSender(
                topic,
                allocation,
                wireFileName,
                metadata,
                expiryAbsoluteSeconds,
                true,
                data.length,
                null,
                data.clone());
    }

    String topic() {
        return topic;
    }

    long sequence() {
        return sequence;
    }

    String messageUuid() {
        return messageUuid;
    }

    String wireFileName() {
        return wireFileName;
    }

    long bytesSent() {
        return bytesSent;
    }

    long totalBytes() {
        return totalBytes;
    }

    boolean isFinished() {
        return firstSent && bytesSent >= totalBytes;
    }

    boolean isCancelled() {
        return cancelled;
    }

    boolean hasMoreFrames() {
        return !closed && !cancelled && !isFinished();
    }

    OutboundFrame nextFrame() throws IOException {
        if (closed || cancelled || isFinished()) {
            return null;
        }
        if (!firstSent) {
            int firstLen = (int) Math.min(CHUNK_SIZE, totalBytes);
            byte[] firstChunk = readSlice(0L, firstLen);
            byte[] headerBplist = null;
            byte[] gzipped = null;
            byte[] payload = null;
            try {
                Map<String, Object> header = new LinkedHashMap<>();
                header.put("ids-message-resource-transfer-url", "file:///" + wireFileName);
                header.put("ids-message-resource-transfer-total-bytes", totalBytes);
                if (metadata != null && !metadata.isEmpty()) {
                    header.put("ids-message-resource-transfer-metadata", metadata);
                }
                header.put("ids-message-resource-transfer-data", firstChunk);
                if (expiryAbsoluteSeconds != null) {
                    header.put("ids-message-resource-transfer-expiry-date",
                            Double.valueOf(expiryAbsoluteSeconds.doubleValue()));
                }
                headerBplist = AppleBinaryPropertyList.encode(header);
                gzipped = tryGzip(headerBplist);
                boolean compress = gzipped != null && gzipped.length < headerBplist.length;
                byte[] body = compress ? gzipped : headerBplist;
                payload = new byte[1 + body.length];
                payload[0] = (byte) TYPE_FIRST_MESSAGE;
                System.arraycopy(body, 0, payload, 1, body.length);
                firstSent = true;
                bytesSent = firstLen;
                int flags = (wantsAppAck ? IdsSocketPairCodec.FLAG_WANTS_APP_ACK : 0)
                        | (compress ? IdsSocketPairCodec.FLAG_COMPRESSED : 0);
                return new OutboundFrame(
                        topic,
                        sequence,
                        messageUuid,
                        flags,
                        payload,
                        bytesSent >= totalBytes,
                        bytesSent,
                        totalBytes);
            } finally {
                wipe(firstChunk);
                wipe(headerBplist);
                wipe(gzipped);
                wipe(payload);
            }
        }

        long currentOffset = bytesSent;
        int chunkLen = (int) Math.min(CHUNK_SIZE, totalBytes - currentOffset);
        byte[] chunk = readSlice(currentOffset, chunkLen);
        byte[] gzipped = null;
        byte[] payload = null;
        try {
            gzipped = tryGzip(chunk);
            boolean compress = gzipped != null && gzipped.length < chunk.length;
            byte[] body = compress ? gzipped : chunk;
            payload = new byte[8 + body.length];
            writeBe56ChunkHeader(payload, TYPE_DATA_CHUNK, currentOffset);
            System.arraycopy(body, 0, payload, 8, body.length);
            bytesSent = currentOffset + chunkLen;
            int flags = (wantsAppAck ? IdsSocketPairCodec.FLAG_WANTS_APP_ACK : 0)
                    | (compress ? IdsSocketPairCodec.FLAG_COMPRESSED : 0);
            return new OutboundFrame(
                    topic,
                    sequence,
                    messageUuid,
                    flags,
                    payload,
                    bytesSent >= totalBytes,
                    bytesSent,
                    totalBytes);
        } finally {
            wipe(chunk);
            wipe(gzipped);
            wipe(payload);
        }
    }

    /**
     * Handles an inbound {@code 0x02} Resume control offset from the peer.
     * Returns {@code false} if the offset is invalid or the transfer is closed/cancelled.
     */
    boolean handleResume(long nextByteOffset) {
        if (closed || cancelled || nextByteOffset < 0L || nextByteOffset > totalBytes) {
            return false;
        }
        if (nextByteOffset == 0L) {
            firstSent = false;
            bytesSent = 0L;
        } else {
            firstSent = true;
            bytesSent = nextByteOffset;
        }
        return true;
    }

    OutboundFrame buildCancelFrame(int cancelReason) {
        cancelled = true;
        closeResources();
        byte[] payload = new byte[] {
                (byte) TYPE_CANCEL,
                (byte) (cancelReason & 0xff)
        };
        try {
            return new OutboundFrame(
                    topic,
                    sequence,
                    messageUuid,
                    0,
                    payload,
                    true,
                    bytesSent,
                    totalBytes);
        } finally {
            wipe(payload);
        }
    }

    static byte[] buildResumePayload(long nextByteOffset) {
        if (nextByteOffset < 0L || (nextByteOffset >>> 56) != 0L) {
            throw new IllegalArgumentException("Invalid resource resume offset");
        }
        byte[] out = new byte[8];
        writeBe56ChunkHeader(out, TYPE_RESUME, nextByteOffset);
        return out;
    }

    static byte[] buildCancelPayload(int reason) {
        return new byte[] { (byte) TYPE_CANCEL, (byte) (reason & 0xff) };
    }

    private byte[] readSlice(long offset, int length) throws IOException {
        if (length == 0) {
            return new byte[0];
        }
        if (memoryBytes != null) {
            int start = (int) offset;
            return Arrays.copyOfRange(memoryBytes, start, start + length);
        }
        if (fileChannel == null) {
            throw new IllegalStateException("Resource transfer channel is closed");
        }
        byte[] buf = new byte[length];
        ByteBuffer dst = ByteBuffer.wrap(buf);
        long pos = offset;
        boolean ok = false;
        try {
            while (dst.hasRemaining()) {
                int read = fileChannel.read(dst, pos);
                if (read < 0) {
                    throw new IOException("Unexpected EOF while reading resource transfer file");
                }
                pos += read;
            }
            ok = true;
            return buf;
        } finally {
            if (!ok) {
                wipe(buf);
            }
        }
    }

    private static void writeBe56ChunkHeader(byte[] dest, int type, long offset) {
        dest[0] = (byte) (type & 0xff);
        dest[1] = (byte) ((offset >>> 48) & 0xff);
        dest[2] = (byte) ((offset >>> 40) & 0xff);
        dest[3] = (byte) ((offset >>> 32) & 0xff);
        dest[4] = (byte) ((offset >>> 24) & 0xff);
        dest[5] = (byte) ((offset >>> 16) & 0xff);
        dest[6] = (byte) ((offset >>> 8) & 0xff);
        dest[7] = (byte) (offset & 0xff);
    }

    private static byte[] tryGzip(byte[] raw) {
        if (raw == null || raw.length < 32) {
            return null;
        }
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(raw.length);
             GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
            gzip.write(raw);
            gzip.finish();
            return baos.toByteArray();
        } catch (IOException ignored) {
            return null;
        }
    }

    static String sanitizeWireFileName(String name) {
        if (name == null || name.isEmpty()) {
            return "file.bin";
        }
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String base = slash >= 0 ? name.substring(slash + 1) : name;
        StringBuilder out = new StringBuilder(Math.min(base.length(), 180));
        for (int i = 0; i < base.length() && out.length() < 180; i++) {
            char c = base.charAt(i);
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '+' || c == '-') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        String sanitized = out.toString();
        while (sanitized.contains("..")) {
            sanitized = sanitized.replace("..", "_");
        }
        if (sanitized.isEmpty() || ".".equals(sanitized)) {
            return "file.bin";
        }
        return sanitized;
    }

    private static Map<String, Object> copyMetadata(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object val = entry.getValue();
            if (val instanceof byte[] bytes) {
                copy.put(entry.getKey(), bytes.clone());
            } else {
                copy.put(entry.getKey(), val);
            }
        }
        return copy;
    }

    private void closeResources() {
        if (fileChannel != null) {
            try {
                fileChannel.close();
            } catch (IOException ignored) {
            }
            fileChannel = null;
        }
        if (memoryBytes != null) {
            wipe(memoryBytes);
            memoryBytes = null;
        }
        if (metadata != null) {
            for (Object val : metadata.values()) {
                if (val instanceof byte[] bytes) {
                    wipe(bytes);
                }
            }
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        closeResources();
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
