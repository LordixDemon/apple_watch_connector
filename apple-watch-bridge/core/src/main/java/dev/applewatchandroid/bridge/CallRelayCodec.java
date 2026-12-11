package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

/** 21S71 CSDMessagingRelayMessage payloads for Phone Continuity data and native call sessions. */
final class CallRelayCodec {
    static final String TOPIC = "com.apple.private.alloy.phonecontinuity";
    static final String TELEPHONY_PROVIDER = "com.apple.coretelephony";
    static final String SNAPSHOT = "CALL_RELAY_STATE:";
    static final int MAX_BYTES = 32_768;
    static final int MEDIA_PREPARED_DIAL = 1; // Owned root-to-app event, never a native CSD message type.
    // Native TUCall statuses; these are not Android Call.STATE_* values.
    static final int ACTIVE=1, HELD=2, DIALING=3, INCOMING=4, DISCONNECTING=5, ENDED=6;
    record Call(UUID id, int state, String name, String number, String provider, String appName,
                boolean outgoing, long created, long connected, boolean hold, boolean dtmf, boolean muted) {
        Call {
            if (id==null || state<ACTIVE || state>ENDED || created<0 || connected<0) throw invalid();
            for (String value:List.of(name,number,provider,appName)) if(value.length()>256) throw invalid();
            if(provider.isBlank()) throw invalid();
        }
        Map<String,Object> dictionary() {
            return Map.ofEntries(Map.entry("id",id.toString()),Map.entry("state",(long)state),Map.entry("name",name),
                    Map.entry("number",number),Map.entry("provider",provider),Map.entry("app",appName),
                    Map.entry("outgoing",outgoing),Map.entry("created",created),Map.entry("connected",connected),
                    Map.entry("hold",hold),Map.entry("dtmf",dtmf),Map.entry("muted",muted));
        }
    }
    record Snapshot(boolean available, List<Call> calls) {
        Snapshot {
            calls=List.copyOf(calls);
            if(calls.size()>16 || !available && !calls.isEmpty()
                    || calls.stream().map(Call::id).distinct().count()!=calls.size()) throw invalid();
        }
        byte[] encode() {
            var encoded = new ArrayList<Map<String, Object>>(calls.size());
            for (Call call : calls) encoded.add(call.dictionary());
            return AppleBinaryPropertyList.encode(Map.of("available", available, "calls", encoded));
        }
        static Snapshot decode(byte[] bytes) {
            if(bytes==null || bytes.length>MAX_BYTES || !(AppleBinaryPropertyList.decode(bytes) instanceof Map<?,?> root)
                    || !(root.get("calls") instanceof List<?> list) || list.size()>16) throw invalid();
            var calls=new ArrayList<Call>();
            for(Object item:list) {
                if(!(item instanceof Map<?,?> m)) throw invalid();
                long state=integer(m,"state");if(state<ACTIVE || state>ENDED)throw invalid();
                calls.add(new Call(UUID.fromString(text(m,"id")),(int)state,text(m,"name"),
                        text(m,"number"),text(m,"provider"),text(m,"app"),bool(m,"outgoing"),integer(m,"created"),
                        integer(m,"connected"),bool(m,"hold"),bool(m,"dtmf"),bool(m,"muted")));
            }
            return new Snapshot(bool(root,"available"),calls);
        }
    }
    record Control(int type, UUID call, Boolean muted, Character digit) { }
    record Dial(UUID call,String number,long sent,boolean phoneAudio,String nativeId) { }
    static Dial dial(byte[] payload,long now) {
        if(payload==null || payload.length>MAX_BYTES)throw invalid();
        var p=CallProtoWire.Proto.parse(payload);
        if(p.integer(1,-1)!=2 || p.integer(6,1)!=1 || p.integer(39,0)!=0)throw invalid();
        String nativeId=p.text(2,"");
        UUID call=UUID.fromString(nativeId);
        if(!call.toString().equalsIgnoreCase(nativeId))throw invalid();
        byte[] handleBytes=p.bytes(33),providerBytes=p.bytes(38);
        if(handleBytes==null || providerBytes==null)throw invalid();
        var handle=CallProtoWire.Proto.parse(handleBytes);
        String number=handle.text(2,"");
        if(handle.integer(1,-1)!=2 || !number.matches("[+0-9(),;. -]{1,64}")
                || number.chars().noneMatch(Character::isDigit)
                || !number.equals(p.text(3,number))
                || !TELEPHONY_PROVIDER.equals(CallProtoWire.Proto.parse(providerBytes).text(1,"")))throw invalid();
        double sent=p.decimal(22,-1)*1000.0;
        if(sent<now-30_000.0 || sent>now+5_000.0)throw invalid();
        long phoneAudio=p.integer(24,0);if(phoneAudio<0 || phoneAudio>1)throw invalid();
        return new Dial(call,number,(long)sent,phoneAudio==1,nativeId);
    }
    static Control control(byte[] payload) {
        var fields=fields(payload);
        long valueType=number(fields,1,-1);if(valueType<0 || valueType>64)throw invalid();
        int type=(int)valueType;
        UUID call=null;
        if(fields.containsKey(2))call=UUID.fromString(string(fields,2));
        Boolean muted=null;Character digit=null;
        if(type==38) {
            long value=number(fields,40,0);if(value<0 || value>1)throw invalid();muted=value==1;
        }
        if(type==7) {
            String value=string(fields,9);
            if(value.length()!=1 || "0123456789*#ABCD".indexOf(value.charAt(0))<0)throw invalid();digit=value.charAt(0);
        }
        if(type!=28 && call==null)throw invalid();
        return new Control(type,call,muted,digit);
    }
    static byte[] commandPayload(String command) {
        if(!command.startsWith(SNAPSHOT) || command.length()>45_000)throw invalid();
        byte[] bytes=Base64.getDecoder().decode(command.substring(SNAPSHOT.length()));
        if(bytes.length>MAX_BYTES)throw invalid();return bytes;
    }
    static byte[] incoming(Call c,long now) {
        // The native session adds an audio offer only after Android's codec/redirection preflight.
        return message(1,now).text(2,c.id.toString()).text(4,c.provider).integer(6,1).integer(8,0)
                .text(13,c.name).integer(24,1).integer(25,0).bytes(32,model(c)).bytes(33,handle(c))
                .bytes(38,phoneProvider(c.appName)).integer(39,0).decimal(21,c.created/1000.0).data();
    }
    static byte[] change(int type,Call c,String nativeId,long now) {
        var p=message(type,now).text(2,nativeId);
        if(type==6)p.integer(10,1); // Native generic disconnected reason, not a claimed carrier cause.
        if(type==8 || type==17)p.bytes(32,model(c));
        if(type==39)p.integer(41,c.muted?1:0);
        return p.data();
    }
    static byte[] dialed(Call c,String nativeId,long now) {
        return message(3,now).text(2,nativeId).text(4,c.provider).integer(6,1)
                .text(13,c.name).bytes(32,model(c)).bytes(33,handle(c)).bytes(38,phoneProvider(c.appName))
                .integer(39,0).integer(24,1).integer(25,1).data();
    }
    static byte[] cancelDial(UUID call,long now) { return message(9,now).text(2,call.toString()).data(); }
    static byte[] dialFailed(String nativeId,long now) {
        return message(18,now).text(2,nativeId).integer(10,10).data();
    }
    static byte[] state(Snapshot snapshot,boolean reset,long now,Function<UUID,String> nativeId) {
        var p=message(reset?23:26,now);
        // ResetState creates missing Watch calls. An ended Android call may still be
        // present until onCallRemoved, or be the last snapshot after a failed dial.
        for(var c:snapshot.calls)if(!reset || c.state()!=ENDED)p.bytes(14,call(c,nativeId.apply(c.id())));
        return p.data();
    }
    static byte[] context(Snapshot snapshot,long now) {
        var p=message(33,now);
        if(snapshot.available)p.bytes(35,phoneProvider("Android"));
        return p.data();
    }
    private static Pb message(int type,long now) { return new Pb().integer(1,type).integer(18,3).decimal(22,now/1000.0); }
    private static byte[] call(Call c,String nativeId) {
        var p=new Pb().text(1,nativeId).integer(2,c.state).text(5,c.provider).integer(6,1).text(10,c.name)
                .integer(12,c.outgoing?1:0).integer(17,0).bytes(18,handle(c)).bytes(20,phoneProvider(c.appName))
                .integer(21,0).integer(22,c.muted?1:0).bytes(23,model(c));
        // CSDMessagingCall.dateConnected uses NSDate's reference date; envelope send times use Unix.
        if(c.connected>0)p.decimal(11,c.connected/1000.0-978_307_200.0);return p.data();
    }
    private static byte[] handle(Call c) { return new Pb().integer(1,2).text(2,c.number).data(); }
    private static byte[] model(Call c) { return new Pb().integer(1,c.hold?1:0).integer(2,0).integer(3,0).integer(4,c.dtmf?1:0).integer(7,0).data(); }
    private static byte[] phoneProvider(String name) {
        // Watch10 NPHCall classifies custom providers as Hosting, not phone relay.
        // Android Telecom is our one remote phone adapter; labels and scoped call IDs retain the source.
        return new Pb().text(1,TELEPHONY_PROVIDER).text(2,name).integer(4,1).integer(5,1).integer(6,1).integer(7,0).integer(8,0).integer(13,2).data();
    }
    private static String text(Map<?,?> m,String key) { if(!(m.get(key) instanceof String v) || v.length()>256)throw invalid();return v; }
    private static long integer(Map<?,?> m,String key) { if(!(m.get(key) instanceof Long v))throw invalid();return v; }
    private static boolean bool(Map<?,?> m,String key) { if(!(m.get(key) instanceof Boolean v))throw invalid();return v; }
    private record Field(int wire,long value,byte[] bytes) { }
    private static Map<Integer,Field> fields(byte[] bytes) {
        if(bytes==null || bytes.length>MAX_BYTES)throw invalid();
        var in=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);var result=new HashMap<Integer,Field>();int count=0;
        while(in.hasRemaining()) {
            long tag=varint(in);if(tag<8 || tag>0xffff_ffffL || ++count>96)throw invalid();
            int wire=(int)tag&7;long value=0;byte[] data=null;
            if(wire==0)value=varint(in);
            else if(wire==1 && in.remaining()>=8)value=in.getLong();
            else if(wire==5 && in.remaining()>=4)value=in.getInt();
            else if(wire==2) {
                long length=varint(in);if(length<0 || length>in.remaining())throw invalid();data=new byte[(int)length];in.get(data);
            } else throw invalid();
            int field=(int)(tag>>>3);
            // Only consumed control fields are singular; unknown repeated extension fields remain skippable.
            if(field==1 || field==2 || field==9 || field==40)
                if(result.put(field,new Field(wire,value,data))!=null)throw invalid();
        }
        return result;
    }
    private static long number(Map<Integer,Field> fields,int tag,long fallback) {
        var f=fields.get(tag);if(f==null)return fallback;if(f.wire!=0)throw invalid();return f.value;
    }
    private static String string(Map<Integer,Field> fields,int tag) {
        var f=fields.get(tag);if(f==null || f.wire!=2 || f.bytes.length>512)throw invalid();
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(f.bytes)).toString();}
        catch(CharacterCodingException invalid){throw invalid();}
    }
    private static long varint(ByteBuffer in) {
        long value=0;
        for(int i=0;i<10;i++) { if(!in.hasRemaining())throw invalid();int b=in.get()&255;
            if(i==9 && (b&254)!=0)throw invalid();value|=(long)(b&127)<<(7*i);if((b&128)==0)return value; }
        throw invalid();
    }
    private static final class Pb {
        private final ByteArrayOutputStream out=new ByteArrayOutputStream();
        Pb integer(int tag,long value) { write((long)tag<<3);write(value);return this; }
        Pb bytes(int tag,byte[] data) { write(((long)tag<<3)|2);write(data.length);out.writeBytes(data);return this; }
        Pb text(int tag,String text) { return bytes(tag,text.getBytes(StandardCharsets.UTF_8)); }
        Pb decimal(int tag,double value) { write(((long)tag<<3)|1);out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array());return this; }
        void write(long value) { while((value&~127L)!=0) {out.write(((int)value&127)|128);value>>>=7;}out.write((int)value); }
        byte[] data() { return out.toByteArray(); }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native call relay message"); }
}
