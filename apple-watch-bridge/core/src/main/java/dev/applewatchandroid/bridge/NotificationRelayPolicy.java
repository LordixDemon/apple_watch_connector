package dev.applewatchandroid.bridge;

import java.util.Set;

/** Phone-side policy uses exact package identities, never guessed app categories. */
final class NotificationRelayPolicy {
    static final int MAX_APPS = 1024;

    enum ScreenOnMode {
        ALWAYS(0),
        DELIVER_QUIETLY(1),
        SKIP(2);

        private final int code;

        ScreenOnMode(int code) {
            this.code = code;
        }

        int code() {
            return code;
        }

        static ScreenOnMode fromCode(int code) {
            return switch (code) {
                case 0 -> ALWAYS;
                case 1 -> DELIVER_QUIETLY;
                case 2 -> SKIP;
                default -> throw new IllegalArgumentException("Invalid screenOnMode");
            };
        }
    }

    private final boolean enabled;
    private final Set<String> blocked;
    private final boolean includeImages;
    private final ScreenOnMode screenOnMode;
    private final boolean mirrorDnd;

    NotificationRelayPolicy(boolean enabled, Set<String> blocked) {
        this(enabled, blocked, ScreenOnMode.ALWAYS, true, false);
    }

    NotificationRelayPolicy(boolean enabled, Set<String> blocked, boolean onlyWhenScreenOff) {
        this(enabled, blocked, onlyWhenScreenOff ? ScreenOnMode.SKIP : ScreenOnMode.ALWAYS, true, false);
    }

    NotificationRelayPolicy(boolean enabled, Set<String> blocked, boolean onlyWhenScreenOff, boolean includeImages) {
        this(enabled, blocked, onlyWhenScreenOff ? ScreenOnMode.SKIP : ScreenOnMode.ALWAYS, includeImages, false);
    }

    NotificationRelayPolicy(boolean enabled, Set<String> blocked, ScreenOnMode screenOnMode, boolean includeImages) {
        this(enabled, blocked, screenOnMode, includeImages, false);
    }

    NotificationRelayPolicy(
            boolean enabled,
            Set<String> blocked,
            ScreenOnMode screenOnMode,
            boolean includeImages,
            boolean mirrorDnd) {
        if (screenOnMode == null || blocked == null || blocked.size() > MAX_APPS
                || blocked.stream().anyMatch(p -> !validPackage(p))) {
            throw new IllegalArgumentException("Invalid notification application policy");
        }
        this.enabled = enabled;
        this.blocked = Set.copyOf(blocked);
        this.screenOnMode = screenOnMode;
        this.includeImages = includeImages;
        this.mirrorDnd = mirrorDnd;
    }

    boolean includeImages() { return includeImages; }

    boolean mirrorDnd() { return mirrorDnd; }

    ScreenOnMode screenOnMode() { return screenOnMode; }

    boolean onlyWhenScreenOff() {
        return screenOnMode == ScreenOnMode.SKIP;
    }

    boolean shouldDeliverQuietlyWhenUnlocked(boolean phoneInteractiveUnlocked) {
        return phoneInteractiveUnlocked && screenOnMode == ScreenOnMode.DELIVER_QUIETLY;
    }

    boolean allows(String packageName) {
        return enabled && validPackage(packageName) && !blocked.contains(packageName);
    }

    boolean allows(String packageName, boolean phoneInteractiveUnlocked) {
        return allows(packageName) && (screenOnMode != ScreenOnMode.SKIP || !phoneInteractiveUnlocked);
    }

    static boolean validPackage(String value) {
        return value != null && value.length() <= 256
                && value.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+");
    }
}
