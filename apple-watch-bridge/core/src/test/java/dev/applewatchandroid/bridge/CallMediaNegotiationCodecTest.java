package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.Assert.*;

public class CallMediaNegotiationCodecTest {
    static final long SYNTHETIC_SSRC = 0xa19c73d5L;

    static byte[] syntheticOpusOffer() throws IOException {
        byte[] audio = new CallProtoWire.Pb().integer(1,SYNTHETIC_SSRC).integer(2,1).integer(4,64).data();
        byte[] raw = new CallProtoWire.Pb().bytes(3,audio).text(6,"Test-q6ZtC4W8mJ2Y")
                .integer(14,2).integer(16,2).data();
        return compressed(raw);
    }

    private static byte[] compressed(byte[] raw) throws IOException {
        var out=new ByteArrayOutputStream();try(var zip=new DeflaterOutputStream(out)) { zip.write(raw); }return out.toByteArray();
    }
    @Test public void decodesSyntheticPeerOpusOffer() throws Exception {
        var offer=CallMediaNegotiationCodec.decode(syntheticOpusOffer());
        assertEquals(SYNTHETIC_SSRC,offer.ssrc());assertTrue(offer.supportsOpus());
        assertEquals(64,offer.payloadFlags());assertEquals(119,CallMediaNegotiationCodec.OPUS_PAYLOAD);
    }
    @Test public void encodedAudioBlobCarriesExpectedWireFields() throws Exception {
        byte[] encoded = CallMediaNegotiationCodec.opusBlob(SYNTHETIC_SSRC);
        try (var input = new InflaterInputStream(new ByteArrayInputStream(encoded))) {
            var blob = CallProtoWire.Proto.parse(input.readAllBytes());
            assertEquals(2,blob.integer(14,-1));
            assertEquals(2,blob.integer(16,-1));
            assertEquals("AppleWatchBridge/0.2",blob.text(6,""));
            assertEquals(0,blob.integer(8,-1));
            var audio = CallProtoWire.Proto.parse(blob.bytes(3));
            assertEquals(SYNTHETIC_SSRC,audio.integer(1,-1));
            assertEquals(64,audio.integer(4,-1));
            for (int field : new int[]{2,3,5,6}) assertEquals(0,audio.integer(field,-1));
        }
    }
    @Test public void pairedPhoneMediaReplyDisablesLegacySipWithoutAdvertisingExtraFeatures() throws Exception {
        byte[] encoded=CallMediaNegotiationCodec.opusBlob(SYNTHETIC_SSRC);
        try(var input=new InflaterInputStream(new ByteArrayInputStream(encoded))) {
            var blob=CallProtoWire.Proto.parse(input.readAllBytes());
            var faceTime=CallProtoWire.Proto.parse(blob.bytes(17));
            assertEquals(2,faceTime.integer(1,-1)); // Native SIPDisabled capability.
            assertEquals(0,faceTime.integer(2,-1));
            assertEquals(1,faceTime.integer(4,-1));
            assertEquals(0,faceTime.integer(5,-1));
        }
    }
    @Test public void mediaAnswerIsTypeZeroAndHasNoCallUuid() {
        byte[] answer=CallMediaNegotiationCodec.answer(SYNTHETIC_SSRC,1_800_000_000_000L);
        var p=CallProtoWire.Proto.parse(answer);
        assertEquals(0,p.integer(1,-1));assertNull(p.bytes(2));assertEquals(3,p.integer(18,-1));
        assertEquals(1_800_000_000.0,p.decimal(22,0),0);
        assertTrue(CallMediaNegotiationCodec.fromRelay(answer).supportsOpus());
    }
    @Test public void truncatedTrailingAndOversizedCompressedBlobsAreRejected() throws Exception {
        byte[] valid=syntheticOpusOffer();
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.decode(Arrays.copyOf(valid,valid.length-1)));
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.decode(Arrays.copyOf(valid,valid.length+1)));
        byte[] oversized=compressed(new byte[16_385]);
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.decode(oversized));
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.decode(new byte[16_385]));
    }
    @Test public void codecAbsenceIsDistinctFromMalformedNegotiation() throws Exception {
        byte[] noOpus=new CallProtoWire.Pb().bytes(3,new CallProtoWire.Pb().integer(1,1).integer(4,8).data())
                .integer(14,2).integer(16,2).data();
        assertFalse(CallMediaNegotiationCodec.decode(compressed(noOpus)).supportsOpus());
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.decode(compressed(
                new CallProtoWire.Pb().integer(14,99).data())));
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.opusBlob(0x1_0000_0000L));
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.fromRelay(new byte[]{8,2}));
    }
    @Test public void nativeMediaAnswerIncludesPeerCallInfoAlongsideTheCodecOffer() {
        byte[] answer=CallMediaNegotiationCodec.answer(SYNTHETIC_SSRC,1);
        var invite=CallProtoWire.Proto.parse(CallProtoWire.Proto.parse(answer).bytes(37));
        assertNotNull(invite.bytes(2));assertNotNull(invite.bytes(3));
        var info=CallProtoWire.Proto.parse(invite.bytes(3));
        assertEquals(SYNTHETIC_SSRC,info.integer(1,0));assertEquals(1,info.integer(2,0));
        assertEquals("AppleWatchBridge",info.text(3,""));
    }

    @Test public void callInfoCarriesExpectedWireFields() {
        var info = CallProtoWire.Proto.parse(CallMediaNegotiationCodec.callInfo(SYNTHETIC_SSRC));
        assertEquals(SYNTHETIC_SSRC,info.integer(1,-1));
        assertEquals(1,info.integer(2,-1));
        assertEquals("AppleWatchBridge",info.text(3,""));
        assertEquals("2000.8.1.1.1",info.text(4,""));
        assertEquals("Android16",info.text(5,""));
        assertThrows(IllegalArgumentException.class,()->CallMediaNegotiationCodec.callInfo(0));
        var answer=CallProtoWire.Proto.parse(CallMediaNegotiationCodec.answer(0,1));
        var invite=CallProtoWire.Proto.parse(answer.bytes(37));
        assertEquals(1,CallProtoWire.Proto.parse(invite.bytes(3)).integer(1,0));
    }

}
