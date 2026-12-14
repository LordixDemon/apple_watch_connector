package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Test;

public final class TimeSyncAndLocaleTest {
    private static final String FOUNDATION_FIXTURE =
            "YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9i"
                    + "amVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEICV8QHFBCQnJpZGdlTG9j"
                    + "YWxlUHJlZmVyZW5jZXNLZXmAAaoLDBcYGRofICEnVSRudWxs0w0ODxATFldO"
                    + "Uy5rZXlzWk5TLm9iamVjdHNWJGNsYXNzohESgAKAA6IUFYAEgAWACVtBcHBs"
                    + "ZUxvY2FsZV5BcHBsZUxhbmd1YWdlc1V1a19VQdIODxseohwdgAaAB4AIVWVu"
                    + "LVVTVXVrLVVB0iIjJCVaJGNsYXNzbmFtZVgkY2xhc3Nlc1dOU0FycmF5oiQm"
                    + "WE5TT2JqZWN00iIjKClcTlNEaWN0aW9uYXJ5oigmAAgAEQAaACQAKQAyADcA"
                    + "SQBMAGsAbQB4AH4AhQCNAJgAnwCiAKQApgCpAKsArQCvALsAygDQANUA2ADa"
                    + "ANwA3gDkAOoA7wD6AQMBCwEOARcBHAEpAAAAAAAAAgEAAAAAAAAAKgAAAAAA"
                    + "AAAAAAAAAAAAASw=";

    private static byte[] timeSyncRequest(long mach) {
        return AppleBinaryPropertyList.encode(Map.of(
                "kTMLSLinkMsgKey", 8,
                "kTMLSLinkRemoteMachKey", mach,
                "kTMLSLinkRTCKey", 1234.5,
                "kTMLSLinkUncertaintyKey", 0.002));
    }

    // --- TimeSyncLinkCodec ---

    @Test
    public void completesNativeRtcExchangeBeforeSendingCocoaDeviceTime() {
        long sample = 12_000_000_000L;
        long now = 13_000_000_000L;
        byte[] request = timeSyncRequest(sample);
        assertEquals(8, TimeSyncLinkCodec.messageType(request));
        byte[][] replies = TimeSyncLinkCodec.clockConversionResponses(request, 978_307_205_000L, now);
        Map<?, ?> rtc = (Map<?, ?>) AppleBinaryPropertyList.decode(replies[0]);
        assertEquals(9, TimeSyncLinkCodec.messageType(replies[0]));
        assertEquals(12.0, (Double) rtc.get("kTMLSLinkRTCKey"), 0);
        assertEquals(1234.5, (Double) rtc.get("kTMLSLinkRemoteRTCKey"), 0);
        assertEquals(0.003, (Double) rtc.get("kTMLSLinkUncertaintyKey"), 1e-12);
        Map<?, ?> time = (Map<?, ?>) AppleBinaryPropertyList.decode(replies[1]);
        assertEquals(1, TimeSyncLinkCodec.messageType(replies[1]));
        assertEquals(5.0, (Double) time.get("kTMLSLinkTimeKey"), 0);
        assertEquals(13.0, (Double) time.get("kTMLSLinkRTCKey"), 0);
        assertEquals("TMLSSourceComputed", time.get("kTMLSLinkSourceKey"));
        assertEquals(false, time.get("kTMLSLinkReliableKey"));
        Map<?, ?> tz = (Map<?, ?>) AppleBinaryPropertyList.decode(TimeSyncLinkCodec.sourceAndTimeZone("Europe/Rome"));
        assertEquals(4, ((Number) tz.get("kTMLSLinkMsgKey")).intValue());
        assertEquals("TMLSSourceDevice", tz.get("kTMLSLinkSourceKey"));
        assertEquals("Europe/Rome", tz.get("kTMLSLinkTimeZoneKey"));
    }

    @Test
    public void rejectsFutureExpiredAndIncompleteConversionSamples() {
        assertThrows(
                IllegalArgumentException.class,
                () -> TimeSyncLinkCodec.clockConversionResponses(timeSyncRequest(20), 1000, 10));
        assertThrows(
                IllegalArgumentException.class,
                () -> TimeSyncLinkCodec.clockConversionResponses(timeSyncRequest(1), 1000, 301_000_000_001L));
        assertThrows(
                IllegalArgumentException.class,
                () -> TimeSyncLinkCodec.clockConversionResponses(
                        TimeSyncLinkCodec.requestAcknowledgement(), 1000, 10));
        assertEquals(7, TimeSyncLinkCodec.messageType(TimeSyncLinkCodec.requestAcknowledgement()));
        assertEquals(-1, TimeSyncLinkCodec.messageType(new byte[]{1, 2}));
    }

    // --- WatchLocaleSnapshot ---

    @Test
    public void preservesWatchLanguageOrderAndRegionDespiteRussianPhoneLocale() {
        Locale original = Locale.getDefault();
        byte[] archive = null;
        try {
            Locale.setDefault(Locale.forLanguageTag("ru-RU"));
            var input = new ArrayList<>(List.of("de-DE", "en-GB"));
            var observed = new WatchLocaleSnapshot(input, "de_AT");
            input.clear();
            archive = LocalePreferencesArchiveCodec.encodeSetupPreferences(observed.languages(), observed.locale());
            var decoded = LocalePreferencesArchiveCodec.decode(archive);
            assertEquals(List.of("de-DE", "en-GB"), decoded.appleLanguages());
            assertEquals("de_AT", decoded.appleLocale());
            assertThrows(UnsupportedOperationException.class, () -> observed.languages().add("ru-RU"));
        } finally {
            BridgeTestBytes.wipe(archive);
            Locale.setDefault(original);
        }
    }

    @Test
    public void missingMalformedAndUnorderedObservationsHaveNoPhoneFallback() {
        var tag = NanoRegistryPropertyCodec.PropertyValue.string("ja-JP");
        var tags = NanoRegistryPropertyCodec.PropertyValue.array(List.of(tag));
        var locale = NanoRegistryPropertyCodec.PropertyValue.string("ja_JP");
        assertEquals(
                new WatchLocaleSnapshot(List.of("ja-JP"), "ja_JP"),
                WatchLocaleSnapshot.fromProperties(tags, locale));
        assertThrows(IllegalArgumentException.class, () -> WatchLocaleSnapshot.fromProperties(null, locale));
        assertThrows(IllegalArgumentException.class, () -> WatchLocaleSnapshot.fromProperties(tags, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> WatchLocaleSnapshot.fromProperties(NanoRegistryPropertyCodec.PropertyValue.set(List.of(tag)),
                        locale));
        assertThrows(
                IllegalArgumentException.class,
                () -> WatchLocaleSnapshot.fromProperties(
                        NanoRegistryPropertyCodec.PropertyValue.array(
                                List.of(NanoRegistryPropertyCodec.PropertyValue.data(new byte[]{1}))),
                        locale));
    }

    // --- LocalePreferencesArchiveCodec ---

    @Test
    public void minimalArchiveRoundTripsAndFeedsTypeTwentyFive() {
        byte[] archive = LocalePreferencesArchiveCodec.encodeSetupPreferences(List.of("en-US", "uk-UA"), "uk_UA");
        LocalePreferencesArchiveCodec.Preferences decoded = LocalePreferencesArchiveCodec.decode(archive);
        PbBridgeCodec.LanguageAndLocale message =
                new PbBridgeCodec.LanguageAndLocale(decoded.appleLanguages(), decoded.appleLocale(), archive);
        byte[] protobuf = PbBridgeCodec.encode(message);
        try {
            assertArrayEquals("bplist00".getBytes(StandardCharsets.US_ASCII), Arrays.copyOf(archive, 8));
            assertEquals(List.of("en-US", "uk-UA"), decoded.appleLanguages());
            assertEquals("uk_UA", decoded.appleLocale());
            assertNull(decoded.appleTemperatureUnit());
            assertNull(decoded.force12Hour());
            assertNull(decoded.force24Hour());
            assertNull(decoded.archivedInflection());
            assertTrue(protobuf.length > archive.length);
            assertEquals(PbBridgeCodec.TYPE_LANGUAGE_AND_LOCALE, message.protobufType());
            assertFalse(message.response());
        } finally {
            decoded.destroy();
            message.destroy();
            BridgeTestBytes.wipe(archive);
            BridgeTestBytes.wipe(protobuf);
        }
    }

    @Test
    public void decodesIndependentFoundationSecureArchive() {
        byte[] archive = Base64.getDecoder().decode(FOUNDATION_FIXTURE);
        LocalePreferencesArchiveCodec.Preferences decoded = LocalePreferencesArchiveCodec.decode(archive);
        try {
            assertEquals(List.of("en-US", "uk-UA"), decoded.appleLanguages());
            assertEquals("uk_UA", decoded.appleLocale());
        } finally {
            decoded.destroy();
            BridgeTestBytes.wipe(archive);
        }
    }

    @Test
    public void rejectsMissingUnsafeOrAmbiguousPreferences() {
        assertThrows(
                IllegalArgumentException.class,
                () -> LocalePreferencesArchiveCodec.encodeSetupPreferences(List.of(), "uk_UA"));
        assertThrows(
                IllegalArgumentException.class,
                () -> LocalePreferencesArchiveCodec.encodeSetupPreferences(List.of("uk-UA", "uk-UA"), "uk_UA"));
        assertThrows(
                IllegalArgumentException.class,
                () -> LocalePreferencesArchiveCodec.encodeSetupPreferences(List.of("uk-UA"), ""));
        assertThrows(IllegalArgumentException.class, () -> LocalePreferencesArchiveCodec.decode(new byte[0]));

        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        root.put("$version", 100000L);
        root.put("$archiver", "NSKeyedArchiver");
        root.put("$top", new LinkedHashMap<>());
        root.put("$objects", List.of("$null"));
        byte[] wrongTop = AppleBinaryPropertyList.encode(root);
        try {
            assertThrows(IllegalArgumentException.class, () -> LocalePreferencesArchiveCodec.decode(wrongTop));
        } finally {
            BridgeTestBytes.wipe(wrongTop);
        }
    }
}
