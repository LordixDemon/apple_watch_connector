package dev.applewatchandroid.bridge;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure JVM unit tests for {@link BridgeSetupEngine#phaseForLogLine(String)} phase mapping
 * (including BT 5.0 Extended Scan discovery transitions).
 */
public final class BridgeSetupEnginePhaseTest {

    @Test
    public void mapsLegacyAndExtendedScanActiveLinesToDiscoveringAndAdvancesSetupProgress() {
        String legacyPhase = BridgeSetupEngine.phaseForLogLine(
                "[WatchHal] [T+00120ms|Δ0001ms] LE SCAN ACTIVE: FE25/subtype 06");
        assertEquals("DISCOVERING", legacyPhase);

        String extendedPhase = BridgeSetupEngine.phaseForLogLine(
                "[WatchHal] [T+00120ms|Δ0001ms] LE EXTENDED SCAN ACTIVE: FE25/subtype 06");
        assertEquals("DISCOVERING", extendedPhase);

        SetupProgressState state = new SetupProgressState();
        state.reset();
        assertEquals(SetupProgressState.Phase.STARTING, state.phase());
        assertTrue(state.observe(SetupProgressState.Phase.valueOf(extendedPhase)));
        assertEquals(SetupProgressState.Phase.DISCOVERING, state.phase());
    }

    @Test
    public void preservesExistingPhaseMappingsPrecedenceAndNullHandling() {
        assertNull(BridgeSetupEngine.phaseForLogLine(null));
        assertNull(BridgeSetupEngine.phaseForLogLine("Ordinary diagnostic log line"));
        assertEquals("CONNECTING", BridgeSetupEngine.phaseForLogLine(
                "[WatchHal] WATCH TARGET LOCKED: product=Watch7,1 watchOS=11.6.2"));
        assertEquals("DISCOVERING", BridgeSetupEngine.phaseForLogLine(
                "LE EXTENDED SCAN ACTIVE: WATCH TARGET LOCKED: product=Watch7,1 watchOS=11.6.2"));
        assertEquals("SECURITY", BridgeSetupEngine.phaseForLogLine("SMP LINK ENCRYPTION PASS: handle=0x0040"));
        assertEquals("SECURITY", BridgeSetupEngine.phaseForLogLine("LE link encryption active!"));
        assertEquals("IDS", BridgeSetupEngine.phaseForLogLine("IDS CONTROL CHECKPOINT PASS: ready"));
        assertEquals("REGISTRY", BridgeSetupEngine.phaseForLogLine("INITIAL NANO SETUP START: session"));
        assertEquals("CONFIGURING", BridgeSetupEngine.phaseForLogLine("INITIAL PROPERTIES CHECKPOINT PASS: ok"));
        assertEquals("FAILED", BridgeSetupEngine.phaseForLogLine("RESULT: FAIL"));
        assertEquals("FAILED", BridgeSetupEngine.phaseForLogLine("Startup error: timeout"));
    }
}
