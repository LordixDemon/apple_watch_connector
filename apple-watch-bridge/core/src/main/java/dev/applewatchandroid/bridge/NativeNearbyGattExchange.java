package dev.applewatchandroid.bridge;

import java.util.Arrays;

/** Bounded WPNearby exchange. Conversations restore configuration when explicitly finished or expired. */
final class NativeNearbyGattExchange implements AutoCloseable {
    private final NativeNearbyGattDiscovery discovery;
    static final int MAX_DATA = 4096;
    private byte[] outgoing;
    private final byte[] reply = new byte[MAX_DATA + 2];
    private final boolean conversation;
    private final java.util.ArrayDeque<byte[]> replies = new java.util.ArrayDeque<>();
    private int messageCount, writeCount = 1;
    private boolean finishPending;
    private int sent, replyLength = -1;
    private final long deadline;
    private int value, end, next, cccd, original, received, pages;
    private int mtu;
    private boolean mtuExchanged;
    private boolean subscriptionChanged;
    private String status = "DISCOVERY", outcome;

    NativeNearbyGattExchange(boolean encrypted, byte[] data, long deadline) {
        this(encrypted,data,deadline,false);
    }
    NativeNearbyGattExchange(boolean encrypted,byte[] data,long deadline,boolean conversation) {
        this(encrypted,data,deadline,conversation,23,false);
    }
    NativeNearbyGattExchange(boolean encrypted,byte[] data,long deadline,boolean conversation,int mtu,boolean negotiateMtu) {
        if (data == null || data.length == 0 || data.length > MAX_DATA) throw new IllegalArgumentException();
        if(mtu<23 || mtu>251)throw new IllegalArgumentException();
        discovery = new NativeNearbyGattDiscovery(encrypted, deadline);
        outgoing = frame(data); this.deadline = deadline; this.conversation=conversation;
        this.mtu=mtu;mtuExchanged=!negotiateMtu;
        if(negotiateMtu)status="MTU_NEW";
    }
    byte[] start() {
        if("MTU_NEW".equals(status)) { status="MTU";return new byte[]{2,(byte)251,0}; }
        return discovery.start();
    }

    NativeNearbyGattDiscovery.Result accept(int cid, byte[] pdu, long now) {
        if("MTU".equals(status)) {
            if(cid!=4 || pdu==null || pdu.length==0 || pdu[0]!=3
                    && !(pdu[0]==1 && pdu.length>=2 && pdu[1]==2))return null;
            if(pdu[0]==3 && pdu.length==3 && u16(pdu,1)>=23 && u16(pdu,1)<=517) {
                mtu=Math.min(251,u16(pdu,1));
            }else if(pdu.length==5 && pdu[0]==1 && pdu[1]==2 && pdu[2]==0 && pdu[3]==0 && pdu[4]==6) {
                mtu=23; // Older servers may reject MTU exchange; retain safe default framing.
            }else return finish("NATIVE_NEARBY_MTU_REJECTED",now);
            mtuExchanged=true;
            if(now>=deadline)return finish("NATIVE_NEARBY_DATA_TIMEOUT",now);
            if(finishPending)return finish(outcome,now);
            status="DISCOVERY";return result(discovery.start());
        }
        if ("DISCOVERY".equals(status)) {
            var result = discovery.accept(cid, pdu, now);
            if (result == null) return null;
            if(finishPending)return finish(outcome,now);
            if ("NATIVE_NEARBY_GATT_FOUND".equals(discovery.status())) {
                value = discovery.valueHandle(); end = discovery.serviceEnd(); next = value + 1;
                if (next > end) return finish("NATIVE_NEARBY_CCCD_ABSENT", now);
                status = "DESCRIPTORS";
                return result(descriptors());
            }
            if (!discovery.status().startsWith("WAITING_")) return finish(discovery.status(), now);
            return result;
        }
        if (cid != 4 || pdu == null || pdu.length == 0 || terminal()) return null;
        int op = pdu[0] & 255;
        int expected = switch (status) { case "DESCRIPTORS" -> 4; case "READ_CONFIG" -> 10;
            case "SUBSCRIBE", "WRITE_DATA", "RESTORE" -> 18; default -> 0; };
        boolean notification = op == 0x1b && pdu.length >= 3 && u16(pdu, 1) == value
                && ("WRITE_DATA".equals(status) || "REPLY".equals(status) || conversation && "OPEN".equals(status));
        if (!notification && (expected == 0 || (op != expected + 1
                && !(op == 1 && pdu.length >= 2 && (pdu[1] & 255) == expected)))) return null;
        if ("RESTORE".equals(status)) {
            status = now < deadline + 2000 && op == 19 && pdu.length == 1 ? outcome : "NATIVE_NEARBY_RESTORE_UNCONFIRMED";
            return result(null);
        }
        if(now>=deadline) {
            if(conversation && notification && "WRITE_DATA".equals(status)) {
                outcome="NATIVE_NEARBY_DATA_TIMEOUT";finishPending=true;return result(null);
            }
            return finish("NATIVE_NEARBY_DATA_TIMEOUT",now);
        }
        if(finishPending && !notification)return finish(outcome,now);
        try {
            if (op == 1) {
                if (pdu.length != 5) throw new IllegalArgumentException();
                return finish("NATIVE_NEARBY_DATA_ERROR_" + (pdu[4] & 255), now);
            }
            if (notification) {
                if(conversation) {
                    if(finishPending)return result(null);
                    if(pdu.length<4)throw new IllegalArgumentException();
                    for(int i=3;i<pdu.length;i++) {
                        reply[received++]=pdu[i];
                        if(received==2) {
                            replyLength=u16(reply,0);
                            if(replyLength==0 || replyLength>MAX_DATA)throw new IllegalArgumentException();
                        }
                        if(replyLength>=0 && received==replyLength+2) {
                            if(++messageCount>8 || replies.size()>=4)throw new IllegalArgumentException();
                            replies.addLast(Arrays.copyOfRange(reply,2,received));
                            Arrays.fill(reply,(byte)0);received=0;replyLength=-1;
                        }
                    }
                    return result(null);
                }
                if (outcome != null) return result(null);
                if (pdu.length < 4 || received + pdu.length - 3 > reply.length) throw new IllegalArgumentException();
                System.arraycopy(pdu, 3, reply, received, pdu.length - 3); received += pdu.length - 3;
                if (received >= 2) {
                    if (replyLength < 0) replyLength = u16(reply, 0);
                    if (replyLength == 0 || replyLength > MAX_DATA || received > replyLength + 2) throw new IllegalArgumentException();
                    if (received == replyLength + 2) {
                        if (sent != outgoing.length) throw new IllegalArgumentException();
                        outcome = "NATIVE_NEARBY_RESPONSE_RECEIVED";
                        if ("REPLY".equals(status)) return finish(outcome, now);
                    }
                }
                return result(null);
            }
            if ("DESCRIPTORS".equals(status)) {
                if (pdu.length < 2 || ++pages > 32) throw new IllegalArgumentException();
                int size = pdu[1] == 1 ? 4 : pdu[1] == 2 ? 18 : 0;
                if (size == 0 || pdu.length <= 2 || (pdu.length - 2) % size != 0) throw new IllegalArgumentException();
                int last = next - 1;
                for (int i = 2; i < pdu.length; i += size) {
                    int handle = u16(pdu, i);
                    if (handle <= last || handle < next || handle > end) throw new IllegalArgumentException();
                    last = handle;
                    if (size == 4 && u16(pdu, i + 2) == 0x2803) return finish("NATIVE_NEARBY_CCCD_ABSENT", now);
                    if (size == 4 && u16(pdu, i + 2) == 0x2902) {
                        cccd = handle; status = "READ_CONFIG";
                        return result(new byte[]{10, (byte)cccd, (byte)(cccd >>> 8)});
                    }
                }
                if (last >= end) return finish("NATIVE_NEARBY_CCCD_ABSENT", now);
                next = last + 1; return result(descriptors());
            }
            if ("READ_CONFIG".equals(status)) {
                if (pdu.length != 3 || (original = u16(pdu, 1)) > 1) throw new IllegalArgumentException();
                if (original == 1) return writeData();
                status = "SUBSCRIBE"; subscriptionChanged = true;
                return result(config(1));
            }
            if (pdu.length != 1) throw new IllegalArgumentException();
            if ("SUBSCRIBE".equals(status)) return writeData();
            if ("WRITE_DATA".equals(status)) {
                if(finishPending)return finish(outcome,now);
                if (outcome != null) return finish(outcome, now);
                if (sent < outgoing.length) return writeData();
                status = conversation?"OPEN":"REPLY"; return result(null);
            }
            throw new IllegalArgumentException();
        } catch (IllegalArgumentException rejected) {
            if ("WRITE_DATA".equals(status)) {
                outcome = "NATIVE_NEARBY_DATA_REJECTED";finishPending=conversation;return result(null);
            }
            return finish("NATIVE_NEARBY_DATA_REJECTED", now);
        }
    }

    byte[] poll(long now) {
        if ("RESTORE".equals(status)) {
            if (now >= deadline + 2000) status = "NATIVE_NEARBY_RESTORE_UNCONFIRMED";
        } else if(conversation && "WRITE_DATA".equals(status) && now>=deadline) {
            outcome="NATIVE_NEARBY_DATA_TIMEOUT";finishPending=true;
            if(now>=deadline+2000)status="NATIVE_NEARBY_RESTORE_UNCONFIRMED";
        } else if (!terminal() && now >= deadline) return finish("NATIVE_NEARBY_DATA_TIMEOUT", now).request();
        return null;
    }
    /** Send only after all writes from the previous message were acknowledged. Deadline never extends. */
    byte[] sendNext(byte[] data,long now) {
        if(!conversation || !"OPEN".equals(status) || finishPending || now>=deadline || writeCount>=4
                || data==null || data.length==0 || data.length>MAX_DATA)throw new IllegalStateException();
        Arrays.fill(outgoing,(byte)0);outgoing=frame(data);sent=0;writeCount++;
        return writeData().request();
    }
    byte[] takeReply() {
        return conversation && "OPEN".equals(status)?replies.pollFirst():null;
    }
    byte[] finishConversation(long now) {
        if(!conversation || terminal() || "RESTORE".equals(status))return null;
        outcome="NATIVE_NEARBY_CONVERSATION_CLOSED";
        if(!"OPEN".equals(status) && !"REPLY".equals(status)) { finishPending=true;return null; }
        return finish(outcome,now).request();
    }
    private NativeNearbyGattDiscovery.Result writeData() {
        int size = Math.min(mtu-3, outgoing.length - sent);
        byte[] request = new byte[size + 3]; request[0] = 18; request[1] = (byte)value; request[2] = (byte)(value >>> 8);
        System.arraycopy(outgoing, sent, request, 3, size); sent += size;
        status = "WRITE_DATA"; return result(request);
    }
    byte[] reply() {
        if (!"NATIVE_NEARBY_RESPONSE_RECEIVED".equals(status)) throw new IllegalStateException();
        return Arrays.copyOfRange(reply, 2, replyLength + 2);
    }
    private NativeNearbyGattDiscovery.Result finish(String outcome, long now) {
        this.outcome = outcome;
        if (subscriptionChanged && now < deadline + 2000) {
            subscriptionChanged = false; status = "RESTORE"; return result(config(original));
        }
        status = outcome; return result(null);
    }
    private byte[] descriptors() { return new byte[]{4, (byte)next, (byte)(next >>> 8), (byte)end, (byte)(end >>> 8)}; }
    private byte[] config(int config) { return new byte[]{18, (byte)cccd, (byte)(cccd >>> 8), (byte)config, 0}; }
    private NativeNearbyGattDiscovery.Result result(byte[] request) { return new NativeNearbyGattDiscovery.Result(request); }
    private boolean terminal() { return status.startsWith("NATIVE_") || "CLOSED".equals(status); }
    String status() { return "DISCOVERY".equals(status) ? discovery.status() : status; }
    int mtu() { return mtu; }
    boolean mtuExchanged() { return mtuExchanged; }
    void limitMtu(int value) {
        if(value<23 || value>251)throw new IllegalArgumentException();
        if(mtuExchanged)mtu=Math.min(mtu,value);
    }
    @Override public void close() {
        discovery.close();Arrays.fill(outgoing,(byte)0);Arrays.fill(reply,(byte)0);
        for(byte[] data:replies)Arrays.fill(data,(byte)0);replies.clear();status="CLOSED";
    }
    private static byte[] frame(byte[] data) {
        byte[] framed=new byte[data.length+2];framed[0]=(byte)data.length;framed[1]=(byte)(data.length>>>8);
        System.arraycopy(data,0,framed,2,data.length);return framed;
    }
    private static int u16(byte[] pdu, int offset) { return (pdu[offset] & 255) | ((pdu[offset + 1] & 255) << 8); }
}
