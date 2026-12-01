package dev.applewatchandroid.bridge;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** UI and foreground service share one rotation/write lock. No payloads belong here. */
final class BridgeJournal {
    private static final Object LOCK = new Object();
    private static final long MAX_LOG_BYTES = 5L * 1024 * 1024;
    private static final int KEEP_TAIL_BYTES = 1024 * 1024;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern(
            "uuuu-MM-dd HH:mm:ss.SSS XXX", Locale.US);
    private static File openFile;
    private static FileOutputStream openStream;
    private static long openBytes;

    static String entry(String line) {
        return "[" + ZonedDateTime.now().format(TIME) + "] " + line;
    }

    static boolean isHighFrequencyNoise(String line) {
        if (line == null) return false;
        return line.contains("HCI COMPLETED PACKETS")
                || line.contains("[ERTM")
                || line.contains(" ERTM ")
                || line.contains("payloadBytes=2; bytes logged=false")
                || line.contains("HCI ACL DATA")
                || line.contains("[NormalLink")
                || line.contains("[KnownIp")
                || line.contains("TCP CHECKSUM:")
                || line.contains("[TCP RX]")
                || line.contains("[TCP TX]")
                || line.contains("[TCP Router]")
                || line.contains("[LiveIds] acceptFrame:")
                || line.contains("NORMAL RX: cid=")
                || line.contains("NORMAL IDS RX")
                || line.contains("NORMAL LINK DIRECTOR CONTROL");
    }

    static void append(Context context, String entry) throws IOException {
        synchronized (LOCK) {
            File file = new File(context.getFilesDir(), "bluetooth-runs.log");
            if (openStream == null || !file.equals(openFile) || !file.isFile()) {
                closeQuietly();
                openFile = file;
                openBytes = file.isFile() ? file.length() : 0L;
                openStream = new FileOutputStream(file, true);
            }
            if (openBytes > MAX_LOG_BYTES) {
                closeQuietly();
                try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                    long len = raf.length();
                    if (len > KEEP_TAIL_BYTES) {
                        raf.seek(len - KEEP_TAIL_BYTES);
                        byte[] tail = new byte[KEEP_TAIL_BYTES];
                        raf.readFully(tail);
                        raf.setLength(0);
                        raf.seek(0);
                        raf.write(tail);
                        openBytes = KEEP_TAIL_BYTES;
                    } else {
                        openBytes = len;
                    }
                }
                openFile = file;
                openStream = new FileOutputStream(file, true);
            }
            byte[] lineBytes = (entry + "\n").getBytes(StandardCharsets.UTF_8);
            try {
                openStream.write(lineBytes);
                openStream.flush();
                openBytes += lineBytes.length;
            } catch (IOException error) {
                closeQuietly();
                throw error;
            }
        }
    }

    private static void closeQuietly() {
        if (openStream != null) {
            try { openStream.close(); } catch (IOException ignored) { }
            openStream = null;
        }
        openFile = null;
        openBytes = 0L;
    }
}
