package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.nio.ByteBuffer;
import java.util.Arrays;
import static org.junit.Assert.*;

public class CallMediaRtpCodecTest {
    private final byte[] opus={(byte)0xf8,(byte)0xff,(byte)0xfe};
    private CallMediaRtpCodec sender() { return new CallMediaRtpCodec(0x10203040L,2,65535,0xffff_ff00L); }
    private CallMediaRtpCodec receiver() { return new CallMediaRtpCodec(2,0x10203040L,0,0); }
    @Test public void opusUsesNative24kRtpClockAndWrapsTimestampAndSequence() {
        var sender=sender();var receiver=receiver();
        byte[] first=sender.encode(opus,0),second=sender.encode(opus,20_000);
        assertEquals(0xff,first[2]&255);assertEquals(0xff,first[3]&255);assertEquals(0,second[2]);assertEquals(0,second[3]);
        assertEquals(119|128,first[1]&255);assertEquals(119,second[1]&255);
        assertEquals(480L,(Integer.toUnsignedLong(ByteBuffer.wrap(second,4,4).getInt())
                -Integer.toUnsignedLong(ByteBuffer.wrap(first,4,4).getInt()))&0xffff_ffffL);
        try(var a=receiver.decode(first).get(0);var b=receiver.decode(second).get(0)) {
            assertArrayEquals(opus,a.bytes());assertEquals(0,a.presentationUs());assertEquals(20_000,b.presentationUs());
        }
    }
    @Test public void duplicatesAndLatePacketsDoNotReachDecoder() {
        var sender=sender();var receiver=receiver();byte[] first=sender.encode(opus,0),second=sender.encode(opus,20_000);
        receiver.decode(first).get(0).close();assertTrue(receiver.decode(first).isEmpty());
        receiver.decode(second).get(0).close();assertTrue(receiver.decode(first).isEmpty());
    }
    @Test public void handlesRtpContributorsExtensionAndPaddingWithoutLeakingThemIntoOpus() {
        byte[] original=sender().encode(opus,0),extended=new byte[31],framed=CallMediaPacketCodec.encode(opus);
        System.arraycopy(original,0,extended,0,12);extended[0]=(byte)0xb1; // padding, extension, one CSRC
        extended[16]=(byte)0xbe;extended[17]=(byte)0xde;extended[19]=1;
        System.arraycopy(framed,0,extended,24,framed.length);extended[30]=3;
        try(var audio=receiver().decode(extended).get(0)) { assertArrayEquals(opus,audio.bytes()); }
        extended[19]=127;assertThrows(IllegalArgumentException.class,()->receiver().decode(extended));
    }
    @Test public void validatesNegotiatedSsrcAndRejectsTruncationBeforeChangingReceiveState() {
        var receiver=receiver();byte[] valid=sender().encode(opus,0),foreign=valid.clone();foreign[8]^=1;
        assertThrows(IllegalArgumentException.class,()->receiver.decode(foreign));
        assertThrows(IllegalArgumentException.class,()->receiver.decode(Arrays.copyOf(valid,11)));
        try(var audio=receiver.decode(valid).get(0)) { assertArrayEquals(opus,audio.bytes()); }
        byte[] rtcp=valid.clone();rtcp[1]=(byte)200;assertTrue(receiver.decode(rtcp).isEmpty());
    }
    @Test public void multipleNativeFramesReachDecoderWithDistinctPresentationTimes() {
        byte[] first=sender().encode(opus,0),framed=CallMediaPacketCodec.encode(opus);
        byte[] combined=Arrays.copyOf(first,first.length+framed.length);
        System.arraycopy(framed,0,combined,first.length,framed.length);
        var audio=receiver().decode(combined);assertEquals(2,audio.size());
        assertEquals(0,audio.get(0).presentationUs());assertEquals(20_000,audio.get(1).presentationUs());
        audio.forEach(CallMediaRtpCodec.Audio::close);
    }
    @Test public void nativeBundledPacketTimestampsPreserveFramePacing() {
        byte[] framed=CallMediaPacketCodec.encode(opus);
        byte[] first=Arrays.copyOf(sender().encode(opus,0),12+framed.length*3);
        for(int n=0;n<3;n++)System.arraycopy(framed,0,first,12+n*framed.length,framed.length);
        byte[] second=sender().encode(opus,0);
        ByteBuffer.wrap(second,2,2).putShort((short)0);
        ByteBuffer.wrap(second,4,4).putInt(ByteBuffer.wrap(first,4,4).getInt()+1440);
        var receive=receiver();var a=receive.decode(first);var b=receive.decode(second);
        try {
            assertEquals(3,a.size());assertEquals(0,a.get(0).presentationUs());
            assertEquals(20_000,a.get(1).presentationUs());assertEquals(40_000,a.get(2).presentationUs());
            assertEquals(60_000,b.get(0).presentationUs());assertEquals(24_000,receive.observedClockRate());
        } finally { a.forEach(CallMediaRtpCodec.Audio::close);b.forEach(CallMediaRtpCodec.Audio::close); }
    }
    @Test public void observesPeerClockFromFrameDurationWithoutLoggingAudio() {
        var send=sender();var receive=receiver();byte[] first=send.encode(opus,0),second=send.encode(opus,20_000);
        receive.decode(first).forEach(CallMediaRtpCodec.Audio::close);
        receive.decode(second).forEach(CallMediaRtpCodec.Audio::close);assertEquals(24_000,receive.observedClockRate());
        receive=receiver();ByteBuffer.wrap(second,4,4).putInt(ByteBuffer.wrap(first,4,4).getInt()+960);
        receive.decode(first).forEach(CallMediaRtpCodec.Audio::close);
        receive.decode(second).forEach(CallMediaRtpCodec.Audio::close);assertEquals(48_000,receive.observedClockRate());
    }
}
