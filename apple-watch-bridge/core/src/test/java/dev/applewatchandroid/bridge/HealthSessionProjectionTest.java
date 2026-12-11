package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import org.junit.Test;

public final class HealthSessionProjectionTest {
    private static final long NOW=1700000000000L;
    private static byte[] blob(int field,byte[] value) {
        var out=new ByteArrayOutputStream();varint(out,field*8L+2);varint(out,value.length);out.writeBytes(value);return out.toByteArray();
    }
    private static void varint(ByteArrayOutputStream out,long value) { do { int b=(int)value&127;value>>>=7;out.write(b|(value==0 ? 0 : 128)); }while(value!=0); }
    private static byte[] number(int field,long value) { var out=new ByteArrayOutputStream();varint(out,field*8L);varint(out,value);return out.toByteArray(); }
    private static byte[] real(int field,double value) { var out=new ByteArrayOutputStream();varint(out,field*8L+1);out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array());return out.toByteArray(); }
    private static byte[] join(byte[]... values) { var out=new ByteArrayOutputStream();for(var value:values)out.writeBytes(value);return out.toByteArray(); }
    private static HealthObservationRecord stage(int id,int value,double start,double end) {
        byte[] uuid=ByteBuffer.allocate(16).putLong(1).putLong(id).array();
        byte[] sample=join(blob(1,blob(1,uuid)),number(2,63),real(3,700000000+start),real(4,700000000+end));
        byte[] wire=blob(3,join(blob(1,sample),number(2,value)));
        return HealthObservationRecord.decode("CATEGORY",ByteBuffer.allocate(wire.length+8).putInt(3).putInt(0).put(wire).array());
    }
    private static void add(HealthSessionProjection projection,int id,int value,double start,double end) {
        try(var record=stage(id,value,start,end)) { projection.add(record); }
    }
    @Test public void workoutProjectionPreservesTypeAndDates() {
        byte[] id = new byte[16];
        id[15] = 1;
        byte[] sample = join(blob(1, blob(1, id)), number(2, NativeHealthTypeCatalog.CODE_WORKOUT),
                real(3, 700000000), real(4, 700001800));
        byte[] wire = blob(5, join(blob(1, sample), number(2, 52), real(4, 1800), real(5, 120), real(6, 1500)));
        try (var record = HealthObservationRecord.decode("WORKOUT",
                ByteBuffer.allocate(wire.length + 8).putInt(5).putInt(0).put(wire).array())) {
            var projection = new HealthSessionProjection("21S71", NOW);
            projection.add(record);
            var workout = projection.workouts().get(0);
            assertEquals(52, workout.activity());
            assertEquals(1800000, workout.end() - workout.start());
        }
    }
    @Test public void inBedDoesNotImplySleepAndConnectedStagesUseRecordedBoundaries() {
        var projection=new HealthSessionProjection("21S71",NOW);
        add(projection,1,0,0,3600);assertTrue(projection.sleep().isEmpty());
        add(projection,2,3,300,1200);add(projection,3,4,1200,1800);add(projection,4,2,1800,2100);add(projection,5,5,2100,3000);
        var sleep=projection.sleep().get(0);assertEquals(3600000,sleep.end()-sleep.start());
        assertEquals(List.of(3,4,2,5),sleep.stages().stream().map(HealthSessionProjection.Stage::value).toList());
        assertEquals(2700000,sleep.stages().stream().mapToLong(s->s.end()-s.start()).sum());
    }
    @Test public void specificSleepRefinesUnspecifiedAndContradictoryStagesRemainUnclassified() {
        var projection=new HealthSessionProjection("21S71",NOW);
        add(projection,1,1,0,180);add(projection,2,4,30,60);
        assertEquals(List.of(1,4,1),projection.sleep().get(0).stages().stream().map(HealthSessionProjection.Stage::value).toList());
        var conflict=new HealthSessionProjection("21S71",NOW);
        add(conflict,1,3,0,120);add(conflict,2,2,60,180);
        var stages=conflict.sleep().get(0).stages();assertEquals(2,stages.size());
        assertEquals(60000,stages.get(1).start()-stages.get(0).end());
    }
    @Test public void separateRecordedPeriodsStaySeparateAndLaterStagesKeepTheSessionIdentity() {
        var projection=new HealthSessionProjection("21S71",NOW);add(projection,1,3,0,60);
        var id=projection.sleep().get(0).id();add(projection,2,4,60,120);
        assertEquals(id,projection.sleep().get(0).id());add(projection,3,3,1000,1100);
        assertEquals(2,projection.sleep().size());
    }
}
