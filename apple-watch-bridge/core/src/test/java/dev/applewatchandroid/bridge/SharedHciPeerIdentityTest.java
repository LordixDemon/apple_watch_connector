package dev.applewatchandroid.bridge;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class SharedHciPeerIdentityTest {
    private static final byte[] LOCAL={1,2,3,4,5,(byte)0xc0},PEER={6,7,8,9,10,(byte)0xc0},PREVIOUS={11,12,13,14,15,0x40};
    private static byte[] key(int seed) { byte[] key=new byte[16];for(int i=0;i<16;i++)key[i]=(byte)(seed+i);return key; }
    private static byte[] bond() { return BluetoothBondSecretRecord.encode(1,LOCAL,1,PREVIOUS,1,PEER,key(32),key(64),key(96),16); }
    @Test public void resolvingListEntryContainsOnlyTheSavedPeerAndItsTwoIrks() {
        byte[] bond=bond(),before=bond.clone();
        try(var identity=new SharedHciPeerIdentity(bond)) {
            byte[] command=identity.resolvingListCommand();assertEquals(42,command.length);
            assertArrayEquals(new byte[]{0x27,0x20,39,1},Arrays.copyOf(command,4));assertArrayEquals(PEER,Arrays.copyOfRange(command,4,10));
            assertArrayEquals(key(96),Arrays.copyOfRange(command,10,26));assertArrayEquals(key(64),Arrays.copyOfRange(command,26,42));
            assertArrayEquals(before,bond);assertTrue(identity.matchesLocalAddress(LOCAL));assertFalse(identity.matchesLocalAddress(PEER));
        }
    }
    @Test public void connectionUsesPeerScopedPrivacyWithoutChangingOriginalHostCommand() {
        try(var identity=new SharedHciPeerIdentity(bond())) {
            byte[] host=HciCodec.buildCommand(0x200d,HciCodec.buildLeCreateConnectionParameters(PREVIOUS,1,1));byte[] before=host.clone();
            byte[] physical=identity.createConnection(host);assertArrayEquals(before,host);
            assertArrayEquals(new byte[]{0x43,0x20,26,0,3,1},Arrays.copyOf(physical,6));
            assertArrayEquals(PEER,Arrays.copyOfRange(physical,6,12));assertEquals(1,physical[12]);
            assertArrayEquals(Arrays.copyOfRange(host,3,7),Arrays.copyOfRange(physical,13,17));
            assertArrayEquals(Arrays.copyOfRange(host,16,28),Arrays.copyOfRange(physical,17,29));
            byte[] foreign=host.clone();Arrays.fill(foreign,9,15,(byte)0x22);
            assertThrows(IllegalArgumentException.class,()->identity.createConnection(foreign));
        }
    }
    @Test public void closedIdentityCannotGenerateCommandsOrMatchDeviceAddresses() {
        var identity=new SharedHciPeerIdentity(bond());identity.close();identity.close();
        assertThrows(IllegalStateException.class,identity::resolvingListCommand);
        assertThrows(IllegalStateException.class,()->identity.matchesPeer(1,PEER));
        assertThrows(IllegalStateException.class,()->identity.matchesLocalAddress(LOCAL));
        byte[] invalid=bond();invalid[25]=0x40;
        assertThrows(IllegalArgumentException.class,()->new SharedHciPeerIdentity(invalid));
    }
}
