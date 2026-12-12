package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Thread-safe persistent store for all binary-verified Watch {@code NanoPreferencesSync} settings.
 *
 * <p>Persists typed values ({@code BOOLEAN}, {@code INTEGER}, {@code FLOAT}, {@code DOUBLE},
 * {@code STRING}) plus per-setting provenance metadata ({@code origin}, {@code phoneWriteMs},
 * {@code observedAtMs}, {@code sourceTimestamp}) in {@code SharedPreferences("watch_settings")},
 * performs an idempotent one-time migration of the 4 legacy {@code watch_notif_*} keys from
 * {@code notification_relay}, enforces timestamp precedence against stale Watch echoes, and
 * clears values cleanly on Watch deletion tombstones and unpair.</p>
 */
final class WatchSettingsStore {
    static final String PREFS_NAME = "watch_settings";
    static final String LEGACY_NOTIFICATION_RELAY_PREFS = "notification_relay";
    static final String BUNDLE_KEY_WATCH_SETTINGS = "watchSettings";
    static final Object PREFS_LOCK = new Object();

    private static final String KEY_MIGRATED_LEGACY_V1 = "migrated_notification_relay_v1";
    private static final String KEY_VALUE_PREFIX = "val.";
    private static final String KEY_VALUE_BITS_PREFIX = "val_bits.";
    private static final String KEY_ORIGIN_PREFIX = "origin.";
    private static final String KEY_PHONE_WRITE_MS_PREFIX = "phone_write_ms.";
    private static final String KEY_OBSERVED_AT_MS_PREFIX = "observed_at.";
    private static final String KEY_SOURCE_TS_BITS_PREFIX = "source_ts_bits.";
    private static final String LEGACY_PHONE_WRITE_MS_PREFIX = "watch_notif_phone_write_ms.";

    enum Origin {
        PHONE("phone"),
        WATCH("watch");

        private final String wireName;

        Origin(String wireName) {
            this.wireName = wireName;
        }

        String wireName() {
            return wireName;
        }

        static Origin fromWireName(String wireName) {
            if (PHONE.wireName.equals(wireName)) {
                return PHONE;
            }
            if (WATCH.wireName.equals(wireName)) {
                return WATCH;
            }
            return null;
        }
    }

    /** Immutable stored state for a single Watch setting, including tombstones ({@code value == null}). */
    record StoredSetting(
            WatchSettingsCodec.Setting setting,
            Object value,
            Origin origin,
            long phoneWriteMs,
            long observedAtMs,
            Double sourceTimestamp) {

        StoredSetting {
            if (setting == null) {
                throw new IllegalArgumentException("Missing Watch setting");
            }
            if (origin == null) {
                throw new IllegalArgumentException("Missing Watch setting origin");
            }
            if (value != null) {
                value = setting.validateValue(value);
            }
            phoneWriteMs = Math.max(0L, phoneWriteMs);
            observedAtMs = Math.max(0L, observedAtMs);
            if (sourceTimestamp != null && (!Double.isFinite(sourceTimestamp) || sourceTimestamp <= 0.0)) {
                sourceTimestamp = null;
            }
        }

        boolean hasValue() {
            return value != null;
        }

        Boolean booleanValue() {
            return value instanceof Boolean flag ? flag : null;
        }

        Long integerValue() {
            return value instanceof Long number ? number : null;
        }

        Double doubleValue() {
            return value instanceof Double real ? real : null;
        }

        String stringValue() {
            return value instanceof String text ? text : null;
        }
    }

    private final SharedPreferences preferences;
    private final SharedPreferences legacyNotificationPrefs;

    WatchSettingsStore(Context context) {
        this(requireAppContext(context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                requireAppContext(context).getSharedPreferences(LEGACY_NOTIFICATION_RELAY_PREFS, Context.MODE_PRIVATE));
    }

    WatchSettingsStore(SharedPreferences preferences, SharedPreferences legacyNotificationPrefs) {
        if (preferences == null) {
            throw new IllegalArgumentException("Missing watch_settings SharedPreferences");
        }
        this.preferences = preferences;
        this.legacyNotificationPrefs = legacyNotificationPrefs;
    }

    private static Context requireAppContext(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("Missing Context");
        }
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    /**
     * Validates, normalizes, and persists a phone-originated write for {@code setting}.
     *
     * @throws IllegalArgumentException if {@code setting} is null or {@code rawValue} fails codec validation.
     * @return immutable stored setting snapshot, or {@code null} if the SharedPreferences commit failed.
     */
    StoredSetting recordPhoneWrite(WatchSettingsCodec.Setting setting, Object rawValue) {
        return recordPhoneWrite(setting, rawValue, System.currentTimeMillis());
    }

    StoredSetting recordPhoneWrite(WatchSettingsCodec.Setting setting, Object rawValue, long nowMs) {
        if (setting == null) {
            throw new IllegalArgumentException("Missing Watch setting");
        }
        Object normalized = setting.validateValue(rawValue);
        long writeMs = Math.max(0L, nowMs);
        synchronized (PREFS_LOCK) {
            migrateIfNeededLocked();
            long existingObservedAtMs = readObservedAtMsLocked(setting);
            Double existingSourceTs = readSourceTimestampLocked(setting);
            SharedPreferences.Editor edit = preferences.edit();
            putValueLocked(edit, setting, normalized);
            edit.putString(originKey(setting), Origin.PHONE.wireName());
            if (writeMs > 0L) {
                edit.putLong(phoneWriteMsKey(setting), writeMs);
            } else {
                edit.remove(phoneWriteMsKey(setting));
            }
            if (!edit.commit()) {
                return null;
            }
            return new StoredSetting(
                    setting,
                    normalized,
                    Origin.PHONE,
                    writeMs,
                    existingObservedAtMs,
                    existingSourceTs);
        }
    }

    /**
     * Applies a single Watch-observed {@link WatchSettingsObservation.Value} (including deletion
     * tombstones where {@code observation.value() == null}).
     *
     * @return {@code true} if persisted semantic state (value or origin) changed and committed.
     */
    boolean applyObserved(
            WatchSettingsCodec.Setting setting,
            WatchSettingsObservation.Value observation,
            long nowMs) {
        if (setting == null || observation == null) {
            return false;
        }
        long observedAtMs = observation.observedAt() > 0L ? observation.observedAt() : Math.max(0L, nowMs);
        Double rawSourceTs = Double.isFinite(observation.sourceTimestamp()) && observation.sourceTimestamp() > 0.0
                ? Double.valueOf(observation.sourceTimestamp())
                : null;
        return applyObserved(setting, observation.value(), rawSourceTs, observedAtMs);
    }

    /**
     * Applies a single Watch-observed value or tombstone with optional Apple CFAbsoluteTime
     * {@code sourceTimestamp}. Invalid non-null values fail closed and return {@code false}.
     */
    boolean applyObserved(
            WatchSettingsCodec.Setting setting,
            Object rawValue,
            Double sourceTimestamp,
            long observedAtMs) {
        if (setting == null) {
            return false;
        }
        Double normalizedSourceTs = normalizeSourceTimestamp(sourceTimestamp);
        long sourceUnixMs = normalizedSourceTs == null
                ? 0L
                : WatchSettingsCodec.sourceTimestampToUnixMs(normalizedSourceTs);
        if (sourceUnixMs <= 0L) {
            normalizedSourceTs = null;
        }
        return applyObservedWithUnixSourceMs(
                setting,
                rawValue,
                sourceUnixMs,
                normalizedSourceTs,
                Math.max(0L, observedAtMs));
    }

    /**
     * Applies a batch of Watch observations atomically under a single {@link #PREFS_LOCK}
     * acquisition and single {@code SharedPreferences.Editor.commit()}.
     *
     * @return {@code true} if at least one setting's persisted semantic state changed and committed.
     */
    boolean applyObservations(
            Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> observations,
            long nowMs) {
        if (observations == null || observations.isEmpty()) {
            return false;
        }
        long safeNowMs = Math.max(0L, nowMs);
        synchronized (PREFS_LOCK) {
            migrateIfNeededLocked();
            SharedPreferences.Editor edit = null;
            boolean anyWrite = false;
            boolean anySemanticChange = false;
            for (Map.Entry<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> entry
                    : observations.entrySet()) {
                WatchSettingsCodec.Setting setting = entry.getKey();
                WatchSettingsObservation.Value obs = entry.getValue();
                if (setting == null || obs == null) {
                    continue;
                }
                long observedAtMs = obs.observedAt() > 0L ? obs.observedAt() : safeNowMs;
                Double normalizedSourceTs = normalizeSourceTimestamp(obs.sourceTimestamp());
                long sourceUnixMs = normalizedSourceTs == null
                        ? 0L
                        : WatchSettingsCodec.sourceTimestampToUnixMs(normalizedSourceTs);
                if (sourceUnixMs <= 0L) {
                    normalizedSourceTs = null;
                }
                ApplyOutcome outcome = stageObservedLocked(
                        edit,
                        setting,
                        obs.value(),
                        sourceUnixMs,
                        normalizedSourceTs,
                        observedAtMs);
                if (outcome.editor != null) {
                    edit = outcome.editor;
                }
                if (outcome.stagedWrite) {
                    anyWrite = true;
                }
                if (outcome.semanticChange) {
                    anySemanticChange = true;
                }
            }
            if (!anyWrite || edit == null) {
                return false;
            }
            return edit.commit() && anySemanticChange;
        }
    }

    /**
     * Package-private entry allowing legacy Unix-millisecond precedence callers (e.g.,
     * {@link NotificationRelaySettings#applyObservedWatchNotificationSetting}) to delegate cleanly
     * without losing sub-epoch synthetic test timestamps.
     */
    boolean applyObservedWithUnixSourceMs(
            WatchSettingsCodec.Setting setting,
            Object rawValue,
            long sourceTimestampUnixMs,
            Double normalizedSourceTs,
            long observedAtMs) {
        if (setting == null) {
            return false;
        }
        long safeSourceUnixMs = Math.max(0L, sourceTimestampUnixMs);
        Double safeSourceTs = safeSourceUnixMs > 0L ? normalizeSourceTimestamp(normalizedSourceTs) : null;
        long safeObservedAtMs = Math.max(0L, observedAtMs);
        synchronized (PREFS_LOCK) {
            migrateIfNeededLocked();
            ApplyOutcome outcome = stageObservedLocked(
                    null,
                    setting,
                    rawValue,
                    safeSourceUnixMs,
                    safeSourceTs,
                    safeObservedAtMs);
            if (!outcome.stagedWrite || outcome.editor == null) {
                return false;
            }
            return outcome.editor.commit() && outcome.semanticChange;
        }
    }

    /** Returns the stored state for {@code setting}, or {@code null} if unknown/untracked. */
    StoredSetting get(WatchSettingsCodec.Setting setting) {
        if (setting == null) {
            return null;
        }
        synchronized (PREFS_LOCK) {
            migrateIfNeededLocked();
            return readSettingLocked(setting);
        }
    }

    /** Returns an immutable snapshot of all settings that have stored value or metadata. */
    Map<WatchSettingsCodec.Setting, StoredSetting> snapshotAll() {
        synchronized (PREFS_LOCK) {
            migrateIfNeededLocked();
            EnumMap<WatchSettingsCodec.Setting, StoredSetting> snapshot =
                    new EnumMap<>(WatchSettingsCodec.Setting.class);
            for (WatchSettingsCodec.Setting setting : WatchSettingsCodec.Setting.values()) {
                StoredSetting stored = readSettingLocked(setting);
                if (stored != null) {
                    snapshot.put(setting, stored);
                }
            }
            return Collections.unmodifiableMap(snapshot);
        }
    }

    static Map<WatchSettingsCodec.Setting, StoredSetting> snapshotAll(Context context) {
        if (context == null) {
            return Map.of();
        }
        return new WatchSettingsStore(context).snapshotAll();
    }

    /**
     * Clears a specific subset of settings from {@code watch_settings}.
     *
     * @return number of settings that had persisted state and were removed, or {@code -1} on commit failure.
     */
    int clearSettings(Collection<WatchSettingsCodec.Setting> settings) {
        if (settings == null || settings.isEmpty()) {
            return 0;
        }
        synchronized (PREFS_LOCK) {
            migrateIfNeededLocked();
            SharedPreferences.Editor edit = null;
            int removedCount = 0;
            for (WatchSettingsCodec.Setting setting : settings) {
                if (setting == null || !hasAnyKeyLocked(setting)) {
                    continue;
                }
                if (edit == null) {
                    edit = preferences.edit();
                }
                removeAllKeysLocked(edit, setting);
                removedCount++;
            }
            if (removedCount == 0 || edit == null) {
                return 0;
            }
            return edit.commit() ? removedCount : -1;
        }
    }

    /**
     * Completely clears all stored Watch settings on unpair and prevents legacy notification
     * preferences from re-importing previously wiped values.
     */
    boolean clearAll() {
        synchronized (PREFS_LOCK) {
            clearLegacyWatchNotificationKeys();
            return preferences.edit()
                    .clear()
                    .putBoolean(KEY_MIGRATED_LEGACY_V1, true)
                    .commit();
        }
    }

    static boolean clearAll(Context context) {
        if (context == null) {
            return false;
        }
        return new WatchSettingsStore(context).clearAll();
    }

    /**
     * Publishes both the unified nested {@code "watchSettings"} sub-Bundle and backward-compatible
     * flat {@code watchSetting_<NAME>} / {@code watchSetting_<NAME>_observedAt} entries into
     * {@code state}.
     */
    static void appendState(
            Bundle state,
            Map<WatchSettingsCodec.Setting, StoredSetting> snapshot) {
        appendState(state, snapshot, Bundle::new);
    }

    static void appendState(
            Bundle state,
            Map<WatchSettingsCodec.Setting, StoredSetting> snapshot,
            Supplier<Bundle> bundleFactory) {
        if (state == null || bundleFactory == null) {
            return;
        }
        Bundle watchSettingsBundle = bundleFactory.get();
        if (snapshot != null) {
            for (Map.Entry<WatchSettingsCodec.Setting, StoredSetting> entry : snapshot.entrySet()) {
                WatchSettingsCodec.Setting setting = entry.getKey();
                StoredSetting stored = entry.getValue();
                if (setting == null || stored == null) {
                    continue;
                }
                Bundle item = bundleFactory.get();
                if (stored.value() != null) {
                    putTypedScalar(item, "value", stored.value(), setting.valueType());
                }
                item.putString("valueType", setting.valueType().name());
                item.putString("origin", stored.origin().wireName());
                if (stored.observedAtMs() > 0L) {
                    item.putLong("observedAtMs", stored.observedAtMs());
                }
                if (stored.sourceTimestamp() != null && Double.isFinite(stored.sourceTimestamp())) {
                    item.putDouble("sourceTimestamp", stored.sourceTimestamp());
                }
                if (stored.phoneWriteMs() > 0L) {
                    item.putLong("phoneWriteMs", stored.phoneWriteMs());
                }
                watchSettingsBundle.putBundle(setting.name(), item);

                // Backward-compatible flat watchSetting_<NAME> scalars for non-null values.
                if (stored.value() != null) {
                    String flatKey = "watchSetting_" + setting.name();
                    putTypedScalar(state, flatKey, stored.value(), setting.valueType());
                    long flatObservedAt = stored.origin() == Origin.WATCH && stored.observedAtMs() > 0L
                            ? stored.observedAtMs()
                            : stored.phoneWriteMs() > 0L ? stored.phoneWriteMs() : stored.observedAtMs();
                    if (flatObservedAt > 0L) {
                        state.putLong(flatKey + "_observedAt", flatObservedAt);
                    }
                }
            }
        }
        state.putBundle(BUNDLE_KEY_WATCH_SETTINGS, watchSettingsBundle);
    }

    /** Writes a canonical Watch setting scalar into {@code bundle} using its exact typed setter. */
    static void putTypedScalar(
            Bundle bundle,
            String key,
            Object value,
            WatchSettingsCodec.ValueType valueType) {
        if (bundle == null || key == null || value == null || valueType == null) {
            return;
        }
        switch (valueType) {
            case BOOLEAN -> {
                if (value instanceof Boolean flag) {
                    bundle.putBoolean(key, flag);
                }
            }
            case INTEGER -> {
                if (value instanceof Long number) {
                    bundle.putLong(key, number);
                }
            }
            case FLOAT, DOUBLE -> {
                if (value instanceof Double real && Double.isFinite(real)) {
                    bundle.putDouble(key, real);
                }
            }
            case STRING -> {
                if (value instanceof String text) {
                    bundle.putString(key, text);
                }
            }
        }
    }

    /**
     * Merges durable {@link WatchSettingsStore} entries with live in-session
     * {@link WatchSettingsObservation.Value} reports using the same timestamp precedence rules so
     * state projections never observe transient listener-order skew.
     */
    static Map<WatchSettingsCodec.Setting, StoredSetting> mergeWithRuntimeObservations(
            Map<WatchSettingsCodec.Setting, StoredSetting> persisted,
            Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> runtimeObserved,
            boolean connected) {
        EnumMap<WatchSettingsCodec.Setting, StoredSetting> merged =
                new EnumMap<>(WatchSettingsCodec.Setting.class);
        if (persisted != null) {
            merged.putAll(persisted);
        }
        if (!connected || runtimeObserved == null || runtimeObserved.isEmpty()) {
            return Collections.unmodifiableMap(merged);
        }
        for (Map.Entry<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> entry
                : runtimeObserved.entrySet()) {
            WatchSettingsCodec.Setting setting = entry.getKey();
            WatchSettingsObservation.Value obs = entry.getValue();
            if (setting == null || obs == null) {
                continue;
            }
            Object validatedValue = null;
            if (obs.value() != null) {
                try {
                    validatedValue = setting.validateValue(obs.value());
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
            }
            Double normalizedSourceTs = normalizeSourceTimestamp(obs.sourceTimestamp());
            long sourceUnixMs = normalizedSourceTs == null
                    ? 0L
                    : WatchSettingsCodec.sourceTimestampToUnixMs(normalizedSourceTs);
            if (sourceUnixMs <= 0L) {
                normalizedSourceTs = null;
            }
            StoredSetting existing = merged.get(setting);
            if (existing != null) {
                if (existing.phoneWriteMs() > 0L && sourceUnixMs < existing.phoneWriteMs()) {
                    continue;
                }
                if (existing.sourceTimestamp() != null) {
                    if (normalizedSourceTs == null || normalizedSourceTs <= existing.sourceTimestamp()) {
                        continue;
                    }
                }
            }
            long phoneWriteMs = existing != null ? existing.phoneWriteMs() : 0L;
            long observedAtMs = obs.observedAt() > 0L
                    ? obs.observedAt()
                    : (existing != null ? existing.observedAtMs() : 0L);
            merged.put(setting, new StoredSetting(
                    setting,
                    validatedValue,
                    Origin.WATCH,
                    phoneWriteMs,
                    observedAtMs,
                    normalizedSourceTs));
        }
        return Collections.unmodifiableMap(merged);
    }

    private record ApplyOutcome(SharedPreferences.Editor editor, boolean stagedWrite, boolean semanticChange) { }

    private ApplyOutcome stageObservedLocked(
            SharedPreferences.Editor existingEditor,
            WatchSettingsCodec.Setting setting,
            Object rawValue,
            long sourceUnixMs,
            Double normalizedSourceTs,
            long observedAtMs) {
        Object normalizedValue = null;
        if (rawValue != null) {
            try {
                normalizedValue = setting.validateValue(rawValue);
            } catch (IllegalArgumentException invalid) {
                return new ApplyOutcome(existingEditor, false, false);
            }
        }
        long lastPhoneWriteMs = readPhoneWriteMsLocked(setting);
        if (lastPhoneWriteMs > 0L && sourceUnixMs < lastPhoneWriteMs) {
            return new ApplyOutcome(existingEditor, false, false);
        }
        Double prevSourceTs = readSourceTimestampLocked(setting);
        if (prevSourceTs != null) {
            if (normalizedSourceTs == null || normalizedSourceTs <= prevSourceTs) {
                return new ApplyOutcome(existingEditor, false, false);
            }
        }
        StoredSetting current = readSettingLocked(setting);
        boolean sameWatchValue = current != null
                && current.origin() == Origin.WATCH
                && Objects.equals(current.value(), normalizedValue);
        boolean metadataChanged = current == null
                || !Objects.equals(current.sourceTimestamp(), normalizedSourceTs)
                || (observedAtMs > 0L && current.observedAtMs() != observedAtMs);
        if (sameWatchValue && !metadataChanged) {
            return new ApplyOutcome(existingEditor, false, false);
        }

        SharedPreferences.Editor edit = existingEditor != null ? existingEditor : preferences.edit();
        if (normalizedValue == null) {
            edit.remove(valueKey(setting));
            edit.remove(valueBitsKey(setting));
        } else {
            putValueLocked(edit, setting, normalizedValue);
        }
        edit.putString(originKey(setting), Origin.WATCH.wireName());
        if (observedAtMs > 0L) {
            edit.putLong(observedAtMsKey(setting), observedAtMs);
        }
        if (normalizedSourceTs != null) {
            edit.putLong(sourceTsBitsKey(setting), Double.doubleToRawLongBits(normalizedSourceTs));
        }
        return new ApplyOutcome(edit, true, !sameWatchValue);
    }

    /** Idempotent one-time migration of the 4 legacy {@code watch_notif_*} keys from {@code notification_relay}. */
    private void migrateIfNeededLocked() {
        if (isMigrationMarkedLocked()) {
            return;
        }
        SharedPreferences.Editor edit = preferences.edit();
        if (legacyNotificationPrefs != null) {
            for (NotificationRelaySettings.WatchNotificationSetting legacy
                    : NotificationRelaySettings.WatchNotificationSetting.values()) {
                WatchSettingsCodec.Setting target = legacy.codecSetting();
                if (hasAnyKeyLocked(target)) {
                    continue;
                }
                String legacyValueKey = legacy.prefKey();
                if (!legacyNotificationPrefs.contains(legacyValueKey)) {
                    continue;
                }
                boolean value;
                try {
                    value = legacyNotificationPrefs.getBoolean(legacyValueKey, legacy.defaultValue());
                } catch (ClassCastException corrupt) {
                    continue;
                }
                long phoneWriteMs = 0L;
                String legacyWriteMsKey = LEGACY_PHONE_WRITE_MS_PREFIX + legacyValueKey;
                if (legacyNotificationPrefs.contains(legacyWriteMsKey)) {
                    try {
                        phoneWriteMs = Math.max(0L, legacyNotificationPrefs.getLong(legacyWriteMsKey, 0L));
                    } catch (ClassCastException corrupt) {
                        phoneWriteMs = 0L;
                    }
                }
                putValueLocked(edit, target, Boolean.valueOf(value));
                Origin origin = phoneWriteMs > 0L ? Origin.PHONE : Origin.WATCH;
                edit.putString(originKey(target), origin.wireName());
                if (phoneWriteMs > 0L) {
                    edit.putLong(phoneWriteMsKey(target), phoneWriteMs);
                }
            }
        }
        edit.putBoolean(KEY_MIGRATED_LEGACY_V1, true);
        edit.commit();
    }

    private void clearLegacyWatchNotificationKeys() {
        if (legacyNotificationPrefs == null) {
            return;
        }
        SharedPreferences.Editor edit = null;
        for (NotificationRelaySettings.WatchNotificationSetting legacy
                : NotificationRelaySettings.WatchNotificationSetting.values()) {
            String valueKey = legacy.prefKey();
            String writeMsKey = LEGACY_PHONE_WRITE_MS_PREFIX + valueKey;
            if (legacyNotificationPrefs.contains(valueKey) || legacyNotificationPrefs.contains(writeMsKey)) {
                if (edit == null) {
                    edit = legacyNotificationPrefs.edit();
                }
                edit.remove(valueKey);
                edit.remove(writeMsKey);
            }
        }
        if (edit != null) {
            edit.commit();
        }
    }

    private boolean isMigrationMarkedLocked() {
        try {
            return preferences.getBoolean(KEY_MIGRATED_LEGACY_V1, false);
        } catch (ClassCastException corrupt) {
            return false;
        }
    }

    private StoredSetting readSettingLocked(WatchSettingsCodec.Setting setting) {
        if (!hasAnyKeyLocked(setting)) {
            return null;
        }
        Object value = readValueLocked(setting);
        long phoneWriteMs = readPhoneWriteMsLocked(setting);
        long observedAtMs = readObservedAtMsLocked(setting);
        Double sourceTs = readSourceTimestampLocked(setting);
        Origin origin = readOriginLocked(setting);
        if (value == null && origin == null && phoneWriteMs == 0L && observedAtMs == 0L && sourceTs == null) {
            return null;
        }
        if (origin == null) {
            origin = phoneWriteMs > 0L ? Origin.PHONE : Origin.WATCH;
        }
        return new StoredSetting(setting, value, origin, phoneWriteMs, observedAtMs, sourceTs);
    }

    private Object readValueLocked(WatchSettingsCodec.Setting setting) {
        try {
            return switch (setting.valueType()) {
                case BOOLEAN -> {
                    String key = valueKey(setting);
                    yield preferences.contains(key)
                            ? setting.validateValue(preferences.getBoolean(key, false))
                            : null;
                }
                case INTEGER -> {
                    String key = valueKey(setting);
                    yield preferences.contains(key)
                            ? setting.validateValue(preferences.getLong(key, 0L))
                            : null;
                }
                case FLOAT, DOUBLE -> {
                    String key = valueBitsKey(setting);
                    if (!preferences.contains(key)) {
                        yield null;
                    }
                    double real = Double.longBitsToDouble(preferences.getLong(key, 0L));
                    yield Double.isFinite(real) ? setting.validateValue(real) : null;
                }
                case STRING -> {
                    String key = valueKey(setting);
                    if (!preferences.contains(key)) {
                        yield null;
                    }
                    String text = preferences.getString(key, null);
                    yield text == null ? null : setting.validateValue(text);
                }
            };
        } catch (ClassCastException | IllegalArgumentException corrupt) {
            return null;
        }
    }

    private static void putValueLocked(
            SharedPreferences.Editor edit,
            WatchSettingsCodec.Setting setting,
            Object canonicalValue) {
        switch (setting.valueType()) {
            case BOOLEAN -> {
                edit.remove(valueBitsKey(setting));
                edit.putBoolean(valueKey(setting), (Boolean) canonicalValue);
            }
            case INTEGER -> {
                edit.remove(valueBitsKey(setting));
                edit.putLong(valueKey(setting), (Long) canonicalValue);
            }
            case FLOAT, DOUBLE -> {
                edit.remove(valueKey(setting));
                edit.putLong(valueBitsKey(setting), Double.doubleToRawLongBits((Double) canonicalValue));
            }
            case STRING -> {
                edit.remove(valueBitsKey(setting));
                edit.putString(valueKey(setting), (String) canonicalValue);
            }
        }
    }

    private Origin readOriginLocked(WatchSettingsCodec.Setting setting) {
        String key = originKey(setting);
        if (!preferences.contains(key)) {
            return null;
        }
        try {
            return Origin.fromWireName(preferences.getString(key, null));
        } catch (ClassCastException corrupt) {
            return null;
        }
    }

    private long readPhoneWriteMsLocked(WatchSettingsCodec.Setting setting) {
        String key = phoneWriteMsKey(setting);
        if (!preferences.contains(key)) {
            return 0L;
        }
        try {
            return Math.max(0L, preferences.getLong(key, 0L));
        } catch (ClassCastException corrupt) {
            return 0L;
        }
    }

    private long readObservedAtMsLocked(WatchSettingsCodec.Setting setting) {
        String key = observedAtMsKey(setting);
        if (!preferences.contains(key)) {
            return 0L;
        }
        try {
            return Math.max(0L, preferences.getLong(key, 0L));
        } catch (ClassCastException corrupt) {
            return 0L;
        }
    }

    private Double readSourceTimestampLocked(WatchSettingsCodec.Setting setting) {
        String key = sourceTsBitsKey(setting);
        if (!preferences.contains(key)) {
            return null;
        }
        try {
            double ts = Double.longBitsToDouble(preferences.getLong(key, 0L));
            return Double.isFinite(ts) && ts > 0.0 ? Double.valueOf(ts) : null;
        } catch (ClassCastException corrupt) {
            return null;
        }
    }

    private boolean hasAnyKeyLocked(WatchSettingsCodec.Setting setting) {
        return preferences.contains(valueKey(setting))
                || preferences.contains(valueBitsKey(setting))
                || preferences.contains(originKey(setting))
                || preferences.contains(phoneWriteMsKey(setting))
                || preferences.contains(observedAtMsKey(setting))
                || preferences.contains(sourceTsBitsKey(setting));
    }

    private static void removeAllKeysLocked(SharedPreferences.Editor edit, WatchSettingsCodec.Setting setting) {
        edit.remove(valueKey(setting));
        edit.remove(valueBitsKey(setting));
        edit.remove(originKey(setting));
        edit.remove(phoneWriteMsKey(setting));
        edit.remove(observedAtMsKey(setting));
        edit.remove(sourceTsBitsKey(setting));
    }

    private static Double normalizeSourceTimestamp(Double sourceTimestamp) {
        if (sourceTimestamp == null || !Double.isFinite(sourceTimestamp) || sourceTimestamp <= 0.0) {
            return null;
        }
        return sourceTimestamp;
    }

    private static String valueKey(WatchSettingsCodec.Setting setting) {
        return KEY_VALUE_PREFIX + setting.name();
    }

    private static String valueBitsKey(WatchSettingsCodec.Setting setting) {
        return KEY_VALUE_BITS_PREFIX + setting.name();
    }

    private static String originKey(WatchSettingsCodec.Setting setting) {
        return KEY_ORIGIN_PREFIX + setting.name();
    }

    private static String phoneWriteMsKey(WatchSettingsCodec.Setting setting) {
        return KEY_PHONE_WRITE_MS_PREFIX + setting.name();
    }

    private static String observedAtMsKey(WatchSettingsCodec.Setting setting) {
        return KEY_OBSERVED_AT_MS_PREFIX + setting.name();
    }

    private static String sourceTsBitsKey(WatchSettingsCodec.Setting setting) {
        return KEY_SOURCE_TS_BITS_PREFIX + setting.name();
    }
}
