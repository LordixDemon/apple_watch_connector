package dev.applewatchandroid.bridge;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure parsing for "which init service runs the Bluetooth HCI HAL on this
 * device", so the root shared-HCI backend can {@code setprop ctl.restart} the
 * right service instead of a hard-coded Qualcomm name.
 *
 * <p>Inputs are captured by the root helper ({@code /proc/<pid>/cmdline},
 * {@code getprop} output and {@code *.rc} files); nothing here performs I/O.
 * Resolution order, applied by {@code HciBackendProbe}:</p>
 * <ol>
 *   <li>an explicit root-owned override file,</li>
 *   <li>{@code init.svc_debug_pid.<service>} matching the HAL server pid,</li>
 *   <li>the first {@code service} stanza in the init {@code .rc} files whose
 *       binary is a Bluetooth HCI HAL server.</li>
 * </ol>
 */
final class VendorHalServiceResolver {
    /** init accepts more, but anything passed to setprop/sh must stay inert. */
    private static final Pattern SERVICE_NAME = Pattern.compile("[A-Za-z0-9._@-]{1,96}");
    /**
     * HAL server basenames seen across vendors:
     * {@code android.hardware.bluetooth@1.1-service-qti},
     * {@code android.hardware.bluetooth@1.0-service},
     * {@code android.hardware.bluetooth@1.1-service.btlinux},
     * {@code android.hardware.bluetooth-service.default} (AIDL).
     * Audio/LE-audio offload servers ({@code android.hardware.bluetooth.audio...})
     * deliberately do not match.
     */
    private static final Pattern HAL_BINARY =
            Pattern.compile("android\\.hardware\\.bluetooth(@[0-9]+\\.[0-9]+)?-service[A-Za-z0-9._-]*");
    private static final Pattern DEBUG_PID =
            Pattern.compile("^\\[init\\.svc_debug_pid\\.([^\\]]+)\\]: \\[([0-9]+)\\]\\s*$", Pattern.MULTILINE);
    private static final Pattern RC_SERVICE =
            Pattern.compile("^\\s*service\\s+(\\S+)\\s+(\\S+)", Pattern.MULTILINE);

    private VendorHalServiceResolver() {
    }

    static boolean isValidServiceName(String name) {
        return name != null && SERVICE_NAME.matcher(name).matches();
    }

    /** True for an executable path or argv[0] that is a Bluetooth HCI HAL server. */
    static boolean isBluetoothHciHalBinary(String path) {
        if (path == null) return false;
        String trimmed = path.trim();
        int slash = trimmed.lastIndexOf('/');
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        return HAL_BINARY.matcher(base).matches();
    }

    /** HIDL interface version embedded in the binary name, or null for AIDL/unversioned servers. */
    static String hidlVersion(String path) {
        if (!isBluetoothHciHalBinary(path)) return null;
        String base = path.substring(path.lastIndexOf('/') + 1);
        Matcher matcher = HAL_BINARY.matcher(base);
        return matcher.matches() ? stripAt(matcher.group(1)) : null;
    }

    /** argv[0] from a NUL-separated {@code /proc/<pid>/cmdline}. */
    static String argv0(byte[] cmdline) {
        if (cmdline == null || cmdline.length == 0) return "";
        int end = 0;
        while (end < cmdline.length && cmdline[end] != 0) end++;
        return new String(cmdline, 0, end, java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Maps a server pid to its init service using the
     * {@code [init.svc_debug_pid.<name>]: [<pid>]} lines of {@code getprop}.
     */
    static String serviceForPid(String getpropOutput, int pid) {
        if (getpropOutput == null || pid <= 0) return null;
        Matcher matcher = DEBUG_PID.matcher(getpropOutput);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (String.valueOf(pid).equals(matcher.group(2)) && isValidServiceName(name)) return name;
        }
        return null;
    }

    /**
     * Returns the first {@code service} stanza whose binary is a Bluetooth HCI
     * HAL server, preferring one whose binary carries {@code preferredVersion}
     * (for example {@code "1.1"}); null when none matches.
     */
    static String serviceFromInitRc(List<String> rcFiles, String preferredVersion) {
        String fallback = null;
        if (rcFiles == null) return null;
        for (String text : rcFiles) {
            if (text == null) continue;
            Matcher matcher = RC_SERVICE.matcher(text);
            while (matcher.find()) {
                String name = matcher.group(1);
                String binary = matcher.group(2);
                if (!isValidServiceName(name) || !isBluetoothHciHalBinary(binary)) continue;
                if (preferredVersion == null || preferredVersion.equals(hidlVersion(binary))) return name;
                if (fallback == null) fallback = name;
            }
        }
        return fallback;
    }

    /** True only when an init {@code .rc} service stanza explicitly declares a Bluetooth HCI HAL binary for {@code version}. */
    static boolean declaresHidlVersion(List<String> rcFiles, String version) {
        if (rcFiles == null || version == null) return false;
        for (String text : rcFiles) {
            if (text == null) continue;
            Matcher matcher = RC_SERVICE.matcher(text);
            while (matcher.find()) {
                String name = matcher.group(1);
                String binary = matcher.group(2);
                if (isValidServiceName(name) && isBluetoothHciHalBinary(binary)
                        && version.equals(hidlVersion(binary))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** First non-comment line of an override file, validated; null when absent or invalid. */
    static String overrideName(String fileText) {
        if (fileText == null) return null;
        for (String line : fileText.split("\n")) {
            String value = line.trim();
            if (value.isEmpty() || value.startsWith("#")) continue;
            return isValidServiceName(value) ? value : null;
        }
        return null;
    }

    private static String stripAt(String version) {
        return version == null ? null : version.substring(1).toLowerCase(Locale.ROOT);
    }
}
