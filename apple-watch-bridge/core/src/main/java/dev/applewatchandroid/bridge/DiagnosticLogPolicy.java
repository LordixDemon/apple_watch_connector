package dev.applewatchandroid.bridge;

/**
 * Release logging defaults for the protocol helper. A stock iPhone keeps no per-packet journal, so routine
 * link traffic is dropped at its source (before it is formatted onto the helper's stdout pipe) unless wire
 * diagnostics are enabled with {@code -Dwatch.wire.verbose=true}. Errors, retransmissions, state changes and
 * session start/stop are always kept.
 */
public final class DiagnosticLogPolicy {
    /** Helper JVM property that enables per-packet wire diagnostics. */
    public static final String VERBOSE_PROPERTY = "watch.wire.verbose";

    private static volatile boolean verbose =
            "true".equalsIgnoreCase(System.getProperty(VERBOSE_PROPERTY));

    /** Per-packet, per-frame and per-acknowledgement lines (thousands per minute on a live link). */
    private static final String[] ROUTINE_PREFIXES = {
            "[ERTM TX] RR", "[ERTM RX cid=", "[ERTM ACK", "[ERTM RR-STALE", "[ERTM RX] SREJ ignored",
            "PAIRED NORMAL ERTM RX:", "NORMAL ERTM KEEPALIVE", "NORMAL IDS RX", "NORMAL RX:",
            "NORMAL OUTBOUND APP TX", "NORMAL LINK DIRECTOR CONTROL", "[LiveIds]", "[NormalLink", "[TCP RX",
            "[TCP Router] accept:",
            "[Lowpan", "[KnownIp", "[NR RX]", "[OUTBOUND APP TX]", "TCP CHECKSUM:", "HCI ACL CREDIT STATUS",
            "IDS EVENT: type=ACK_SENT", "IDS EVENT: type=ACK_RECEIVED", "IDS EVENT: type=APP_ACK_SENT",
            "IDS EVENT: type=APP_ACK_RECEIVED", "IDS EVENT: type=PROTOBUF_SENT",
            "IDS EVENT: type=PROTOBUF_RECEIVED", "IDS EVENT: type=DATA_SENT", "IDS EVENT: type=DATA_RECEIVED",
            "IDS EVENT: type=KEEP_ALIVE_RECEIVED", "IDS DICTIONARY RX:",
    };

    private DiagnosticLogPolicy() { }

    public static boolean verbose() { return verbose; }

    /** Runtime override (tests, or a host that toggles wire diagnostics without a restart). */
    public static void setVerbose(boolean enabled) { verbose = enabled; }

    /** True when the line should be written/emitted under the current verbosity. */
    public static boolean shouldLog(String message) {
        return verbose || !isRoutineTraffic(message);
    }

    /** Classifies high-frequency link traffic by its message prefix. */
    public static boolean isRoutineTraffic(String message) {
        if (message == null || message.isEmpty()) return false;
        for (String prefix : ROUTINE_PREFIXES) if (message.startsWith(prefix)) return true;
        return false;
    }
}
