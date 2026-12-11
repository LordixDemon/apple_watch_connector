package dev.applewatchandroid.bridge;

import java.util.Locale;

/**
 * Pure capability policy for the rooted Bluetooth HCI backends.
 *
 * <ul>
 *   <li><b>Exclusive</b> (upstream path): the root helper owns the AIDL or HIDL
 *       HAL while Android Bluetooth is OFF. Works on every HAL generation.</li>
 *   <li><b>Shared HIDL 1.1</b>: a persistent root server keeps the vendor
 *       {@code @1.1::IBluetoothHci} open, re-registers itself as that service
 *       and multiplexes Android's stack and the Watch, so phone Bluetooth stays
 *       ON. Only possible when Android binds the HIDL HAL, i.e. no AIDL HAL is
 *       declared. AIDL interposition is not implemented.</li>
 * </ul>
 *
 * <p>Admission is by these facts, not by device model. The optional override
 * ({@code /data/adb/apple_watch_bridge/hci-backend}) can force
 * {@code exclusive} (never start the shared server) or keep {@code auto}.</p>
 */
final class HciBackendPolicy {
    enum Override { AUTO, EXCLUSIVE }

    /** Facts gathered by the root probe; no initialize() is performed to collect them. */
    record Facts(boolean aidlDeclared, boolean hidl10, boolean hidl11, boolean root,
                 Override override, boolean forceAdmission) {
        String describe() {
            return "aidl=" + aidlDeclared + " hidl1.0=" + hidl10 + " hidl1.1=" + hidl11
                    + " root=" + root + " override=" + override.name().toLowerCase(Locale.ROOT)
                    + (forceAdmission ? " forcedAdmission=true" : "");
        }
    }

    private HciBackendPolicy() {
    }

    static Override parseOverride(String text) {
        if (text == null) return Override.AUTO;
        for (String line : text.split("\n")) {
            String value = line.trim().toLowerCase(Locale.ROOT);
            if (value.isEmpty() || value.startsWith("#")) continue;
            return "exclusive".equals(value) ? Override.EXCLUSIVE : Override.AUTO;
        }
        return Override.AUTO;
    }

    /** Null when a root helper may own a standard Bluetooth HCI HAL; otherwise the reason. */
    static String admissionRefusal(Facts facts) {
        if (!facts.root()) return "Root Bluetooth HCI helper requires uid=0";
        if (facts.aidlDeclared() || facts.hidl10() || facts.hidl11() || facts.forceAdmission()) return null;
        return "No standard Bluetooth HCI HAL found (" + facts.describe()
                + "); create /data/adb/apple_watch_bridge/allow-untested-target to override";
    }

    /** Null when the shared HIDL 1.1 backend may start; otherwise why exclusive mode is required. */
    static String sharedRefusal(Facts facts) {
        String admission = admissionRefusal(facts);
        if (admission != null) return admission;
        if (facts.override() == Override.EXCLUSIVE) return "Shared HCI disabled by hci-backend override";
        if (facts.aidlDeclared()) {
            return "Android binds the AIDL Bluetooth HAL; shared HCI interposition is HIDL 1.1 only";
        }
        if (!facts.hidl11()) return "Shared HCI requires android.hardware.bluetooth@1.1::IBluetoothHci/default";
        return null;
    }
}
