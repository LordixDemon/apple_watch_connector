package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Ordered protobuf fields for the native call relay and media negotiation. */
final class CallProtoWire {
    private static final int MAX_BYTES = 128 * 1024;

    private CallProtoWire() { }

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
    private static IllegalArgumentException malformed() {
        return new IllegalArgumentException("Malformed call relay protobuf");
    }
}
