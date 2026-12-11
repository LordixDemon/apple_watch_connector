package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Root-side, non-invasive capability probe for the Bluetooth HCI backends.
 *
 * <p>It only looks services up (AIDL {@code isDeclared}, HIDL
 * {@code getService}) and reads {@code /proc}, {@code getprop} and init
 * {@code .rc} files. It never calls {@code initialize()} and never changes
 * Bluetooth state, so it is safe while Android Bluetooth is ON. Policy lives
 * in the pure {@link HciBackendPolicy}; init-service parsing in
 * {@link VendorHalServiceResolver}.</p>
 *
 * <p>Owner overrides (root-only directory, all optional):</p>
 * <ul>
 *   <li>{@code allow-untested-target}: admit even when no standard HAL is found;</li>
 *   <li>{@code hci-backend}: {@code exclusive} never starts the shared server;</li>
 *   <li>{@code vendor-hal-service}: init service name used for {@code ctl.restart}.</li>
 * </ul>
 */
final class HciBackendProbe {
    static final File RUNTIME_DIRECTORY = new File("/data/adb/apple_watch_bridge");
    static final File FORCE_ADMISSION = new File(RUNTIME_DIRECTORY, "allow-untested-target");
    static final File BACKEND_OVERRIDE = new File(RUNTIME_DIRECTORY, "hci-backend");
    static final File SERVICE_OVERRIDE = new File(RUNTIME_DIRECTORY, "vendor-hal-service");
    private static final String[] INIT_DIRECTORIES = {
            "/vendor/etc/init", "/odm/etc/init", "/system/etc/init", "/vendor/etc/init/hw",
    };
    private static final int MAX_FILE_BYTES = 256 * 1024;

    private HciBackendProbe() {
    }

    static HciBackendPolicy.Facts facts() {
        boolean root = android.os.Process.myUid() == 0;
        boolean aidl = RootBluetoothHalHost.isAidlHalDeclared();
        boolean hidl11 = HidlBluetoothController.isRegistered(HidlBluetoothController.HCI_11_DESCRIPTOR);
        boolean hidl10 = hidl11 || HidlBluetoothController.isRegistered(HidlBluetoothController.HCI_DESCRIPTOR);
        return new HciBackendPolicy.Facts(aidl, hidl10, hidl11, root,
                HciBackendPolicy.parseOverride(readSmall(BACKEND_OVERRIDE)), FORCE_ADMISSION.isFile());
    }

    /** Null when a root helper may take the HAL on this device; never based on the model name. */
    static String admissionRefusal() {
        return HciBackendPolicy.admissionRefusal(facts());
    }

    /**
     * Null when the shared HIDL 1.1 backend may start.
     *
     * <p>A resolved vendor init service is always required so an abnormal exit
     * or failed restore can recover Bluetooth via {@code ctl.restart}. A proxy
     * that died abnormally leaves neither HIDL 1.0 nor HIDL 1.1 registered;
     * only in that case (never when HIDL 1.0 is registered without 1.1) and
     * only when init {@code .rc} explicitly declares an {@code @1.1} HAL
     * binary or the owner supplied a {@code vendor-hal-service} override does
     * the probe admit crashed-proxy recovery.</p>
     */
    static String sharedRefusal(HciBackendPolicy.Facts facts, String vendorService) {
        return sharedRefusal(facts, vendorService, isHidl11RecoveryEligible());
    }

    static String sharedRefusal(HciBackendPolicy.Facts facts, String vendorService, boolean hidl11RecoveryEligible) {
        if (vendorService == null) {
            String base = HciBackendPolicy.sharedRefusal(facts);
            return base != null ? base : "Shared HCI requires a resolved vendor HAL init service for safe recovery";
        }
        if (!facts.aidlDeclared() && !facts.hidl10() && !facts.hidl11() && hidl11RecoveryEligible) {
            facts = new HciBackendPolicy.Facts(false, true, true, facts.root(),
                    facts.override(), facts.forceAdmission());
        }
        return HciBackendPolicy.sharedRefusal(facts);
    }

    private static boolean isHidl11RecoveryEligible() {
        if (VendorHalServiceResolver.overrideName(readSmall(SERVICE_OVERRIDE)) != null) return true;
        return VendorHalServiceResolver.declaresHidlVersion(readBluetoothInitRcFiles(), "1.1");
    }

    /**
     * Resolves the init service that hosts the vendor Bluetooth HCI HAL, so a
     * crashed proxy can be replaced by restarting exactly that service. Null
     * when nothing trustworthy is found; callers then refuse instead of
     * guessing a vendor-specific name.
     */
    static String vendorHalInitService() {
        String override = VendorHalServiceResolver.overrideName(readSmall(SERVICE_OVERRIDE));
        if (override != null) return override;
        int pid = halServerPid();
        if (pid > 0) {
            String byPid = VendorHalServiceResolver.serviceForPid(getprop(), pid);
            if (byPid != null) return byPid;
        }
        return VendorHalServiceResolver.serviceFromInitRc(readBluetoothInitRcFiles(), "1.1");
    }

    private static List<String> readBluetoothInitRcFiles() {
        List<String> rc = new ArrayList<>();
        for (String directory : INIT_DIRECTORIES) {
            File[] files = new File(directory).listFiles((dir, name) -> name.endsWith(".rc"));
            if (files == null) continue;
            java.util.Arrays.sort(files);
            for (File file : files) {
                String text = readSmall(file);
                if (text != null && text.contains("android.hardware.bluetooth")) rc.add(text);
            }
        }
        return rc;
    }

    /** Pid of the first process whose argv[0] is a Bluetooth HCI HAL server, or -1. */
    static int halServerPid() {
        File[] entries = new File("/proc").listFiles();
        if (entries == null) return -1;
        int self = android.os.Process.myPid();
        for (File entry : entries) {
            String name = entry.getName();
            if (name.isEmpty() || !name.chars().allMatch(Character::isDigit)) continue;
            int pid;
            try { pid = Integer.parseInt(name); } catch (NumberFormatException ignored) { continue; }
            if (pid == self) continue;
            try {
                byte[] cmdline = Files.readAllBytes(new File(entry, "cmdline").toPath());
                if (VendorHalServiceResolver.isBluetoothHciHalBinary(VendorHalServiceResolver.argv0(cmdline))) return pid;
            } catch (IOException | RuntimeException vanished) {
                // Process exited or is not readable; keep scanning.
            }
        }
        return -1;
    }

    private static String getprop() {
        try {
            Process process = new ProcessBuilder("/system/bin/getprop").redirectErrorStream(true).start();
            byte[] output;
            try (InputStream input = process.getInputStream()) { output = readBounded(input, 1024 * 1024); }
            if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); return null; }
            return new String(output, StandardCharsets.UTF_8);
        } catch (IOException failed) {
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static String readSmall(File file) {
        if (file == null || !file.isFile() || file.length() > MAX_FILE_BYTES) return null;
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (output.size() + read > limit) throw new IOException("Command output exceeds bound");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
