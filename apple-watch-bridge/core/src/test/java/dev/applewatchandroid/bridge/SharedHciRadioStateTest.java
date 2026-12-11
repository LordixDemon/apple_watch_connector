package dev.applewatchandroid.bridge;

import org.junit.Test;
import static org.junit.Assert.*;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client.*;

public class SharedHciRadioStateTest {
    @Test public void eachStacksMasksSurviveTheOtherStacksChangesAndLogicalReset() {
        var state=new SharedHciRadioState();
        byte[] watch={3,0,0,0,0,0,0,0},android={0,4,0,0,0,0,0,0};
        state.eventMask(WATCH,1,watch);assertArrayEquals(new byte[]{3,4,0,0,0,0,0,0},state.eventMask(ANDROID,1,android));
        state.reset(ANDROID);assertArrayEquals(watch,state.eventMask(1));
        state.eventMask(ANDROID,1,android);state.reset(WATCH);assertArrayEquals(android,state.eventMask(1));
    }
    @Test public void stoppingWatchScanPreservesAndroidCodedAnd1mParameters() {
        var state=new SharedHciRadioState();
        byte[] android={3,1,5,0,0x60,0,0x10,0,0,0x60,0,0x10,0};
        state.scanParameters(ANDROID,android,true);state.scanEnabled(ANDROID,true);
        state.scanParameters(WATCH,new byte[]{1,0x30,0,0x20,0,1,0},false);state.scanEnabled(WATCH,true);
        assertArrayEquals(new byte[]{3,0,5,1,0x30,0,0x20,0,0,0x60,0,0x10,0},state.scanParameters());
        state.scanEnabled(WATCH,false);assertTrue(state.scanEnabled());assertArrayEquals(android,state.scanParameters());
        state.reset(WATCH);assertTrue(state.scanEnabled());assertArrayEquals(android,state.scanParameters());
    }
    @Test public void stoppingAndroidScanPreservesWatchScannerAndTimingIsValidForBoth() {
        var state=new SharedHciRadioState();
        state.scanParameters(WATCH,new byte[]{0,0x60,0,0x60,0,1,0},false);state.scanEnabled(WATCH,true);
        state.scanParameters(ANDROID,new byte[]{0,0,1,1,0x20,0,0x10,0},true);state.scanEnabled(ANDROID,true);
        assertArrayEquals(new byte[]{0,0,1,1,0x20,0,0x20,0},state.scanParameters());
        state.reset(ANDROID);assertTrue(state.scanEnabled());assertArrayEquals(new byte[]{1,0,1,0,0x60,0,0x60,0},state.scanParameters());
    }
    @Test public void invalidUpdatesDoNotReplaceAnExistingScanner() {
        var state=new SharedHciRadioState();state.scanEnabled(WATCH,true);byte[] before=state.scanParameters();
        for(byte[] invalid:new byte[][]{{0,0,2},{0,0,1,0,4,0,5,0},{0,0,5,0,4,0,4,0},{0,0,1,2,4,0,4,0}})
            assertThrows(IllegalArgumentException.class,()->state.scanParameters(WATCH,invalid,true));
        assertArrayEquals(before,state.scanParameters());
    }
}
