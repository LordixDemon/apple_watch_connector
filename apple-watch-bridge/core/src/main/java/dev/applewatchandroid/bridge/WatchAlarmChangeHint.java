package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Watch-side alarm change hint and recent snooze/dismiss action extractor for inbound
 * {@code NPSUserDefaultsBackupMsg} ({@link PairedSyncCodec#PROTOBUF_TYPE_USER_DEFAULT_BACKUP})
 * carrying {@code domain = "com.apple.mobiletimerd"} and key {@code "MTAlarms"}.
 *
 * <p>Delegates protobuf decoding exclusively to {@link PairedSyncCodec#decodeBackup(byte[])},
 * unconditionally wipes all copied key values and decoded plist trees in {@code finally}, and
 * emits only alarm identifiers and bounded timestamps (never labels or schedules).</p>
 */
final class WatchAlarmChangeHint {
    static final String DOMAIN = "com.apple.mobiletimerd";
    static final String ALARMS_KEY = "MTAlarms";
    static final String OUTPUT_HINT = "WATCH_ALARM_HINT";
    static final String OUTPUT_ACTION = "WATCH_ALARM_ACTION:";
    static final long RECENT_MS = 5 * 60_000L;
    static final int MAX_EVENTS = 16;
    static final int MAX_ALARM_ID_LENGTH = 64;

    private static final long COCOA_EPOCH_MS = 978_307_200_000L;
    private static final double MIN_COCOA_SECONDS = -3.15576e9;
    private static final double MAX_COCOA_SECONDS = 3.15576e9;
    private static final long MIN_ACTION_AT_MS = 1L;
    private static final long MAX_ACTION_AT_MS = 4_134_067_200_000L;
    private static final long MAX_UNMODIFIED_SNOOZE_HORIZON_MS = 30 * 60_000L;
    private static final Pattern ALARM_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern UUID_PATTERN =
            Pattern.compile("^[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}$");

    enum ActionKind {
        SNOOZED,
        DISMISSED
    }

    /** A recent Watch snooze or dismiss action: kind, validated alarm ID, and bounded epoch ms. */
    record Action(ActionKind kind, String alarmId, long atMs) {
        Action {
            if (kind == null
                    || !isValidAlarmId(alarmId)
                    || atMs < MIN_ACTION_AT_MS
                    || atMs > MAX_ACTION_AT_MS) {
                throw new IllegalArgumentException("Invalid Watch alarm action");
            }
        }

        String formatLine() {
            return OUTPUT_ACTION + kind.name() + ":" + alarmId + ":" + atMs;
        }

        /** Matches Siri alarm identifiers of the form {@code x-apple-clock:alarm?id=<UUID>}. */
        boolean matchesWatchIdentifier(String watchIdentifier) {
            return watchIdentifier != null
                    && watchIdentifier.toUpperCase(Locale.ROOT)
                            .endsWith("?ID=" + alarmId.toUpperCase(Locale.ROOT));
        }

        @Override
        public String toString() {
            return "WatchAlarmAction[kind=" + kind + ", atMs=" + atMs + "]";
        }
    }

    private WatchAlarmChangeHint() { }

    static boolean isValidAlarmId(String alarmId) {
        return alarmId != null
                && alarmId.length() <= MAX_ALARM_ID_LENGTH
                && ALARM_ID_PATTERN.matcher(alarmId).matches();
    }

    /**
     * Extracts recent snooze/dismiss actions from an already-decoded PairedSync backup message
     * using {@link System#currentTimeMillis()}.
     *
     * @return {@code null} when {@code backup} is not a {@code com.apple.mobiletimerd / MTAlarms}
     *         backup (or carries a corrupt plist); an empty list when it is an alarm backup with
     *         no recent snooze/dismiss actions; or up to {@value #MAX_EVENTS} recent actions.
     */
    static List<Action> events(PairedSyncCodec.UserDefaultsMessage backup) {
        return events(backup, System.currentTimeMillis());
    }

    /** Deterministic-clock overload of {@link #events(PairedSyncCodec.UserDefaultsMessage)}. */
    static List<Action> events(PairedSyncCodec.UserDefaultsMessage backup, long nowMs) {
        if (backup == null || !DOMAIN.equals(backup.domain)) {
            return null;
        }
        List<PairedSyncCodec.UserDefaultsKey> keys;
        try {
            keys = backup.keys();
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        byte[] raw = null;
        Object root = null;
        try {
            boolean found = false;
            for (PairedSyncCodec.UserDefaultsKey key : keys) {
                if (ALARMS_KEY.equals(key.key)) {
                    found = true;
                    raw = key.value();
                    break;
                }
            }
            if (!found) {
                return null;
            }
            if (raw == null || raw.length == 0) {
                return List.of();
            }
            root = AppleBinaryPropertyList.decode(raw);
            return extractRecentActions(root, nowMs);
        } catch (IllegalArgumentException malformed) {
            return null;
        } finally {
            if (raw != null) {
                Arrays.fill(raw, (byte) 0);
            }
            if (root != null) {
                IdsMessageProtectionIdentity.wipeValues(root);
            }
            for (PairedSyncCodec.UserDefaultsKey key : keys) {
                key.destroy();
            }
        }
    }

    /**
     * Decodes a raw {@code NPSUserDefaultsBackupMsg} payload via
     * {@link PairedSyncCodec#decodeBackup(byte[])}, extracts recent Watch alarm actions, and
     * unconditionally destroys the decoded backup in {@code finally}.
     */
    static List<Action> eventsFromBackupPayload(byte[] payload) {
        return eventsFromBackupPayload(payload, System.currentTimeMillis());
    }

    /** Deterministic-clock overload of {@link #eventsFromBackupPayload(byte[])}. */
    static List<Action> eventsFromBackupPayload(byte[] payload, long nowMs) {
        if (payload == null) {
            return null;
        }
        PairedSyncCodec.UserDefaultsMessage backup = null;
        try {
            backup = PairedSyncCodec.decodeBackup(payload);
            return events(backup, nowMs);
        } catch (IllegalArgumentException malformed) {
            return null;
        } finally {
            if (backup != null) {
                backup.destroy();
            }
        }
    }

    /** Formats stdout lines for a non-null result of {@link #events}. */
    static List<String> formatLines(List<Action> actions) {
        if (actions == null) {
            return List.of();
        }
        List<String> lines = new ArrayList<>(1 + actions.size());
        lines.add(OUTPUT_HINT);
        for (Action action : actions) {
            lines.add(action.formatLine());
        }
        return List.copyOf(lines);
    }

    /**
     * Parses a single {@code WATCH_ALARM_ACTION:<SNOOZED|DISMISSED>:<alarmId>:<atMs>} line.
     * Returns {@code null} when the line does not match or fails validation.
     */
    static Action parseActionLine(String line) {
        if (line == null || !line.startsWith(OUTPUT_ACTION) || line.length() > 128) {
            return null;
        }
        String body = line.substring(OUTPUT_ACTION.length());
        String[] parts = body.split(":", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            ActionKind kind = ActionKind.valueOf(parts[0]);
            long atMs = Long.parseLong(parts[2]);
            return new Action(kind, parts[1], atMs);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static List<Action> extractRecentActions(Object root, long nowMs) {
        if (!(root instanceof Map<?, ?> top) || !(top.get(ALARMS_KEY) instanceof List<?> alarms)) {
            return List.of();
        }
        List<Action> actions = new ArrayList<>();
        for (Object item : alarms) {
            // watchOS archives each alarm dictionary as {"$MTAlarm": {...}}.
            if (item instanceof Map<?, ?> wrapper
                    && wrapper.size() == 1
                    && wrapper.get("$MTAlarm") != null) {
                item = wrapper.get("$MTAlarm");
            }
            if (!(item instanceof Map<?, ?> alarm)
                    || !(alarm.get("MTAlarmID") instanceof String rawId)
                    || !isValidAlarmId(rawId)) {
                continue;
            }
            boolean hasModified = alarm.containsKey("MTAlarmLastModifiedDate");
            long modifiedMs = cocoaToEpochMs(alarm.get("MTAlarmLastModifiedDate"));
            if (hasModified && (modifiedMs <= 0 || Math.abs(nowMs - modifiedMs) > RECENT_MS)) {
                continue;
            }
            Object dismissedObj = alarm.get("MTAlarmDismissDate");
            if (dismissedObj == null) {
                dismissedObj = alarm.get("MTAlarmDismissedDate");
            }
            long dismissedMs = cocoaToEpochMs(dismissedObj);
            long snoozeMs = cocoaToEpochMs(alarm.get("MTAlarmSnoozeFireDate"));

            boolean dismissed = dismissedMs > 0
                    && Math.abs(nowMs - dismissedMs) <= RECENT_MS
                    && (!hasModified || dismissedMs >= modifiedMs - 2_000L);
            boolean snoozed = !dismissed
                    && snoozeMs > nowMs
                    && (hasModified
                            ? Math.abs(nowMs - modifiedMs) <= RECENT_MS
                            : snoozeMs - nowMs <= MAX_UNMODIFIED_SNOOZE_HORIZON_MS);
            if (!dismissed && !snoozed) {
                continue;
            }
            String alarmId = UUID_PATTERN.matcher(rawId).matches()
                    ? rawId.toUpperCase(Locale.ROOT)
                    : rawId;
            try {
                actions.add(dismissed
                        ? new Action(ActionKind.DISMISSED, alarmId, dismissedMs)
                        : new Action(ActionKind.SNOOZED, alarmId, snoozeMs));
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            if (actions.size() == MAX_EVENTS) {
                break;
            }
        }
        return List.copyOf(actions);
    }

    private static long cocoaToEpochMs(Object date) {
        if (!(date instanceof AppleBinaryPropertyList.CocoaDate cocoa)) {
            return 0L;
        }
        double seconds = cocoa.secondsSince2001();
        if (!Double.isFinite(seconds)
                || seconds < MIN_COCOA_SECONDS
                || seconds > MAX_COCOA_SECONDS) {
            return 0L;
        }
        long epochMs = Math.round(seconds * 1000.0) + COCOA_EPOCH_MS;
        return epochMs >= MIN_ACTION_AT_MS && epochMs <= MAX_ACTION_AT_MS ? epochMs : 0L;
    }
}
