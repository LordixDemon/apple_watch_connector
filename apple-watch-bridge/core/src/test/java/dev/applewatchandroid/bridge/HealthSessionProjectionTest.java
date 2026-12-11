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
            assertNull(workout.indoor());
            assertNull(workout.swimmingLocationType());
        }
    }
    @Test public void workoutProjectionCarriesIndoorAndSwimmingLocationMetadata() {
        byte[] id1 = new byte[16]; id1[15] = 2;
        byte[] indoorPair = join(blob(1, "HKIndoorWorkout".getBytes(java.nio.charset.StandardCharsets.UTF_8)), number(4, 1));
        byte[] runSample = join(blob(1, join(blob(1, id1), blob(2, blob(1, indoorPair)))),
                number(2, NativeHealthTypeCatalog.CODE_WORKOUT), real(3, 700000000), real(4, 700001800));
        byte[] runWire = blob(5, join(blob(1, runSample), number(2, 37), real(4, 1800)));

        byte[] id2 = new byte[16]; id2[15] = 3;
        byte[] swimPair = join(blob(1, "HKSwimmingLocationType".getBytes(java.nio.charset.StandardCharsets.UTF_8)), number(4, 2));
        byte[] swimSample = join(blob(1, join(blob(1, id2), blob(2, blob(1, swimPair)))),
                number(2, NativeHealthTypeCatalog.CODE_WORKOUT), real(3, 700002000), real(4, 700003800));
        byte[] swimWire = blob(5, join(blob(1, swimSample), number(2, 46), real(4, 1800), real(10, 520), real(11, 3)));

        byte[] id3 = new byte[16]; id3[15] = 4;
        byte[] badSwimPair = join(blob(1, "HKSwimmingLocationType".getBytes(java.nio.charset.StandardCharsets.UTF_8)), number(4, 9));
        byte[] badSwimSample = join(blob(1, join(blob(1, id3), blob(2, blob(1, badSwimPair)))),
                number(2, NativeHealthTypeCatalog.CODE_WORKOUT), real(3, 700004000), real(4, 700005800));
        byte[] badSwimWire = blob(5, join(blob(1, badSwimSample), number(2, 46), real(4, 1800)));

        var projection = new HealthSessionProjection("23S620", NOW);
        try (var r1 = HealthObservationRecord.decode("WORKOUT",
                ByteBuffer.allocate(runWire.length + 8).putInt(5).putInt(0).put(runWire).array());
             var r2 = HealthObservationRecord.decode("WORKOUT",
                ByteBuffer.allocate(swimWire.length + 8).putInt(5).putInt(0).put(swimWire).array());
             var r3 = HealthObservationRecord.decode("WORKOUT",
                ByteBuffer.allocate(badSwimWire.length + 8).putInt(5).putInt(0).put(badSwimWire).array())) {
            assertEquals(Boolean.TRUE, r1.workoutSummary().indoor());
            assertNull(r1.workoutSummary().swimmingLocationType());
            assertEquals(Integer.valueOf(2), r2.workoutSummary().swimmingLocationType());
            assertEquals(Double.valueOf(520.0), r2.workoutSummary().totalSwimmingStrokeCount());
            assertEquals(Double.valueOf(3.0), r2.workoutSummary().totalFlightsClimbed());
            assertNull(r3.workoutSummary().swimmingLocationType());
            projection.add(r1);
            projection.add(r2);
            projection.add(r3);
        }
        var workouts = projection.workouts();
        assertEquals(3, workouts.size());
        assertEquals(37, workouts.get(0).activity());
        assertEquals(Boolean.TRUE, workouts.get(0).indoor());
        assertNull(workouts.get(0).swimmingLocationType());
        assertEquals(46, workouts.get(1).activity());
        assertNull(workouts.get(1).indoor());
        assertEquals(Integer.valueOf(2), workouts.get(1).swimmingLocationType());
        assertEquals(46, workouts.get(2).activity());
        assertNull(workouts.get(2).swimmingLocationType());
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
    @Test public void mindfulnessSessionsProjectValidIntervalsAndRespectTombstones() {
        byte[] id1 = ByteBuffer.allocate(16).putLong(2).putLong(1).array();
        byte[] id2 = ByteBuffer.allocate(16).putLong(2).putLong(2).array();
        byte[] idZeroLen = ByteBuffer.allocate(16).putLong(2).putLong(3).array();
        byte[] s1 = join(blob(1, blob(1, id1)), number(2, NativeHealthTypeCatalog.CODE_MINDFUL_SESSION),
                real(3, 700000000), real(4, 700000300));
        byte[] w1 = blob(3, join(blob(1, s1), number(2, 0)));
        byte[] s2 = join(blob(1, blob(1, id2)), number(2, NativeHealthTypeCatalog.CODE_MINDFUL_SESSION),
                real(3, 700000400), real(4, 700000700));
        byte[] w2 = blob(3, join(blob(1, s2), number(2, 0)));
        byte[] del2 = blob(9, join(blob(1, s2)));
        byte[] sZero = join(blob(1, blob(1, idZeroLen)), number(2, NativeHealthTypeCatalog.CODE_MINDFUL_SESSION),
                real(3, 700000800), real(4, 700000800));
        byte[] wZero = blob(3, join(blob(1, sZero), number(2, 0)));

        var projection = new HealthSessionProjection("23S620", NOW);
        try (var r1 = HealthObservationRecord.decode("CATEGORY", ByteBuffer.allocate(w1.length + 8).putInt(3).putInt(0).put(w1).array());
             var r2 = HealthObservationRecord.decode("CATEGORY", ByteBuffer.allocate(w2.length + 8).putInt(3).putInt(0).put(w2).array());
             var d2 = HealthObservationRecord.decode("DELETED", ByteBuffer.allocate(del2.length + 8).putInt(9).putInt(0).put(del2).array());
             var rZero = HealthObservationRecord.decode("CATEGORY", ByteBuffer.allocate(wZero.length + 8).putInt(3).putInt(0).put(wZero).array())) {
            projection.add(r1);
            projection.add(r2);
            projection.add(d2);
            projection.add(rZero);
        }
        assertEquals(1, projection.mindfulness().size());
        var session = projection.mindfulness().get(0);
        assertEquals(300_000L, session.end() - session.start());
        assertFalse(session.toString().contains("700000"));
    }
}
