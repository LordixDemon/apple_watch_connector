package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HexFormat;
import org.junit.Test;

public class NativeNearbyGattExchangeTest {
    private byte[] b(String hex) { return HexFormat.of().parseHex(hex); }
    private byte[] receive(NativeNearbyGattExchange exchange,String hex) { return exchange.accept(4,b(hex),1).request(); }
    private byte[] subscribed(NativeNearbyGattExchange exchange) {
        exchange.start();receive(exchange,"0720003000");
        receive(exchange,"09152100182200cce349c57ba77a91cd43995bb1ad0baf");
        receive(exchange,"050123000229");receive(exchange,"0b0000");
        return receive(exchange,"13");
    }
    @Test public void chunksTheNativeLengthPrefixedRequestAtMtu23AndWaitsForEachAck() {
        byte[] payload=new byte[241];for(int i=0;i<payload.length;i++)payload[i]=(byte)i;
        try(var exchange=new NativeNearbyGattExchange(true,payload,10000)) {
            var sent=new ByteArrayOutputStream();byte[] write=subscribed(exchange);
            while(write!=null) {
                assertEquals(18,write[0]);assertEquals(0x22,write[1]);assertTrue(write.length<=23);
                sent.writeBytes(Arrays.copyOfRange(write,3,write.length));
                assertNull(exchange.poll(2));assertNull(exchange.accept(4,b("1d090000"),2));
                write=receive(exchange,"13");
            }
            assertEquals("REPLY",exchange.status());
            byte[] expected=new byte[243];expected[0]=(byte)241;System.arraycopy(payload,0,expected,2,241);
            assertArrayEquals(expected,sent.toByteArray());
            assertThrows(IllegalStateException.class,exchange::reply);
        }
    }
    @Test public void negotiatedMtuCoalescesAuthenticationWritesAndWaitsForEachAck() {
        for(int advertised:new int[]{185,251,517}) {
            byte[] payload=new byte[241];Arrays.fill(payload,(byte)7);
            try(var exchange=new NativeNearbyGattExchange(true,payload,10000,true,23,true)) {
                assertArrayEquals(b("02fb00"),exchange.start());assertEquals("MTU",exchange.status());
                assertNull(exchange.accept(5,b("03fb00"),1));assertNull(exchange.accept(4,b("1b220001"),1));
                byte[] discovery=exchange.accept(4,new byte[]{3,(byte)advertised,(byte)(advertised>>>8)},1).request();
                assertEquals(6,discovery[0]);assertTrue(exchange.mtuExchanged());assertEquals(Math.min(251,advertised),exchange.mtu());
                receive(exchange,"0720003000");receive(exchange,"09152100182200cce349c57ba77a91cd43995bb1ad0baf");
                receive(exchange,"050123000229");byte[] write=receive(exchange,"0b0100");
                var sent=new ByteArrayOutputStream();int writes=0;
                while(write!=null) {
                    assertTrue(write.length<=Math.min(251,advertised));sent.writeBytes(Arrays.copyOfRange(write,3,write.length));writes++;
                    assertNull(exchange.poll(2));write=receive(exchange,"13");
                }
                assertEquals(advertised==185?2:1,writes);assertEquals("OPEN",exchange.status());
                byte[] expected=new byte[243];expected[0]=(byte)241;System.arraycopy(payload,0,expected,2,241);
                assertArrayEquals(expected,sent.toByteArray());
            }
        }
    }
    @Test public void reusedMtuSkipsNegotiationAndBoundsEveryChunk() {
        byte[] payload=new byte[300];Arrays.fill(payload,(byte)7);
        try(var exchange=new NativeNearbyGattExchange(true,payload,10000,true,251,false)) {
            var sent=new ByteArrayOutputStream();byte[] write=subscribed(exchange);int writes=0;
            while(write!=null) {
                assertTrue(write.length<=251);sent.writeBytes(Arrays.copyOfRange(write,3,write.length));writes++;
                write=receive(exchange,"13");
            }
            assertEquals(2,writes);assertEquals("OPEN",exchange.status());
            byte[] expected=new byte[302];expected[0]=44;expected[1]=1;System.arraycopy(payload,0,expected,2,300);
            assertArrayEquals(expected,sent.toByteArray());
        }
    }
    @Test public void unsupportedMtuExchangeRetainsDefaultFramingButOtherErrorsReject() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7},10000,true,23,true)) {
            exchange.start();assertEquals(6,receive(exchange,"0102000006")[0]);
            assertTrue(exchange.mtuExchanged());assertEquals(23,exchange.mtu());
        }
        for(String reply:new String[]{"031600","030602","03fb0000","0102000005","0102010006","03"}) {
            try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7},10000,true,23,true)) {
                exchange.start();assertNull(receive(exchange,reply));
                assertEquals("NATIVE_NEARBY_MTU_REJECTED",exchange.status());assertFalse(exchange.mtuExchanged());
            }
        }
    }
    @Test public void cancellationAndDeadlineDuringMtuExchangeDoNotStartDiscovery() {
        for(boolean cancel:new boolean[]{false,true}) {
            try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7},10000,true,23,true)) {
                exchange.start();if(cancel)assertNull(exchange.finishConversation(1));
                assertNull(exchange.accept(4,b("03fb00"),cancel?2:10000).request());
                assertEquals(cancel?"NATIVE_NEARBY_CONVERSATION_CLOSED":"NATIVE_NEARBY_DATA_TIMEOUT",exchange.status());
                // The valid negotiated bearer size still belongs to this connection after cancellation.
                assertTrue(exchange.mtuExchanged());assertEquals(251,exchange.mtu());
            }
        }
    }
    @Test public void peerMtuReductionBoundsLaterWritesWithoutIncreasingTheLimit() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[40],10000,true,251,false)) {
            exchange.limitMtu(23);exchange.limitMtu(185);assertEquals(23,exchange.mtu());
            assertEquals(23,subscribed(exchange).length);
        }
    }
    @Test public void reassemblesBoundedRepliesAndExposesThemOnlyAfterRestoreAcknowledgement() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},10000)) {
            subscribed(exchange);receive(exchange,"13");
            assertNull(receive(exchange,"1b220003"));
            assertArrayEquals(b("1223000000"),receive(exchange,"1b220000070809"));
            assertThrows(IllegalStateException.class,exchange::reply);
            receive(exchange,"13");assertEquals("NATIVE_NEARBY_RESPONSE_RECEIVED",exchange.status());
            assertArrayEquals(b("070809"),exchange.reply());
            exchange.reply()[0]=0;assertArrayEquals(b("070809"),exchange.reply());
        }
    }
    @Test public void oversizedEmptyOverlongOrEarlyRepliesNeverBecomeResponses() {
        for(String packet:new String[]{"1b22000000","1b22000110","1b220001000708"})
            try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},10000)) {
                subscribed(exchange);receive(exchange,"13");receive(exchange,packet);receive(exchange,"13");
                assertEquals("NATIVE_NEARBY_DATA_REJECTED",exchange.status());
                assertThrows(IllegalStateException.class,exchange::reply);
            }
        try(var exchange=new NativeNearbyGattExchange(true,new byte[50],10000)) {
            subscribed(exchange);receive(exchange,"1b2200010007");receive(exchange,"13");receive(exchange,"13");
            assertEquals("NATIVE_NEARBY_DATA_REJECTED",exchange.status());
        }
    }
    @Test public void rejectsUnencryptedAndUnboundedRequestsAndWipesClosedResponses() {
        for(int size:new int[]{0,4097})assertThrows(IllegalArgumentException.class,()->new NativeNearbyGattExchange(true,new byte[size],10000));
        assertThrows(IllegalArgumentException.class,()->new NativeNearbyGattExchange(false,new byte[]{7},10000));
        var exchange=new NativeNearbyGattExchange(true,new byte[]{7},10000);
        subscribed(exchange);receive(exchange,"13");receive(exchange,"1b2200010007");receive(exchange,"13");exchange.close();
        assertThrows(IllegalStateException.class,exchange::reply);assertNull(exchange.accept(4,b("13"),1));
    }
    @Test public void conversationCarriesSeveralMessagesWithoutRewritingTheSubscription() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},10000,true)) {
            subscribed(exchange);receive(exchange,"13");assertEquals("OPEN",exchange.status());
            assertNull(receive(exchange,"1b2200030007"));assertNull(exchange.takeReply());
            assertNull(receive(exchange,"1b2200080902000701"));
            assertArrayEquals(b("070809"),exchange.takeReply());assertArrayEquals(b("0701"),exchange.takeReply());
            assertNull(exchange.takeReply());
            assertArrayEquals(b("1222000300070203"),exchange.sendNext(b("070203"),2));
            assertThrows(IllegalStateException.class,()->exchange.sendNext(b("0703"),2));
            receive(exchange,"13");assertEquals("OPEN",exchange.status());
            assertArrayEquals(b("1223000000"),exchange.finishConversation(3));
            assertEquals("RESTORE",exchange.status());receive(exchange,"13");
            assertEquals("NATIVE_NEARBY_CONVERSATION_CLOSED",exchange.status());
            assertThrows(IllegalStateException.class,()->exchange.sendNext(b("0704"),4));
        }
    }
    @Test public void conversationWaitsForTheLastWriteAckBeforeExposingAnEarlyReplyOrClosing() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},10000,true)) {
            subscribed(exchange);receive(exchange,"1b220002000709");assertNull(exchange.takeReply());
            receive(exchange,"13");assertArrayEquals(b("0709"),exchange.takeReply());
            exchange.sendNext(new byte[40],2);assertNull(exchange.finishConversation(3));
            assertArrayEquals(b("1223000000"),receive(exchange,"13"));
            receive(exchange,"13");assertEquals("NATIVE_NEARBY_CONVERSATION_CLOSED",exchange.status());
        }
    }
    @Test public void conversationBoundsQueuesMessagesWritesAndItsFixedDeadline() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},10000,true)) {
            subscribed(exchange);receive(exchange,"13");
            assertArrayEquals(b("1223000000"),receive(exchange,"1b2200010007010007010007010007010007"));
            receive(exchange,"13");assertEquals("NATIVE_NEARBY_DATA_REJECTED",exchange.status());
        }
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},10000,true)) {
            subscribed(exchange);receive(exchange,"13");
            for(int i=0;i<8;i++) { receive(exchange,"1b2200010007");assertArrayEquals(b("07"),exchange.takeReply()); }
            assertArrayEquals(b("1223000000"),receive(exchange,"1b2200010007"));
        }
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7,1},10000,true)) {
            subscribed(exchange);receive(exchange,"13");
            for(int i=0;i<3;i++) { exchange.sendNext(b("07"),2);receive(exchange,"13"); }
            assertThrows(IllegalStateException.class,()->exchange.sendNext(b("07"),3));
            assertArrayEquals(b("1223000000"),exchange.poll(10000));
            receive(exchange,"13");assertEquals("NATIVE_NEARBY_DATA_TIMEOUT",exchange.status());
        }
    }
    @Test public void conversationDeadlineDuringAWriteDoesNotInterleaveAnotherAttRequest() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[40],10000,true)) {
            subscribed(exchange);assertNull(exchange.poll(10000));
            assertNull(exchange.accept(4,b("1b2200010007"),10000).request());
            assertArrayEquals(b("1223000000"),exchange.accept(4,b("13"),10001).request());
            exchange.accept(4,b("13"),10002);assertEquals("NATIVE_NEARBY_DATA_TIMEOUT",exchange.status());
        }
        try(var exchange=new NativeNearbyGattExchange(true,new byte[40],10000,true)) {
            subscribed(exchange);assertNull(exchange.poll(12000));
            assertEquals("NATIVE_NEARBY_RESTORE_UNCONFIRMED",exchange.status());
        }
    }
    @Test public void conversationCancellationDuringDiscoverySendsNoMoreDiscoveryRequests() {
        try(var exchange=new NativeNearbyGattExchange(true,new byte[]{7},10000,true)) {
            exchange.start();assertNull(exchange.finishConversation(1));
            assertNull(receive(exchange,"0720003000"));
            assertEquals("NATIVE_NEARBY_CONVERSATION_CLOSED",exchange.status());
        }
    }
}
