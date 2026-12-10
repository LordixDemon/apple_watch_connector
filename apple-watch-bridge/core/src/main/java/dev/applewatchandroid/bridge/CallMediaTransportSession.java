package dev.applewatchandroid.bridge;

import java.security.SecureRandom;
import java.util.*;

/** Phone Continuity UDP sockets scoped to authenticated IDSSession invitations in this link epoch. */
final class CallMediaTransportSession implements AutoCloseable {
    record Datagram(UUID session,byte[] bytes) implements AutoCloseable {
        @Override public void close() { Arrays.fill(bytes,(byte)0); }
    }
    private static final String ACCOUNT="account";
    private static final int MAX_PENDING=8;
    private final SecureRandom random;
    private final Set<UUID> authorized=new HashSet<>();
    private final Map<UUID,Lane> lanes=new HashMap<>();
    private final ArrayDeque<Datagram> pending=new ArrayDeque<>();
    private boolean closed;

    private static final class Lane {
        final UUID session;
        final String remoteGuid,localGuid;
        final int localPort,remotePort;
        final byte[] reply;
        Lane(UUID session,String remoteGuid,String localGuid,int localPort,int remotePort,byte[] reply) {
            this.session=session;this.remoteGuid=remoteGuid;this.localGuid=localGuid;
            this.localPort=localPort;this.remotePort=remotePort;this.reply=reply;
        }
    }
    CallMediaTransportSession(SecureRandom random) { this.random=Objects.requireNonNull(random); }

    void retain(Set<UUID> sessions) {
        if(closed || sessions==null || sessions.size()>16)throw invalid();
        for(UUID session:sessions)if(session==null)throw invalid();
        authorized.retainAll(sessions);authorized.addAll(sessions);
        lanes.entrySet().removeIf(entry->{
            if(authorized.contains(entry.getKey()))return false;
            Arrays.fill(entry.getValue().reply,(byte)0);return true;
        });
        pending.removeIf(packet->{if(authorized.contains(packet.session()))return false;packet.close();return true;});
    }

    byte[] setup(IdsControlChannelCodec.Message message) {
        if(closed)return null;
        String account,service,name,guid,forGuid;
        int protocol,localPort,remotePort;
        boolean encrypted=message instanceof IdsControlChannelCodec.SetupEncryptedChannelMessage;
        if(encrypted) {
            var request=(IdsControlChannelCodec.SetupEncryptedChannelMessage)message;
            account=request.account;service=request.service;name=request.name;guid=request.remoteConnectionGuid;
            forGuid=request.forLocalGuid;protocol=request.protocol;localPort=request.remotePort;remotePort=request.localPort;
        } else if(message instanceof IdsControlChannelCodec.SetupChannelMessage request) {
            account=request.account;service=request.service;name=request.name;guid=request.remoteConnectionGuid;
            forGuid=request.forLocalGuid;protocol=request.protocol;localPort=request.remotePort;remotePort=request.localPort;
        } else return null;
        if(protocol!=IdsControlChannelCodec.PROTOCOL_UDP || !ACCOUNT.equals(account)
                || !CallRelayCodec.TOPIC.equals(service) || forGuid!=null || localPort<1026 || remotePort<1026)return null;
        UUID session;
        try { session=UUID.fromString(name);if(!session.toString().equalsIgnoreCase(name))return null; }
        catch(IllegalArgumentException malformed) { return null; }
        if(!authorized.contains(session))return null;
        Lane old=lanes.get(session);
        if(old!=null)return old.remoteGuid.equals(guid) && old.localPort==localPort && old.remotePort==remotePort
                && ((old.reply[2]&255)==message.type)?old.reply.clone():null;
        for(var lane:lanes.values())if(lane.localPort==localPort && lane.remotePort==remotePort)return null;
        String localGuid=UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        byte[] contribution=new byte[IdsControlChannelCodec.CURRENT_KEY_MATERIAL_LENGTH];
        IdsControlChannelCodec.Message reply=null;
        try {
            if(encrypted) {
                random.nextBytes(contribution);
                reply=new IdsControlChannelCodec.SetupEncryptedChannelMessage(IdsControlChannelCodec.PROTOCOL_UDP,
                        localPort,remotePort,localGuid,guid,account,service,name,
                        Integer.toUnsignedLong(random.nextInt()),random.nextInt(65536),contribution);
            } else reply=new IdsControlChannelCodec.SetupChannelMessage(IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_UDP,localPort,remotePort,localGuid,guid,account,service,name,null);
            byte[] frame=IdsControlChannelCodec.encodeFramed(reply);
            lanes.put(session,new Lane(session,guid,localGuid,localPort,remotePort,frame));
            return frame.clone();
        } finally { Arrays.fill(contribution,(byte)0);if(reply!=null)reply.destroy(); }
    }

    void end(IdsControlChannelCodec.CloseChannelMessage close) {
        if(closed || !ACCOUNT.equals(close.account) || !CallRelayCodec.TOPIC.equals(close.service))return;
        for(var iterator=lanes.entrySet().iterator();iterator.hasNext();) {
            var lane=iterator.next().getValue();
            if(lane.session.toString().equalsIgnoreCase(close.name) && lane.remoteGuid.equals(close.remoteConnectionGuid)
                    && lane.localGuid.equals(close.forLocalGuid)) {
                Arrays.fill(lane.reply,(byte)0);iterator.remove();
                pending.removeIf(packet->{if(!packet.session().equals(lane.session))return false;packet.close();return true;});
            }
        }
    }

    boolean accept(NormalLinkPipeSession.DeliveredIp packet,byte[] local,byte[] remote) {
        if(closed || !packet.protectedByEsp || packet.dataClass!=OrdinaryIkeAuth.DataClass.CLASS_D)return false;
        Ipv6UdpPacketCodec.Packet udp;
        try { udp=Ipv6UdpPacketCodec.decode(packet.packet); }
        catch(IllegalArgumentException unrelated) { return false; }
        try {
            if(!Arrays.equals(local,udp.destination()) || !Arrays.equals(remote,udp.source()))return false;
            for(var lane:lanes.values())if(udp.sourcePort()==lane.remotePort && udp.destinationPort()==lane.localPort) {
                // 21S71 startDataChannelWithDevice uses NRParametersPhoneCallRelay for UDP.
                // Its modern socket carries media directly; legacy IDSStreamEncryption is not added here.
                if(pending.size()==MAX_PENDING)pending.removeFirst().close();
                pending.addLast(new Datagram(lane.session,udp.data().clone()));return true;
            }
            return false;
        } finally { udp.destroy(); }
    }

    boolean hasLanes() { return !lanes.isEmpty(); }

    List<Datagram> drain() { var result=new ArrayList<>(pending);pending.clear();return result; }
    boolean established(UUID session) { return !closed && lanes.containsKey(session); }

    byte[] send(UUID session,byte[] local,byte[] remote,byte[] bytes) {
        Lane lane=closed?null:lanes.get(session);if(lane==null)throw invalid();
        return Ipv6UdpPacketCodec.encode(local,remote,lane.localPort,lane.remotePort,bytes);
    }

    @Override public void close() {
        if(closed)return;retain(Set.of());closed=true;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid call media transport session"); }
}
