package dev.applewatchandroid.bridge;

import java.util.*;

/** VCPacketBundler legacy audio framing, independently serialized by iOS 17 AVConference. */
final class CallMediaPacketCodec {
    static byte[] encode(byte[] frame) {
        if(frame==null || frame.length<2 || frame.length>767)throw invalid();
        int header=frame.length<256?1:2;byte[] out=new byte[header+frame.length];
        if(header==1)out[0]=(byte)frame.length;
        else { out[0]=(byte)(frame.length&1);out[1]=(byte)((frame.length-256)>>>1); }
        System.arraycopy(frame,0,out,header,frame.length);return out;
    }
    static List<byte[]> decode(byte[] bundle) {
        if(bundle==null || bundle.length==0 || bundle.length>1200)throw invalid();
        var frames=new ArrayList<byte[]>();int offset=0;
        try {
            while(offset<bundle.length) {
                int size=bundle[offset++]&255;
                if(size<2) {
                    if(offset==bundle.length)throw invalid();
                    size+=256+2*(bundle[offset++]&255);
                }
                if(frames.size()==10 || size>bundle.length-offset)throw invalid();
                frames.add(Arrays.copyOfRange(bundle,offset,offset+size));offset+=size;
            }
            return frames;
        } catch(RuntimeException malformed) { frames.forEach(bytes->Arrays.fill(bytes,(byte)0));throw malformed; }
    }
    static long durationUs(byte[] opus) {
        if(opus==null || opus.length<2)throw invalid();
        int toc=opus[0]&255,code=toc&3;
        int frames=code==0?1:code<3?2:opus[1]&63;
        int samples;
        if((toc&128)!=0)samples=(48_000<<((toc>>>3)&3))/400;
        else if((toc&96)==96)samples=(toc&8)!=0?960:480;
        else { int size=(toc>>>3)&3;samples=size==3?2880:(48_000<<size)/100; }
        if(frames==0 || samples*frames>5760)throw invalid();
        return samples*frames*1_000_000L/48_000;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native audio bundle"); }
}
