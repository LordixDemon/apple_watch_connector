package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Standalone regression tests for desktop application event projection. */
public final class DesktopApplicationEventProjectorTest {
    public static void main(String[] args) throws Exception {
        testAboutProjectionAndSentinel();
        testWatchSettingsProjectionIncludingNotificationSettings();
        testWatchSettingsProjectionTypedValuesAndPairedSyncTopic();
        testInboundBulletinActionProjectionsAndZeroPiiLeakage();
        testInboundBulletinSettingsProjections();
        testUnrelatedAndMalformedPayloads();
        System.out.println("Desktop application event projector: PASS");
    }

    private static void testAboutProjectionAndSentinel() throws IOException {
        DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
        byte[] aboutPayload = encodeAbout(123456789L, 4L, 1L, 12L, 82L, true, 512L, 128L);
        String encoded = encodeFrame(
                NanoSystemSettingsDiagnostics.TOPIC,
                NanoSystemSettingsDiagnostics.ABOUT_RESPONSE,
                true,
                aboutPayload);
        DesktopApplicationEventProjector.Result result = projector.project(encoded, 1_750_000_000_123L);
        if (result.wireLines().size() != 1) {
            throw new AssertionError("Expected 1 ABOUT wire line");
        }
        String wire = result.wireLines().get(0);
        if (!wire.startsWith("DESKTOP_ABOUT_V1:{")
                || !wire.contains("\"observedAt\":1750000000123")
                || !wire.contains("\"batteryLevel\":82")
                || !wire.contains("\"isCharging\":true")
                || !wire.contains("\"chargingObserved\":true")
                || !wire.contains("\"availableStorageBytes\":123456789")
                || !wire.contains("\"numberOfApps\":4")) {
            throw new AssertionError("Unexpected ABOUT JSON: " + wire);
        }
        if (result.logSummary().contains(encoded)) {
            throw new AssertionError("Raw base64 leaked into log summary");
        }

        // Exact MobileGestalt sentinel 101 must map to null batteryLevel.
        String sentinelEncoded = encodeFrame(
                NanoSystemSettingsDiagnostics.TOPIC,
                NanoSystemSettingsDiagnostics.ABOUT_RESPONSE,
                true,
                encodeAbout(999L, 0L, 0L, 0L, 101L, false, null, null));
        DesktopApplicationEventProjector.Result sentinelResult = projector.project(sentinelEncoded, 1_750_000_000_999L);
        String sentinelWire = sentinelResult.wireLines().get(0);
        if (!sentinelWire.contains("\"batteryLevel\":null") || !sentinelWire.contains("\"isCharging\":false")) {
            throw new AssertionError("Expected null batteryLevel for sentinel 101: " + sentinelWire);
        }
    }

    private static void testWatchSettingsProjectionIncludingNotificationSettings() {
        DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
        long now = 1_750_000_000_000L;
        byte[] payload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.RIGHT_WRIST, true),
                now);
        String encoded = encodeFrame(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, 0, false, payload);
        DesktopApplicationEventProjector.Result result = projector.project(encoded, now);
        if (result.wireLines().size() != 1) {
            throw new AssertionError("Expected 1 settings wire line");
        }
        String wire = result.wireLines().get(0);
        if (!wire.startsWith("DESKTOP_WATCH_SETTINGS_V1:{")
                || !wire.contains("\"RIGHT_WRIST\":{\"value\":true,\"observedAt\":" + now + "}")) {
            throw new AssertionError("Unexpected watch settings JSON: " + wire);
        }
        // Stale or duplicate report should not re-emit wire line.
        DesktopApplicationEventProjector.Result duplicate = projector.project(encoded, now);
        if (!duplicate.wireLines().isEmpty()) {
            throw new AssertionError("Expected duplicate setting observation to emit no wire lines");
        }
        // All 4 Watch notification settings must project cleanly too.
        for (WatchSettingsCodec.Setting setting : new WatchSettingsCodec.Setting[]{
                WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR,
                WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS,
                WatchSettingsCodec.Setting.NOTIFICATION_PRIVACY,
                WatchSettingsCodec.Setting.COVER_TO_MUTE}) {
            byte[] notifPayload = WatchSettingsCodec.encode(new WatchSettingsCodec.Change(setting, false), now + 500L);
            String notifEncoded = encodeFrame(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, 0, false, notifPayload);
            DesktopApplicationEventProjector.Result notifResult = projector.project(notifEncoded, now + 500L);
            if (notifResult.wireLines().size() != 1
                    || !notifResult.wireLines().get(0).contains("\"" + setting.name() + "\":{\"value\":false")) {
                throw new AssertionError("Watch notification setting did not project: " + setting);
            }
        }
        projector.reset();
        DesktopApplicationEventProjector.Result afterReset = projector.project(encoded, now + 1000L);
        if (afterReset.wireLines().size() != 1) {
            throw new AssertionError("Expected setting observation after reset to emit wire line");
        }
    }

    private static void testWatchSettingsProjectionTypedValuesAndPairedSyncTopic() {
        DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
        long now = 1_750_000_005_000L;

        // 1) Integer (-1) on PAIRED_SYNC_SERVICE (preferencessync.pairedsync)
        byte[] negIntPayload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1L), now);
        var negRes = projector.project(
                encodeFrame(IdsApplicationRoute.PAIRED_SYNC_SERVICE, 0, false, negIntPayload), now);
        if (negRes.wireLines().size() != 1
                || !negRes.wireLines().get(0).contains("\"RETURN_TO_CLOCK\":{\"value\":-1,\"observedAt\":" + now + "}")) {
            throw new AssertionError("Negative integer on PAIRED_SYNC_SERVICE did not project: " + negRes.wireLines());
        }

        // 2) Float (0.75f and 0.6f) on PAIRED_SYNC_SERVICE
        byte[] floatPayload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, 0.75f), now + 100L);
        var floatRes = projector.project(
                encodeFrame(IdsApplicationRoute.PAIRED_SYNC_SERVICE, 0, false, floatPayload), now + 100L);
        if (floatRes.wireLines().size() != 1
                || !floatRes.wireLines().get(0).contains("\"TAPTIC_TIME_SPEED\":{\"value\":0.75,\"observedAt\":" + (now + 100L) + "}")) {
            throw new AssertionError("Float setting did not project cleanly: " + floatRes.wireLines());
        }

        byte[] balancePayload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.AUDIO_BALANCE, 0.6f), now + 150L);
        var balanceRes = projector.project(
                encodeFrame(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, 0, false, balancePayload), now + 150L);
        if (balanceRes.wireLines().size() != 1
                || !balanceRes.wireLines().get(0).contains("\"AUDIO_BALANCE\":{\"value\":0.6,\"observedAt\":" + (now + 150L) + "}")) {
            throw new AssertionError("Non-dyadic float did not project cleanly: " + balanceRes.wireLines());
        }

        // 3) String (must be JSON-quoted!) and multi-key MEASUREMENT_SYSTEM ("UK")
        byte[] textPayload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.TEXT_SIZE, "UICTContentSizeCategoryXL"), now + 200L);
        var textRes = projector.project(
                encodeFrame(IdsApplicationRoute.PAIRED_SYNC_SERVICE, 0, false, textPayload), now + 200L);
        if (textRes.wireLines().size() != 1
                || !textRes.wireLines().get(0).contains("\"TEXT_SIZE\":{\"value\":\"UICTContentSizeCategoryXL\",\"observedAt\":" + (now + 200L) + "}")
                || textRes.logSummary().contains("UICTContentSizeCategoryXL")) {
            throw new AssertionError("String setting did not project properly or leaked in log: " + textRes);
        }

        byte[] ukPayload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.MEASUREMENT_SYSTEM, "UK"), now + 300L);
        var ukRes = projector.project(
                encodeFrame(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, 0, false, ukPayload), now + 300L);
        if (ukRes.wireLines().size() != 1
                || !ukRes.wireLines().get(0).contains("\"MEASUREMENT_SYSTEM\":{\"value\":\"UK\",\"observedAt\":" + (now + 300L) + "}")) {
            throw new AssertionError("MEASUREMENT_SYSTEM UK did not project properly: " + ukRes.wireLines());
        }

        // 4) Tombstone deletion must serialize as JSON null.
        double refTs = (now + 400L) / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
        var removedKey = new PairedSyncCodec.UserDefaultsKey("UIPreferredContentSizeCategoryName", null, true, refTs);
        var removedMsg = new PairedSyncCodec.UserDefaultsMessage(refTs, "com.apple.UIKit", List.of(removedKey), false);
        byte[] removedPayload;
        try { removedPayload = PairedSyncCodec.encode(removedMsg); }
        finally { removedKey.destroy(); removedMsg.destroy(); }
        var removedRes = projector.project(
                encodeFrame(IdsApplicationRoute.PAIRED_SYNC_SERVICE, 0, false, removedPayload), now + 400L);
        if (removedRes.wireLines().size() != 1
                || !removedRes.wireLines().get(0).contains("\"TEXT_SIZE\":{\"value\":null,\"observedAt\":" + (now + 400L) + "}")) {
            throw new AssertionError("Tombstone did not serialize as null: " + removedRes.wireLines());
        }
    }

    private static void testInboundBulletinActionProjectionsAndZeroPiiLeakage() {
        DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
        UUID sessionId = UUID.fromString("aaaaaaaa-1111-4111-8111-aaaaaaaaaaaa");
        String pubUuid = "11111111-2222-4333-8444-555555555555";
        String recUuid = "66666666-7777-4888-8999-aaaaaaaaaaaa";
        String replyTokenUuid = "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff";
        String secretReplyText = "My top secret reply 987654";
        long t0 = 1_750_000_010_000L;

        // 1) DISMISS
        byte[] dismissWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.DismissActionRequest(pubUuid, recUuid, "com.whatsapp").encode(),
                sessionId, 1, true, 1);
        var dismissRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_DISMISS_ACTION, false, dismissWire),
                t0);
        assertActionResult(dismissRes, "DISMISS", "com.whatsapp",
                "DISMISSED_FROM_WATCH", "watch_dismiss", List.of(pubUuid, recUuid));

        // 2) REPLY — reply text and raw IDs MUST NEVER appear in wireLines, diagnostics, or logSummary!
        byte[] replyWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SupplementaryActionRequest(
                        "com.whatsapp.reply.0", pubUuid, recUuid, "com.whatsapp", secretReplyText).encode(),
                sessionId, 2, false, 0);
        var replyRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, replyWire),
                t0 + 1000L);
        assertActionResult(replyRes, "REPLY", "com.whatsapp",
                "REPLIED_FROM_WATCH", "watch_reply", List.of(secretReplyText, pubUuid, recUuid, "com.whatsapp.reply.0"));
        if (!replyRes.wireLines().get(0).contains("\"hasReplyText\":true")
                || replyRes.wireLines().get(0).contains(secretReplyText)) {
            throw new AssertionError("REPLY wire event leaked reply text or omitted hasReplyText: "
                    + replyRes.wireLines().get(0));
        }

        // 3) ACTION (supplementary non-reply button)
        byte[] actionWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SupplementaryActionRequest(
                        "com.whatsapp.act.mark_read", pubUuid, recUuid, "com.whatsapp", null).encode(),
                sessionId, 3, false, 0);
        var actionRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, actionWire),
                t0 + 2000L);
        assertActionResult(actionRes, "ACTION", "com.whatsapp",
                "ACTION_FROM_WATCH", "watch_action", List.of(pubUuid, recUuid, "com.whatsapp.act.mark_read"));

        // 4) ACKNOWLEDGE
        byte[] ackWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.AcknowledgeActionRequest(pubUuid, recUuid, "com.example.mail").encode(),
                sessionId, 4, false, 0);
        var ackRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false, ackWire),
                t0 + 3000L);
        assertActionResult(ackRes, "ACKNOWLEDGE", "com.example.mail",
                "ACTION_FROM_WATCH", "watch_acknowledge", List.of(pubUuid, recUuid));

        // 5) SNOOZE
        byte[] snoozeWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SnoozeActionRequest(pubUuid, recUuid, "com.example.cal").encode(),
                sessionId, 5, false, 0);
        var snoozeRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_SNOOZE_ACTION, false, snoozeWire),
                t0 + 4000L);
        assertActionResult(snoozeRes, "SNOOZE", "com.example.cal",
                "SNOOZED_FROM_WATCH", "watch_snooze", List.of(pubUuid, recUuid));

        // 6) REMOVE_BULLETIN (Watch -> Phone type 10)
        byte[] removeWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.RemoveBulletinRequest(pubUuid, recUuid, "com.whatsapp").encode(),
                sessionId, 6, false, 0);
        var removeRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH, false, removeWire),
                t0 + 5000L);
        assertActionResult(removeRes, "REMOVE_BULLETIN", "com.whatsapp",
                "DISMISSED_FROM_WATCH", "watch_remove", List.of(pubUuid, recUuid));

        // 7) LIGHTS_OBSERVED (didPlay = true, then didPlay = false)
        byte[] lightsPlayedWire = BulletinDistributorCodec.packWithTrailer(
                encodeDidPlayLights(true, pubUuid, "com.whatsapp", replyTokenUuid),
                sessionId, 7, false, 0);
        var lightsPlayedRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_DID_PLAY_LIGHTS_AND_SIRENS, false, lightsPlayedWire),
                t0 + 6000L);
        assertActionResult(lightsPlayedRes, "LIGHTS_OBSERVED", "com.whatsapp",
                "LIGHTS_PLAYED", "lights_played", List.of(pubUuid, replyTokenUuid));
        if (!lightsPlayedRes.wireLines().get(0).contains("\"didPlay\":true")
                || lightsPlayedRes.wireLines().get(0).contains(replyTokenUuid)
                || projector.lastLightsObservedMs() != t0 + 6000L
                || !Boolean.TRUE.equals(projector.lastLightsPlayed())) {
            throw new AssertionError("LIGHTS_OBSERVED(true) state mismatch");
        }

        byte[] lightsSuppressedWire = BulletinDistributorCodec.packWithTrailer(
                encodeDidPlayLights(false, pubUuid, "com.whatsapp", replyTokenUuid),
                sessionId, 8, false, 0);
        var lightsSuppressedRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_DID_PLAY_LIGHTS_AND_SIRENS, false, lightsSuppressedWire),
                t0 + 7000L);
        assertActionResult(lightsSuppressedRes, "LIGHTS_OBSERVED", "com.whatsapp",
                "LIGHTS_SUPPRESSED", "lights_suppressed", List.of(pubUuid, replyTokenUuid));
        if (!lightsSuppressedRes.wireLines().get(0).contains("\"didPlay\":false")
                || projector.lastLightsObservedMs() != t0 + 7000L
                || !Boolean.FALSE.equals(projector.lastLightsPlayed())) {
            throw new AssertionError("LIGHTS_OBSERVED(false) state mismatch");
        }

        // 8) Non-package / UUID sectionId must be sanitized to "unknown" everywhere!
        String rawUuidSection = "99999999-8888-4777-8666-555555555555";
        byte[] unsafeSectionWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.DismissActionRequest(pubUuid, recUuid, rawUuidSection).encode(),
                sessionId, 9, false, 0);
        var unsafeSectionRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_DISMISS_ACTION, false, unsafeSectionWire),
                t0 + 7500L);
        assertActionResult(unsafeSectionRes, "DISMISS", "unknown",
                "DISMISSED_FROM_WATCH", "watch_dismiss", List.of(pubUuid, recUuid, rawUuidSection));

        if (projector.notificationDiagnosticsSnapshot().size() != 9) {
            throw new AssertionError("Expected 9 diagnostic entries, got "
                    + projector.notificationDiagnosticsSnapshot().size());
        }

        // Missing trailer must fail closed without adding diagnostics.
        byte[] missingTrailer = new BulletinDistributorCodec.DismissActionRequest(pubUuid, recUuid, "com.whatsapp").encode();
        var badRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE,
                        BulletinDistributorCodec.TYPE_DISMISS_ACTION, false, missingTrailer),
                t0 + 8000L);
        if (!badRes.wireLines().isEmpty() || !badRes.logSummary().contains("rejected")) {
            throw new AssertionError("Missing trailer action should have been rejected");
        }
        if (projector.notificationDiagnosticsSnapshot().size() != 9) {
            throw new AssertionError("Rejected action mutated diagnostics");
        }

        // Reset clears diagnostics and lights telemetry.
        projector.reset();
        if (!projector.notificationDiagnosticsSnapshot().isEmpty()
                || projector.lastLightsObservedMs() != 0L
                || projector.lastLightsPlayed() != null) {
            throw new AssertionError("reset() did not clear notification diagnostics state");
        }
    }

    private static void testInboundBulletinSettingsProjections() {
        DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
        UUID sessionId = UUID.fromString("cccccccc-1111-4111-8111-cccccccccccc");
        long t0 = 1_750_000_020_000L;

        // 1) SET_SECTION_INFO_RESPONSE
        byte[] respWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetSectionInfoResponse().encode(), sessionId, 1, true, 1);
        var respRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_SET_SECTION_INFO, true, respWire),
                t0);
        assertSettingsWire(respRes, "SET_SECTION_INFO_RESPONSE", "\"timestampMs\":" + t0);

        // 2) SET_SECTION_INFO (must not leak displayName)
        byte[] infoWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetSectionInfoRequest(
                        new BulletinDistributorCodec.SectionInfo("com.whatsapp", "Private App Name", false, null)).encode(),
                sessionId, 2, false, 0);
        var infoRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_SET_SECTION_INFO, false, infoWire),
                t0 + 100L);
        assertSettingsWire(infoRes, "SET_SECTION_INFO", "\"allowsNotifications\":false");
        if (infoRes.wireLines().get(0).contains("Private App Name")
                || infoRes.logSummary().contains("Private App Name")) {
            throw new AssertionError("SET_SECTION_INFO leaked displayName");
        }

        // 3) REMOVE_SECTION
        byte[] remWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.RemoveSectionRequest("com.legacy.app").encode(), sessionId, 3, false, 0);
        var remRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, remWire),
                t0 + 200L);
        assertSettingsWire(remRes, "REMOVE_SECTION", "\"sectionId\":\"com.legacy.app\"");

        // 4) SET_ALERT_LEVEL
        byte[] alertWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                        BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, "com.whatsapp", true).encode(),
                sessionId, 4, false, 0);
        var alertRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, false, alertWire),
                t0 + 300L);
        assertSettingsWire(alertRes, "SET_ALERT_LEVEL", "\"alertLevel\":1,\"mirror\":true");

        // 5) SET_GROUPING
        byte[] groupWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                        BulletinDistributorCodec.GROUPING_BY_APP, "com.whatsapp").encode(),
                sessionId, 5, false, 0);
        var groupRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, false, groupWire),
                t0 + 400L);
        assertSettingsWire(groupRes, "SET_GROUPING", "\"grouping\":1");

        // 6) SET_SOUND
        byte[] soundWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsSoundRequest(
                        BulletinDistributorCodec.SOUND_OFF, "com.whatsapp").encode(),
                sessionId, 6, false, 0);
        var soundRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, false, soundWire),
                t0 + 500L);
        assertSettingsWire(soundRes, "SET_SOUND", "\"sound\":0");

        // 7) SET_CRITICAL_ALERT
        byte[] criticalWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                        BulletinDistributorCodec.CRITICAL_ALERT_ON, "com.med.alert").encode(),
                sessionId, 7, false, 0);
        var criticalRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT, false, criticalWire),
                t0 + 600L);
        assertSettingsWire(criticalRes, "SET_CRITICAL_ALERT", "\"criticalAlert\":2");

        // 8) Non-package / UUID sectionId in settings MUST sanitize to "unknown" and never leak raw value.
        String unsafeSettingsSection = "77777777-6666-4555-8444-333333333333";
        byte[] unsafeSettingsWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                        BulletinDistributorCodec.GROUPING_OFF, unsafeSettingsSection).encode(),
                sessionId, 8, false, 0);
        var unsafeSettingsRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, false, unsafeSettingsWire),
                t0 + 650L);
        assertSettingsWire(unsafeSettingsRes, "SET_GROUPING", "\"sectionId\":\"unknown\"");
        if (unsafeSettingsRes.wireLines().get(0).contains(unsafeSettingsSection)
                || unsafeSettingsRes.logSummary().contains(unsafeSettingsSection)) {
            throw new AssertionError("Raw UUID sectionId leaked in DESKTOP_BULLETIN_SETTINGS_V1");
        }

        String contactSection = "Alice Private Contact";
        byte[] contactSettingsWire = BulletinDistributorCodec.packWithTrailer(
                new BulletinDistributorCodec.RemoveSectionRequest(contactSection).encode(),
                sessionId, 9, false, 0);
        var contactSettingsRes = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, contactSettingsWire),
                t0 + 675L);
        assertSettingsWire(contactSettingsRes, "REMOVE_SECTION", "\"sectionId\":\"unknown\"");
        if (contactSettingsRes.wireLines().get(0).contains(contactSection)
                || contactSettingsRes.logSummary().contains(contactSection)) {
            throw new AssertionError("Unsanitized non-package sectionId leaked in DESKTOP_BULLETIN_SETTINGS_V1");
        }

        // Missing trailer must fail closed.
        byte[] noTrailer = new BulletinDistributorCodec.RemoveSectionRequest("com.bad").encode();
        var bad = projector.project(
                encodeFrame(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE,
                        BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, noTrailer),
                t0 + 700L);
        if (!bad.wireLines().isEmpty() || !bad.logSummary().contains("rejected")) {
            throw new AssertionError("Settings event without trailer was not rejected");
        }
    }

    private static void assertActionResult(
            DesktopApplicationEventProjector.Result res,
            String expectedKind,
            String expectedSection,
            String expectedDiagKind,
            String expectedDetailCode,
            List<String> forbiddenEverywhere) {
        if (res.wireLines().size() != 2) {
            throw new AssertionError("Expected 2 wire lines for " + expectedKind + ", got " + res.wireLines());
        }
        String actionWire = res.wireLines().get(0);
        String diagWire = res.wireLines().get(1);
        if (!actionWire.startsWith(DesktopApplicationEventProjector.BULLETIN_ACTION_PREFIX + "{")
                || !actionWire.contains("\"kind\":\"" + expectedKind + "\"")
                || !actionWire.contains("\"sectionId\":\"" + expectedSection + "\"")) {
            throw new AssertionError("Unexpected action wire JSON: " + actionWire);
        }
        for (String forbiddenKey : new String[]{"\"publisherId\"", "\"recordId\"", "\"actionId\""}) {
            if (actionWire.contains(forbiddenKey)) {
                throw new AssertionError("Forbidden identifier key " + forbiddenKey + " in action wire JSON: " + actionWire);
            }
        }
        if (!diagWire.startsWith(DesktopApplicationEventProjector.NOTIFICATION_DIAGNOSTICS_PREFIX + "{")
                || !diagWire.contains("\"kind\":\"" + expectedDiagKind + "\"")
                || !diagWire.contains("\"detailCode\":\"" + expectedDetailCode + "\"")) {
            throw new AssertionError("Unexpected diagnostics wire JSON: " + diagWire);
        }
        for (String forbidden : forbiddenEverywhere) {
            if (actionWire.contains(forbidden)) {
                throw new AssertionError("Forbidden value leaked into action wire line: " + forbidden);
            }
            if (res.logSummary().contains(forbidden)) {
                throw new AssertionError("Forbidden value leaked into logSummary: " + forbidden);
            }
            if (diagWire.contains(forbidden)) {
                throw new AssertionError("Forbidden value leaked into diagnostics wire line: " + forbidden);
            }
        }
    }

    private static void assertSettingsWire(
            DesktopApplicationEventProjector.Result res,
            String expectedKind,
            String expectedFragment) {
        if (res.wireLines().size() != 1) {
            throw new AssertionError("Expected 1 wire line for " + expectedKind + ", got " + res.wireLines());
        }
        String wire = res.wireLines().get(0);
        if (!wire.startsWith(DesktopApplicationEventProjector.BULLETIN_SETTINGS_PREFIX + "{")
                || !wire.contains("\"kind\":\"" + expectedKind + "\"")
                || !wire.contains(expectedFragment)) {
            throw new AssertionError("Unexpected settings wire JSON: " + wire);
        }
        if (!res.logSummary().contains("DESKTOP BULLETIN SETTINGS RX: kind=" + expectedKind)
                || !res.logSummary().contains("content/identifiers logged=false.")) {
            throw new AssertionError("Unexpected settings log summary: " + res.logSummary());
        }
    }

    private static byte[] encodeDidPlayLights(boolean didPlay, String pubMatchId, String sectionId, String replyToken) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, 1 << 3);
        writeVarint(out, didPlay ? 1L : 0L);
        writeStringField(out, 2, pubMatchId);
        writeStringField(out, 3, sectionId);
        writeStringField(out, 5, replyToken);
        return out.toByteArray();
    }

    private static void writeStringField(ByteArrayOutputStream out, int field, String value) {
        if (value == null) return;
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        writeVarint(out, (field << 3) | 2);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void testUnrelatedAndMalformedPayloads() {
        DesktopApplicationEventProjector projector = new DesktopApplicationEventProjector();
        String other = encodeFrame(IdsApplicationRoute.HEALTH_SYNC_SERVICE, 1, false, new byte[]{1, 2, 3});
        DesktopApplicationEventProjector.Result otherResult = projector.project(other, 1_750_000_000_000L);
        if (!otherResult.wireLines().isEmpty() || !otherResult.logSummary().contains("payload logged=false")) {
            throw new AssertionError("Unexpected handling of non-projected topic");
        }
        DesktopApplicationEventProjector.Result bad = projector.project("not-valid-base64!!!", 1_750_000_000_000L);
        if (!bad.wireLines().isEmpty() || !bad.logSummary().contains("rejected")) {
            throw new AssertionError("Malformed frame was not safely rejected");
        }
    }

    private static String encodeFrame(String topic, int type, boolean response, byte[] payload) {
        try (BridgeApplicationEventCodec.Event event =
                     new BridgeApplicationEventCodec.Event(topic, type, response, payload)) {
            return BridgeBase64.encodeToString(BridgeApplicationEventCodec.encode(event), BridgeBase64.NO_WRAP);
        }
    }

    private static byte[] encodeAbout(
            Long storage, Long apps, Long songs, Long photos,
            Long battery, Boolean charging, Long purgeable, Long deletable) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarintField(out, 1, storage);
        writeVarintField(out, 2, apps);
        writeVarintField(out, 3, songs);
        writeVarintField(out, 4, photos);
        writeVarintField(out, 5, battery);
        if (charging != null) writeVarintField(out, 6, charging ? 1L : 0L);
        writeVarintField(out, 7, purgeable);
        writeVarintField(out, 8, deletable);
        return out.toByteArray();
    }

    private static void writeVarintField(ByteArrayOutputStream out, int field, Long value) {
        if (value == null) return;
        writeVarint(out, field << 3);
        writeVarint(out, value);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }
}
