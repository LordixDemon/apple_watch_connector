package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

/** Private app/root diagnostic channel. Payloads are opaque and never journaled or exposed via Companion IPC. */
final class NativeNearbyGattProbeWire {
    static final String COMMAND = "WATCH_NEARBY_PROTECTED_PROBE_V1:", EVENT = "WATCH_NEARBY_PROTECTED_RESULT_V1:";
    static final String CONVERSATION="WATCH_NEARBY_PROTECTED_CONVERSATION_V1:", NEXT="WATCH_NEARBY_CONTINUE_V1:";
    static final String BLUETOOTH_CONVERSATION="WATCH_NEARBY_BLUETOOTH_CONVERSATION_V1:";
    private static final int MAX = NativeNearbyGattExchange.MAX_DATA;
    private NativeNearbyGattProbeWire() { }

    static final class Request implements AutoCloseable {
        final UUID id, epoch;
        final long deadline;
        final boolean conversation,proximity;
        private final byte[] data;
        Request(UUID id, UUID epoch, long deadline, byte[] data) {
            this(id,epoch,deadline,data,false);
        }
        Request(UUID id,UUID epoch,long deadline,byte[] data,boolean conversation) {
            this(id,epoch,deadline,data,conversation,false);
        }
        Request(UUID id,UUID epoch,long deadline,byte[] data,boolean conversation,boolean proximity) {
            require(id); require(epoch);
            if(deadline<0 || data==null || data.length<2 || data.length>MAX || data[0]!=7 || proximity && !conversation)throw new IllegalArgumentException();
            this.id=id;this.epoch=epoch;this.deadline=deadline;this.data=data.clone();this.conversation=conversation;
            this.proximity=proximity;
        }
        byte[] data() { return data.clone(); }
        @Override public void close() { Arrays.fill(data,(byte)0); }
        @Override public String toString() { return "NativeNearbyProbe[valuesRedacted=true]"; }
    }
    static String command(Request request) {
        return (request.proximity?BLUETOOTH_CONVERSATION:request.conversation?CONVERSATION:COMMAND)+request.id+":"+request.epoch+":"+request.deadline+":"+Base64.getEncoder().encodeToString(request.data);
    }
    static boolean isRequest(String command) {
        return command!=null && (command.startsWith(COMMAND) || command.startsWith(CONVERSATION) || command.startsWith(BLUETOOTH_CONVERSATION));
    }
    static Request request(String command) {
        if(!isRequest(command) || command.length()>6000)throw new IllegalArgumentException();
        boolean proximity=command.startsWith(BLUETOOTH_CONVERSATION),conversation=proximity || command.startsWith(CONVERSATION);
        String[] parts=command.substring(proximity?BLUETOOTH_CONVERSATION.length():conversation?CONVERSATION.length():COMMAND.length()).split(":",-1);
        if(parts.length!=4)throw new IllegalArgumentException();
        byte[] data=Base64.getDecoder().decode(parts[3]);
        try { return new Request(UUID.fromString(parts[0]),UUID.fromString(parts[1]),Long.parseLong(parts[2]),data,conversation,proximity); }
        finally { Arrays.fill(data,(byte)0); }
    }
    static final class Continuation implements AutoCloseable {
        final UUID id,epoch;
        final int sequence;
        private final byte[] data;
        Continuation(UUID id,UUID epoch,int sequence,byte[] data) {
            require(id);require(epoch);
            if(sequence<1 || sequence>4 || data==null || data.length>MAX || data.length>0 && (data.length<2 || data[0]!=7))throw new IllegalArgumentException();
            this.id=id;this.epoch=epoch;this.sequence=sequence;this.data=data.clone();
        }
        byte[] data() { return data.clone(); }
        @Override public void close() { Arrays.fill(data,(byte)0); }
        @Override public String toString() { return "NativeNearbyContinuation[valuesRedacted=true]"; }
    }
    static String next(Continuation next) {
        return NEXT+next.id+":"+next.epoch+":"+next.sequence+":"+Base64.getEncoder().encodeToString(next.data);
    }
    static Continuation continuation(String command) {
        if(command==null || !command.startsWith(NEXT) || command.length()>6000)throw new IllegalArgumentException();
        String[] parts=command.substring(NEXT.length()).split(":",-1);
        if(parts.length!=4)throw new IllegalArgumentException();
        byte[] data=Base64.getDecoder().decode(parts[3]);
        try { return new Continuation(UUID.fromString(parts[0]),UUID.fromString(parts[1]),Integer.parseInt(parts[2]),data); }
        finally { Arrays.fill(data,(byte)0); }
    }
    static String event(Request request,String status,byte[] data) {
        byte[] code=status.getBytes(StandardCharsets.US_ASCII);
        if(!status.matches("NATIVE_NEARBY_[A-Z_0-9]{1,60}") || data==null || data.length>MAX)throw new IllegalArgumentException();
        byte[] wire=ByteBuffer.allocate(35+code.length+data.length)
                .putLong(request.id.getMostSignificantBits()).putLong(request.id.getLeastSignificantBits())
                .putLong(request.epoch.getMostSignificantBits()).putLong(request.epoch.getLeastSignificantBits())
                .put((byte)code.length).put(code).putShort((short)data.length).put(data).array();
        try { return EVENT+Base64.getEncoder().encodeToString(wire); } finally { Arrays.fill(wire,(byte)0); }
    }
    static Result result(String event, UUID id, UUID epoch) {
        if(event==null || !event.startsWith(EVENT) || event.length()>6000)throw new IllegalArgumentException();
        byte[] data=Base64.getDecoder().decode(event.substring(EVENT.length()));
        try {
            var in=ByteBuffer.wrap(data);
            if(in.remaining()<35 || !new UUID(in.getLong(),in.getLong()).equals(id)
                    || !new UUID(in.getLong(),in.getLong()).equals(epoch))throw new IllegalArgumentException();
            int length=in.get()&255;
            if(length>80 || in.remaining()<length+2)throw new IllegalArgumentException();
            byte[] code=new byte[length];in.get(code);String status=new String(code,StandardCharsets.US_ASCII);
            int size=in.getShort()&65535;
            if(!status.matches("NATIVE_NEARBY_[A-Z_0-9]{1,60}") || size>MAX || in.remaining()!=size)throw new IllegalArgumentException();
            byte[] payload=new byte[size];in.get(payload);
            return new Result(status,payload);
        } finally { Arrays.fill(data,(byte)0); }
    }
    record Result(String status,byte[] data) implements AutoCloseable {
        @Override public void close() { Arrays.fill(data,(byte)0); }
        @Override public String toString() { return "NativeNearbyResult[valuesRedacted=true]"; }
    }
    private static void require(UUID id) { if(id==null || id.version()!=4 || id.variant()!=2)throw new IllegalArgumentException(); }
}
