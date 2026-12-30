package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Objects;

/**
 * {@link ByteArrayOutputStream} whose internal buffer is zeroed whenever it grows, resets, or closes.
 */
final class WipeableByteArrayOutputStream extends ByteArrayOutputStream {
    WipeableByteArrayOutputStream() {
        super();
    }

    WipeableByteArrayOutputStream(int size) {
        super(size);
    }

    @Override
    public synchronized void write(int b) {
        ensureCapacityWiping((long) count + 1L);
        buf[count] = (byte) b;
        count += 1;
    }

    @Override
    public synchronized void write(byte[] b, int off, int len) {
        Objects.requireNonNull(b);
        if (off < 0 || len < 0 || off > b.length - len) {
            throw new IndexOutOfBoundsException();
        }
        if (len == 0) {
            return;
        }
        ensureCapacityWiping((long) count + (long) len);
        System.arraycopy(b, off, buf, count, len);
        count += len;
    }

    private void ensureCapacityWiping(long minCapacity) {
        if (minCapacity > buf.length) {
            if (minCapacity > Integer.MAX_VALUE - 8L) {
                throw new OutOfMemoryError();
            }
            long doubled = (long) buf.length << 1;
            int newCap = (int) Math.min(Integer.MAX_VALUE - 8L, Math.max(minCapacity, doubled));
            byte[] next = new byte[newCap];
            System.arraycopy(buf, 0, next, 0, count);
            Arrays.fill(buf, (byte) 0);
            buf = next;
        }
    }

    synchronized void wipe() {
        Arrays.fill(buf, (byte) 0);
        count = 0;
    }

    @Override
    public synchronized void reset() {
        wipe();
    }

    @Override
    public synchronized void close() {
        wipe();
    }
}
