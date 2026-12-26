package dev.applewatchandroid.bridge;

import java.util.Arrays;

/**
 * Pure Java, zero-dependency, strictly bounds-checked raw LZ4 block compressor and
 * decompressor compatible with Apple {@code libcompression} {@code COMPRESSION_LZ4_RAW}
 * used inside WatchConnectivity {@code PizBuf} payloads.
 */
final class Lz4BlockCodec {
    static final int MAX_DECOMPRESSED_BYTES = 512 * 1024;
    private static final int MIN_MATCH = 4;
    private static final int LAST_LITERALS = 5;
    private static final int MFLIMIT = 12;
    private static final int MAX_DISTANCE = 65_535;
    private static final int HASH_LOG = 14;
    private static final int HASH_TABLE_SIZE = 1 << HASH_LOG;
    private static final int HASH_SHIFT = 32 - HASH_LOG;
    private static final int HASH_MULTIPLIER = 0x9E3779B1;

    private Lz4BlockCodec() {
    }

    static byte[] decompress(byte[] src, int srcOff, int srcLen, int maxOutputBytes) {
        if (src == null
                || srcOff < 0
                || srcLen < 0
                || srcOff > src.length
                || srcLen > src.length - srcOff) {
            throw new IllegalArgumentException("Invalid LZ4 input range");
        }
        if (maxOutputBytes < 0 || maxOutputBytes > MAX_DECOMPRESSED_BYTES) {
            throw new IllegalArgumentException("Invalid LZ4 output cap");
        }
        if (srcLen == 0) {
            return new byte[0];
        }
        int end = srcOff + srcLen;
        int pos = srcOff;
        int initialCap = Math.min(maxOutputBytes, Math.max(64, Math.min(srcLen * 2, 16 * 1024)));
        byte[] out = new byte[initialCap];
        int outPos = 0;
        try {
            while (pos < end) {
                int token = src[pos++] & 0xff;
                int litLen = token >>> 4;
                if (litLen == 15) {
                    while (true) {
                        if (pos >= end) {
                            throw new IllegalArgumentException("Truncated LZ4 literal length");
                        }
                        int add = src[pos++] & 0xff;
                        litLen += add;
                        if (litLen < 0 || litLen > maxOutputBytes) {
                            throw new IllegalArgumentException("LZ4 literal length exceeds cap");
                        }
                        if (add != 255) {
                            break;
                        }
                    }
                }
                if (litLen > end - pos) {
                    throw new IllegalArgumentException("Truncated LZ4 literal bytes");
                }
                if (litLen > maxOutputBytes - outPos) {
                    throw new IllegalArgumentException("LZ4 output exceeds cap");
                }
                out = ensureCapacity(out, outPos + litLen, maxOutputBytes);
                System.arraycopy(src, pos, out, outPos, litLen);
                pos += litLen;
                outPos += litLen;

                if (pos == end) {
                    break;
                }
                if (end - pos < 2) {
                    throw new IllegalArgumentException("Truncated LZ4 match offset");
                }
                int offset = (src[pos] & 0xff) | ((src[pos + 1] & 0xff) << 8);
                pos += 2;
                if (offset <= 0 || offset > outPos) {
                    throw new IllegalArgumentException("Invalid LZ4 match offset");
                }

                int matchLen = (token & 0x0f) + MIN_MATCH;
                if ((token & 0x0f) == 15) {
                    while (true) {
                        if (pos >= end) {
                            throw new IllegalArgumentException("Truncated LZ4 match length");
                        }
                        int add = src[pos++] & 0xff;
                        matchLen += add;
                        if (matchLen < 0 || matchLen > maxOutputBytes) {
                            throw new IllegalArgumentException("LZ4 match length exceeds cap");
                        }
                        if (add != 255) {
                            break;
                        }
                    }
                }
                if (matchLen > maxOutputBytes - outPos) {
                    throw new IllegalArgumentException("LZ4 match output exceeds cap");
                }
                out = ensureCapacity(out, outPos + matchLen, maxOutputBytes);
                int matchPos = outPos - offset;
                for (int i = 0; i < matchLen; i++) {
                    out[outPos++] = out[matchPos + i];
                }
            }
            return Arrays.copyOf(out, outPos);
        } finally {
            Arrays.fill(out, (byte) 0);
        }
    }

    static byte[] compress(byte[] src) {
        if (src == null) {
            throw new IllegalArgumentException("LZ4 input is null");
        }
        if (src.length > MAX_DECOMPRESSED_BYTES) {
            throw new IllegalArgumentException("LZ4 input exceeds cap");
        }
        if (src.length == 0) {
            return new byte[0];
        }
        int srcLen = src.length;
        int maxCompressed = srcLen + (srcLen / 255) + 16;
        byte[] dst = new byte[maxCompressed];
        int[] hashTable = new int[HASH_TABLE_SIZE];
        Arrays.fill(hashTable, -1);
        int dstPos = 0;
        try {
            int anchor = 0;
            if (srcLen >= MFLIMIT) {
                int matchLimit = srcLen - LAST_LITERALS;
                int mfLimit = srcLen - MFLIMIT;
                int pos = 0;
                hashTable[hash4(src, 0)] = 0;
                pos = 1;

                while (pos <= mfLimit) {
                    int step = 1;
                    int searchMatchNb = 1 << 6;
                    int ref = -1;
                    while (pos <= mfLimit) {
                        int h = hash4(src, pos);
                        int candidate = hashTable[h];
                        hashTable[h] = pos;
                        if (candidate >= 0
                                && pos - candidate <= MAX_DISTANCE
                                && equals4(src, candidate, pos)) {
                            ref = candidate;
                            break;
                        }
                        pos += step;
                        step = (searchMatchNb++) >>> 6;
                    }
                    if (ref < 0) {
                        break;
                    }

                    // Expand match backward where possible before anchor.
                    while (pos > anchor && ref > 0 && src[pos - 1] == src[ref - 1]) {
                        pos--;
                        ref--;
                    }

                    int litLen = pos - anchor;
                    int tokenPos = dstPos++;
                    if (litLen >= 15) {
                        dst[tokenPos] = (byte) 0xf0;
                        int rem = litLen - 15;
                        while (rem >= 255) {
                            dst[dstPos++] = (byte) 0xff;
                            rem -= 255;
                        }
                        dst[dstPos++] = (byte) rem;
                    } else {
                        dst[tokenPos] = (byte) (litLen << 4);
                    }
                    if (litLen > 0) {
                        System.arraycopy(src, anchor, dst, dstPos, litLen);
                        dstPos += litLen;
                    }

                    // Write match offset (16-bit LE).
                    int offset = pos - ref;
                    dst[dstPos++] = (byte) (offset & 0xff);
                    dst[dstPos++] = (byte) ((offset >>> 8) & 0xff);

                    // Count match length beyond MIN_MATCH.
                    pos += MIN_MATCH;
                    ref += MIN_MATCH;
                    int matchExtra = 0;
                    while (pos < matchLimit && src[pos] == src[ref]) {
                        pos++;
                        ref++;
                        matchExtra++;
                    }

                    if (matchExtra >= 15) {
                        dst[tokenPos] |= 0x0f;
                        int rem = matchExtra - 15;
                        while (rem >= 255) {
                            dst[dstPos++] = (byte) 0xff;
                            rem -= 255;
                        }
                        dst[dstPos++] = (byte) rem;
                    } else {
                        dst[tokenPos] |= (byte) matchExtra;
                    }

                    anchor = pos;
                    if (pos <= mfLimit) {
                        hashTable[hash4(src, pos - 2)] = pos - 2;
                    }
                }
            }

            // Final literals sequence.
            int lastLiterals = srcLen - anchor;
            int tokenPos = dstPos++;
            if (lastLiterals >= 15) {
                dst[tokenPos] = (byte) 0xf0;
                int rem = lastLiterals - 15;
                while (rem >= 255) {
                    dst[dstPos++] = (byte) 0xff;
                    rem -= 255;
                }
                dst[dstPos++] = (byte) rem;
            } else {
                dst[tokenPos] = (byte) (lastLiterals << 4);
            }
            if (lastLiterals > 0) {
                System.arraycopy(src, anchor, dst, dstPos, lastLiterals);
                dstPos += lastLiterals;
            }
            return Arrays.copyOf(dst, dstPos);
        } finally {
            Arrays.fill(dst, (byte) 0);
            Arrays.fill(hashTable, 0);
        }
    }

    private static byte[] ensureCapacity(byte[] current, int needed, int maxOutputBytes) {
        if (needed <= current.length) {
            return current;
        }
        int nextCap = current.length;
        while (nextCap < needed) {
            int doubled = nextCap << 1;
            if (doubled <= 0 || doubled > maxOutputBytes) {
                nextCap = maxOutputBytes;
                break;
            }
            nextCap = doubled;
        }
        byte[] grown = Arrays.copyOf(current, nextCap);
        Arrays.fill(current, (byte) 0);
        return grown;
    }

    private static int hash4(byte[] buf, int pos) {
        int val = (buf[pos] & 0xff)
                | ((buf[pos + 1] & 0xff) << 8)
                | ((buf[pos + 2] & 0xff) << 16)
                | ((buf[pos + 3] & 0xff) << 24);
        return (val * HASH_MULTIPLIER) >>> HASH_SHIFT;
    }

    private static boolean equals4(byte[] buf, int a, int b) {
        return buf[a] == buf[b]
                && buf[a + 1] == buf[b + 1]
                && buf[a + 2] == buf[b + 2]
                && buf[a + 3] == buf[b + 3];
    }
}
