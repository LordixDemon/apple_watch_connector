package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client;

/** Connection/event ownership at the HCI boundary; L2CAP contents never enter this router. */
final class SharedHciEventRouter {
    record Delivery(Client client,byte[] bytes) { }
    private final SharedHciAclBudget budget;
    private final Set<Integer> synchronous=new HashSet<>();
    private Client initiating;
    private byte[] watchTarget;
    private int watchTargetType;

    SharedHciEventRouter(SharedHciAclBudget budget) { this.budget=budget; }
    Client client(int handle) { return synchronous.contains(handle)?Client.ANDROID:budget.client(handle); }
    List<Integer> handles(Client client) {
        var handles=new ArrayList<>(budget.handles(client));
        if(client==Client.ANDROID)handles.addAll(synchronous);
        return handles;
    }
    boolean initiating() { return initiating!=null; }
    Client initiatingClient() { return initiating; }
    void initiating(Client client,int addressType,byte[] address) {
        if(initiating!=null)throw new IllegalStateException("LE initiation already pending");
        if(client==null || address==null || address.length!=6 || addressType<0 || addressType>3)
            throw new IllegalArgumentException("Invalid LE initiation");
        initiating=client;
        if(client==Client.WATCH) { watchTarget=address.clone();watchTargetType=addressType&1; }
    }
    void initiationFailed() {
        initiating=null;
        if(watchTarget!=null)Arrays.fill(watchTarget,(byte)0);
        watchTarget=null;
    }
    List<Delivery> acl(byte[] bytes) {
        if(bytes==null || bytes.length<4 || le16(bytes,2)!=bytes.length-4)
            throw new IllegalArgumentException("Invalid received HCI ACL packet");
        Client client=budget.client(le16(bytes,0)&0xfff);
        return List.of(new Delivery(client==null?Client.ANDROID:client,bytes.clone()));
    }
    List<Delivery> event(byte[] bytes) {
        if(bytes==null || bytes.length<2 || (bytes[1]&255)!=bytes.length-2)
            throw new IllegalArgumentException("Invalid received HCI event");
        int code=bytes[0]&255;
        if(code==0x13)return completions(bytes);
        if(code==0x03) {
            require(bytes,13);
            if(bytes[2]==0)budget.connected(Client.ANDROID,le16(bytes,3)&0xfff,false);
            return one(Client.ANDROID,bytes);
        }
        if(code==0x2c) { // SCO/eSCO handles belong to Android but consume no ACL credits.
            require(bytes,19);
            if(bytes[2]==0) {
                int handle=le16(bytes,3)&0xfff;
                if(handle>0xeff || budget.client(handle)!=null)throw new IllegalArgumentException("Invalid synchronous HCI handle");
                synchronous.add(handle);
            }
            return one(Client.ANDROID,bytes);
        }
        if(code==0x05) {
            require(bytes,6);int handle=le16(bytes,3)&0xfff;Client client=budget.client(handle);
            if(bytes[2]==0) { budget.disconnected(handle);synchronous.remove(handle); }
            return one(client,bytes);
        }
        if(code==0x3e) {
            require(bytes,3);int sub=bytes[2]&255;
            if(sub==1 || sub==0x0a || sub==0x29)return connected(bytes,sub);
            if(sub==2)return both(bytes);
            if(sub==0x0d) {
                var result=new ArrayList<>(one(Client.ANDROID,bytes));
                byte[] legacy=legacyAdvertising(bytes);
                if(legacy!=null)result.add(new Delivery(Client.WATCH,legacy));
                return result;
            }
            int offset=switch(sub) {
                case 3,4,0x0c,0x1a,0x23 -> 4;
                case 5,6,7,0x14 -> 3;
                default -> -1;
            };
            return offset<0?one(Client.ANDROID,bytes):handle(bytes,offset);
        }
        // Encryption change/key refresh/payload timeout apply to one connection.
        if(code==8 || code==0x30 || code==0x59)return handle(bytes,3);
        if(code==0x57)return handle(bytes,2);
        if(code==0x10)return both(bytes); // Controller hardware error affects both stacks.
        return one(Client.ANDROID,bytes);
    }
    private List<Delivery> connected(byte[] bytes,int sub) {
        require(bytes,4);
        if(bytes[3]!=0) {
            Client client=initiating;initiationFailed();
            return one(client,client==Client.WATCH?new byte[]{0x3e,2,1,bytes[3]}:bytes);
        }
        require(bytes,sub==1?21:33);
        Client client=bytes[6]==0 && initiating!=null?initiating:Client.ANDROID;
        byte[] delivered=bytes.clone();
        if(client==Client.WATCH) {
            if(sub!=1) {
                delivered=new byte[21];System.arraycopy(bytes,0,delivered,0,14);
                delivered[1]=19;delivered[2]=1;System.arraycopy(bytes,26,delivered,14,7);
            }
            delivered[7]=(byte)watchTargetType;System.arraycopy(watchTarget,0,delivered,8,6);
        }
        budget.connected(client,le16(bytes,4)&0xfff,true);
        // A peripheral connection from Android can arrive during Watch's pending central initiation.
        if(bytes[6]==0)initiationFailed();
        return List.of(new Delivery(client,delivered));
    }
    private List<Delivery> completions(byte[] bytes) {
        require(bytes,3);int count=bytes[2]&255;
        if(bytes.length!=3+4*count)throw new IllegalArgumentException("Invalid completed-packet vector");
        var android=new ByteArrayOutputStream();var watch=new ByteArrayOutputStream();
        for(int i=0;i<count;i++) {
            int offset=3+4*i,handle=le16(bytes,offset)&0xfff;
            var completion=budget.completed(handle,le16(bytes,offset+2));
            if(completion.packets()==0)continue;
            var out=completion.client()==Client.WATCH?watch:android;
            out.write(handle&255);out.write(handle>>8);out.write(completion.packets()&255);out.write(completion.packets()>>8);
        }
        var result=new ArrayList<Delivery>();
        completed(result,Client.ANDROID,android.toByteArray());completed(result,Client.WATCH,watch.toByteArray());
        return result;
    }
    private static void completed(List<Delivery> result,Client client,byte[] entries) {
        if(entries.length==0)return;
        byte[] event=new byte[3+entries.length];event[0]=0x13;event[1]=(byte)(entries.length+1);event[2]=(byte)(entries.length/4);
        System.arraycopy(entries,0,event,3,entries.length);result.add(new Delivery(client,event));
    }
    /** Convert legacy-format records delivered by the controller's extended scanner for the existing Watch host. */
    private static byte[] legacyAdvertising(byte[] bytes) {
        require(bytes,4);int count=bytes[3]&255,offset=4,kept=0;var records=new ByteArrayOutputStream();
        for(int i=0;i<count;i++) {
            require(bytes,offset+24);int length=bytes[offset+23]&255;require(bytes,offset+24+length);
            int flags=le16(bytes,offset);
            if((flags&0x10)!=0 && (flags&0x60)==0 && length<=31 && (bytes[offset+2]&255)<=3) {
                int kind=(flags&8)!=0?4:(flags&4)!=0?1:(flags&1)!=0?0:(flags&2)!=0?2:3;
                records.write(kind);records.write(bytes[offset+2]&1);records.write(bytes,offset+3,6);
                records.write(length);records.write(bytes,offset+24,length);records.write(bytes[offset+13]);kept++;
            }
            offset+=24+length;
        }
        if(offset!=bytes.length)throw new IllegalArgumentException("Invalid extended advertising vector");
        if(kept==0)return null;
        byte[] data=records.toByteArray(),event=new byte[data.length+4];
        event[0]=0x3e;event[1]=(byte)(event.length-2);event[2]=2;event[3]=(byte)kept;
        System.arraycopy(data,0,event,4,data.length);return event;
    }
    private List<Delivery> handle(byte[] bytes,int offset) {
        require(bytes,offset+2);return one(budget.client(le16(bytes,offset)&0xfff),bytes);
    }
    private static List<Delivery> one(Client client,byte[] bytes) { return List.of(new Delivery(client==null?Client.ANDROID:client,bytes.clone())); }
    private static List<Delivery> both(byte[] bytes) { return List.of(new Delivery(Client.ANDROID,bytes.clone()),new Delivery(Client.WATCH,bytes.clone())); }
    private static void require(byte[] bytes,int minimum) { if(bytes.length<minimum)throw new IllegalArgumentException("Truncated HCI event"); }
    private static int le16(byte[] bytes,int offset) { return (bytes[offset]&255)|((bytes[offset+1]&255)<<8); }
}
