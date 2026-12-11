package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

public class VendorHalServiceResolverTest {
    // Captured read-only from a SM8650 (pineapple) vendor image; no identifiers.
    private static final String QTI_RC = """
            service vendor.bluetooth-1-1-qti /vendor/bin/hw/android.hardware.bluetooth@1.1-service-qti
                class hal
                user bluetooth
                group bluetooth system wakelock
                capabilities BLOCK_SUSPEND NET_ADMIN
            """;

    @Test public void recognisesHciHalServersButNotAudioOrUnrelatedBinaries() {
        assertTrue(VendorHalServiceResolver.isBluetoothHciHalBinary("/vendor/bin/hw/android.hardware.bluetooth@1.1-service-qti"));
        assertTrue(VendorHalServiceResolver.isBluetoothHciHalBinary("/vendor/bin/hw/android.hardware.bluetooth@1.0-service"));
        assertTrue(VendorHalServiceResolver.isBluetoothHciHalBinary("android.hardware.bluetooth@1.1-service.btlinux"));
        assertTrue(VendorHalServiceResolver.isBluetoothHciHalBinary("/vendor/bin/hw/android.hardware.bluetooth-service.default"));
        assertFalse(VendorHalServiceResolver.isBluetoothHciHalBinary("/vendor/bin/hw/android.hardware.bluetooth.audio-service"));
        assertFalse(VendorHalServiceResolver.isBluetoothHciHalBinary("/vendor/bin/hw/vendor.qti.hardware.bluetooth_audio@2.1-service"));
        assertFalse(VendorHalServiceResolver.isBluetoothHciHalBinary("/system/bin/app_process64"));
        assertFalse(VendorHalServiceResolver.isBluetoothHciHalBinary(null));
        assertEquals("1.1", VendorHalServiceResolver.hidlVersion("/vendor/bin/hw/android.hardware.bluetooth@1.1-service-qti"));
        assertNull(VendorHalServiceResolver.hidlVersion("/vendor/bin/hw/android.hardware.bluetooth-service.default"));
    }

    @Test public void mapsServerPidThroughInitDebugPidProperties() {
        String getprop = """
                [init.svc.vendor.bluetooth-1-1-qti]: [running]
                [init.svc_debug_pid.adbd]: [26554]
                [init.svc_debug_pid.vendor.bluetooth-1-1-qti]: [1741]
                [init.svc_debug_pid.vendor.bluetooth_sar]: [17410]
                """;
        assertEquals("vendor.bluetooth-1-1-qti", VendorHalServiceResolver.serviceForPid(getprop, 1741));
        assertNull(VendorHalServiceResolver.serviceForPid(getprop, 174));
        assertNull(VendorHalServiceResolver.serviceForPid(getprop, 0));
    }

    @Test public void initRcFallbackPrefersTheRequestedHidlVersion() {
        String legacy = "service bt-1-0 /vendor/bin/hw/android.hardware.bluetooth@1.0-service\n    class hal\n";
        String audio = "service bt-audio /vendor/bin/hw/android.hardware.bluetooth.audio-service\n";
        assertEquals("vendor.bluetooth-1-1-qti",
                VendorHalServiceResolver.serviceFromInitRc(List.of(audio, legacy, QTI_RC), "1.1"));
        assertEquals("bt-1-0", VendorHalServiceResolver.serviceFromInitRc(List.of(audio, legacy), "1.1"));
        assertNull(VendorHalServiceResolver.serviceFromInitRc(List.of(audio), null));
        assertTrue(VendorHalServiceResolver.declaresHidlVersion(List.of(audio, legacy, QTI_RC), "1.1"));
        assertFalse(VendorHalServiceResolver.declaresHidlVersion(List.of(audio, legacy), "1.1"));
        assertTrue(VendorHalServiceResolver.declaresHidlVersion(List.of(audio, legacy), "1.0"));
        assertFalse(VendorHalServiceResolver.declaresHidlVersion(List.of(audio), "1.1"));
    }

    @Test public void rejectsNamesThatCouldEscapeASetpropOrShellArgument() {
        assertTrue(VendorHalServiceResolver.isValidServiceName("vendor.bluetooth-1-1-qti"));
        for (String bad : new String[]{null, "", "a b", "x;reboot", "$(id)", "a/b", "x".repeat(97)}) {
            assertFalse(String.valueOf(bad), VendorHalServiceResolver.isValidServiceName(bad));
        }
        assertEquals("vendor.bt", VendorHalServiceResolver.overrideName("# comment\n vendor.bt \n"));
        assertNull(VendorHalServiceResolver.overrideName("bad name\n"));
        assertNull(VendorHalServiceResolver.overrideName(null));
    }

    @Test public void argv0StopsAtTheFirstNul() {
        byte[] cmdline = "/vendor/bin/hw/android.hardware.bluetooth@1.1-service-qti\0--flag\0".getBytes(StandardCharsets.UTF_8);
        assertEquals("/vendor/bin/hw/android.hardware.bluetooth@1.1-service-qti", VendorHalServiceResolver.argv0(cmdline));
        assertEquals("", VendorHalServiceResolver.argv0(new byte[0]));
    }
}
