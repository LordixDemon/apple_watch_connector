package dev.applewatchandroid.bridge;

import java.util.Arrays;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client;

/** Logical event masks and LE scanners belonging to two hosts on one physical radio. */
final class SharedHciRadioState {
    private static final byte[] DEFAULT_MASK={(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,0x1f,0,0};
    private final byte[][][] masks=new byte[2][3][8];
    private static final class Scan {
        byte[] parameters={0,0,1,0,0x60,0,0x60,0};
        boolean enabled;
    }
    private final Scan[] scans={new Scan(),new Scan()};
    SharedHciRadioState() { System.arraycopy(DEFAULT_MASK,0,masks[0][0],0,8); }
    void reset(Client client) {
        for(byte[] mask:masks[client.ordinal()])Arrays.fill(mask,(byte)0);
        System.arraycopy(DEFAULT_MASK,0,masks[client.ordinal()][0],0,8);
        scans[client.ordinal()]=new Scan();
    }
    byte[] eventMask(Client client,int page,byte[] parameters) {
        if(page<0 || page>2 || parameters==null || parameters.length!=8)throw new IllegalArgumentException("Invalid HCI event mask");
        System.arraycopy(parameters,0,masks[client.ordinal()][page],0,8);
        return eventMask(page);
    }
    byte[] eventMask(int page) {
        byte[] combined=new byte[8];
        for(int i=0;i<8;i++)combined[i]=(byte)(masks[0][page][i]|masks[1][page][i]);
        return combined;
    }
    void scanParameters(Client client,byte[] parameters,boolean extended) {
        if(parameters==null)throw new IllegalArgumentException("Missing LE scan parameters");
        byte[] canonical;
        if(extended) {
            if(parameters.length<3 || (parameters[2]!=1 && parameters[2]!=4 && parameters[2]!=5) ||
                    parameters.length!=3+5*Integer.bitCount(parameters[2]))throw new IllegalArgumentException("Invalid extended LE scan parameters");
            canonical=parameters.clone();
        } else {
            if(parameters.length!=7)throw new IllegalArgumentException("Invalid legacy LE scan parameters");
            canonical=new byte[]{parameters[5],parameters[6],1,parameters[0],parameters[1],parameters[2],parameters[3],parameters[4]};
        }
        if((canonical[0]&255)>3 || (canonical[1]&255)>3)throw new IllegalArgumentException("Invalid LE scan address or filter policy");
        for(int offset=3;offset<canonical.length;offset+=5) {
            int interval=le16(canonical,offset+1),window=le16(canonical,offset+3);
            if((canonical[offset]&255)>1 || interval<4 || interval>0x4000 || window<4 || window>interval)
                throw new IllegalArgumentException("Invalid LE scan timing");
        }
        scans[client.ordinal()].parameters=canonical;
    }
    void scanEnabled(Client client,boolean enabled) { scans[client.ordinal()].enabled=enabled; }
    boolean scanEnabled(Client client) { return scans[client.ordinal()].enabled; }
    boolean scanEnabled() { return scans[0].enabled || scans[1].enabled; }
    /** Physical extended-scan parameters; preserve Android's requested PHYs and add Watch's 1M scanner. */
    byte[] scanParameters() {
        Scan android=scans[0],watch=scans[1];
        if(!watch.enabled)return android.parameters.clone();
        if(!android.enabled)return watch.parameters.clone();
        int phys=(android.parameters[2]|watch.parameters[2])&5;
        byte[] combined=new byte[3+5*Integer.bitCount(phys)];
        combined[0]=android.parameters[0];
        combined[1]=(byte)(android.parameters[1]==watch.parameters[1]?android.parameters[1]:0);combined[2]=(byte)phys;
        int out=3;
        for(int phy:new int[]{1,4})if((phys&phy)!=0) {
            int a=offset(android.parameters,phy),w=offset(watch.parameters,phy);
            if(a<0 || w<0)System.arraycopy(a<0?watch.parameters:android.parameters,a<0?w:a,combined,out,5);
            else {
                combined[out]=(byte)(android.parameters[a]|watch.parameters[w]);
                int interval=Math.min(le16(android.parameters,a+1),le16(watch.parameters,w+1));
                int window=Math.min(interval,Math.max(le16(android.parameters,a+3),le16(watch.parameters,w+3)));
                put16(combined,out+1,interval);put16(combined,out+3,window);
            }
            out+=5;
        }
        return combined;
    }
    private static int offset(byte[] parameters,int phy) {
        if((parameters[2]&phy)==0)return -1;
        return phy==4 && (parameters[2]&1)!=0?8:3;
    }
    private static int le16(byte[] bytes,int offset) { return (bytes[offset]&255)|((bytes[offset+1]&255)<<8); }
    private static void put16(byte[] bytes,int offset,int value) { bytes[offset]=(byte)value;bytes[offset+1]=(byte)(value>>8); }
}
