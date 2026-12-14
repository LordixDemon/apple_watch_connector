package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

public final class HalHostAndShellPolicyTest {

    // --- RootBluetoothHalHostStopTest ---

    @Test
        public void stopDuringLiveHoldLeavesTheAclForCleanup() {
            assertFalse(ReconnectStopPolicy.tearDownIncompleteReconnect(false, true));
            assertTrue(ReconnectStopPolicy.tearDownIncompleteReconnect(false, false));
            assertFalse(ReconnectStopPolicy.tearDownIncompleteReconnect(true, false));
            assertFalse(ReconnectStopPolicy.tearDownIncompleteReconnect(true, true));
        }

    // --- RootShellCommandTest ---

    @Test
        public void buildsUidShellArgvWithScriptAsSingleArgument() {
            String script = "CLASSPATH='/data/app/a.apk' app_process /system/bin Main";

            assertEquals(
                    List.of("su", "0", "-c", script),
                    RootShellCommand.arguments(script));
        }

    // --- VendorHalServiceResolverTest ---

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

    // --- HciBackendPolicyTest ---

    private static HciBackendPolicy.Facts facts(boolean aidl, boolean hidl10, boolean hidl11) {
            return new HciBackendPolicy.Facts(aidl, hidl10, hidl11, true, HciBackendPolicy.Override.AUTO, false);
        }

    @Test public void hidl11WithoutAidlAdmitsSharedMode() {
            assertNull(HciBackendPolicy.admissionRefusal(facts(false, true, true)));
            assertNull(HciBackendPolicy.sharedRefusal(facts(false, true, true)));
        }

    @Test public void aidlAndHidl10DevicesAreAdmittedButStayExclusive() {
            assertNull(HciBackendPolicy.admissionRefusal(facts(true, false, false)));
            assertTrue(HciBackendPolicy.sharedRefusal(facts(true, false, false)).contains("AIDL"));
            assertNull(HciBackendPolicy.admissionRefusal(facts(false, true, false)));
            assertTrue(HciBackendPolicy.sharedRefusal(facts(false, true, false)).contains("@1.1"));
            // Android binds AIDL when both are present, so replacing the HIDL registration would be inert.
            assertNotNull(HciBackendPolicy.sharedRefusal(facts(true, true, true)));
        }

    @Test public void noHalRefusesUnlessTheOwnerOptsIn() {
            assertTrue(HciBackendPolicy.admissionRefusal(facts(false, false, false)).contains("allow-untested-target"));
            var forced = new HciBackendPolicy.Facts(false, false, false, true, HciBackendPolicy.Override.AUTO, true);
            assertNull(HciBackendPolicy.admissionRefusal(forced));
            var notRoot = new HciBackendPolicy.Facts(false, true, true, false, HciBackendPolicy.Override.AUTO, true);
            assertNotNull(HciBackendPolicy.admissionRefusal(notRoot));
        }

    @Test public void exclusiveOverrideDisablesSharedMode() {
            assertEquals(HciBackendPolicy.Override.EXCLUSIVE, HciBackendPolicy.parseOverride("# pin\nExclusive\n"));
            assertEquals(HciBackendPolicy.Override.AUTO, HciBackendPolicy.parseOverride("auto"));
            assertEquals(HciBackendPolicy.Override.AUTO, HciBackendPolicy.parseOverride(null));
            var pinned = new HciBackendPolicy.Facts(false, true, true, true, HciBackendPolicy.Override.EXCLUSIVE, false);
            assertTrue(HciBackendPolicy.sharedRefusal(pinned).contains("override"));
        }

    @Test public void helperTokenIsGenericAndTheLegacyTokenStillParses() {
            assertEquals("awc-helper-v1", HalHostArguments.TARGET);
            HalHostArguments.parse(new String[]{"--acknowledge-target", HalHostArguments.LEGACY_TARGET});
            HalHostArguments.parse(new String[]{"--acknowledge-target", HalHostArguments.TARGET});
        }
}
