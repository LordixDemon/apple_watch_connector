package dev.applewatchandroid.bridge;

import java.util.HashMap;
import java.util.Map;
import java.util.List;

/** ACL accounting for Android and Watch sharing one controller; never sees L2CAP contents. */
final class SharedHciAclBudget {
    enum Client { ANDROID, WATCH }
    record Completion(Client client,int packets) { }
    private static final class Link {
        final Client client;
        final int pool;
        int packets;
        Link(Client client,int pool) { this.client=client;this.pool=pool; }
    }
    private final int[] capacities;
    private final int[] watchShares;
    private final int[][] outstanding=new int[2][2];
    private final Map<Integer,Link> links=new HashMap<>();

    SharedHciAclBudget(int classicPackets,int lePackets) {
        int shared=lePackets==0?classicPackets:lePackets;
        if(classicPackets<0 || lePackets<0 || shared<2)throw new IllegalArgumentException("Insufficient shared HCI buffers");
        capacities=new int[]{classicPackets,lePackets};
        watchShares=new int[]{lePackets==0?Math.max(1,classicPackets/4):0,lePackets==0?0:Math.max(1,lePackets/4)};
    }
    int advertisedPackets(Client client,boolean le) {
        int pool=le?1:0;
        return client==Client.WATCH?watchShares[pool]:capacities[pool]-watchShares[pool];
    }
    void connected(Client client,int handle,boolean le) {
        if(client==null || handle<0 || handle>0xeff || client==Client.WATCH && !le)
            throw new IllegalArgumentException("Invalid shared HCI link");
        int pool=le && capacities[1]>0?1:0;
        Link old=links.get(handle);
        if(old!=null) {
            if(old.client!=client || old.pool!=pool)throw new IllegalArgumentException("HCI handle already owned");
            return;
        }
        links.put(handle,new Link(client,pool));
    }
    /** False leaves the packet queued by its sender; no packet or payload is retained here. */
    boolean claim(Client client,byte[] acl) {
        if(acl==null || acl.length<4 || ((acl[2]&255)|((acl[3]&255)<<8))!=acl.length-4)
            throw new IllegalArgumentException("Invalid shared HCI ACL length");
        int handle=((acl[0]&255)|((acl[1]&255)<<8))&0xfff;
        Link link=links.get(handle);
        if(link==null || link.client!=client)throw new IllegalArgumentException("Foreign HCI ACL handle");
        int[] used=outstanding[client.ordinal()];
        int quota=client==Client.WATCH?watchShares[link.pool]:capacities[link.pool]-watchShares[link.pool];
        if(used[link.pool]>=quota)return false;
        used[link.pool]++;link.packets++;return true;
    }
    Completion completed(int handle,int packets) {
        if(packets<0)throw new IllegalArgumentException("Invalid HCI completion count");
        Link link=links.get(handle);
        // ISO/SCO completions belong to Android and do not charge this ACL budget.
        if(link==null)return new Completion(Client.ANDROID,packets);
        int returned=Math.min(link.packets,packets);
        link.packets-=returned;outstanding[link.client.ordinal()][link.pool]-=returned;
        return new Completion(link.client,returned);
    }
    void disconnected(int handle) {
        Link link=links.remove(handle);
        if(link!=null)outstanding[link.client.ordinal()][link.pool]-=link.packets;
    }
    Client client(int handle) { Link link=links.get(handle);return link==null?null:link.client; }
    List<Integer> handles(Client client) { return links.entrySet().stream().filter(entry->entry.getValue().client==client).map(Map.Entry::getKey).toList(); }
}
