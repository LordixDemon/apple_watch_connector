package dev.applewatchandroid.bridge;

import java.util.Arrays;

/** Keeps Watch's existing local IRK scoped to its resolving-list entry, without changing Android's identity. */
final class SharedHciPeerIdentity implements AutoCloseable {
    private final int peerType;
    private final byte[] peerAddress,previousAddress,localAddress,peerIrk,localIrk;
    private boolean closed;
    SharedHciPeerIdentity(byte[] bond) {
        BluetoothBondSecretRecord.validateSerialized(bond);
        peerType=BluetoothBondSecretRecord.extractPeerIdentityAddressType(bond);
        peerAddress=BluetoothBondSecretRecord.extractPeerIdentityAddress(bond);
        previousAddress=BluetoothBondSecretRecord.extractPeerConnectionAddress(bond);
        localAddress=BluetoothBondSecretRecord.extractLocalAddress(bond);
        peerIrk=BluetoothBondSecretRecord.extractPeerIdentityResolvingKey(bond);
        localIrk=BluetoothBondSecretRecord.extractLocalIdentityResolvingKey(bond);
        if(peerType==1 && (peerAddress[5]&0xc0)!=0xc0) {
            close();throw new IllegalArgumentException("Watch resolving-list identity is not static");
        }
    }
    byte[] resolvingListCommand() {
        requireOpen();byte[] parameters=new byte[39];parameters[0]=(byte)peerType;
        System.arraycopy(peerAddress,0,parameters,1,6);System.arraycopy(peerIrk,0,parameters,7,16);System.arraycopy(localIrk,0,parameters,23,16);
        try { return HciCodec.buildCommand(0x2027,parameters); }
        finally { Arrays.fill(parameters,(byte)0); }
    }
    /** Translate Watch's legacy request to the extended initiator used by Android, with per-peer privacy. */
    byte[] createConnection(byte[] command) {
        requireOpen();
        if(command==null || command.length!=28 || command[0]!=0x0d || command[1]!=0x20 || command[2]!=25 || command[7]!=0)
            throw new IllegalArgumentException("Expected direct LE Create Connection command");
        byte[] target=Arrays.copyOfRange(command,9,15);
        try {
            if(!matchesPeer(command[8]&255,target))throw new IllegalArgumentException("Watch connection targets another peer");
        } finally { Arrays.fill(target,(byte)0); }
        byte[] parameters=new byte[26];parameters[0]=0;parameters[1]=3;parameters[2]=(byte)peerType;
        System.arraycopy(peerAddress,0,parameters,3,6);parameters[9]=1; // Initiating_PHYs: 1M.
        System.arraycopy(command,3,parameters,10,4); // Scan interval/window.
        System.arraycopy(command,16,parameters,14,12); // Connection interval, latency, supervision and event lengths.
        try { return HciCodec.buildCommand(0x2043,parameters); }
        finally { Arrays.fill(parameters,(byte)0); }
    }
    boolean matchesPeer(int type,byte[] address) {
        requireOpen();
        return address!=null && address.length==6 && type>=0 && type<=3 &&
                (((type&1)==peerType && Arrays.equals(peerAddress,address)) ||
                Arrays.equals(previousAddress,address) || BleSecureConnectionsCrypto.matchesRpa(address,peerIrk));
    }
    boolean matchesLocalAddress(byte[] address) { requireOpen();return Arrays.equals(localAddress,address); }
    byte[] fingerprint() {
        requireOpen();
        try {
            var hash=java.security.MessageDigest.getInstance("SHA-256");hash.update((byte)peerType);
            for(byte[] bytes:new byte[][]{peerAddress,localAddress,peerIrk,localIrk})hash.update(bytes);
            return hash.digest();
        } catch(java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }
    @Override public void close() {
        closed=true;
        for(byte[] value:new byte[][]{peerAddress,previousAddress,localAddress,peerIrk,localIrk})Arrays.fill(value,(byte)0);
    }
    private void requireOpen() { if(closed)throw new IllegalStateException("Watch HCI identity closed"); }
}
