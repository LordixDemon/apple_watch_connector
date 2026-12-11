package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** watchOS 10 VCMediaNegotiationBlob inside CSDMessagingAVConferenceInviteData. */
final class CallMediaNegotiationCodec {
    static final int OPUS_PAYLOAD=119, SAMPLE_RATE=24_000;
    static final long OPUS_MASK=64;
    private static final int MAX_BLOB=16_384;
    private static final String USER_AGENT="AppleWatchBridge/0.2";
    record Offer(long ssrc,long payloadFlags) {
        boolean supportsOpus() { return (payloadFlags&OPUS_MASK)!=0; }
    }

    static Offer fromRelay(byte[] context) {
        if(context==null || context.length>CallRelayCodec.MAX_BYTES)throw invalid();
        byte[] invite=CallProtoWire.Proto.parse(context).bytes(37);
        if(invite==null)throw invalid();
        byte[] blob=null;
        try {
            blob=CallProtoWire.Proto.parse(invite).bytes(2);
            if(blob==null)throw invalid();
            return decode(blob);
        } finally { Arrays.fill(invite,(byte)0);if(blob!=null)Arrays.fill(blob,(byte)0); }
    }
    static Offer decode(byte[] compressed) {
        byte[] raw=inflate(compressed);
        try {
            var blob=CallProtoWire.Proto.parse(raw);
            if(blob.integer(14,-1)!=2 || blob.integer(16,-1)!=2)throw invalid();
            byte[] audioBytes=blob.bytes(3);if(audioBytes==null)throw invalid();
            var audio=CallProtoWire.Proto.parse(audioBytes);
            long ssrc=audio.integer(1,-1);requireSsrc(ssrc);
            return new Offer(ssrc,audio.integer(4,0));
        } finally { Arrays.fill(raw,(byte)0); }
    }
    static byte[] opusBlob(long ssrc) {
        requireSsrc(ssrc);
        byte[] audio=new CallProtoWire.Pb().integer(1,ssrc).integer(2,0).integer(3,0)
                .integer(4,OPUS_MASK).integer(5,0).integer(6,0).data();
        // Native callers otherwise leave SIP enabled despite accepting the Opus response.
        byte[] faceTime=new CallProtoWire.Pb().integer(1,2).integer(2,0).integer(4,1).integer(5,0).data();
        byte[] raw=new CallProtoWire.Pb().bytes(3,audio).text(6,USER_AGENT).integer(8,0)
                .integer(14,2).integer(16,2).bytes(17,faceTime).data();
        var deflater=new Deflater(9);byte[] buffer=new byte[1024];
        try {
            deflater.setInput(raw);deflater.finish();var out=new ByteArrayOutputStream();
            while(!deflater.finished()) { int count=deflater.deflate(buffer);if(count==0)throw invalid();out.write(buffer,0,count); }
            return out.toByteArray();
        } finally { deflater.end();Arrays.fill(buffer,(byte)0);Arrays.fill(raw,(byte)0);Arrays.fill(audio,(byte)0);Arrays.fill(faceTime,(byte)0); }
    }
    static byte[] answer(long ssrc,long now) {
        byte[] invite=inviteData(ssrc);
        try {
            // Native _handleRetrievedLocalInviteDictionary:forMessage: accepts with type 0 and no call UUID.
            return new CallProtoWire.Pb().integer(1,0).integer(18,3).decimal(22,now/1000.0).bytes(37,invite).data();
        } finally { Arrays.fill(invite,(byte)0); }
    }
    static byte[] incoming(byte[] context,long ssrc) {
        var original=CallProtoWire.Proto.parse(context);
        if(original.integer(1,-1)!=1)throw invalid();
        original.field(24);original.field(37);
        var result=copyExcept(original,24,37);
        byte[] invite=inviteData(ssrc);
        try { return result.integer(24,0).bytes(37,invite).data(); }
        finally { Arrays.fill(invite,(byte)0); }
    }
    static byte[] callInfo(long callId) {
        requireSsrc(callId);if(callId==0)throw invalid();
        // VCCallInfoBlob wire format and reference framework version independently serialized by iOS 17.
        return new CallProtoWire.Pb().integer(1,callId).integer(2,1).text(3,"AppleWatchBridge")
                .text(4,"2000.8.1.1.1").text(5,"Android16").data();
    }
    private static byte[] inviteData(long ssrc) {
        byte[] blob=opusBlob(ssrc),info=callInfo(ssrc==0?1:ssrc);
        try { return new CallProtoWire.Pb().bytes(2,blob).bytes(3,info).data(); }
        finally { Arrays.fill(blob,(byte)0);Arrays.fill(info,(byte)0); }
    }
    static byte[] dialed(byte[] context) {
        var original=CallProtoWire.Proto.parse(context);if(original.integer(1,-1)!=3)throw invalid();
        original.field(24);original.field(25);
        return copyExcept(original,24,25).integer(24,0).integer(25,0).data();
    }
    private static CallProtoWire.Pb copyExcept(CallProtoWire.Proto original,int first,int second) {
        var result=new CallProtoWire.Pb();
        for(var field:original.fields) {
            if(field.tag()==first || field.tag()==second)continue;
            if(field.wire()==0)result.integer(field.tag(),field.value());
            else if(field.wire()==1)result.decimal(field.tag(),Double.longBitsToDouble(field.value()));
            else if(field.wire()==5)result.floating(field.tag(),Float.intBitsToFloat((int)field.value()));
            else result.bytes(field.tag(),field.bytes());
        }
        return result;
    }
    private static byte[] inflate(byte[] bytes) {
        if(bytes==null || bytes.length==0 || bytes.length>MAX_BLOB)throw invalid();
        var inflater=new Inflater();byte[] buffer=new byte[1024];
        try {
            inflater.setInput(bytes);var out=new ByteArrayOutputStream();
            while(!inflater.finished()) {
                int count=inflater.inflate(buffer);
                if(out.size()+count>MAX_BLOB || count==0 && !inflater.finished())throw invalid();
                out.write(buffer,0,count);
            }
            if(inflater.getRemaining()!=0)throw invalid();return out.toByteArray();
        } catch(DataFormatException malformed) { throw invalid(); }
        finally { inflater.end();Arrays.fill(buffer,(byte)0); }
    }
    private static void requireSsrc(long ssrc) { if(ssrc<0 || ssrc>0xffff_ffffL)throw invalid(); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid native call media negotiation"); }
}
