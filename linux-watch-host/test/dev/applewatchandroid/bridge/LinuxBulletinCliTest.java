package dev.applewatchandroid.bridge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;

/** Standalone regression tests for LinuxBulletinCli argument parsing and payload construction. */
public final class LinuxBulletinCliTest {
    private static final byte[] MINIMAL_PNG = {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 'I', 'H', 'D', 'R'
    };

    public static void main(String[] args) throws Exception {
        testSendLegacyAndSubcommand();
        testRemoveLegacyAndSubcommand();
        testStatusAndHelp();
        testSectionInfoWithAndWithoutIcons();
        testSettingsAllTypesAndRejections();
        System.out.println("Linux bulletin CLI: PASS");
    }

    private static void testSendLegacyAndSubcommand() throws Exception {
        var legacy = LinuxBulletinCli.parseAndPrepare(new String[]{
                "--title", "Build Done",
                "--subtitle", "CI",
                "--body", "All checks passed",
                "--section", "com.example.ci",
                "--section-name", "Build Bot",
                "--silent",
                "--print",
                "--socket", "/tmp/test.sock"
        });
        assertEquals("sendBulletin", legacy.method());
        assertTrue(legacy.printOnly());
        assertEquals(Path.of("/tmp/test.sock"), legacy.socketOverride());
        assertTrue(legacy.requestJson().startsWith("{\"method\":\"sendBulletin\",\"payload\":\""));
        var decodedLegacy = BulletinDistributorCodec.BulletinRequest.decode(
                BridgeBase64.decode(legacy.payloadBase64(), BridgeBase64.NO_WRAP));
        assertNotNull(decodedLegacy.bulletin);
        assertEquals("Build Done", decodedLegacy.bulletin.title);
        assertEquals("CI", decodedLegacy.bulletin.subtitle);
        assertEquals("All checks passed", decodedLegacy.bulletin.messageTitle);
        assertEquals("com.example.ci", decodedLegacy.bulletin.sectionId);
        assertEquals("Build Bot", decodedLegacy.bulletin.sectionDisplayName);
        assertTrue(!decodedLegacy.bulletin.includesSound && !decodedLegacy.shouldPlayLightsAndSirens);

        var sub = LinuxBulletinCli.parseAndPrepare(new String[]{
                "send", "--title", "Ping", "--body", "Hello"
        });
        assertEquals("sendBulletin", sub.method());
        var decodedSub = BulletinDistributorCodec.BulletinRequest.decode(
                BridgeBase64.decode(sub.payloadBase64(), BridgeBase64.NO_WRAP));
        assertTrue(decodedSub.bulletin.includesSound && decodedSub.shouldPlayLightsAndSirens);

        mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{"send"}));
        mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{"send", "--unknown"}));
    }

    private static void testRemoveLegacyAndSubcommand() throws Exception {
        var legacy = LinuxBulletinCli.parseAndPrepare(new String[]{
                "--remove", "bul-123", "--section", "com.example.chat"
        });
        assertEquals("removeBulletin", legacy.method());
        var rm = BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(
                BridgeBase64.decode(legacy.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals("bul-123", rm.publisherBulletinId);
        assertEquals("bul-123", rm.recordId);
        assertEquals("com.example.chat", rm.sectionId);

        var subFlag = LinuxBulletinCli.parseAndPrepare(new String[]{
                "remove", "--id", "bul-456", "--section", "com.example.mail", "--print"
        });
        assertEquals("removeBulletin", subFlag.method());
        assertTrue(subFlag.printOnly());
        var rm2 = BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(
                BridgeBase64.decode(subFlag.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals("bul-456", rm2.publisherBulletinId);
        assertEquals("com.example.mail", rm2.sectionId);

        var subPositional = LinuxBulletinCli.parseAndPrepare(new String[]{"remove", "bul-789"});
        var rm3 = BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(
                BridgeBase64.decode(subPositional.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals("bul-789", rm3.publisherBulletinId);
        assertEquals("com.apple.MobileSMS", rm3.sectionId);

        mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{"remove"}));
    }

    private static void testStatusAndHelp() throws Exception {
        var legacyStatus = LinuxBulletinCli.parseAndPrepare(new String[]{"--status"});
        assertEquals("bulletinStatus", legacyStatus.method());
        assertEquals("{\"method\":\"bulletinStatus\"}", legacyStatus.requestJson());

        var subStatus = LinuxBulletinCli.parseAndPrepare(new String[]{"status", "--socket", "/tmp/s.sock"});
        assertEquals("bulletinStatus", subStatus.method());
        assertEquals(Path.of("/tmp/s.sock"), subStatus.socketOverride());

        assertTrue(LinuxBulletinCli.parseAndPrepare(new String[]{"--help"}).help());
        assertTrue(LinuxBulletinCli.parseAndPrepare(new String[]{"help"}).help());
        mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{}));
    }

    private static void testSectionInfoWithAndWithoutIcons() throws Exception {
        Path tmp = Files.createTempDirectory("watch-bulletin-cli-test-");
        try {
            // Without icon, disabled, icons-stripped, grouping=by-app
            var plain = LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info",
                    "--section", "com.example.app",
                    "--display-name", "Example App",
                    "--allows", "false",
                    "--icons-stripped",
                    "--grouping", "by-app",
                    "--print"
            });
            assertEquals("sendSectionInfo", plain.method());
            assertEquals(Integer.valueOf(BulletinDistributorCodec.TYPE_SET_SECTION_INFO), plain.protobufType());
            assertTrue(plain.requestJson().startsWith("{\"method\":\"sendSectionInfo\",\"payloadBase64\":\""));
            var decodedPlain = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(
                    BridgeBase64.decode(plain.payloadBase64(), BridgeBase64.NO_WRAP));
            assertEquals("com.example.app", decodedPlain.sectionInfo().sectionId());
            assertEquals("Example App", decodedPlain.sectionInfo().displayName());
            assertTrue(!decodedPlain.sectionInfo().allowsNotifications());
            assertTrue(decodedPlain.sectionInfo().iconsStripped());
            assertEquals(Integer.valueOf(BulletinDistributorCodec.GROUPING_BY_APP),
                    decodedPlain.sectionInfo().groupingSetting());

            // With valid PNG + Ultra 49mm profile (formats 30 & 28, precomposed=false)
            Path validPng = tmp.resolve("icon.png");
            Files.write(validPng, MINIMAL_PNG);
            var ultra = LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info",
                    "--section", "com.whatsapp",
                    "--display-name", "WhatsApp",
                    "--allows", "true",
                    "--icon-png", validPng.toString(),
                    "--product-type", "Watch7,5"
            });
            var decodedUltra = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(
                    BridgeBase64.decode(ultra.payloadBase64(), BridgeBase64.NO_WRAP));
            assertNotNull(decodedUltra.sectionInfo().icon());
            var variants = decodedUltra.sectionInfo().icon().variants();
            assertEquals(Integer.valueOf(2), Integer.valueOf(variants.size()));
            assertEquals(Integer.valueOf(30), Integer.valueOf(variants.get(0).format()));
            assertEquals(Integer.valueOf(28), Integer.valueOf(variants.get(1).format()));
            assertTrue(!variants.get(0).precomposed() && !variants.get(1).precomposed());
            assertTrue(Arrays.equals(MINIMAL_PNG, variants.get(0).imageData()));

            // With 45/46mm profile (formats 23 & 21)
            var large = LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info",
                    "--section", "com.whatsapp",
                    "--display-name", "WhatsApp",
                    "--icon-png", validPng.toString(),
                    "--product-type", "Watch7,9"
            });
            var decodedLarge = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(
                    BridgeBase64.decode(large.payloadBase64(), BridgeBase64.NO_WRAP));
            var largeVariants = decodedLarge.sectionInfo().icon().variants();
            assertEquals(Integer.valueOf(23), Integer.valueOf(largeVariants.get(0).format()));
            assertEquals(Integer.valueOf(21), Integer.valueOf(largeVariants.get(1).format()));

            // Reject invalid PNG magic, oversized PNG, missing required flags, conflicting --icons-stripped
            Path badPng = tmp.resolve("bad.png");
            Files.writeString(badPng, "NOT A PNG FILE AT ALL");
            Path hugePng = tmp.resolve("huge.png");
            byte[] huge = new byte[BulletinDistributorCodec.SectionIconVariant.MAX_IMAGE_BYTES + 1];
            System.arraycopy(MINIMAL_PNG, 0, huge, 0, MINIMAL_PNG.length);
            Files.write(hugePng, huge);

            mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info", "--section", "com.a"
            }));
            mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info", "--section", "com.a", "--display-name", "A",
                    "--icon-png", validPng.toString(), "--icons-stripped"
            }));
            mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info", "--section", "com.a", "--display-name", "A",
                    "--icon-png", badPng.toString()
            }));
            mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info", "--section", "com.a", "--display-name", "A",
                    "--icon-png", hugePng.toString()
            }));
            mustThrow(() -> LinuxBulletinCli.parseAndPrepare(new String[]{
                    "section-info", "--section", "com.a", "--display-name", "A",
                    "--icon-png", tmp.resolve("missing.png").toString()
            }));
        } finally {
            try (var paths = Files.walk(tmp)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }

    private static void testSettingsAllTypesAndRejections() throws Exception {
        // Type 19: --remove-section
        var remove = LinuxBulletinCli.parseAndPrepare(new String[]{
                "settings", "--section", "com.legacy.app", "--remove-section", "--print"
        });
        assertEquals("sendBulletinSettings", remove.method());
        assertEquals(Integer.valueOf(19), remove.protobufType());
        assertTrue(remove.requestJson().startsWith("{\"method\":\"sendBulletinSettings\",\"type\":19,\"payloadBase64\":\""));
        assertTrue(remove.printOutput().startsWith("19:"));
        var decodedRemove = BulletinDistributorCodec.RemoveSectionRequest.decodeExact(
                BridgeBase64.decode(remove.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals("com.legacy.app", decodedRemove.sectionId());

        // Type 20: --alert-level + --mirror
        var alert = LinuxBulletinCli.parseAndPrepare(new String[]{
                "settings", "--section", "com.whatsapp", "--alert-level", "nc", "--mirror", "true"
        });
        assertEquals(Integer.valueOf(20), alert.protobufType());
        var decodedAlert = BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(
                BridgeBase64.decode(alert.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals(Integer.valueOf(BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER),
                Integer.valueOf(decodedAlert.level()));
        assertEquals("com.whatsapp", decodedAlert.sectionId());
        assertTrue(decodedAlert.mirror());

        // Type 21: --grouping
        var grouping = LinuxBulletinCli.parseAndPrepare(new String[]{
                "settings", "--section", "com.whatsapp", "--grouping", "by-app"
        });
        assertEquals(Integer.valueOf(21), grouping.protobufType());
        var decodedGrouping = BulletinDistributorCodec.SetNotificationsGroupingRequest.decodeExact(
                BridgeBase64.decode(grouping.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals(Integer.valueOf(BulletinDistributorCodec.GROUPING_BY_APP),
                Integer.valueOf(decodedGrouping.grouping()));
        assertEquals("com.whatsapp", decodedGrouping.sectionId());

        // Type 22: --sound
        var sound = LinuxBulletinCli.parseAndPrepare(new String[]{
                "settings", "--section", "com.whatsapp", "--sound", "off"
        });
        assertEquals(Integer.valueOf(22), sound.protobufType());
        var decodedSound = BulletinDistributorCodec.SetNotificationsSoundRequest.decodeExact(
                BridgeBase64.decode(sound.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals(Integer.valueOf(BulletinDistributorCodec.SOUND_OFF),
                Integer.valueOf(decodedSound.sound()));
        assertEquals("com.whatsapp", decodedSound.sectionId());

        // Type 23: --critical-alert
        var critical = LinuxBulletinCli.parseAndPrepare(new String[]{
                "settings", "--section", "com.med.alert", "--critical-alert", "on"
        });
        assertEquals(Integer.valueOf(23), critical.protobufType());
        var decodedCritical = BulletinDistributorCodec.SetNotificationsCriticalAlertRequest.decodeExact(
                BridgeBase64.decode(critical.payloadBase64(), BridgeBase64.NO_WRAP));
        assertEquals(Integer.valueOf(BulletinDistributorCodec.CRITICAL_ALERT_ON),
                Integer.valueOf(decodedCritical.criticalAlertSetting()));
        assertEquals("com.med.alert", decodedCritical.sectionId());

        // Reject invalid combinations
        for (String[] invalid : new String[][]{
                {"settings", "--section", "com.whatsapp"},
                {"settings", "--alert-level", "all"},
                {"settings", "--section", "com.whatsapp", "--alert-level", "all", "--sound", "on"},
                {"settings", "--section", "com.whatsapp", "--sound", "on", "--mirror", "true"},
                {"settings", "--section", "com.whatsapp", "--alert-level", "99"},
                {"settings", "--section", "com.whatsapp", "--grouping", "weird"},
                {"settings", "--section", "com.whatsapp", "--sound", "loud"},
                {"settings", "--section", "com.whatsapp", "--critical-alert", "9"},
        }) {
            mustThrow(() -> LinuxBulletinCli.parseAndPrepare(invalid));
        }
    }

    private interface Action { void run() throws Exception; }

    private static void mustThrow(Action action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        } catch (Exception other) {
            throw new AssertionError("Unexpected exception type: " + other, other);
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }

    private static void assertTrue(boolean condition) {
        if (!condition) throw new AssertionError("Assertion failed");
    }

    private static void assertNotNull(Object value) {
        if (value == null) throw new AssertionError("Expected non-null");
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("Expected " + expected + " but got " + actual);
        }
    }
}
