package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

/** Order-sensitive SHA-256 over encoded call-history records and their identifiers (no contents kept). */
final class CallHistoryDigest {
    private CallHistoryDigest() { }

    static String of(List<byte[]> records, Collection<String> identifiers) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (byte[] record : records) {
                digest.update(ByteBuffer.allocate(4).putInt(record.length).array());
                digest.update(record);
            }
            List<String> sorted = new ArrayList<>(identifiers);
            java.util.Collections.sort(sorted);
            for (String id : sorted) {
                byte[] bytes = id.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return Base64.getEncoder().encodeToString(digest.digest());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
