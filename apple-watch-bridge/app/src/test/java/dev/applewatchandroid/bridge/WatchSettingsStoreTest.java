package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.mockito.Mockito;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public final class WatchSettingsStoreTest {
    private static final String BRIDGE_PKG = "dev.applewatchandroid.bridge";
    private static final long BASE_NOW_MS = 1_791_253_000_000L;

    @Test
    public void allSeventyOneSettingsAndValueTypesRoundTripLosslessly() {
        assertEquals(71, WatchSettingsCodec.Setting.values().length);
        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, null);

        long ts = BASE_NOW_MS;
        Map<WatchSettingsCodec.Setting, Object> expected = new EnumMap<>(WatchSettingsCodec.Setting.class);
        for (WatchSettingsCodec.Setting setting : WatchSettingsCodec.Setting.values()) {
            List<Object> samples = sampleValuesFor(setting);
            assertFalse("Need sample values for " + setting, samples.isEmpty());
            for (Object sample : samples) {
                ts += 10L;
                WatchSettingsStore.StoredSetting written = store.recordPhoneWrite(setting, sample, ts);
                assertNotNull("Commit must succeed for " + setting, written);
                assertEquals(setting, written.setting());
                assertEquals(WatchSettingsStore.Origin.PHONE, written.origin());
                assertEquals(ts, written.phoneWriteMs());
                assertEquals(0L, written.observedAtMs());
                assertNull(written.sourceTimestamp());

                WatchSettingsStore.StoredSetting readBack = store.get(setting);
                assertNotNull("Stored value must read back for " + setting, readBack);
                assertEquals("Exact value mismatch for " + setting, written.value(), readBack.value());
                assertEquals(WatchSettingsStore.Origin.PHONE, readBack.origin());
                assertEquals(ts, readBack.phoneWriteMs());
                if (setting.valueType() == WatchSettingsCodec.ValueType.FLOAT
                        || setting.valueType() == WatchSettingsCodec.ValueType.DOUBLE) {
                    assertEquals(
                            "Lossless IEEE-754 bits required for " + setting,
                            Double.doubleToRawLongBits(written.doubleValue()),
                            Double.doubleToRawLongBits(readBack.doubleValue()));
                }
                expected.put(setting, written.value());
            }
        }

        // Verify negative integer (-1L) for RETURN_TO_CLOCK specifically.
        var negOne = store.recordPhoneWrite(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1, ts + 100L);
        assertNotNull(negOne);
        assertEquals(Long.valueOf(-1L), negOne.integerValue());
        assertEquals(Long.valueOf(-1L), store.get(WatchSettingsCodec.Setting.RETURN_TO_CLOCK).integerValue());
        expected.put(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, Long.valueOf(-1L));

        // Verify -0.0 canonicalizes to +0.0 bits for AUDIO_BALANCE.
        var negZero = store.recordPhoneWrite(WatchSettingsCodec.Setting.AUDIO_BALANCE, -0.0, ts + 200L);
        assertNotNull(negZero);
        assertEquals(
                Double.doubleToRawLongBits(0.0),
                Double.doubleToRawLongBits(store.get(WatchSettingsCodec.Setting.AUDIO_BALANCE).doubleValue()));
        expected.put(WatchSettingsCodec.Setting.AUDIO_BALANCE, Double.valueOf(0.0));

        // Verify snapshotAll returns all 71 immutable entries with matching values.
        Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> snapshot = store.snapshotAll();
        assertEquals(71, snapshot.size());
        for (Map.Entry<WatchSettingsCodec.Setting, Object> e : expected.entrySet()) {
            assertEquals("Snapshot mismatch for " + e.getKey(), e.getValue(), snapshot.get(e.getKey()).value());
        }
        assertThrows(UnsupportedOperationException.class, snapshot::clear);

        // Verify ValueType.DOUBLE scalar export path directly as well.
        Bundle doubleBundle = mock(Bundle.class);
        WatchSettingsStore.putTypedScalar(doubleBundle, "pi", Math.PI, WatchSettingsCodec.ValueType.DOUBLE);
        verify(doubleBundle).putDouble("pi", Math.PI);
    }

    @Test
    public void validationRejectsInvalidTypesOutOfRangeNonFiniteAndCorruptPrefsFailClosed() {
        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, null);

        // Null setting or null value rejected on phone write.
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(null, true, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.RIGHT_WRIST, null, BASE_NOW_MS));

        // Wrong runtime types rejected.
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.RIGHT_WRIST, "true", BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.RIGHT_WRIST, 1, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, true, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, 5.0, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, "1.0", BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.TEXT_SIZE, 1, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.TEXT_SIZE, "", BASE_NOW_MS));

        // Non-finite and out-of-range floats rejected.
        for (Object badFloat : List.of(
                Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                0.49, 2.01, -1.0)) {
            assertThrows("Expected rejection for TAPTIC_TIME_SPEED=" + badFloat,
                    IllegalArgumentException.class,
                    () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, badFloat, BASE_NOW_MS));
        }
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.AUDIO_BALANCE, -0.01, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.AUDIO_BALANCE, 1.01, BASE_NOW_MS));

        // Disallowed enum integers and strings rejected.
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL, 3L, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, 0L, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.DOUBLE_TAP_SMART_STACK_ACTION, 0L, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.HIGH_HR_ALERT_BPM, 105L, BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.TEXT_SIZE, "UICTContentSizeCategoryM", BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.TEMPERATURE_UNIT, "Kelvin", BASE_NOW_MS));
        assertThrows(IllegalArgumentException.class,
                () -> store.recordPhoneWrite(WatchSettingsCodec.Setting.MEASUREMENT_SYSTEM, "Imperial", BASE_NOW_MS));

        // Inbound observations with malformed non-null values fail closed without mutating store.
        double appleTs = unixMsToAppleSeconds(BASE_NOW_MS);
        assertFalse(store.applyObserved(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, Double.NaN, appleTs, BASE_NOW_MS));
        assertFalse(store.applyObserved(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, 9.5, appleTs, BASE_NOW_MS));
        assertFalse(store.applyObserved(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL, 99L, appleTs, BASE_NOW_MS));
        assertFalse(store.applyObserved(WatchSettingsCodec.Setting.TEXT_SIZE, "InvalidSize", appleTs, BASE_NOW_MS));
        assertFalse(store.applyObserved(WatchSettingsCodec.Setting.RIGHT_WRIST, "not-bool", appleTs, BASE_NOW_MS));
        assertTrue(store.snapshotAll().isEmpty());

        // Corrupted persisted values on disk fail closed to null value rather than throwing.
        watchPrefs.edit()
                .putLong("val_bits.TAPTIC_TIME_SPEED", Double.doubleToRawLongBits(Double.NaN))
                .putLong("val_bits.AUDIO_BALANCE", Double.doubleToRawLongBits(5.0))
                .putLong("val.BRIGHTNESS_LEVEL", 42L)
                .putString("val.TEXT_SIZE", "NotAllowed")
                .commit();
        assertNull(store.get(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED));
        assertNull(store.get(WatchSettingsCodec.Setting.AUDIO_BALANCE));
        assertNull(store.get(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL));
        assertNull(store.get(WatchSettingsCodec.Setting.TEXT_SIZE));
    }

    @Test
    public void idempotentOneTimeMigrationCopiesLegacyNotificationSettingsWithoutOverwritingExisting() {
        var legacyPrefs = new InMemorySharedPreferences();
        legacyPrefs.edit()
                .putBoolean("watch_notif_indicator", false)
                .putLong("watch_notif_phone_write_ms.watch_notif_indicator", BASE_NOW_MS + 100L)
                .putBoolean("watch_notif_cover_to_mute", false) // no phoneWriteMs -> migrated as WATCH origin
                .putBoolean("watch_notif_tap_to_show_full", true)
                .putLong("watch_notif_phone_write_ms.watch_notif_tap_to_show_full", BASE_NOW_MS + 200L)
                .putBoolean("enabled", false) // phone-local relay setting must stay untouched
                .commit();

        // Pre-populate COVER_TO_MUTE in watch_settings BEFORE migration marker is set.
        var watchPrefs = new InMemorySharedPreferences();
        watchPrefs.edit()
                .putBoolean("val.COVER_TO_MUTE", true)
                .putString("origin.COVER_TO_MUTE", "phone")
                .putLong("phone_write_ms.COVER_TO_MUTE", BASE_NOW_MS + 999L)
                .commit();

        var store = new WatchSettingsStore(watchPrefs, legacyPrefs);
        var snap = store.snapshotAll();

        // Existing COVER_TO_MUTE in watch_settings MUST NOT be overwritten by legacy false.
        var cover = snap.get(WatchSettingsCodec.Setting.COVER_TO_MUTE);
        assertNotNull(cover);
        assertEquals(Boolean.TRUE, cover.booleanValue());
        assertEquals(WatchSettingsStore.Origin.PHONE, cover.origin());
        assertEquals(BASE_NOW_MS + 999L, cover.phoneWriteMs());

        // Legacy NOTIFICATION_INDICATOR and NOTIFICATION_PRIVACY migrated with exact metadata.
        var indicator = snap.get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR);
        assertNotNull(indicator);
        assertEquals(Boolean.FALSE, indicator.booleanValue());
        assertEquals(WatchSettingsStore.Origin.PHONE, indicator.origin());
        assertEquals(BASE_NOW_MS + 100L, indicator.phoneWriteMs());

        var privacy = snap.get(WatchSettingsCodec.Setting.NOTIFICATION_PRIVACY);
        assertNotNull(privacy);
        assertEquals(Boolean.TRUE, privacy.booleanValue());
        assertEquals(WatchSettingsStore.Origin.PHONE, privacy.origin());
        assertEquals(BASE_NOW_MS + 200L, privacy.phoneWriteMs());

        // NOTIFICATION_SHOW_PREVIEWS was absent in legacy -> stays absent.
        assertNull(snap.get(WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS));

        // Now test a clean migration of a Watch-origin legacy key (no phone_write_ms).
        var watchPrefs2 = new InMemorySharedPreferences();
        var store2 = new WatchSettingsStore(watchPrefs2, legacyPrefs);
        var migratedCover = store2.get(WatchSettingsCodec.Setting.COVER_TO_MUTE);
        assertNotNull(migratedCover);
        assertEquals(Boolean.FALSE, migratedCover.booleanValue());
        assertEquals(WatchSettingsStore.Origin.WATCH, migratedCover.origin());
        assertEquals(0L, migratedCover.phoneWriteMs());

        // Mutating legacyPrefs after migration has completed MUST NOT re-import on repeated access or new instances.
        legacyPrefs.edit()
                .putBoolean("watch_notif_indicator", true)
                .putBoolean("watch_notif_show_summary_when_locked", false)
                .commit();
        var secondInstance = new WatchSettingsStore(watchPrefs, legacyPrefs);
        assertEquals(Boolean.FALSE, secondInstance.get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR).booleanValue());
        assertNull(secondInstance.get(WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS));
        assertFalse("Phone-local relay setting must remain intact", legacyPrefs.getBoolean("enabled", true));
    }

    @Test
    public void notificationRelaySettingsDelegatesWatchSettingsAsSingleSourceOfTruth() {
        var legacyPrefs = new InMemorySharedPreferences();
        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, legacyPrefs);
        var relay = new NotificationRelaySettings(null, legacyPrefs, BRIDGE_PKG, store);

        // Phone-local rule + non-notification watch setting.
        assertTrue(relay.updateMirrorDnd(true));
        assertNotNull(store.recordPhoneWrite(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, 120L, BASE_NOW_MS));

        // Writing through NotificationRelaySettings writes into WatchSettingsStore (never into legacyPrefs).
        assertTrue(relay.setWatchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.NOTIFICATION_INDICATOR,
                false,
                BASE_NOW_MS + 100L));
        assertFalse(relay.watchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.NOTIFICATION_INDICATOR));
        assertEquals(Boolean.FALSE, store.get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR).booleanValue());
        assertEquals(WatchSettingsStore.Origin.PHONE,
                store.get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR).origin());
        assertEquals(BASE_NOW_MS + 100L,
                store.get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR).phoneWriteMs());
        assertFalse("Delegated write must not duplicate legacy key", legacyPrefs.contains("watch_notif_indicator"));

        // Writing through WatchSettingsStore is immediately visible in NotificationRelaySettings & appendState().
        double watchTs = unixMsToAppleSeconds(BASE_NOW_MS + 200L);
        assertTrue(store.applyObserved(
                WatchSettingsCodec.Setting.COVER_TO_MUTE,
                Boolean.FALSE,
                watchTs,
                BASE_NOW_MS + 250L));
        assertFalse(relay.watchNotificationSetting(NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE));

        // Tombstoning COVER_TO_MUTE reverts NotificationRelaySettings boolean getter to defaultValue (true)
        // while WatchSettingsStore retains the tombstone record.
        double tombstoneTs = unixMsToAppleSeconds(BASE_NOW_MS + 300L);
        assertTrue(store.applyObserved(
                WatchSettingsCodec.Setting.COVER_TO_MUTE,
                null,
                tombstoneTs,
                BASE_NOW_MS + 350L));
        assertTrue(relay.watchNotificationSetting(NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE));
        assertNull(store.get(WatchSettingsCodec.Setting.COVER_TO_MUTE).value());
        assertEquals(WatchSettingsStore.Origin.WATCH, store.get(WatchSettingsCodec.Setting.COVER_TO_MUTE).origin());

        // appendState reflects unified store values.
        Bundle state = mock(Bundle.class);
        relay.appendState(state);
        verify(state).putBoolean("watchNotificationIndicator", false);
        verify(state).putBoolean("watchShowSummaryWhenLocked", true);
        verify(state).putBoolean("watchTapToShowFullNotification", false);
        verify(state).putBoolean("watchCoverToMute", true);

        // clearWatchNotificationSettings clears ONLY the 4 notification settings & advances catalogRevision,
        // preserving non-notification settings in WatchSettingsStore and phone-local relay rules.
        long revBefore = relay.catalogRevision();
        assertTrue(relay.clearWatchNotificationSettings());
        assertTrue(relay.catalogRevision() > revBefore);
        assertNull(store.get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR));
        assertNull(store.get(WatchSettingsCodec.Setting.COVER_TO_MUTE));
        assertEquals(Long.valueOf(120L), store.get(WatchSettingsCodec.Setting.RETURN_TO_CLOCK).integerValue());
        assertTrue(relay.mirrorDnd());

        // Second clear when already clean is an idempotent no-op without advancing catalogRevision.
        long revAfter = relay.catalogRevision();
        assertTrue(relay.clearWatchNotificationSettings());
        assertEquals(revAfter, relay.catalogRevision());
    }

    @Test
    public void applyObservedEnforcesTimestampPrecedenceAndHandlesTombstones() {
        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, null);
        var setting = WatchSettingsCodec.Setting.RETURN_TO_CLOCK;

        long phoneWriteMs = BASE_NOW_MS + 100_000L;
        assertNotNull(store.recordPhoneWrite(setting, -1L, phoneWriteMs));

        // Stale Watch observation (60s older than phone write, even with newer local observedAt) rejected.
        double staleTs = unixMsToAppleSeconds(phoneWriteMs - 60_000L);
        assertFalse(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(5L, staleTs, phoneWriteMs + 30_000L),
                phoneWriteMs + 30_000L));
        assertEquals(Long.valueOf(-1L), store.get(setting).integerValue());
        assertEquals(WatchSettingsStore.Origin.PHONE, store.get(setting).origin());

        // Non-timestamped / invalid-timestamp observations cannot overwrite a phone write.
        assertFalse(store.applyObserved(setting, 120L, null, phoneWriteMs + 40_000L));
        for (double badTs : new double[]{0.0, -5.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertFalse(store.applyObserved(
                    setting,
                    new WatchSettingsObservation.Value(120L, badTs, phoneWriteMs + 50_000L),
                    phoneWriteMs + 50_000L));
        }
        assertEquals(Long.valueOf(-1L), store.get(setting).integerValue());

        // Stale tombstone older than phone write is ALSO rejected.
        assertFalse(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(null, staleTs, phoneWriteMs + 60_000L),
                phoneWriteMs + 60_000L));
        assertEquals(Long.valueOf(-1L), store.get(setting).integerValue());

        // Watch observation with sourceTimestamp == phoneWriteMs confirming same value transitions PHONE -> WATCH.
        double equalTs = unixMsToAppleSeconds(phoneWriteMs);
        assertTrue(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(-1L, equalTs, phoneWriteMs + 500L),
                phoneWriteMs + 500L));
        var confirmed = store.get(setting);
        assertEquals(Long.valueOf(-1L), confirmed.integerValue());
        assertEquals(WatchSettingsStore.Origin.WATCH, confirmed.origin());
        assertEquals(phoneWriteMs + 500L, confirmed.observedAtMs());
        assertEquals(equalTs, confirmed.sourceTimestamp(), 0.0);

        // Idempotent Watch report with newer timestamp and same value updates metadata but returns false.
        double laterSameTs = unixMsToAppleSeconds(phoneWriteMs + 1_000L);
        assertFalse(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(-1L, laterSameTs, phoneWriteMs + 1_500L),
                phoneWriteMs + 1_500L));
        assertEquals(laterSameTs, store.get(setting).sourceTimestamp(), 0.0);
        assertEquals(phoneWriteMs + 1_500L, store.get(setting).observedAtMs());

        // Out-of-order older Watch observation (<= prevSourceTs) is rejected.
        assertFalse(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(3600L, equalTs, phoneWriteMs + 2_000L),
                phoneWriteMs + 2_000L));
        assertEquals(Long.valueOf(-1L), store.get(setting).integerValue());

        // Newer Watch value update succeeds.
        double newerTs = unixMsToAppleSeconds(phoneWriteMs + 5_000L);
        assertTrue(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(3600L, newerTs, phoneWriteMs + 5_100L),
                phoneWriteMs + 5_100L));
        assertEquals(Long.valueOf(3600L), store.get(setting).integerValue());

        // Newer Watch deletion tombstone clears stored value while keeping Watch metadata.
        double tombstoneTs = unixMsToAppleSeconds(phoneWriteMs + 10_000L);
        assertTrue(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(null, tombstoneTs, phoneWriteMs + 10_200L),
                phoneWriteMs + 10_200L));
        var tombstoned = store.get(setting);
        assertNotNull(tombstoned);
        assertFalse(tombstoned.hasValue());
        assertNull(tombstoned.value());
        assertEquals(WatchSettingsStore.Origin.WATCH, tombstoned.origin());
        assertEquals(phoneWriteMs + 10_200L, tombstoned.observedAtMs());
        assertEquals(tombstoneTs, tombstoned.sourceTimestamp(), 0.0);

        // Repeated tombstone with newer timestamp updates metadata without claiming semantic change.
        double tombstoneTs2 = unixMsToAppleSeconds(phoneWriteMs + 12_000L);
        assertFalse(store.applyObserved(
                setting,
                new WatchSettingsObservation.Value(null, tombstoneTs2, phoneWriteMs + 12_100L),
                phoneWriteMs + 12_100L));
        assertNull(store.get(setting).value());
        assertEquals(tombstoneTs2, store.get(setting).sourceTimestamp(), 0.0);

        // Missing-timestamp observation accepted when setting has no prior phoneWriteMs or sourceTimestamp.
        assertTrue(store.applyObserved(
                WatchSettingsCodec.Setting.TEMPERATURE_UNIT,
                "Celsius",
                null,
                BASE_NOW_MS));
        assertEquals("Celsius", store.get(WatchSettingsCodec.Setting.TEMPERATURE_UNIT).stringValue());

        // Batch applyObservations commits mixed valid entries, skips stale/invalid entries atomically.
        Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> batch = new EnumMap<>(WatchSettingsCodec.Setting.class);
        double batchTs = unixMsToAppleSeconds(phoneWriteMs + 20_000L);
        batch.put(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED,
                new WatchSettingsObservation.Value(1.5, batchTs, phoneWriteMs + 20_100L));
        batch.put(WatchSettingsCodec.Setting.TEXT_SIZE,
                new WatchSettingsObservation.Value("UICTContentSizeCategoryXL", batchTs, phoneWriteMs + 20_100L));
        batch.put(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL,
                new WatchSettingsObservation.Value(99L, batchTs, phoneWriteMs + 20_100L)); // invalid -> ignored
        batch.put(setting,
                new WatchSettingsObservation.Value(120L, staleTs, phoneWriteMs + 20_100L)); // stale -> ignored
        assertTrue(store.applyObservations(batch, phoneWriteMs + 20_100L));
        assertEquals(Double.valueOf(1.5), store.get(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED).doubleValue());
        assertEquals("UICTContentSizeCategoryXL", store.get(WatchSettingsCodec.Setting.TEXT_SIZE).stringValue());
        assertNull(store.get(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL));
        assertNull(store.get(setting).value());
    }

    @Test
    public void clearAllWipesAllSettingsAndPreventsLegacyResurrection() {
        var legacyPrefs = new InMemorySharedPreferences();
        legacyPrefs.edit()
                .putBoolean("watch_notif_cover_to_mute", false)
                .putLong("watch_notif_phone_write_ms.watch_notif_cover_to_mute", BASE_NOW_MS)
                .putBoolean("enabled", false)
                .putStringSet("blocked", Set.of("com.whatsapp"))
                .commit();

        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, legacyPrefs);

        // Trigger migration and store mixed-type settings + tombstone.
        assertEquals(Boolean.FALSE, store.get(WatchSettingsCodec.Setting.COVER_TO_MUTE).booleanValue());
        assertNotNull(store.recordPhoneWrite(WatchSettingsCodec.Setting.RIGHT_WRIST, true, BASE_NOW_MS + 10_000L));
        assertNotNull(store.recordPhoneWrite(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1L, BASE_NOW_MS + 10_000L));
        assertNotNull(store.recordPhoneWrite(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, 0.75, BASE_NOW_MS + 10_000L));
        assertNotNull(store.recordPhoneWrite(WatchSettingsCodec.Setting.MEASUREMENT_SYSTEM, "UK", BASE_NOW_MS + 10_000L));
        assertTrue(store.applyObserved(
                WatchSettingsCodec.Setting.BOLD_TEXT,
                null,
                unixMsToAppleSeconds(BASE_NOW_MS + 11_000L),
                BASE_NOW_MS + 11_000L));
        assertEquals(6, store.snapshotAll().size());

        // Clear all on unpair.
        assertTrue(store.clearAll());
        assertTrue(store.snapshotAll().isEmpty());
        for (WatchSettingsCodec.Setting s : WatchSettingsCodec.Setting.values()) {
            assertNull("Expected cleared setting " + s, store.get(s));
        }
        assertFalse(legacyPrefs.contains("watch_notif_cover_to_mute"));
        assertFalse(legacyPrefs.contains("watch_notif_phone_write_ms.watch_notif_cover_to_mute"));
        // Phone-local notification relay rules MUST survive unpair.
        assertFalse(legacyPrefs.getBoolean("enabled", true));
        assertTrue(legacyPrefs.getStringSet("blocked", Set.of()).contains("com.whatsapp"));

        // Even if an external stale legacy SharedPreferences still had old keys, migration MUST NOT resurrect them.
        var staleLegacy = new InMemorySharedPreferences();
        staleLegacy.edit().putBoolean("watch_notif_cover_to_mute", false).commit();
        var reopened = new WatchSettingsStore(watchPrefs, staleLegacy);
        assertTrue(reopened.snapshotAll().isEmpty());
        assertNull(reopened.get(WatchSettingsCodec.Setting.COVER_TO_MUTE));

        // Lower timestamp from a newly paired Watch is now accepted because old high phoneWriteMs was cleared.
        double lowerWatchTs = unixMsToAppleSeconds(BASE_NOW_MS - 1_000_000L);
        assertTrue(reopened.applyObserved(
                WatchSettingsCodec.Setting.RIGHT_WRIST,
                false,
                lowerWatchTs,
                BASE_NOW_MS + 20_000L));
        assertEquals(Boolean.FALSE, reopened.get(WatchSettingsCodec.Setting.RIGHT_WRIST).booleanValue());
    }

    @Test
    public void companionBridgeServicePolymorphicArgParsingAndStateBundleExport() {
        // Polymorphic scalar parsing accepts all valid boxed types and produces policy-allowed commands.
        var boolChange = CompanionBridgeService.parseSetWatchSettingArgs("WAKE_ON_WRIST_RAISE", Boolean.FALSE);
        assertEquals(WatchSettingsCodec.Setting.WAKE_ON_WRIST_RAISE, boolChange.setting());
        assertEquals(Boolean.FALSE, boolChange.booleanValue());
        assertTrue(OperationalCommandPolicy.isAllowed(
                WatchSettingsCodec.command(boolChange.setting().name(), boolChange.value())));

        var intChange = CompanionBridgeService.parseSetWatchSettingArgs("RETURN_TO_CLOCK", Integer.valueOf(-1));
        assertEquals(Long.valueOf(-1L), intChange.integerValue());
        assertEquals("SET_WATCH_SETTING:RETURN_TO_CLOCK:-1",
                WatchSettingsCodec.command(intChange.setting().name(), intChange.value()));
        assertTrue(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:RETURN_TO_CLOCK:-1"));

        var longChange = CompanionBridgeService.parseSetWatchSettingArgs("BRIGHTNESS_LEVEL", Long.valueOf(2L));
        assertEquals(Long.valueOf(2L), longChange.integerValue());

        var floatChange = CompanionBridgeService.parseSetWatchSettingArgs("TAPTIC_TIME_SPEED", Float.valueOf(0.75f));
        assertEquals(Double.valueOf(0.75), floatChange.doubleValue());
        var intToFloatChange = CompanionBridgeService.parseSetWatchSettingArgs("TAPTIC_TIME_SPEED", Integer.valueOf(1));
        assertEquals(Double.valueOf(1.0), intToFloatChange.doubleValue());
        var doubleChange = CompanionBridgeService.parseSetWatchSettingArgs("AUDIO_BALANCE", Double.valueOf(0.25));
        assertEquals(Double.valueOf(0.25), doubleChange.doubleValue());

        var stringChange = CompanionBridgeService.parseSetWatchSettingArgs(
                "TEXT_SIZE", "UICTContentSizeCategoryAccessibilityL");
        assertEquals("UICTContentSizeCategoryAccessibilityL", stringChange.stringValue());
        assertTrue(OperationalCommandPolicy.isAllowed(
                WatchSettingsCodec.command(stringChange.setting().name(), stringChange.value())));

        // Invalid setting names, type mismatches, NaN/Inf, out-of-range, arbitrary objects throw IllegalArgumentException.
        for (Object[] bad : new Object[][]{
                {null, true},
                {"", true},
                {"UNKNOWN_SETTING", true},
                {"RIGHT_WRIST", null},
                {"RIGHT_WRIST", "true"},
                {"RIGHT_WRIST", 1},
                {"RETURN_TO_CLOCK", 1.5},
                {"RETURN_TO_CLOCK", -2},
                {"TAPTIC_TIME_SPEED", Double.NaN},
                {"TAPTIC_TIME_SPEED", Float.POSITIVE_INFINITY},
                {"TAPTIC_TIME_SPEED", 2.5},
                {"TEXT_SIZE", "UICTContentSizeCategoryM"},
                {"TEXT_SIZE", new Object()},
                {"BRIGHTNESS_LEVEL", new int[]{1}},
        }) {
            assertThrows("Must reject (" + bad[0] + ", " + bad[1] + ")",
                    IllegalArgumentException.class,
                    () -> CompanionBridgeService.parseSetWatchSettingArgs((String) bad[0], bad[1]));
        }

        // State merge + Bundle export (nested watchSettings + backward-compatible flat watchSetting_*).
        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, null);
        long phoneTsMs = BASE_NOW_MS + 5_000L;
        long watchObsMs = BASE_NOW_MS + 6_000L;
        double watchSourceTs = unixMsToAppleSeconds(BASE_NOW_MS + 5_500L);
        double staleSourceTs = unixMsToAppleSeconds(BASE_NOW_MS + 1_000L);

        store.recordPhoneWrite(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, 1.25f, phoneTsMs);
        store.recordPhoneWrite(WatchSettingsCodec.Setting.RIGHT_WRIST, true, phoneTsMs);
        store.applyObserved(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1L, watchSourceTs, watchObsMs);
        store.applyObserved(WatchSettingsCodec.Setting.TEXT_SIZE, "UICTContentSizeCategoryXL", watchSourceTs, watchObsMs);
        store.applyObserved(WatchSettingsCodec.Setting.BOLD_TEXT, null, watchSourceTs, watchObsMs);

        // Runtime map has: a stale RIGHT_WRIST (must NOT override newer phone write),
        // and a brand-new connected ALWAYS_ON_DISPLAY (MUST overlay when connected=true, ignored when connected=false).
        Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> runtime = new EnumMap<>(WatchSettingsCodec.Setting.class);
        runtime.put(WatchSettingsCodec.Setting.RIGHT_WRIST,
                new WatchSettingsObservation.Value(false, staleSourceTs, BASE_NOW_MS + 9_000L));
        runtime.put(WatchSettingsCodec.Setting.ALWAYS_ON_DISPLAY,
                new WatchSettingsObservation.Value(true, watchSourceTs, BASE_NOW_MS + 9_100L));

        // Disconnected merge ignores runtime observations while retaining persisted settings (offline persistence!).
        var offlineMerged = WatchSettingsStore.mergeWithRuntimeObservations(store.snapshotAll(), runtime, false);
        assertFalse(offlineMerged.containsKey(WatchSettingsCodec.Setting.ALWAYS_ON_DISPLAY));
        assertEquals(Boolean.TRUE, offlineMerged.get(WatchSettingsCodec.Setting.RIGHT_WRIST).booleanValue());
        assertEquals(Double.valueOf(1.25), offlineMerged.get(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED).doubleValue());

        // Connected merge overlays newer ALWAYS_ON_DISPLAY but still blocks stale RIGHT_WRIST.
        var onlineMerged = WatchSettingsStore.mergeWithRuntimeObservations(store.snapshotAll(), runtime, true);
        assertEquals(Boolean.TRUE, onlineMerged.get(WatchSettingsCodec.Setting.ALWAYS_ON_DISPLAY).booleanValue());
        assertEquals(Boolean.TRUE, onlineMerged.get(WatchSettingsCodec.Setting.RIGHT_WRIST).booleanValue());
        assertEquals(WatchSettingsStore.Origin.PHONE, onlineMerged.get(WatchSettingsCodec.Setting.RIGHT_WRIST).origin());

        // Export to recorded fake Bundles and inspect every single nested & flat key.
        List<RecordedBundle> created = new ArrayList<>();
        RecordedBundle root = new RecordedBundle();
        WatchSettingsStore.appendState(root.bundle, onlineMerged, () -> {
            RecordedBundle rb = new RecordedBundle();
            created.add(rb);
            return rb.bundle;
        });

        // Verify nested "watchSettings" sub-Bundle.
        assertTrue(root.entries.containsKey("watchSettings"));
        RecordedBundle nestedRoot = findRecorded(created, root.entries.get("watchSettings"));
        assertNotNull(nestedRoot);
        assertEquals(6, nestedRoot.entries.size());

        // Phone-origin FLOAT setting.
        RecordedBundle speedEntry = findRecorded(created, nestedRoot.entries.get("TAPTIC_TIME_SPEED"));
        assertEquals(Double.valueOf(1.25), speedEntry.entries.get("value"));
        assertEquals("FLOAT", speedEntry.entries.get("valueType"));
        assertEquals("phone", speedEntry.entries.get("origin"));
        assertEquals(Long.valueOf(phoneTsMs), speedEntry.entries.get("phoneWriteMs"));
        assertFalse(speedEntry.entries.containsKey("observedAtMs"));
        assertFalse(speedEntry.entries.containsKey("sourceTimestamp"));

        // Watch-origin negative INTEGER setting.
        RecordedBundle rtcEntry = findRecorded(created, nestedRoot.entries.get("RETURN_TO_CLOCK"));
        assertEquals(Long.valueOf(-1L), rtcEntry.entries.get("value"));
        assertEquals("INTEGER", rtcEntry.entries.get("valueType"));
        assertEquals("watch", rtcEntry.entries.get("origin"));
        assertEquals(Long.valueOf(watchObsMs), rtcEntry.entries.get("observedAtMs"));
        assertEquals(Double.valueOf(watchSourceTs), rtcEntry.entries.get("sourceTimestamp"));
        assertFalse(rtcEntry.entries.containsKey("phoneWriteMs"));

        // Watch-origin STRING setting.
        RecordedBundle textEntry = findRecorded(created, nestedRoot.entries.get("TEXT_SIZE"));
        assertEquals("UICTContentSizeCategoryXL", textEntry.entries.get("value"));
        assertEquals("STRING", textEntry.entries.get("valueType"));
        assertEquals("watch", textEntry.entries.get("origin"));

        // Tombstoned BOOLEAN setting: NO "value" key in nested Bundle, NO flat watchSetting_* key!
        RecordedBundle tombstoneEntry = findRecorded(created, nestedRoot.entries.get("BOLD_TEXT"));
        assertFalse("Tombstoned entry must omit value", tombstoneEntry.entries.containsKey("value"));
        assertEquals("BOOLEAN", tombstoneEntry.entries.get("valueType"));
        assertEquals("watch", tombstoneEntry.entries.get("origin"));
        assertEquals(Long.valueOf(watchObsMs), tombstoneEntry.entries.get("observedAtMs"));
        assertEquals(Double.valueOf(watchSourceTs), tombstoneEntry.entries.get("sourceTimestamp"));
        assertFalse(root.entries.containsKey("watchSetting_BOLD_TEXT"));
        assertFalse(root.entries.containsKey("watchSetting_BOLD_TEXT_observedAt"));

        // Flat backward-compatible watchSetting_* scalars & _observedAt timestamps present for all non-null values.
        assertEquals(Boolean.TRUE, root.entries.get("watchSetting_RIGHT_WRIST"));
        assertEquals(Long.valueOf(phoneTsMs), root.entries.get("watchSetting_RIGHT_WRIST_observedAt"));
        assertEquals(Double.valueOf(1.25), root.entries.get("watchSetting_TAPTIC_TIME_SPEED"));
        assertEquals(Long.valueOf(phoneTsMs), root.entries.get("watchSetting_TAPTIC_TIME_SPEED_observedAt"));
        assertEquals(Long.valueOf(-1L), root.entries.get("watchSetting_RETURN_TO_CLOCK"));
        assertEquals(Long.valueOf(watchObsMs), root.entries.get("watchSetting_RETURN_TO_CLOCK_observedAt"));
        assertEquals("UICTContentSizeCategoryXL", root.entries.get("watchSetting_TEXT_SIZE"));
        assertEquals(Boolean.TRUE, root.entries.get("watchSetting_ALWAYS_ON_DISPLAY"));
        assertEquals(Long.valueOf(BASE_NOW_MS + 9_100L), root.entries.get("watchSetting_ALWAYS_ON_DISPLAY_observedAt"));

        // Empty snapshot still emits a non-null empty "watchSettings" Bundle.
        List<RecordedBundle> emptyCreated = new ArrayList<>();
        RecordedBundle emptyRoot = new RecordedBundle();
        WatchSettingsStore.appendState(emptyRoot.bundle, Map.of(), () -> {
            RecordedBundle rb = new RecordedBundle();
            emptyCreated.add(rb);
            return rb.bundle;
        });
        RecordedBundle emptyNested = findRecorded(emptyCreated, emptyRoot.entries.get("watchSettings"));
        assertNotNull(emptyNested);
        assertTrue(emptyNested.entries.isEmpty());
    }

    @Test
    public void concurrentPhoneWritesWatchObservationsAndDelegatedRelayAccessNeverDeadlockOrLoseUpdates()
            throws Exception {
        var watchPrefs = new InMemorySharedPreferences(true);
        var legacyPrefs = new InMemorySharedPreferences(true);
        var storeA = new WatchSettingsStore(watchPrefs, legacyPrefs);
        var storeB = new WatchSettingsStore(watchPrefs, legacyPrefs);
        var relay = new NotificationRelaySettings(null, legacyPrefs, BRIDGE_PKG, storeA);

        final int iterations = 200;
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            var t1 = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        assertNotNull(storeA.recordPhoneWrite(
                                WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL, (long) (i % 3), BASE_NOW_MS + i));
                        assertTrue(relay.setWatchNotificationSetting(
                                NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE,
                                (i % 2) == 0,
                                BASE_NOW_MS + i));
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });
            var t2 = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        double ts = unixMsToAppleSeconds(BASE_NOW_MS + 10_000L + i * 10L);
                        Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> obs =
                                new EnumMap<>(WatchSettingsCodec.Setting.class);
                        obs.put(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED,
                                new WatchSettingsObservation.Value(0.5 + (i % 4) * 0.25, ts, BASE_NOW_MS + i));
                        obs.put(WatchSettingsCodec.Setting.RETURN_TO_CLOCK,
                                new WatchSettingsObservation.Value(i % 2 == 0 ? -1L : 120L, ts, BASE_NOW_MS + i));
                        storeB.applyObservations(obs, BASE_NOW_MS + i);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });
            var t3 = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        assertTrue(relay.updateMirrorDnd((i % 2) == 0));
                        relay.watchNotificationSetting(
                                NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });
            var t4 = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> snap = storeB.snapshotAll();
                        for (WatchSettingsStore.StoredSetting item : snap.values()) {
                            assertNotNull(item.setting());
                            assertNotNull(item.origin());
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });

            start.countDown();
            t1.get(30, TimeUnit.SECONDS);
            t2.get(30, TimeUnit.SECONDS);
            t3.get(30, TimeUnit.SECONDS);
            t4.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        if (failure.get() != null) {
            throw new AssertionError("Concurrent WatchSettingsStore test failed", failure.get());
        }

        // Verify distinct settings owned by independent writers were never lost.
        assertNotNull(storeA.get(WatchSettingsCodec.Setting.BRIGHTNESS_LEVEL));
        assertNotNull(storeA.get(WatchSettingsCodec.Setting.COVER_TO_MUTE));
        assertNotNull(storeA.get(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED));
        assertNotNull(storeA.get(WatchSettingsCodec.Setting.RETURN_TO_CLOCK));
    }

    @Test
    public void stateExportProducesConsistentLegacyDefaultsWhenMergedSnapshotIsEmptyAfterClear() {
        var legacyPrefs = new InMemorySharedPreferences();
        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, legacyPrefs);
        var relay = new NotificationRelaySettings(null, legacyPrefs, BRIDGE_PKG, store);

        // Populate all 4 notification settings with flipped non-default values.
        assertTrue(relay.setWatchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.NOTIFICATION_INDICATOR, false, BASE_NOW_MS));
        assertTrue(relay.setWatchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.SHOW_SUMMARY_WHEN_LOCKED, false, BASE_NOW_MS));
        assertTrue(relay.setWatchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.TAP_TO_SHOW_FULL_NOTIFICATION, true, BASE_NOW_MS));
        assertTrue(relay.setWatchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE, false, BASE_NOW_MS));
        assertNotNull(store.recordPhoneWrite(WatchSettingsCodec.Setting.RIGHT_WRIST, true, BASE_NOW_MS));

        // Passing an explicit merged snapshot (including an un-flushed runtime observation) to
        // NotificationRelaySettings.appendState(Bundle, Map) uses that snapshot directly without rescanning.
        Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> runtimeOverride =
                new EnumMap<>(WatchSettingsCodec.Setting.class);
        runtimeOverride.put(
                WatchSettingsCodec.Setting.COVER_TO_MUTE,
                new WatchSettingsObservation.Value(true, unixMsToAppleSeconds(BASE_NOW_MS + 5_000L), BASE_NOW_MS + 5_000L));
        Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> preClearMerged =
                WatchSettingsStore.mergeWithRuntimeObservations(store.snapshotAll(), runtimeOverride, true);

        List<RecordedBundle> preClearNested = new ArrayList<>();
        RecordedBundle preClearState = new RecordedBundle();
        relay.appendState(preClearState.bundle, preClearMerged);
        CompanionBridgeService.appendWatchSettingsState(preClearState.bundle, preClearMerged, () -> {
            RecordedBundle rb = new RecordedBundle();
            preClearNested.add(rb);
            return rb.bundle;
        });
        assertEquals(Boolean.FALSE, preClearState.entries.get("watchNotificationIndicator"));
        assertEquals(Boolean.FALSE, preClearState.entries.get("watchShowSummaryWhenLocked"));
        assertEquals(Boolean.TRUE, preClearState.entries.get("watchTapToShowFullNotification"));
        assertEquals(Boolean.TRUE, preClearState.entries.get("watchCoverToMute"));
        assertEquals(5, findRecorded(preClearNested, preClearState.entries.get("watchSettings")).entries.size());

        // Simulate clearing WatchSettingsStore (e.g. unpair), plus stale legacy keys in notification_relay
        // to prove appendState(Bundle, emptyMap) never falls back to legacy prefs or leaves stale booleans.
        assertTrue(store.clearAll());
        legacyPrefs.edit()
                .putBoolean("watch_notif_indicator", false)
                .putBoolean("watch_notif_cover_to_mute", false)
                .commit();
        Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> emptyMerged =
                WatchSettingsStore.mergeWithRuntimeObservations(store.snapshotAll(), Map.of(), false);
        assertTrue(emptyMerged.isEmpty());

        List<RecordedBundle> postClearNested = new ArrayList<>();
        RecordedBundle postClearState = new RecordedBundle();
        relay.appendState(postClearState.bundle, emptyMerged);
        CompanionBridgeService.appendWatchSettingsState(postClearState.bundle, emptyMerged, () -> {
            RecordedBundle rb = new RecordedBundle();
            postClearNested.add(rb);
            return rb.bundle;
        });
        RecordedBundle emptyWatchSettings = findRecorded(postClearNested, postClearState.entries.get("watchSettings"));
        assertNotNull(emptyWatchSettings);
        assertTrue(emptyWatchSettings.entries.isEmpty());
        assertFalse(postClearState.entries.containsKey("watchSetting_RIGHT_WRIST"));
        assertEquals(Boolean.TRUE, postClearState.entries.get("watchNotificationIndicator"));
        assertEquals(Boolean.TRUE, postClearState.entries.get("watchShowSummaryWhenLocked"));
        assertEquals(Boolean.FALSE, postClearState.entries.get("watchTapToShowFullNotification"));
        assertEquals(Boolean.TRUE, postClearState.entries.get("watchCoverToMute"));

        // Even if a Bundle already had pre-clear non-default legacy booleans written earlier,
        // appendWatchSettingsState with an empty merged snapshot unconditionally resets all 4 to defaults.
        List<RecordedBundle> resetNested = new ArrayList<>();
        CompanionBridgeService.appendWatchSettingsState(preClearState.bundle, Map.of(), () -> {
            RecordedBundle rb = new RecordedBundle();
            resetNested.add(rb);
            return rb.bundle;
        });
        assertTrue(findRecorded(resetNested, preClearState.entries.get("watchSettings")).entries.isEmpty());
        assertEquals(Boolean.TRUE, preClearState.entries.get("watchNotificationIndicator"));
        assertEquals(Boolean.TRUE, preClearState.entries.get("watchShowSummaryWhenLocked"));
        assertEquals(Boolean.FALSE, preClearState.entries.get("watchTapToShowFullNotification"));
        assertEquals(Boolean.TRUE, preClearState.entries.get("watchCoverToMute"));
    }

    @Test
    public void threeArgApplyObservedWatchNotificationSettingInteroperatesWithAppleTimestampedObservations() {
        var legacyPrefs = new InMemorySharedPreferences();
        var watchPrefs = new InMemorySharedPreferences();
        var store = new WatchSettingsStore(watchPrefs, legacyPrefs);
        var relay = new NotificationRelaySettings(null, legacyPrefs, BRIDGE_PKG, store);
        var coverToMute = NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE;

        // First observation arrives with an Apple CFAbsoluteTime sourceTimestamp.
        double appleTs1 = unixMsToAppleSeconds(BASE_NOW_MS);
        assertTrue(relay.applyObservedWatchNotificationSetting(
                coverToMute,
                new WatchSettingsObservation.Value(false, appleTs1, BASE_NOW_MS + 50L)));
        assertFalse(relay.watchNotificationSetting(coverToMute));
        assertEquals(appleTs1, store.get(WatchSettingsCodec.Setting.COVER_TO_MUTE).sourceTimestamp(), 0.0);

        // Older Unix-ms, equal Unix-ms, and sub-Apple-epoch synthetic timestamps are rejected.
        assertFalse(relay.applyObservedWatchNotificationSetting(coverToMute, true, BASE_NOW_MS - 1_000L));
        assertFalse(relay.applyObservedWatchNotificationSetting(coverToMute, true, BASE_NOW_MS));
        assertFalse(relay.applyObservedWatchNotificationSetting(coverToMute, true, 5_000L));
        assertFalse(relay.watchNotificationSetting(coverToMute));

        // Newer Unix-ms observation derives its Apple timestamp and succeeds cleanly.
        long newerUnixMs = BASE_NOW_MS + 5_000L;
        assertTrue(relay.applyObservedWatchNotificationSetting(coverToMute, true, newerUnixMs));
        assertTrue(relay.watchNotificationSetting(coverToMute));
        assertEquals(
                unixMsToAppleSeconds(newerUnixMs),
                store.get(WatchSettingsCodec.Setting.COVER_TO_MUTE).sourceTimestamp(),
                0.0001);

        // Subsequent Apple-timestamped observation older than newerUnixMs is rejected, newer one succeeds.
        assertFalse(relay.applyObservedWatchNotificationSetting(
                coverToMute,
                new WatchSettingsObservation.Value(false, unixMsToAppleSeconds(BASE_NOW_MS + 2_000L), BASE_NOW_MS + 9_000L)));
        assertTrue(relay.watchNotificationSetting(coverToMute));
        assertTrue(relay.applyObservedWatchNotificationSetting(
                coverToMute,
                new WatchSettingsObservation.Value(false, unixMsToAppleSeconds(BASE_NOW_MS + 10_000L), BASE_NOW_MS + 10_100L)));
        assertFalse(relay.watchNotificationSetting(coverToMute));
    }

    @Test
    public void threeArgNotificationRelaySettingsConstructorToleratesNullApplicationContext() {
        var watchPrefs = new InMemorySharedPreferences();
        var legacyPrefs = new InMemorySharedPreferences();
        Context mockContext = mock(Context.class);
        when(mockContext.getApplicationContext()).thenReturn(null);
        when(mockContext.getSharedPreferences(WatchSettingsStore.PREFS_NAME, Context.MODE_PRIVATE))
                .thenReturn(watchPrefs);
        when(mockContext.getSharedPreferences(WatchSettingsStore.LEGACY_NOTIFICATION_RELAY_PREFS, Context.MODE_PRIVATE))
                .thenReturn(legacyPrefs);

        var relay = new NotificationRelaySettings(mockContext, legacyPrefs, BRIDGE_PKG);
        assertTrue(relay.setWatchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.NOTIFICATION_INDICATOR,
                false,
                BASE_NOW_MS));
        assertFalse(relay.watchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.NOTIFICATION_INDICATOR));
        assertEquals(
                Boolean.FALSE,
                new WatchSettingsStore(watchPrefs, legacyPrefs)
                        .get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR)
                        .booleanValue());
        assertFalse(legacyPrefs.contains("watch_notif_indicator"));
    }

    @Test
    public void bridgeIdentityStoreNewGenerationConditionAndCleanupPreventWatchAToWatchBLeak() {
        byte[] genA = fixedBytes16(0x11);
        byte[] genB = fixedBytes16(0x22);
        byte[] bond = BluetoothBondSecretRecord.encode(
                1, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, (byte) 0xC1},
                1, new byte[]{0x11, 0x12, 0x13, 0x14, 0x15, (byte) 0xC2},
                1, new byte[]{0x21, 0x22, 0x23, 0x24, 0x25, (byte) 0xC3},
                fixedBytes16(0x33), fixedBytes16(0x44), fixedBytes16(0x55), 16);
        byte[] rand = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};

        PairingSessionRecord watchA = PairingSessionRecord.createLegacyBonded(
                genA, PairingStrategyId.SIMULTANEOUS_S1, IdsLinkKind.IDS_BT_LINK, bond,
                false, 0x1234, rand, "Watch A", "10.0", "Watch6,1",
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(), null);
        PairingSessionRecord watchASameGen = PairingSessionRecord.createLegacyBonded(
                genA, PairingStrategyId.SIMULTANEOUS_S1, IdsLinkKind.IDS_BT_LINK, bond,
                false, 0x1234, rand, "Watch A", "10.0", "Watch6,1",
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(), null);
        PairingSessionRecord watchB = PairingSessionRecord.createLegacyBonded(
                genB, PairingStrategyId.SIMULTANEOUS_S1, IdsLinkKind.IDS_BT_LINK, bond,
                false, 0x1234, rand, "Watch B", "10.0", "Watch7,5",
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(), null);
        try {
            // Fresh pairing after retirement/wipe (existing == null) MUST trigger new-generation cleanup.
            assertTrue(BridgeIdentityStore.isNewPairingGeneration(watchB, null));
            // Direct generation replacement MUST trigger new-generation cleanup.
            assertTrue(BridgeIdentityStore.isNewPairingGeneration(watchB, watchA));
            // Same-generation state transition MUST NOT wipe active Watch settings.
            assertFalse(BridgeIdentityStore.isNewPairingGeneration(watchASameGen, watchA));
            assertFalse(BridgeIdentityStore.isNewPairingGeneration(null, null));
        } finally {
            watchA.destroy();
            watchASameGen.destroy();
            watchB.destroy();
        }

        // Verify new-generation cleanup clears Watch A settings + high phoneWriteMs while preserving phone rules.
        var watchPrefs = new InMemorySharedPreferences();
        var legacyPrefs = new InMemorySharedPreferences();
        Context mockContext = mock(Context.class);
        when(mockContext.getApplicationContext()).thenReturn(mockContext);
        when(mockContext.getPackageName()).thenReturn(BRIDGE_PKG);
        when(mockContext.getSharedPreferences(WatchSettingsStore.PREFS_NAME, Context.MODE_PRIVATE))
                .thenReturn(watchPrefs);
        when(mockContext.getSharedPreferences(WatchSettingsStore.LEGACY_NOTIFICATION_RELAY_PREFS, Context.MODE_PRIVATE))
                .thenReturn(legacyPrefs);

        var relay = new NotificationRelaySettings(mockContext);
        var store = new WatchSettingsStore(mockContext);
        assertTrue(relay.update(null, false));
        assertNotNull(relay.updatePackage("com.whatsapp", false));
        assertTrue(relay.setWatchNotificationSetting(
                NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE, false, BASE_NOW_MS + 50_000L));
        assertNotNull(store.recordPhoneWrite(
                WatchSettingsCodec.Setting.RIGHT_WRIST, true, BASE_NOW_MS + 50_000L));
        assertNotNull(store.recordPhoneWrite(
                WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1L, BASE_NOW_MS + 50_000L));

        BridgeIdentityStore.clearWatchSettingsForNewGeneration(mockContext);

        assertTrue(store.snapshotAll().isEmpty());
        assertTrue(relay.watchNotificationSetting(NotificationRelaySettings.WatchNotificationSetting.COVER_TO_MUTE));
        assertFalse(relay.policy().allows("com.whatsapp"));
        assertFalse(legacyPrefs.getBoolean("enabled", true));

        // Watch B can now sync settings with a lower timestamp without being blocked by Watch A's phoneWriteMs.
        double watchBLowerTs = unixMsToAppleSeconds(BASE_NOW_MS - 1_000_000L);
        assertTrue(store.applyObserved(
                WatchSettingsCodec.Setting.RIGHT_WRIST, false, watchBLowerTs, BASE_NOW_MS + 60_000L));
        assertEquals(Boolean.FALSE, store.get(WatchSettingsCodec.Setting.RIGHT_WRIST).booleanValue());
    }

    private static byte[] fixedBytes16(int seed) {
        byte[] bytes = new byte[16];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (seed + i);
        }
        return bytes;
    }

    private static double unixMsToAppleSeconds(long unixMs) {
        return unixMs / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
    }

    private static List<Object> sampleValuesFor(WatchSettingsCodec.Setting setting) {
        return switch (setting.valueType()) {
            case BOOLEAN -> List.of(Boolean.TRUE, Boolean.FALSE);
            case INTEGER -> new ArrayList<>(setting.allowedIntegers);
            case FLOAT, DOUBLE -> List.of(
                    setting.minValue,
                    setting == WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED ? 0.6f : 0.3f,
                    (setting.minValue + setting.maxValue) / 2.0,
                    setting.maxValue);
            case STRING -> new ArrayList<>(setting.allowedStrings);
        };
    }

    private static RecordedBundle findRecorded(List<RecordedBundle> bundles, Object target) {
        for (RecordedBundle rb : bundles) {
            if (rb.bundle == target) {
                return rb;
            }
        }
        return null;
    }

    /** Mockito-backed Android Bundle recorder for inspecting nested put* calls in pure-JVM tests. */
    private static final class RecordedBundle {
        final Map<String, Object> entries = new LinkedHashMap<>();
        final Bundle bundle = mock(Bundle.class);

        RecordedBundle() {
            doAnswer(inv -> {
                entries.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(bundle).putBoolean(anyString(), anyBoolean());
            doAnswer(inv -> {
                entries.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(bundle).putInt(anyString(), anyInt());
            doAnswer(inv -> {
                entries.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(bundle).putLong(anyString(), anyLong());
            doAnswer(inv -> {
                entries.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(bundle).putDouble(anyString(), anyDouble());
            doAnswer(inv -> {
                entries.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(bundle).putString(anyString(), any());
            doAnswer(inv -> {
                entries.put(inv.getArgument(0), inv.getArgument(1));
                return null;
            }).when(bundle).putBundle(anyString(), Mockito.nullable(Bundle.class));
        }
    }

    /** Pure-JVM thread-safe SharedPreferences fake with strict type checks matching Android SharedPreferencesImpl. */
    private static final class InMemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> values = new HashMap<>();
        private final boolean yieldOnAccess;

        InMemorySharedPreferences() {
            this(false);
        }

        InMemorySharedPreferences(boolean yieldOnAccess) {
            this.yieldOnAccess = yieldOnAccess;
        }

        @Override public synchronized Map<String, ?> getAll() { return new HashMap<>(values); }

        @Override public synchronized String getString(String key, String defValue) {
            Object raw = values.get(key);
            if (raw == null) return defValue;
            return (String) raw;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Set<String> result;
            synchronized (this) {
                Object raw = values.get(key);
                result = raw == null ? defValues : new HashSet<>((Set<String>) raw);
            }
            if (yieldOnAccess) Thread.yield();
            return result;
        }

        @Override public synchronized int getInt(String key, int defValue) {
            Object raw = values.get(key);
            if (raw == null) return defValue;
            return (Integer) raw;
        }

        @Override public synchronized long getLong(String key, long defValue) {
            Object raw = values.get(key);
            if (raw == null) return defValue;
            return (Long) raw;
        }

        @Override public synchronized float getFloat(String key, float defValue) {
            Object raw = values.get(key);
            if (raw == null) return defValue;
            return (Float) raw;
        }

        @Override public synchronized boolean getBoolean(String key, boolean defValue) {
            Object raw = values.get(key);
            if (raw == null) return defValue;
            return (Boolean) raw;
        }

        @Override public synchronized boolean contains(String key) { return values.containsKey(key); }
        @Override public Editor edit() { return new InMemoryEditor(); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }

        private final class InMemoryEditor implements Editor {
            private final Map<String, Object> staged = new HashMap<>();
            private final Set<String> removals = new HashSet<>();
            private boolean clearAll;

            @Override public Editor putString(String key, String value) { staged.put(key, value); return this; }
            @Override public Editor putStringSet(String key, Set<String> v) {
                staged.put(key, v == null ? null : new HashSet<>(v));
                return this;
            }
            @Override public Editor putInt(String key, int value) { staged.put(key, value); return this; }
            @Override public Editor putLong(String key, long value) { staged.put(key, value); return this; }
            @Override public Editor putFloat(String key, float value) { staged.put(key, value); return this; }
            @Override public Editor putBoolean(String key, boolean value) { staged.put(key, value); return this; }
            @Override public Editor remove(String key) { removals.add(key); return this; }
            @Override public Editor clear() { clearAll = true; return this; }
            @Override public boolean commit() { apply(); return true; }
            @Override public void apply() {
                if (yieldOnAccess) Thread.yield();
                synchronized (InMemorySharedPreferences.this) {
                    if (clearAll) values.clear();
                    for (String key : removals) values.remove(key);
                    for (Map.Entry<String, Object> e : staged.entrySet()) {
                        if (e.getValue() == null) values.remove(e.getKey());
                        else values.put(e.getKey(), e.getValue());
                    }
                }
            }
        }
    }
}
