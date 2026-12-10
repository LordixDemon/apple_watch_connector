package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HciBackendPolicyTest {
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
