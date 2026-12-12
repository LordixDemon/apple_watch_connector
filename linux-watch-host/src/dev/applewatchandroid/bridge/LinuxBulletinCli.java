package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Local bulletin CLI: encodes one BulletinDistributorCodec request (bulletin,
 * removal, section-info, or per-section settings) and hands it to the running
 * companion/daemon over its same-user control socket.
 * Contributed by Nocehi.
 */
public final class LinuxBulletinCli {
    private static final String DEFAULT_SECTION_ID = "com.apple.MobileSMS";
    private static final int MAX_COMBINED_ICON_BYTES = 120_000;
    private static final byte[] PNG_MAGIC = {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A
    };

    record PreparedCommand(
            String method,
            Integer protobufType,
            String payloadBase64,
            String requestJson,
            String printOutput,
            Path socketOverride,
            boolean printOnly,
            boolean help) { }

    private LinuxBulletinCli() {}

    public static void main(String[] args) throws IOException {
        PreparedCommand prepared;
        try {
            prepared = parseAndPrepare(args);
        } catch (IllegalArgumentException invalid) {
            System.err.println(invalid.getMessage());
            usage();
            System.exit(2);
            return;
        }
        if (prepared.help()) {
            usage();
            return;
        }
        if (prepared.printOnly()) {
            System.out.println(prepared.printOutput());
            return;
        }
        Path path = prepared.socketOverride() != null ? prepared.socketOverride() : defaultSocket();
        System.out.println(exchange(path, prepared.requestJson()));
    }

    static PreparedCommand parseAndPrepare(String[] args) throws IOException {
        if (args == null || args.length == 0) {
            throw new IllegalArgumentException("Expected a subcommand or flags");
        }
        String first = args[0];
        if ("-h".equals(first) || "--help".equals(first) || "help".equals(first)) {
            return new PreparedCommand(null, null, null, null, null, null, false, true);
        }
        return switch (first) {
            case "send" -> parseSend(args, 1);
            case "remove" -> parseRemove(args, 1);
            case "status" -> parseStatus(args, 1);
            case "section-info" -> parseSectionInfo(args, 1);
            case "settings" -> parseSettings(args, 1);
            default -> parseLegacy(args);
        };
    }

    private static PreparedCommand parseLegacy(String[] args) {
        String title = null, subtitle = null, body = null, section = null, sectionName = null;
        String socket = null, removeId = null;
        boolean sound = true, printOnly = false, status = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--title" -> title = value(args, ++i, arg);
                case "--subtitle" -> subtitle = value(args, ++i, arg);
                case "--body" -> body = value(args, ++i, arg);
                case "--section", "--section-id" -> section = value(args, ++i, arg);
                case "--section-name" -> sectionName = value(args, ++i, arg);
                case "--socket" -> socket = value(args, ++i, arg);
                case "--remove" -> removeId = value(args, ++i, arg);
                case "--silent" -> sound = false;
                case "--print" -> printOnly = true;
                case "--status" -> status = true;
                case "-h", "--help" -> {
                    return new PreparedCommand(null, null, null, null, null, null, false, true);
                }
                default -> throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }
        Path socketPath = socket != null ? Path.of(socket) : null;
        if (status) {
            return buildStatusCommand(socketPath, printOnly);
        }
        if (removeId != null) {
            return buildRemoveCommand(removeId, section, socketPath, printOnly);
        }
        return buildSendCommand(title, subtitle, body, section, sectionName, sound, socketPath, printOnly);
    }

    private static PreparedCommand parseSend(String[] args, int start) {
        String title = null, subtitle = null, body = null, section = null, sectionName = null, socket = null;
        boolean sound = true, printOnly = false;
        for (int i = start; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--title" -> title = value(args, ++i, arg);
                case "--subtitle" -> subtitle = value(args, ++i, arg);
                case "--body" -> body = value(args, ++i, arg);
                case "--section", "--section-id" -> section = value(args, ++i, arg);
                case "--section-name" -> sectionName = value(args, ++i, arg);
                case "--socket" -> socket = value(args, ++i, arg);
                case "--silent" -> sound = false;
                case "--print" -> printOnly = true;
                case "-h", "--help" -> {
                    return new PreparedCommand(null, null, null, null, null, null, false, true);
                }
                default -> throw new IllegalArgumentException("Unknown send argument: " + arg);
            }
        }
        return buildSendCommand(title, subtitle, body, section, sectionName, sound,
                socket != null ? Path.of(socket) : null, printOnly);
    }

    private static PreparedCommand parseRemove(String[] args, int start) {
        String removeId = null, section = null, socket = null;
        boolean printOnly = false;
        for (int i = start; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--id", "--remove" -> removeId = value(args, ++i, arg);
                case "--section", "--section-id" -> section = value(args, ++i, arg);
                case "--socket" -> socket = value(args, ++i, arg);
                case "--print" -> printOnly = true;
                case "-h", "--help" -> {
                    return new PreparedCommand(null, null, null, null, null, null, false, true);
                }
                default -> {
                    if (!arg.startsWith("-") && removeId == null) {
                        removeId = arg;
                    } else {
                        throw new IllegalArgumentException("Unknown remove argument: " + arg);
                    }
                }
            }
        }
        if (removeId == null || removeId.isBlank()) {
            throw new IllegalArgumentException("remove requires --id BULLETIN_ID");
        }
        return buildRemoveCommand(removeId, section, socket != null ? Path.of(socket) : null, printOnly);
    }

    private static PreparedCommand parseStatus(String[] args, int start) {
        String socket = null;
        boolean printOnly = false;
        for (int i = start; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--socket" -> socket = value(args, ++i, arg);
                case "--print" -> printOnly = true;
                case "-h", "--help" -> {
                    return new PreparedCommand(null, null, null, null, null, null, false, true);
                }
                default -> throw new IllegalArgumentException("Unknown status argument: " + arg);
            }
        }
        return buildStatusCommand(socket != null ? Path.of(socket) : null, printOnly);
    }

    private static PreparedCommand parseSectionInfo(String[] args, int start) throws IOException {
        String sectionId = null, displayName = null, iconPng = null, productType = null, socket = null;
        boolean allowsNotifications = true;
        boolean iconsStripped = false;
        Integer grouping = null;
        boolean printOnly = false;
        for (int i = start; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--section", "--section-id" -> sectionId = value(args, ++i, arg);
                case "--display-name", "--section-name" -> displayName = value(args, ++i, arg);
                case "--allows", "--allows-notifications" ->
                        allowsNotifications = parseBooleanFlag(value(args, ++i, arg), arg);
                case "--icon-png" -> iconPng = value(args, ++i, arg);
                case "--product-type" -> productType = value(args, ++i, arg);
                case "--icons-stripped" -> iconsStripped = true;
                case "--grouping" -> grouping = parseGrouping(value(args, ++i, arg));
                case "--socket" -> socket = value(args, ++i, arg);
                case "--print" -> printOnly = true;
                case "-h", "--help" -> {
                    return new PreparedCommand(null, null, null, null, null, null, false, true);
                }
                default -> throw new IllegalArgumentException("Unknown section-info argument: " + arg);
            }
        }
        if (sectionId == null || sectionId.isBlank() || displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("section-info requires --section and --display-name");
        }
        if (iconsStripped && iconPng != null) {
            throw new IllegalArgumentException("section-info cannot combine --icons-stripped with --icon-png");
        }
        BulletinDistributorCodec.SectionIcon icon = null;
        if (iconPng != null) {
            icon = loadSectionIcon(Path.of(iconPng), productType);
        }
        BulletinDistributorCodec.SectionInfo info = new BulletinDistributorCodec.SectionInfo(
                sectionId, displayName, allowsNotifications, icon, iconsStripped,
                allowsNotifications, grouping, null, null, null, null);
        byte[] payload = new BulletinDistributorCodec.SetSectionInfoRequest(info).encode();
        String encoded;
        try {
            BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(payload);
            encoded = base64(payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
        String request = "{\"method\":\"sendSectionInfo\",\"payloadBase64\":\"" + encoded + "\"}";
        return new PreparedCommand(
                "sendSectionInfo",
                BulletinDistributorCodec.TYPE_SET_SECTION_INFO,
                encoded,
                request,
                encoded,
                socket != null ? Path.of(socket) : null,
                printOnly,
                false);
    }

    private static PreparedCommand parseSettings(String[] args, int start) {
        String sectionId = null, socket = null;
        boolean removeSection = false;
        Integer alertLevel = null;
        Boolean mirror = null;
        Integer grouping = null;
        Integer sound = null;
        Integer criticalAlert = null;
        boolean printOnly = false;
        for (int i = start; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--section", "--section-id" -> sectionId = value(args, ++i, arg);
                case "--remove-section" -> removeSection = true;
                case "--alert-level" -> alertLevel = parseAlertLevel(value(args, ++i, arg));
                case "--mirror" -> mirror = parseBooleanFlag(value(args, ++i, arg), arg);
                case "--grouping" -> grouping = parseGrouping(value(args, ++i, arg));
                case "--sound" -> sound = parseSound(value(args, ++i, arg));
                case "--critical-alert" -> criticalAlert = parseCriticalAlert(value(args, ++i, arg));
                case "--socket" -> socket = value(args, ++i, arg);
                case "--print" -> printOnly = true;
                case "-h", "--help" -> {
                    return new PreparedCommand(null, null, null, null, null, null, false, true);
                }
                default -> throw new IllegalArgumentException("Unknown settings argument: " + arg);
            }
        }
        if (sectionId == null || sectionId.isBlank()) {
            throw new IllegalArgumentException("settings requires --section");
        }
        int selectedActions = (removeSection ? 1 : 0)
                + (alertLevel != null ? 1 : 0)
                + (grouping != null ? 1 : 0)
                + (sound != null ? 1 : 0)
                + (criticalAlert != null ? 1 : 0);
        if (selectedActions != 1) {
            throw new IllegalArgumentException(
                    "settings requires exactly one of --alert-level, --grouping, --sound, --critical-alert, or --remove-section");
        }
        if (mirror != null && alertLevel == null) {
            throw new IllegalArgumentException("--mirror is only valid with --alert-level");
        }
        int protoType;
        byte[] payload;
        if (removeSection) {
            protoType = BulletinDistributorCodec.TYPE_REMOVE_SECTION;
            payload = new BulletinDistributorCodec.RemoveSectionRequest(sectionId).encode();
        } else if (alertLevel != null) {
            protoType = BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL;
            payload = new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                    alertLevel, sectionId, Boolean.TRUE.equals(mirror)).encode();
        } else if (grouping != null) {
            protoType = BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING;
            payload = new BulletinDistributorCodec.SetNotificationsGroupingRequest(grouping, sectionId).encode();
        } else if (sound != null) {
            protoType = BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND;
            payload = new BulletinDistributorCodec.SetNotificationsSoundRequest(sound, sectionId).encode();
        } else {
            protoType = BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT;
            payload = new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(
                    criticalAlert, sectionId).encode();
        }
        String encoded;
        try {
            BulletinDistributorCodec.validateOutboundSettingsPayload(protoType, payload);
            encoded = base64(payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
        String request = "{\"method\":\"sendBulletinSettings\",\"type\":" + protoType
                + ",\"payloadBase64\":\"" + encoded + "\"}";
        return new PreparedCommand(
                "sendBulletinSettings",
                protoType,
                encoded,
                request,
                protoType + ":" + encoded,
                socket != null ? Path.of(socket) : null,
                printOnly,
                false);
    }

    private static PreparedCommand buildSendCommand(
            String title, String subtitle, String body, String section, String sectionName,
            boolean sound, Path socketPath, boolean printOnly) {
        if (title == null && body == null) {
            throw new IllegalArgumentException("send requires --title or --body");
        }
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        BulletinDistributorCodec.Bulletin bulletin = new BulletinDistributorCodec.Bulletin(
                id, section, sectionName, title, subtitle, body,
                id, id, UUID.randomUUID().toString(), sound, 2, now)
                .withTurnsOnDisplay(sound);
        byte[] payload = new BulletinDistributorCodec.BulletinRequest(
                bulletin, sound, now, BulletinDistributorCodec.UPDATE_TYPE_ADD).encode();
        String encoded;
        try {
            encoded = base64(payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
        String request = "{\"method\":\"sendBulletin\",\"payload\":\"" + encoded + "\"}";
        return new PreparedCommand(
                "sendBulletin",
                BulletinDistributorCodec.TYPE_ADD_BULLETIN,
                encoded,
                request,
                encoded,
                socketPath,
                printOnly,
                false);
    }

    private static PreparedCommand buildRemoveCommand(
            String removeId, String section, Path socketPath, boolean printOnly) {
        byte[] payload = new BulletinDistributorCodec.RemoveBulletinRequest(
                removeId, removeId, section != null ? section : DEFAULT_SECTION_ID).encode();
        String encoded;
        try {
            BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(payload);
            encoded = base64(payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
        String request = "{\"method\":\"removeBulletin\",\"payload\":\"" + encoded + "\"}";
        return new PreparedCommand(
                "removeBulletin",
                BulletinDistributorCodec.TYPE_REMOVE_BULLETIN,
                encoded,
                request,
                encoded,
                socketPath,
                printOnly,
                false);
    }

    private static PreparedCommand buildStatusCommand(Path socketPath, boolean printOnly) {
        String request = "{\"method\":\"bulletinStatus\"}";
        return new PreparedCommand("bulletinStatus", null, null, request, request, socketPath, printOnly, false);
    }

    private static BulletinDistributorCodec.SectionIcon loadSectionIcon(Path iconPath, String productType)
            throws IOException {
        if (!Files.isRegularFile(iconPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Icon path must be a regular PNG file");
        }
        long size = Files.size(iconPath);
        if (size < PNG_MAGIC.length || size > BulletinDistributorCodec.SectionIconVariant.MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("Icon PNG size exceeds limit");
        }
        byte[] pngBytes = Files.readAllBytes(iconPath);
        try {
            if (!isPng(pngBytes)) {
                throw new IllegalArgumentException("Icon file is not a valid PNG");
            }
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(productType);
            List<WatchSectionIconProfile.VariantSpec> specs = profile.variants();
            List<BulletinDistributorCodec.SectionIconVariant> variants = new ArrayList<>(specs.size());
            int totalBytes = 0;
            for (WatchSectionIconProfile.VariantSpec spec : specs) {
                if (!variants.isEmpty() && totalBytes + pngBytes.length > MAX_COMBINED_ICON_BYTES) {
                    break;
                }
                variants.add(new BulletinDistributorCodec.SectionIconVariant(
                        spec.format(), pngBytes, profile.precomposed()));
                totalBytes += pngBytes.length;
            }
            return new BulletinDistributorCodec.SectionIcon(variants);
        } finally {
            Arrays.fill(pngBytes, (byte) 0);
        }
    }

    private static boolean isPng(byte[] bytes) {
        if (bytes == null || bytes.length < PNG_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (bytes[i] != PNG_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean parseBooleanFlag(String raw, String flag) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "on", "yes" -> true;
            case "false", "0", "off", "no" -> false;
            default -> throw new IllegalArgumentException("Invalid boolean for " + flag);
        };
    }

    private static int parseAlertLevel(String raw) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "0", "off" -> BulletinDistributorCodec.ALERT_LEVEL_OFF;
            case "1", "nc", "quiet", "notification-center" ->
                    BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER;
            case "2", "all" -> BulletinDistributorCodec.ALERT_LEVEL_ALL;
            case "3", "non-critical" -> BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL;
            default -> throw new IllegalArgumentException("Invalid --alert-level: " + raw);
        };
    }

    private static int parseGrouping(String raw) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "0", "auto", "default" -> BulletinDistributorCodec.GROUPING_DEFAULT;
            case "1", "by-app" -> BulletinDistributorCodec.GROUPING_BY_APP;
            case "2", "off" -> BulletinDistributorCodec.GROUPING_OFF;
            default -> throw new IllegalArgumentException("Invalid --grouping: " + raw);
        };
    }

    private static int parseSound(String raw) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "0", "off", "false" -> BulletinDistributorCodec.SOUND_OFF;
            case "1", "on", "true" -> BulletinDistributorCodec.SOUND_ON;
            default -> throw new IllegalArgumentException("Invalid --sound: " + raw);
        };
    }

    private static int parseCriticalAlert(String raw) {
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "0", "not-supported", "unsupported" -> BulletinDistributorCodec.CRITICAL_ALERT_NOT_SUPPORTED;
            case "1", "off" -> BulletinDistributorCodec.CRITICAL_ALERT_OFF;
            case "2", "on" -> BulletinDistributorCodec.CRITICAL_ALERT_ON;
            default -> throw new IllegalArgumentException("Invalid --critical-alert: " + raw);
        };
    }

    private static String exchange(Path path, String request) throws IOException {
        try (SocketChannel channel = SocketChannel.open(UnixDomainSocketAddress.of(path))) {
            ByteBuffer out = ByteBuffer.wrap((request + "\n").getBytes(StandardCharsets.UTF_8));
            while (out.hasRemaining()) channel.write(out);
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            ByteBuffer in = ByteBuffer.allocate(4096);
            while (channel.read(in) > 0) {
                response.write(in.array(), 0, in.position());
                in.clear();
                if (response.size() > 64 * 1024) break;
            }
            return response.toString(StandardCharsets.UTF_8).strip();
        }
    }

    private static Path defaultSocket() {
        String override = System.getenv("WATCH_COMPANION_CONTROL_SOCKET");
        if (override != null) return Path.of(override);
        String runtime = System.getenv("XDG_RUNTIME_DIR");
        if (runtime == null) throw new IllegalStateException("XDG_RUNTIME_DIR is not set");
        return Path.of(runtime, "watch-companion", "control.sock");
    }

    private static String base64(byte[] bytes) {
        return BridgeBase64.encodeToString(bytes, BridgeBase64.NO_WRAP);
    }

    private static String value(String[] args, int index, String flag) {
        if (index >= args.length) throw new IllegalArgumentException(flag + " needs a value");
        return args[index];
    }

    private static void usage() {
        System.err.println("""
                LinuxBulletinCli [send] --title T [--subtitle S] [--body B] [--section ID] [--section-name NAME] [--silent] [--print]
                LinuxBulletinCli remove --id BULLETIN_ID [--section ID] [--print]
                LinuxBulletinCli section-info --section ID --display-name NAME [--allows true|false] [--icon-png PATH] [--product-type Watch7,5] [--icons-stripped] [--grouping auto|by-app|off] [--print]
                LinuxBulletinCli settings --section ID (--alert-level off|nc|all|non-critical [--mirror true|false] | --grouping auto|by-app|off | --sound on|off | --critical-alert unsupported|off|on | --remove-section) [--print]
                LinuxBulletinCli status
                Legacy flags: --remove BULLETIN_ID, --status
                Socket: $WATCH_COMPANION_CONTROL_SOCKET or $XDG_RUNTIME_DIR/watch-companion/control.sock""");
    }
}
