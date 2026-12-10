package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.ByteArrayOutputStream;
import java.util.HexFormat;
import org.junit.Test;

public final class HealthSampleProjectionTest {
    private static HealthObservationRecord sample(int type,Double value,String kind) {
        // Independent native PB schema: object UUID, type, Cocoa dates, canonical quantity.
        var header=new ByteArrayOutputStream();
        header.writeBytes(HexFormat.of().parseHex("0a120a10000102030405060708090a0b0c0d0e0f10"));
        header.write(type);header.write(25);header.writeBytes(le(700000000d));
        header.write(33);header.writeBytes(le(700000060d));
        var quantity=new ByteArrayOutputStream();quantity.write(10);quantity.write(header.size());quantity.writeBytes(header.toByteArray());
        if(value!=null) { quantity.write(17);quantity.writeBytes(le(value)); }
        int field=kind.equals("DELETED") ? 9 : 4;
        var collection=new ByteArrayOutputStream();collection.write(field*8+2);collection.write(quantity.size());collection.writeBytes(quantity.toByteArray());
        return HealthObservationRecord.decode(kind,ByteBuffer.allocate(collection.size()+8).putInt(field).putInt(0).put(collection.toByteArray()).array());
    }
    private static byte[] le(double value) { return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array(); }
    @Test public void convertsNativeRateAndCocoaTimeWithoutInventedDefaults() {
        var projection=new HealthSampleProjection("21S71",1700000000000L);
        try(var record=sample(5,1.25,"QUANTITY")) { projection.add(record); }
        var value=projection.samples().get(0);
        assertEquals(75,value.value(),0);assertEquals(1678307260000L,value.end());
        assertEquals(HealthSampleProjection.Kind.HEART_RATE,value.kind());
        var missing=new HealthSampleProjection("21S71",1700000000000L);
        try(var record=sample(7,null,"QUANTITY")) { missing.add(record); }
        assertTrue(missing.samples().isEmpty());
    }
    @Test public void deletesAndConflictingVariantsSuppressValuesInEitherOrder() {
        for(boolean deleteFirst:new boolean[]{false,true}) {
            var projection=new HealthSampleProjection("21S71",1700000000000L);
            try(var value=sample(7,12d,"QUANTITY");var deleted=sample(7,null,"DELETED")) {
                projection.add(deleteFirst ? deleted : value);projection.add(deleteFirst ? value : deleted);
            }
            assertTrue(projection.samples().isEmpty());assertEquals(1,projection.excluded().size());
        }
        var conflict=new HealthSampleProjection("21S71",1700000000000L);
        try(var first=sample(7,12d,"QUANTITY");var second=sample(7,13d,"QUANTITY")) { conflict.add(first);conflict.add(second); }
        assertTrue(conflict.samples().isEmpty());assertEquals(1,conflict.excluded().size());
    }
    @Test public void futureNonfiniteFractionalStepsAndForeignSchemasAreHeld() {
        for(double value:new double[]{Double.NaN,Double.POSITIVE_INFINITY,-1,2.5}) {
            var projection=new HealthSampleProjection("21S71",1700000000000L);
            try(var record=sample(7,value,"QUANTITY")) { projection.add(record); }
            assertTrue(projection.samples().isEmpty());
        }
        for(var projection:new HealthSampleProjection[]{new HealthSampleProjection("unknown",1700000000000L),new HealthSampleProjection("21S71",1600000000000L)}) {
            try(var record=sample(5,1d,"QUANTITY")) { projection.add(record); }
            assertTrue(projection.samples().isEmpty());
        }
    }
}
