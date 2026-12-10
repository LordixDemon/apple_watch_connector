package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

/** Native final outgoing Changes session + NanoSyncStatus (initial or incremental with anchors). */
final class NativeHealthInitialChangesCodec {
    static final int STATUS_CONTINUE = 1;
    static final int STATUS_CHANGES_REQUESTED = 4;
    static final int PRIORITY_DEFAULT = 0;
    static final int PRIORITY_URGENT = 2;

    private NativeHealthInitialChangesCodec() { }
    /** A Watch response may include its child sync identity; read-only status inspection never adopts it. */
    static boolean statusOnly(NativeHealthSyncCodec.Envelope envelope) {
        return envelope.has(8) && !envelope.has(7) && !envelope.has(9);
    }
    static byte[] encode(HealthChangesSessionStore.State state) {
        return encodeWithAnchors(state, null, STATUS_CHANGES_REQUESTED, PRIORITY_DEFAULT);
    }
    static byte[] encodeWithAnchors(HealthChangesSessionStore.State state,
                                    Map<Long, Long> anchors, int statusCode) {
        return encodeWithAnchors(state, anchors, statusCode, PRIORITY_DEFAULT);
    }
    static byte[] encodeWithAnchors(HealthChangesSessionStore.State state,
                                    Map<Long, Long> anchors, int statusCode, int priority) {
        if(state.phase()!=HealthChangesSessionStore.Phase.PREPARED)throw new IllegalArgumentException("Changes not durably prepared");
        if(statusCode!=STATUS_CONTINUE && statusCode!=STATUS_CHANGES_REQUESTED)
            throw new IllegalArgumentException("Unsupported Health sync status code");
        if(priority < 0 || priority > 255)
            throw new IllegalArgumentException("Invalid Health sync priority");
        var changes=new ByteArrayOutputStream();bytes(changes,2,uuid(state.session()));
        varint(changes,(3<<3)|1);long bits=Double.doubleToRawLongBits(state.startDate());
        for(int i=0;i<8;i++)changes.write((int)(bits>>>(8*i))&255);
        number(changes,5,2); // Native ChangeSet.Finished, not completion of incoming data.
        var status=new ByteArrayOutputStream();
        number(status,1,statusCode);
        if(anchors!=null && !anchors.isEmpty()) {
            for(Map.Entry<Long,Long> e:anchors.entrySet()) {
                Long entityId=e.getKey(), anchorVal=e.getValue();
                if(entityId==null || entityId<=0 || anchorVal==null || anchorVal<0)continue;
                var entityMsg=new ByteArrayOutputStream();
                number(entityMsg,2,entityId);
                var anchorMsg=new ByteArrayOutputStream();
                Integer legacyObjectType=legacyObjectTypeForEntity(entityId);
                if(legacyObjectType!=null)number(anchorMsg,1,legacyObjectType);
                number(anchorMsg,2,anchorVal);
                bytes(anchorMsg,3,entityMsg.toByteArray());
                bytes(status,2,anchorMsg.toByteArray());
            }
        }
        var frame=new ByteArrayOutputStream();frame.write(2);frame.write(0);frame.write(priority & 0xff);
        number(frame,2,state.identity().version());bytes(frame,3,uuid(state.identity().persistent()));bytes(frame,4,uuid(state.identity().health()));
        bytes(frame,7,changes.toByteArray());bytes(frame,8,status.toByteArray());return frame.toByteArray();
    }
    /** Matches Apple's -[HDCodableNanoSyncStatus setAnchor:forSyncEntity:] legacy objectType field. */
    private static Integer legacyObjectTypeForEntity(long entityId) {
        return switch((int)entityId) {
            case 1 -> 4;   // ActivityCache
            case 2 -> 1;   // Category
            case 4 -> 2;   // Quantity
            case 5 -> 3;   // Workout
            case 11 -> 10; // Source
            case 13 -> 12; // Device
            case 16 -> 16; // Unprotected Defaults
            case 17 -> 17; // Protected Defaults
            case 18 -> 18; // LocationSeries
            case 19 -> 19; // Deleted Samples
            default -> null;
        };
    }
    private static byte[] uuid(UUID value) { return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array(); }
    private static void bytes(ByteArrayOutputStream out,int field,byte[] value) {
        try { varint(out,(field<<3)|2);varint(out,value.length);out.writeBytes(value); }
        finally { Arrays.fill(value,(byte)0); }
    }
    private static void number(ByteArrayOutputStream out,int field,long value) { varint(out,field<<3);varint(out,value); }
    private static void varint(ByteArrayOutputStream out,long value) {
        while((value&~0x7fL)!=0) { out.write((int)value&0x7f|0x80);value>>>=7; }out.write((int)value);
    }
}
