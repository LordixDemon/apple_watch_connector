package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Queue;

/** Shared deterministic {@link SecureRandom} implementations for {@code :core} tests. */
final class DeterministicSecureRandom {

    private DeterministicSecureRandom() { }

    /** Returns a {@link SecureRandom} that fills every {@code nextBytes} call with exact {@code bytes}. */
    static SecureRandom fixed(byte[] bytes) {
        byte[] copy = bytes.clone();
        return new SecureRandom() {
            @Override
            public void nextBytes(byte[] output) {
                if (output.length != copy.length) {
                    throw new IllegalArgumentException("Unexpected random request length");
                }
                System.arraycopy(copy, 0, output, 0, output.length);
            }
        };
    }

    /** Returns a {@link SecureRandom} that serves queued byte arrays on successive {@code nextBytes} calls. */
    static SecureRandom scripted(byte[]... values) {
        Queue<byte[]> queue = new ArrayDeque<>(values.length);
        for (byte[] value : values) {
            queue.add(value.clone());
        }
        return new SecureRandom() {
            @Override
            public void nextBytes(byte[] output) {
                byte[] value = queue.remove();
                if (value.length != output.length) {
                    throw new IllegalStateException("Scripted random length mismatch");
                }
                System.arraycopy(value, 0, output, 0, output.length);
            }
        };
    }

    /** Returns a {@link SecureRandom} producing {@code (byte) start, (byte) (start + 1), ...}. */
    static SecureRandom incrementing() {
        return incrementing(0);
    }

    static SecureRandom incrementing(int start) {
        return new SecureRandom() {
            private int next = start;

            @Override
            public void nextBytes(byte[] bytes) {
                for (int index = 0; index < bytes.length; index++) {
                    bytes[index] = (byte) next++;
                }
            }
        };
    }

    /** Returns a {@link SecureRandom} returning {@code values} in order from {@link #nextInt()}. */
    static SecureRandom ints(int... values) {
        int[] copy = values.clone();
        return new SecureRandom() {
            private int index;

            @Override
            public int nextInt() {
                if (index >= copy.length) {
                    throw new IllegalStateException("Test random sequence is exhausted");
                }
                return copy[index++];
            }
        };
    }
}
