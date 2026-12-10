package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Bounded keychain protobuf fields; bytes remain opaque until their owning schema validates them. */
final class AppleKeychainWire {
    private static final int MAX=2*1024*1024;
    final ByteArrayOutputStream out=new ByteArrayOutputStream();final byte[] input;int offset;
    AppleKeychainWire(){input=null;}AppleKeychainWire(byte[] input){if(input==null || input.length>MAX)throw invalid();this.input=input;}
    AppleKeychainWire text(int field,String value){return data(field,value.getBytes(StandardCharsets.UTF_8));}
    AppleKeychainWire number(int field,long value){varint(out,(long)field<<3);varint(out,value);return this;}
    AppleKeychainWire data(int field,byte[] value){varint(out,((long)field<<3)|2);varint(out,value.length);out.writeBytes(value);return this;}
    byte[] bytes(){return out.toByteArray();}
    static void varint(ByteArrayOutputStream out,long value){do{int next=(int)value&127;value>>>=7;out.write(next|(value!=0?128:0));}while(value!=0);}
    long varint(){long value=0;for(int i=0;i<10;i++){if(offset==input.length)throw invalid();int next=input[offset++]&255;
            if(i==9 && (next&254)!=0)throw invalid();value|=(long)(next&127)<<(i*7);if((next&128)==0)return value;}throw invalid();}
    static Map<Integer,List<Object>> fields(byte[] bytes){var result=new HashMap<Integer,List<Object>>();var reader=new AppleKeychainWire(bytes);int count=0;
        try {while(reader.offset<bytes.length){long tag=reader.varint();if(++count>4096 || tag<8 || tag>0xffffffffL)throw invalid();
            int field=(int)(tag>>>3),wire=(int)tag&7;Object value;
            if(wire==0)value=reader.varint();else{long length=wire==2?reader.varint():wire==1?8:wire==5?4:-1;
                if(length<0 || length>bytes.length-reader.offset)throw invalid();value=Arrays.copyOfRange(bytes,reader.offset,reader.offset+(int)length);reader.offset+=(int)length;}
            if(wire==1 || wire==5)value=Boolean.FALSE;
            result.computeIfAbsent(field,k->new ArrayList<>()).add(value);}
        return result;}catch(RuntimeException failure){IdsMessageProtectionIdentity.wipeValues(result);throw failure;}}
    static byte[] data(Map<Integer,List<Object>> fields,int field){var values=fields.get(field);if(values==null || values.size()!=1 || !(values.get(0) instanceof byte[] value))throw invalid();return value;}
    static long number(Map<Integer,List<Object>> fields,int field){var values=fields.get(field);if(values==null || values.size()!=1 || !(values.get(0) instanceof Long value))throw invalid();return value;}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid encrypted-data recovery response");}
}
