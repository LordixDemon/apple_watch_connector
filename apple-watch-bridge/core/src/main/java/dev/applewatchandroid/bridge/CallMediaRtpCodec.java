package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.util.*;

/** Native 24 kHz Opus/RTP clock with VCPacketBundler framing inside each RTP payload. */
final class CallMediaRtpCodec {
    record Audio(byte[] bytes,long presentationUs) implements AutoCloseable {
        @Override public void close() { Arrays.fill(bytes,(byte)0); }
    }
    private final long localSsrc,remoteSsrc,timestampBase;
    private int sequence,lastReceived=-1;
    private long lastTimestamp,elapsedTicks;
    private long previousDurationUs;
    private int observedClockRate;
    private boolean first=true;
    CallMediaRtpCodec(long localSsrc,long remoteSsrc,int sequence,long timestampBase) {
        if(localSsrc<0 || localSsrc>0xffff_ffffL || remoteSsrc<0 || remoteSsrc>0xffff_ffffL
                || sequence<0 || sequence>65535 || timestampBase<0 || timestampBase>0xffff_ffffL)throw invalid();
        this.localSsrc=localSsrc;this.remoteSsrc=remoteSsrc;this.sequence=sequence;this.timestampBase=timestampBase;
    }
    byte[] encode(byte[] opus,long presentationUs) {
        if(presentationUs<0)throw invalid();
        byte[] framed=CallMediaPacketCodec.encode(opus),packet=new byte[12+framed.length];
        ByteBuffer.wrap(packet).put((byte)0x80).put((byte)(119|(first?128:0))).putShort((short)sequence)
                .putInt((int)(timestampBase+presentationUs*24/1000)).putInt((int)localSsrc).put(framed);
        Arrays.fill(framed,(byte)0);
        first=false;sequence=(sequence+1)&65535;return packet;
    }
    List<Audio> decode(byte[] packet) {
        if(packet==null || packet.length<12 || packet.length>1200 || (packet[0]&0xc0)!=0x80)throw invalid();
        if((packet[1]&127)!=119)return List.of(); // RTCP and comfort noise are not Opus frames.
        int start=12+4*(packet[0]&15),end=packet.length;
        if(start>end || Integer.toUnsignedLong(ByteBuffer.wrap(packet,8,4).getInt())!=remoteSsrc)throw invalid();
        if((packet[0]&16)!=0) {
            if(start+4>end)throw invalid();
            start+=4+4*(((packet[start+2]&255)<<8)|(packet[start+3]&255));
        }
        if((packet[0]&32)!=0) {
            int padding=packet[end-1]&255;if(padding==0)throw invalid();end-=padding;
        }
        if(start>=end)throw invalid();
        int received=((packet[2]&255)<<8)|(packet[3]&255);
        if(lastReceived>=0) {
            int delta=(received-lastReceived)&65535;
            if(delta==0 || delta>=32768)return List.of();
        }
        long timestamp=Integer.toUnsignedLong(ByteBuffer.wrap(packet,4,4).getInt());
        long delta=lastReceived<0?0:(timestamp-lastTimestamp)&0xffff_ffffL;
        if(delta>=0x8000_0000L)throw invalid();
        byte[] payload=Arrays.copyOfRange(packet,start,end);
        List<byte[]> frames;
        try { frames=CallMediaPacketCodec.decode(payload); }
        finally { Arrays.fill(payload,(byte)0); }
        var result=new ArrayList<Audio>();long duration=0;
        try {
            for(byte[] frame:frames) {
                result.add(new Audio(frame,(elapsedTicks+delta)*1000/24+duration));
                duration+=CallMediaPacketCodec.durationUs(frame);
            }
        } catch(RuntimeException malformed) { frames.forEach(bytes->Arrays.fill(bytes,(byte)0));throw malformed; }
        if(lastReceived>=0 && ((received-lastReceived)&65535)==1 && previousDurationUs>0) {
            long rate=delta*1_000_000/previousDurationUs;
            if(rate==24_000 || rate==48_000)observedClockRate=(int)rate;
        }
        previousDurationUs=duration;elapsedTicks+=delta;lastTimestamp=timestamp;lastReceived=received;
        return result;
    }
    int observedClockRate() { return observedClockRate; }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid call Opus RTP packet"); }
}
