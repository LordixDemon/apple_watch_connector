package dev.applewatchandroid.bridge;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Android Keystore AES-256-GCM storage for user-supplied phone Wi-Fi
 * credentials, shared between the main Bridge process and its isolated
 * {@code :hci} process (same UID). Plaintext passwords never touch disk, logs,
 * or IPC state snapshots.
 */
final class BridgeWifiCredentialStore {
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String KEY_ALIAS = "apple_watch_bridge_wifi_v1";
    private static final String FILE_NAME = "wifi-credential.v1.aesgcm";
    private static final String PREFS_NAME = "watch_wifi_meta";
    private static final String PREF_SAVED_SSID = "saved_ssid";
    private static final String PREF_SAVED_SECURITY = "saved_security";
    private static final String PREF_SAVED_HIDDEN = "saved_hidden";
    private static final byte[] CONTAINER_MAGIC = "AWWF1".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_CONTAINER_LENGTH = 1024;
    private static final Object LOCK = new Object();

    private BridgeWifiCredentialStore() { }

    static void save(Context context, String ssid, String password) throws Exception {
        save(context, ssid, password, WifiNetworkSyncCodec.SecurityMode.WPA2_PSK, false);
    }

    static void save(
            Context context,
            String ssid,
            String password,
            WifiNetworkSyncCodec.SecurityMode security,
            boolean hidden) throws Exception {
        if (security == null) throw new IllegalArgumentException("Missing Wi-Fi security mode");
        Context app = context.getApplicationContext();
        byte[] plaintext = null;
        byte[] ciphertext = null;
        byte[] iv = null;
        byte[] container = null;
        byte[] verified = null;
        synchronized (LOCK) {
            try {
                plaintext = WifiCredentialEnvelope.encode(ssid, password, security, hidden);
                SecretKey key = getOrCreateKey();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key);
                iv = cipher.getIV();
                if (iv == null || iv.length < 12 || iv.length > 16) {
                    throw new IOException("Unexpected Keystore GCM IV length");
                }
                ciphertext = cipher.doFinal(plaintext);
                container = new byte[CONTAINER_MAGIC.length + 1 + iv.length + ciphertext.length];
                int offset = 0;
                System.arraycopy(CONTAINER_MAGIC, 0, container, offset, CONTAINER_MAGIC.length);
                offset += CONTAINER_MAGIC.length;
                container[offset++] = (byte) iv.length;
                System.arraycopy(iv, 0, container, offset, iv.length);
                offset += iv.length;
                System.arraycopy(ciphertext, 0, container, offset, ciphertext.length);

                File file = new File(app.getFilesDir(), FILE_NAME);
                writeAtomic(file, container);
                verified = readCurrentArchive(app.getFilesDir());
                if (verified == null || verified.length == 0) {
                    throw new IOException("Encrypted Wi-Fi readback verification failed");
                }
                app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(PREF_SAVED_SSID, ssid)
                        .putString(PREF_SAVED_SECURITY, security.name())
                        .putBoolean(PREF_SAVED_HIDDEN, hidden)
                        .commit();
            } finally {
                wipe(plaintext);
                wipe(ciphertext);
                wipe(iv);
                wipe(container);
                wipe(verified);
            }
        }
    }

    static void clear(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            deleteQuietly(new File(app.getFilesDir(), FILE_NAME));
            deleteQuietly(new File(app.getFilesDir(), FILE_NAME + ".bak"));
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(PREF_SAVED_SSID)
                    .remove(PREF_SAVED_SECURITY)
                    .remove(PREF_SAVED_HIDDEN)
                    .commit();
        }
    }

    static boolean hasSavedCredentials(Context context) {
        if (context == null) return false;
        Context app = context.getApplicationContext();
        File filesDir = app != null ? app.getFilesDir() : context.getFilesDir();
        return hasSavedCredentials(filesDir);
    }

    static boolean hasSavedCredentials(File filesDir) {
        if (filesDir == null) return false;
        synchronized (LOCK) {
            return new File(filesDir, FILE_NAME).isFile();
        }
    }

    static String savedSsid(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            File file = new File(app.getFilesDir(), FILE_NAME);
            if (!file.isFile()) return "";
            String ssid = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(PREF_SAVED_SSID, "");
            return ssid == null ? "" : ssid;
        }
    }

    static String savedSecurity(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            File file = new File(app.getFilesDir(), FILE_NAME);
            if (!file.isFile()) return WifiNetworkSyncCodec.SecurityMode.WPA2_PSK.name();
            String security = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(PREF_SAVED_SECURITY, WifiNetworkSyncCodec.SecurityMode.WPA2_PSK.name());
            try {
                return WifiNetworkSyncCodec.SecurityMode.fromName(security).name();
            } catch (IllegalArgumentException invalid) {
                return WifiNetworkSyncCodec.SecurityMode.WPA2_PSK.name();
            }
        }
    }

    static boolean savedHidden(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            File file = new File(app.getFilesDir(), FILE_NAME);
            if (!file.isFile()) return false;
            return app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(PREF_SAVED_HIDDEN, false);
        }
    }

    /**
     * Decrypts saved credentials from {@code filesDir} and encodes a fresh
     * Watch V2 ADD Wi-Fi archive, or returns {@code null} when none are saved.
     */
    static byte[] readCurrentArchive(File filesDir) throws Exception {
        if (filesDir == null) return null;
        File file = new File(filesDir, FILE_NAME);
        byte[] container = null;
        byte[] iv = null;
        byte[] plaintext = null;
        synchronized (LOCK) {
            if (!file.isFile()) return null;
            try {
                container = readBounded(file);
                int diff = 0;
                for (int i = 0; i < CONTAINER_MAGIC.length; i++) {
                    diff |= container[i] ^ CONTAINER_MAGIC[i];
                }
                if (diff != 0) {
                    throw new IOException("Invalid encrypted Wi-Fi container magic");
                }
                int ivLen = container[CONTAINER_MAGIC.length] & 0xFF;
                int ctOffset = CONTAINER_MAGIC.length + 1 + ivLen;
                if (ivLen < 12 || ivLen > 16 || ctOffset + 16 > container.length) {
                    throw new IOException("Invalid encrypted Wi-Fi container IV");
                }
                iv = Arrays.copyOfRange(container, CONTAINER_MAGIC.length + 1, ctOffset);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
                plaintext = cipher.doFinal(container, ctOffset, container.length - ctOffset);
                return WifiCredentialEnvelope.decodeToArchive(plaintext);
            } finally {
                wipe(container);
                wipe(iv);
                wipe(plaintext);
            }
        }
    }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
        ks.load(null);
        KeyStore.Entry existing = ks.getEntry(KEY_ALIAS, null);
        if (existing instanceof KeyStore.SecretKeyEntry entry) {
            return entry.getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    private static void writeAtomic(File file, byte[] bytes) throws IOException {
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream out = atomic.startWrite();
        boolean committed = false;
        try {
            out.write(bytes);
            out.flush();
            atomic.finishWrite(out);
            committed = true;
        } finally {
            if (!committed) atomic.failWrite(out);
        }
    }

    private static byte[] readBounded(File file) throws IOException {
        long len = file.length();
        if (len < CONTAINER_MAGIC.length + 1 + 12 + 16 || len > MAX_CONTAINER_LENGTH) {
            throw new IOException("Encrypted Wi-Fi container size out of bounds");
        }
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) len)) {
            byte[] buf = new byte[256];
            try {
                int read;
                while ((read = in.read(buf)) != -1) {
                    out.write(buf, 0, read);
                    if (out.size() > MAX_CONTAINER_LENGTH) {
                        throw new IOException("Encrypted Wi-Fi container exceeded bound");
                    }
                }
                return out.toByteArray();
            } finally {
                wipe(buf);
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (!file.exists()) return;
        try {
            long len = file.length();
            if (len > 0 && len <= MAX_CONTAINER_LENGTH) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(new byte[(int) len]);
                    out.flush();
                }
            }
        } catch (IOException ignored) { }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }
}
