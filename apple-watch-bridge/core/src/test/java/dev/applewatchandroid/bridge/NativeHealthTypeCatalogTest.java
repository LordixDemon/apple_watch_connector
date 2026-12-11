package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.util.HashSet;
import org.junit.Test;

public final class NativeHealthTypeCatalogTest {
    @Test public void exactNativeTableHas267DefinedAnd75ReservedSlots() {
        int defined=0,quantity=0,category=0;var identifiers=new HashSet<String>();
        for(long code=0;code<342;code++) {
            var type=NativeHealthTypeCatalog.lookup("23S303",code);
            if(type==null)continue;
            assertEquals(code,type.code());assertTrue(identifiers.add(type.identifier()));defined++;
            if(type.quantity())quantity++;
            if(type.category())category++;
        }
        assertEquals(267,defined);assertEquals(126,quantity);assertEquals(77,category);
    }
    @Test public void nativeCanonicalUnitsAreNotDisplayUnitGuesses() {
        assertEquals("count/s",NativeHealthTypeCatalog.lookup("23S303",5L).canonicalUnit());
        assertEquals("m",NativeHealthTypeCatalog.lookup("23S303",8L).canonicalUnit());
        assertEquals("kcal",NativeHealthTypeCatalog.lookup("23S303",10L).canonicalUnit());
        assertEquals("%",NativeHealthTypeCatalog.lookup("23S303",14L).canonicalUnit());
        assertEquals("min",NativeHealthTypeCatalog.lookup("23S303",75L).canonicalUnit());
        assertEquals("HKCategoryTypeIdentifierSleepAnalysis",NativeHealthTypeCatalog.lookup("23S303",63L).identifier());
        assertNull(NativeHealthTypeCatalog.lookup("23S303",63L).canonicalUnit());
        // Native UVExposure definition has a nil canonicalUnit. Never manufacture "count".
        assertTrue(NativeHealthTypeCatalog.lookup("23S303",89L).quantity());
        assertNull(NativeHealthTypeCatalog.lookup("23S303",89L).canonicalUnit());
        assertEquals("HKDataTypeAppleSleepScore",NativeHealthTypeCatalog.lookup("23S303",341L).identifier());
    }
    @Test public void foreignBuildNilNegativeReservedOutOfRangeAndOverflowNeverNarrow() {
        for(Long code:new Long[]{null,-1L,6L,11L,340L,342L,Long.MAX_VALUE,Long.MIN_VALUE,4294967301L})
            assertNull(NativeHealthTypeCatalog.lookup("23S303",code));
        for(String build:new String[]{
                null,"","23S303 "," 23S303","23S303\n","23S","23S1","99Z999","21S000","21S071","16U0569","23S303A",
                "16R500","17S84","18R382","19R346","20R361","21V100","22W100","23W100","24R365"
        }) {
            assertNull("Expected null generation for " + build, NativeHealthTypeCatalog.generationForBuild(build));
            assertFalse("Expected unsupported build for " + build, NativeHealthTypeCatalog.isSupportedBuild(build));
            assertNull("Expected null lookup for " + build, NativeHealthTypeCatalog.lookup(build,5L));
        }
    }
    @Test public void verifiedGenerationsEnforceExactProtocolVersionsAndSlotBounds() {
        // watchOS 5.3 (16U*): protocol v10, valid code <= 156, blocks watchOS 6+ >= 157
        for(String build:new String[]{"16U569","16U569a","16U1000"}) {
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_5_3, NativeHealthTypeCatalog.generationForBuild(build));
            assertEquals(10, NativeHealthTypeCatalog.generationForBuild(build).protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isLegacyWatchOs53Build(build));
            assertTrue(NativeHealthTypeCatalog.isSupportedBuild(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_HEART_RATE));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_ECG));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_LOW_HR_EVENT));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_IRREGULAR_RHYTHM_EVENT));
            assertNull(NativeHealthTypeCatalog.lookup(build, 157L));
            assertNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_ENV_AUDIO_EXPOSURE));
            assertNull(NativeHealthTypeCatalog.lookup(build, NativeHealthTypeCatalog.CODE_WALKING_SPEED));
        }

        // watchOS 10.0–10.1.x (21R*, 21S<300): protocol v15, code < 294, reserved {254, 275, 276, 285, 292, 293}
        for(String build:new String[]{"21R356","21R360","21R362","21S67","21S71","21S299","21S299a"}) {
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_10_EARLY, NativeHealthTypeCatalog.generationForBuild(build));
            assertEquals(15, NativeHealthTypeCatalog.generationForBuild(build).protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs10Build(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 5L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 291L));
            for(long reserved:new long[]{254,275,276,285,292,293,294}) {
                assertNull(NativeHealthTypeCatalog.lookup(build, reserved));
            }
        }

        // watchOS 10.2–10.6.x (21S>=300, 21T*, 21U*): protocol v15, code < 294, 292/293 active, reserved {254, 275, 276, 285}
        for(String build:new String[]{"21S300","21S364","21S644","21S651","21T216","21T576","21U577","21U580"}) {
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_10_LATE, NativeHealthTypeCatalog.generationForBuild(build));
            assertEquals(15, NativeHealthTypeCatalog.generationForBuild(build).protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs10Build(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 292L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 293L));
            for(long reserved:new long[]{254,275,276,285,294}) {
                assertNull(NativeHealthTypeCatalog.lookup(build, reserved));
            }
        }

        // watchOS 11.x (22[RSTUV]*): protocol v16, code < 317 (316 allowed by range, 314 highest defined), reserved {254, 285}
        for(String build:new String[]{"22R349","22S560","22T572","22U90","22V100","22V100a"}) {
            var gen = NativeHealthTypeCatalog.generationForBuild(build);
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_11, gen);
            assertEquals(16, gen.protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs11Build(build));
            assertTrue(gen.supportsCode(316L));
            assertFalse(gen.supportsCode(317L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 275L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 276L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 294L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 314L));
            for(long reserved:new long[]{254,285,317,341}) {
                assertNull(NativeHealthTypeCatalog.lookup(build, reserved));
            }
        }

        // watchOS 26.x (23[RSTUV]*): protocol v17, full code < 342
        for(String build:new String[]{"23R350","23S303","23S620","23T100","23U67","23U95","23V100","23V100a"}) {
            var gen = NativeHealthTypeCatalog.generationForBuild(build);
            assertEquals(NativeHealthTypeCatalog.WatchOsGeneration.WATCHOS_26, gen);
            assertEquals(17, gen.protocolVersion);
            assertTrue(NativeHealthTypeCatalog.isWatchOs26UniversalBuild(build));
            assertTrue(NativeHealthTypeCatalog.isSupportedBuild(build));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 254L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 285L));
            assertNotNull(NativeHealthTypeCatalog.lookup(build, 341L));
            assertNull(NativeHealthTypeCatalog.lookup(build, 342L));
        }
    }
    @Test public void watchOs10CatalogHidesSlotsThatWereStillReserved() {
        assertNotNull(NativeHealthTypeCatalog.lookup("21S71",5L));
        for(long reserved:new long[]{254,275,276,285,292,293,294}) {
            assertNull(NativeHealthTypeCatalog.lookup("21S71",reserved));
        }
    }
}
