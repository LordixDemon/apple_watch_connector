package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** watchOS 10 MediaRemote v2 dictionaries and native MRP messages. No media is persisted. */
final class NowPlayingCodec {
    static final String TOPIC = "com.apple.private.alloy.mediaremote.v2";
    static final String SNAPSHOT = "NOW_PLAYING_STATE:";
    static final String RESULT = "NOW_PLAYING_RESULT:";
    static final int MAX_BYTES = 128 * 1024;
    static final int MAX_ARTWORK = 64 * 1024;
    static final int VOLUME = 1000; // Local IPC command; native volume is MRP message 51.

    record State(String playerId, String bundle, String appName, String title, String artist, String album,
                 long durationMs, long positionMs, double rate, double timestamp,
                 List<Long> commands, int repeat, int shuffle, double volume, byte[] artwork) {
        State {
            for (String value : List.of(playerId, bundle, appName, title, artist, album)) {
                if (value.length() > 512 || value.indexOf('\0') >= 0) throw malformed();
            }
            if (!playerId.isEmpty()) UUID.fromString(playerId);
            if (durationMs < 0 || positionMs < 0 || !Double.isFinite(rate) || Math.abs(rate) > 32
                    || !Double.isFinite(timestamp) || timestamp < 0 || !Double.isFinite(volume)
                    || volume < -1 || volume > 1 || repeat < 0 || repeat > 3 || shuffle < 0 || shuffle > 3
                    || commands.size() > 20 || commands.stream().anyMatch(c -> !supportedCommand(c.intValue()))
                    || artwork.length > MAX_ARTWORK) throw malformed();
            commands = List.copyOf(commands); artwork = artwork.clone();
        }
        @Override public byte[] artwork() { return artwork.clone(); }
        boolean present() { return !playerId.isEmpty(); }
        int processIdentifier() {
            // Remote wire identity for this Android media session, not an iOS/Linux process lookup.
            return present()?Math.max(1,UUID.fromString(playerId).hashCode()&Integer.MAX_VALUE):0;
        }
        static State empty() { return new State("", "", "", "", "", "", 0, 0, 0, 0, List.of(), 0, 0, -1, new byte[0]); }
        byte[] encode() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("player", playerId); map.put("bundle", bundle); map.put("app", appName);
            map.put("title", title); map.put("artist", artist); map.put("album", album);
            map.put("duration", durationMs); map.put("position", positionMs); map.put("rate", rate);
            map.put("timestamp", timestamp); map.put("commands", commands); map.put("repeat", (long) repeat);
            map.put("shuffle", (long) shuffle); map.put("volume", volume); map.put("artwork", artwork);
            return AppleBinaryPropertyList.encode(map);
        }
        static State decode(byte[] data) {
            Map<?, ?> map = dictionary(data);
            if (!(map.get("commands") instanceof List<?> list)) throw malformed();
            List<Long> commands = new ArrayList<>(list.size());
            for (Object item : list) {
                if (!(item instanceof Long c)) throw malformed();
                commands.add(c);
            }
            return new State(string(map,"player"), string(map,"bundle"), string(map,"app"), string(map,"title"),
                    string(map,"artist"), string(map,"album"), integer(map,"duration"), integer(map,"position"),
                    number(map,"rate"), number(map,"timestamp"), commands, Math.toIntExact(integer(map,"repeat")),
                    Math.toIntExact(integer(map,"shuffle")), number(map,"volume"), bytes(map,"artwork"));
        }
    }

    static boolean samePlayback(State a,State b) {
        if(a==null || !a.playerId.equals(b.playerId) || !a.bundle.equals(b.bundle) || !a.appName.equals(b.appName)
                || !a.title.equals(b.title) || !a.artist.equals(b.artist) || !a.album.equals(b.album)
                || a.durationMs!=b.durationMs || a.rate!=b.rate || !a.commands.equals(b.commands)
                || a.repeat!=b.repeat || a.shuffle!=b.shuffle || a.volume!=b.volume
                || !Arrays.equals(a.artwork,b.artwork) || b.timestamp<a.timestamp)return false;
        // Watch extrapolates progress from rate and timestamp; refresh seeks, not ordinary position callbacks.
        double expected=a.positionMs+(b.timestamp-a.timestamp)*1000*a.rate;
        if(a.durationMs>0)expected=Math.min(a.durationMs,expected);
        return Math.abs(b.positionMs-Math.max(0,expected))<2000;
    }
    static boolean sameItem(State a,State b) {
        return a.playerId.equals(b.playerId) && a.title.equals(b.title)
                && a.artist.equals(b.artist) && a.album.equals(b.album);
    }
    static boolean supportedCommand(int command) {
        return switch (command) { case 1, 2, 3, 4, 5, 6, 7, 8, 18, 19, 45, 46, 47, VOLUME -> true; default -> false; };
    }
    static byte[] commandPayload(String command, String prefix) {
        if (!command.startsWith(prefix)) throw malformed();
        String encoded = command.substring(prefix.length());
        if (encoded.isEmpty() || encoded.length() > 175_000) throw malformed();
        byte[] decoded = java.util.Base64.getDecoder().decode(encoded);
        if (decoded.length > MAX_BYTES) throw malformed();
        return decoded;
    }
    static Map<?, ?> dictionary(byte[] data) {
        if (data == null || data.length > MAX_BYTES || !(AppleBinaryPropertyList.decode(data) instanceof Map<?, ?> map)
                || map.size() > 24) throw malformed();
        return map;
    }
    static String string(Map<?, ?> map, String key) {
        if (!(map.get(key) instanceof String s) || s.length() > 512) throw malformed();
        return s;
    }
    static long integer(Map<?, ?> map, String key) {
        if (!(map.get(key) instanceof Long value)) throw malformed();
        return value;
    }
    static double number(Map<?, ?> map, String key) {
        if (!(map.get(key) instanceof Number value) || !Double.isFinite(value.doubleValue())) throw malformed();
        return value.doubleValue();
    }
    static byte[] bytes(Map<?, ?> map, String key) {
        if (!(map.get(key) instanceof byte[] value)) throw malformed();
        return value;
    }

    // The 21S71 writers use these fields; float/double field tags are passed in w1, other tags in w2.
    static byte[] deviceInfo(CompanionProtocolProfile profile, String uid) {
        return new Pb().text(1,uid).text(2,"Android").text(3,"Android phone").text(4,profile.build)
                .text(5,"dev.applewatchandroid.bridge").integer(7,1).integer(8,140)
                .integer(9,0).integer(10,0).integer(11,1).text(19,uid).integer(21,1)
                .integer(22,1).text(26,groupUid(uid)).integer(29,1).text(39,profile.model).data();
    }
    private static String groupUid(String uid) {
        // Native phone export keeps groupUID distinct from its device/primary UID.
        return UUID.nameUUIDFromBytes(("awc-now-playing-group-v1/"+uid.toLowerCase(java.util.Locale.ROOT))
                .getBytes(StandardCharsets.US_ASCII)).toString().toUpperCase(java.util.Locale.ROOT);
    }

    static byte[] outputDevices(CompanionProtocolProfile profile, String uid, byte[] configuration) {
        Pb reply = new Pb().bytes(1,outputDeviceDescriptor(profile, uid));
        if (configuration != null) reply.bytes(2,configuration);
        return reply.data(); // DiscoveryUpdateOutputDevices, MRP type109/field91.
    }
    static byte[] syncOutputDevices(CompanionProtocolProfile profile, String uid) {
        byte[] descriptor=outputDeviceDescriptor(profile, uid);
        // 21S71 MRSyncOutputDevicesMessage fills both legacy and cluster-aware device arrays.
        return new Pb().bytes(1,descriptor).bytes(3,descriptor).data();
    }
    static byte[] activePhoneEndpoint(String uid) {
        // 21S71 remote server forwards its local WHAIdentifier as UserSelected (type 0).
        // Watch's receiver applies this as paired-device sync, independently of audio transport.
        byte[] request=new Pb().text(1,uid).integer(2,0).text(3,"Android phone player")
                .integer(4,0).integer(5,0).data();
        return new Pb().bytes(1,request).data();
    }
    private static byte[] outputDeviceDescriptor(CompanionProtocolProfile profile, String uid) {
        return new Pb().text(1,"Android").text(2,uid).text(3,groupUid(uid)).text(4,profile.model).text(43,uid)
                .integer(7,1).integer(8,1).integer(10,4).integer(14,0)
                .integer(25,1).integer(28,1).integer(50,1).integer(56,1).integer(57,3).data();
    }
    static byte[] playerPath(State state) {
        byte[] client = new Pb().integer(1,state.processIdentifier()).text(2,state.bundle).integer(5,state.present()?1:0).text(7,state.appName).data();
        byte[] player = new Pb().text(1,"MediaRemote-DefaultPlayer").text(2,state.appName).data();
        return new Pb().bytes(2,client).bytes(3,player).data();
    }
    static byte[] setClient(State state) {
        return new Pb().bytes(1,new Pb().integer(1,state.processIdentifier()).text(2,state.bundle)
                .integer(5,state.present()?1:0).text(7,state.appName).data()).data();
    }
    static byte[] commandResult(State state,String commandId,boolean success) {
        int sendError=success?0:6, statusCode=success?0:1;
        // MRSendCommandResultStatus.statusWithCode:error: uses statusType 3.
        byte[] status=new Pb().integer(1,statusCode).integer(2,3).data();
        byte[] result=new Pb().bytes(1,playerPath(state)).integer(2,sendError).bytes(3,status).data();
        // MRP type 2 contains _MRSendCommandResultMessageProtobuf, not the nested result itself.
        Pb message=new Pb().integer(1,sendError).integer(2,statusCode).bytes(6,result);
        if(!commandId.isEmpty())message.text(4,commandId);
        return message.data();
    }
    static byte[] setState(State s, byte[] queueRequest) {
        return setState(s,queueRequest,true);
    }
    static byte[] setState(State s, byte[] queueRequest,boolean includeArtwork) {
        Pb info = new Pb().text(1,s.album).text(2,s.artist).decimal(3,s.durationMs/1000.0)
                .decimal(4,s.positionMs/1000.0).floating(5,(float)s.rate).integer(6,s.repeat)
                .integer(7,s.shuffle).decimal(8,s.timestamp).text(9,s.title);
        Pb commands = new Pb();
        for (long command : s.commands) {
            if (command == VOLUME) continue;
            commands.bytes(1,new Pb().integer(1,command).integer(2,1)
                    .integer(10,s.repeat).integer(11,s.shuffle).integer(16,command == 45 ? 1 : 0).data());
        }
        Pb queue = new Pb().integer(1,0).bytes(2,contentItem(s,includeArtwork)).bytes(5,playerPath(s));
        if (queueRequest != null) {
            String requestId = Proto.parse(queueRequest).text(11, "");
            if (!requestId.isEmpty()) queue.text(4,requestId);
        }
        Pb state = new Pb().bytes(1,info.data()).bytes(2,commands.data()).bytes(3,queue.data())
                .text(4,s.bundle).text(5,s.appName).integer(6,s.present() ? s.rate == 0 ? 2 : 1 : 3)
                .bytes(9,playerPath(s)).decimal(11,s.timestamp);
        if (queueRequest != null) state.bytes(10,queueRequest);
        return state.data();
    }
    static byte[] updateContentItem(State s) {
        return new Pb().bytes(1,contentItem(s,true)).bytes(2,playerPath(s)).data();
    }
    private static byte[] contentItem(State s,boolean includeArtwork) {
        String itemId = UUID.nameUUIDFromBytes((s.playerId+"/"+s.title+"/"+s.album+"/"+s.artist)
                .getBytes(StandardCharsets.UTF_8)).toString();
        Pb metadata = new Pb().text(1,s.title).text(6,s.album).text(7,s.artist)
                .decimal(14,s.durationMs/1000.0).decimal(35,s.positionMs/1000.0).floating(39,(float)s.rate)
                .decimal(74,s.timestamp).integer(19,s.artwork.length > 0 ? 1 : 0).text(31,"image/jpeg")
                .text(80,itemId);
        int[] size=jpegDimensions(s.artwork);
        // Native MRContentItem's legacy artworkData field needs metadata width77/height78.
        if(size[0]>0 && size[1]>0)metadata.integer(77,size[0]).integer(78,size[1]);
        Pb item = new Pb().text(1,itemId).bytes(2,metadata.data());
        if(includeArtwork && s.artwork.length>0)item.bytes(3,s.artwork);
        return item.data();
    }
    static int[] jpegDimensions(byte[] image) {
        if(image.length<4 || (image[0]&255)!=255 || (image[1]&255)!=216)return new int[]{0,0};
        int position=2;
        while(position+4<=image.length && (image[position]&255)==255) {
            while(position+1<image.length && (image[position+1]&255)==255)position++;
            if(position+4>image.length)break;
            int marker=image[position+1]&255;
            if(marker==217 || marker==218)break;
            int length=(image[position+2]&255)<<8 | image[position+3]&255;
            if(length<2 || position+2+length>image.length)break;
            if((marker==192 || marker==194) && length>=8)
                return new int[]{(image[position+7]&255)<<8 | image[position+8]&255,
                        (image[position+5]&255)<<8 | image[position+6]&255};
            position+=2+length;
        }
        return new int[]{0,0};
    }
    static byte[] protocol(int type, int field, byte[] payload, String identifier) {
        Pb message = new Pb().integer(1,type).text(85,UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT));
        if (identifier != null && !identifier.isEmpty()) message.text(2,identifier);
        if (payload != null) message.bytes(field,payload);
        return message.data();
    }
    static byte[] frame(byte[] protobuf) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        varint(out,protobuf.length); out.writeBytes(protobuf); return out.toByteArray();
    }
    record Field(int tag, int wire, long value, byte[] bytes) { }
    static final class Proto {
        final List<Field> fields = new ArrayList<>();
        static Proto parse(byte[] data) {
            if (data.length > MAX_BYTES) throw malformed();
            ByteBuffer input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            Proto p = new Proto();
            while (input.hasRemaining()) {
                long tag = varint(input);
                if (tag < 8 || tag > 0xffff_ffffL || p.fields.size() >= 256) throw malformed();
                int wire = (int)tag & 7; long value = 0; byte[] bytes = null;
                if (wire == 0) value = varint(input);
                else if (wire == 1 && input.remaining() >= 8) value = input.getLong();
                else if (wire == 5 && input.remaining() >= 4) value = input.getInt() & 0xffff_ffffL;
                else if (wire == 2) {
                    long length = varint(input);
                    if (length < 0 || length > input.remaining()) throw malformed();
                    bytes = new byte[(int)length]; input.get(bytes);
                } else throw malformed();
                p.fields.add(new Field((int)(tag >>> 3),wire,value,bytes));
            }
            return p;
        }
        Field field(int tag) {
            Field result = null;
            for (Field f : fields) if (f.tag == tag) { if (result != null) throw malformed(); result = f; }
            return result;
        }
        long integer(int tag, long fallback) { Field f=field(tag); if(f==null)return fallback; if(f.wire!=0)throw malformed();return f.value; }
        byte[] bytes(int tag) { Field f=field(tag);if(f==null)return null;if(f.wire!=2)throw malformed();return f.bytes.clone(); }
        String text(int tag, String fallback) { byte[] b=bytes(tag);if(b==null)return fallback;if(b.length>512)throw malformed();return new String(b,StandardCharsets.UTF_8); }
        double decimal(int tag, double fallback) {
            Field f=field(tag);if(f==null)return fallback;
            double v=f.wire==1?Double.longBitsToDouble(f.value):f.wire==5?Float.intBitsToFloat((int)f.value):Double.NaN;
            if(!Double.isFinite(v))throw malformed();return v;
        }
    }
    static final class Pb {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        Pb integer(int field,long value) { varint(out,(long)field<<3);varint(out,value);return this; }
        Pb bytes(int field,byte[] value) { varint(out,((long)field<<3)|2);varint(out,value.length);out.writeBytes(value);return this; }
        Pb text(int field,String value) { return bytes(field,value.getBytes(StandardCharsets.UTF_8)); }
        Pb decimal(int field,double value) { varint(out,((long)field<<3)|1);out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array());return this; }
        Pb floating(int field,float value) { varint(out,((long)field<<3)|5);out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array());return this; }
        byte[] data() { return out.toByteArray(); }
    }
    static void varint(ByteArrayOutputStream out,long value) {
        while ((value & ~127L)!=0) { out.write(((int)value&127)|128);value>>>=7; }out.write((int)value);
    }
    static long varint(ByteBuffer input) {
        long v=0;
        for(int i=0;i<10;i++) {
            if(!input.hasRemaining())throw malformed();int b=input.get()&255;
            if(i==9 && (b&254)!=0)throw malformed();v|=(long)(b&127)<<(7*i);
            if((b&128)==0)return v;
        }
        throw malformed();
    }
    static IllegalArgumentException malformed() { return new IllegalArgumentException("Malformed Now Playing message"); }
}
