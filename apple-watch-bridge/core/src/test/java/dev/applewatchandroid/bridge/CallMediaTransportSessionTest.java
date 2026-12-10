package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.security.SecureRandom;
import java.util.*;
import static org.junit.Assert.*;

public class CallMediaTransportSessionTest {
    private final UUID session=UUID.randomUUID();
    private final String guid=UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
    private final byte[] local=new byte[16],remote=new byte[16];
    public CallMediaTransportSessionTest() { local[0]=(byte)0xfd;local[15]=1;remote[0]=(byte)0xfd;remote[15]=2; }
    private IdsControlChannelCodec.SetupEncryptedChannelMessage request(String account,String topic,String name,int protocol) {
        return new IdsControlChannelCodec.SetupEncryptedChannelMessage(protocol,49160,61314,guid,null,
                account,topic,name,0x10203040L,65535,new byte[60]);
    }
    private IdsControlChannelCodec.SetupEncryptedChannelMessage request() {
        return request("account",CallRelayCodec.TOPIC,session.toString(),17);
    }
    private NormalLinkPipeSession.DeliveredIp packet(byte[] source,byte[] destination,int sourcePort,int destinationPort,
            OrdinaryIkeAuth.DataClass dataClass,boolean esp,int value) {
        return new NormalLinkPipeSession.DeliveredIp(dataClass,esp,
                Ipv6UdpPacketCodec.encode(source,destination,sourcePort,destinationPort,new byte[]{(byte)value}));
    }
    @Test public void unknownSessionsAndOtherServicesCannotOpenAudioPorts() {
        try(var media=new CallMediaTransportSession(new SecureRandom())) {
            assertNull(media.setup(request()));media.retain(Set.of(session));
            assertNull(media.setup(request("idstest",CallRelayCodec.TOPIC,session.toString(),17)));
            assertNull(media.setup(request("account","com.apple.private.alloy.bulletindistributor",session.toString(),17)));
            assertNull(media.setup(request("account",CallRelayCodec.TOPIC,UUID.randomUUID().toString(),17)));
            assertNull(media.setup(request("account",CallRelayCodec.TOPIC,session+"-2",17)));
            assertNull(media.setup(request("account",CallRelayCodec.TOPIC,session.toString(),6)));
        }
    }
    @Test public void nativeEncryptedSetupExchangesContributionsWithoutWrappingModernUdpMedia() {
        try(var media=new CallMediaTransportSession(new SecureRandom())) {
            media.retain(Set.of(session));byte[] frame=media.setup(request());
            var reply=(IdsControlChannelCodec.SetupEncryptedChannelMessage)IdsControlChannelCodec.decodeFramed(frame);
            assertEquals(17,reply.protocol);assertEquals(61314,reply.localPort);assertEquals(49160,reply.remotePort);
            assertEquals(guid,reply.forLocalGuid);assertNotEquals(guid,reply.remoteConnectionGuid);assertEquals(60,reply.keyMaterial.length);
            assertArrayEquals(frame,media.setup(request()));
            byte[] rtp={(byte)0x80,119,0,1,0,0,0,0,0x10,0x20,0x30,0x40,1,2,3};
            var udp=Ipv6UdpPacketCodec.decode(media.send(session,local,remote,rtp));
            assertArrayEquals(rtp,udp.data());assertEquals(61314,udp.sourcePort());assertEquals(49160,udp.destinationPort());
            udp.destroy();reply.destroy();
        }
    }
    @Test public void acceptsOnlyCurrentClassDProtectedExactPeerTuple() {
        try(var media=new CallMediaTransportSession(new SecureRandom())) {
            media.retain(Set.of(session));media.setup(request());
            assertFalse(media.accept(packet(remote,local,49160,61314,OrdinaryIkeAuth.DataClass.CLASS_D,false,1),local,remote));
            assertFalse(media.accept(packet(remote,local,49160,61314,OrdinaryIkeAuth.DataClass.CLASS_C,true,1),local,remote));
            assertFalse(media.accept(packet(local,remote,49160,61314,OrdinaryIkeAuth.DataClass.CLASS_D,true,1),local,remote));
            assertFalse(media.accept(packet(remote,local,49161,61314,OrdinaryIkeAuth.DataClass.CLASS_D,true,1),local,remote));
            assertTrue(media.accept(packet(remote,local,49160,61314,OrdinaryIkeAuth.DataClass.CLASS_D,true,7),local,remote));
            var packets=media.drain();assertEquals(1,packets.size());assertEquals(session,packets.get(0).session());
            assertArrayEquals(new byte[]{7},packets.get(0).bytes());packets.get(0).close();
        }
    }
    @Test public void staleCloseCannotKillCurrentSocketAndCallEndRemovesQueuedAudio() {
        try(var media=new CallMediaTransportSession(new SecureRandom())) {
            media.retain(Set.of(session));var reply=(IdsControlChannelCodec.SetupEncryptedChannelMessage)
                    IdsControlChannelCodec.decodeFramed(media.setup(request()));
            media.end(new IdsControlChannelCodec.CloseChannelMessage(guid,UUID.randomUUID().toString(),
                    "account",CallRelayCodec.TOPIC,session.toString()));
            assertNotNull(media.send(session,local,remote,new byte[]{1}));
            media.accept(packet(remote,local,49160,61314,OrdinaryIkeAuth.DataClass.CLASS_D,true,7),local,remote);
            media.end(new IdsControlChannelCodec.CloseChannelMessage(guid,reply.remoteConnectionGuid,
                    "account",CallRelayCodec.TOPIC,session.toString()));
            assertTrue(media.drain().isEmpty());assertThrows(IllegalArgumentException.class,()->media.send(session,local,remote,new byte[]{1}));
            reply.destroy();
        }
    }
    @Test public void terminalCallAndNewEpochCannotKeepOldTransport() {
        try(var media=new CallMediaTransportSession(new SecureRandom())) {
            media.retain(Set.of(session));media.setup(request());media.retain(Set.of());
            assertNull(media.setup(request()));assertThrows(IllegalArgumentException.class,()->media.send(session,local,remote,new byte[]{1}));
        }
        try(var fresh=new CallMediaTransportSession(new SecureRandom())) { assertNull(fresh.setup(request())); }
    }
    @Test public void burstKeepsBoundedRecentDatagramsRatherThanOldAudioBacklog() {
        try(var media=new CallMediaTransportSession(new SecureRandom())) {
            media.retain(Set.of(session));media.setup(request());
            for(int i=0;i<100;i++)assertTrue(media.accept(packet(remote,local,49160,61314,
                    OrdinaryIkeAuth.DataClass.CLASS_D,true,i),local,remote));
            var packets=media.drain();assertEquals(8,packets.size());assertEquals(92,packets.get(0).bytes()[0]);
            assertEquals(99,packets.get(7).bytes()[0]);packets.forEach(CallMediaTransportSession.Datagram::close);
        }
    }
    @Test public void plainSetupStillRequiresExplicitCallAuthorizationAndCannotDowngradeExistingSetup() {
        try(var media=new CallMediaTransportSession(new SecureRandom())) {
            var plain=new IdsControlChannelCodec.SetupChannelMessage(2,17,49160,61314,guid,null,
                    "account",CallRelayCodec.TOPIC,session.toString(),null);
            assertNull(media.setup(plain));media.retain(Set.of(session));media.setup(request());assertNull(media.setup(plain));
            media.retain(Set.of());media.retain(Set.of(session));
            assertEquals(2,IdsControlChannelCodec.decodeFramed(media.setup(plain)).type);
        }
    }
}
