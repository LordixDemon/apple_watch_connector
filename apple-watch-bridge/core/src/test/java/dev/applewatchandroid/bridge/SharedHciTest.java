package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client.*;
import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Random;
import org.junit.Test;

public final class SharedHciTest {

    // --- SharedHciAclBudgetTest ---

    private static byte[] packet(int handle) { return new byte[]{(byte)handle,(byte)((handle>>8)|0x20),1,0,0}; }

    @Test public void separateLeBuffersPreserveAllClassicCapacityAndIsolateCompletions() {
            var budget=new SharedHciAclBudget(50,16);
            assertEquals(50,budget.advertisedPackets(ANDROID,false));assertEquals(0,budget.advertisedPackets(WATCH,false));
            assertEquals(12,budget.advertisedPackets(ANDROID,true));assertEquals(4,budget.advertisedPackets(WATCH,true));
            budget.connected(ANDROID,1,false);budget.connected(ANDROID,2,true);budget.connected(WATCH,3,true);
            for(int i=0;i<50;i++)assertTrue(budget.claim(ANDROID,packet(1)));
            for(int i=0;i<12;i++)assertTrue(budget.claim(ANDROID,packet(2)));
            for(int i=0;i<4;i++)assertTrue(budget.claim(WATCH,packet(3)));
            assertFalse(budget.claim(ANDROID,packet(1)));assertFalse(budget.claim(ANDROID,packet(2)));assertFalse(budget.claim(WATCH,packet(3)));
            assertEquals(new SharedHciAclBudget.Completion(WATCH,4),budget.completed(3,4));
            assertFalse(budget.claim(ANDROID,packet(2)));assertTrue(budget.claim(WATCH,packet(3)));
            assertEquals(new SharedHciAclBudget.Completion(ANDROID,3),budget.completed(2,3));
            for(int i=0;i<3;i++)assertTrue(budget.claim(ANDROID,packet(2)));
            assertFalse(budget.claim(ANDROID,packet(2)));
        }

    @Test public void sharedControllerNeverOversubscribesDuringMixedDeviceTraffic() {
            var budget=new SharedHciAclBudget(12,0);var random=new Random(7);
            budget.connected(ANDROID,1,false);budget.connected(ANDROID,2,true);budget.connected(WATCH,3,true);
            int[] sent=new int[4];
            for(int i=0;i<10000;i++) {
                int handle=1+random.nextInt(3);var client=handle==3?WATCH:ANDROID;
                if(random.nextBoolean()) {
                    if(budget.claim(client,packet(handle)))sent[handle]++;
                } else {
                    int count=random.nextInt(sent[handle]+1);
                    assertEquals(new SharedHciAclBudget.Completion(client,count),budget.completed(handle,count));sent[handle]-=count;
                }
                assertTrue(sent[1]+sent[2]<=9);assertTrue(sent[3]<=3);assertTrue(sent[1]+sent[2]+sent[3]<=12);
            }
        }

    @Test public void ownershipAndDuplicateConnectionCannotLeakPacketCredits() {
            var budget=new SharedHciAclBudget(12,0);budget.connected(WATCH,1,true);
            for(int i=0;i<3;i++)assertTrue(budget.claim(WATCH,packet(1)));
            budget.connected(WATCH,1,true);assertFalse(budget.claim(WATCH,packet(1)));
            assertThrows(IllegalArgumentException.class,()->budget.connected(ANDROID,1,true));
            assertThrows(IllegalArgumentException.class,()->budget.claim(ANDROID,packet(1)));
            assertThrows(IllegalArgumentException.class,()->budget.claim(WATCH,new byte[]{1,0,2,0,0}));
            budget.disconnected(1);budget.connected(WATCH,1,true);assertTrue(budget.claim(WATCH,packet(1)));
            assertEquals(new SharedHciAclBudget.Completion(WATCH,1),budget.completed(1,10));
            assertEquals(new SharedHciAclBudget.Completion(ANDROID,3),budget.completed(700,3));
        }

    @Test public void recentlyDisconnectedHandlesMatchOnlyPriorOwnerAndClearOnReuse() {
            var budget=new SharedHciAclBudget(12,4);
            budget.connected(ANDROID,5,false);
            assertFalse(budget.isRecentlyDisconnected(ANDROID,packet(5)));
            budget.disconnected(5);
            assertTrue(budget.isRecentlyDisconnected(ANDROID,packet(5)));
            assertFalse(budget.isRecentlyDisconnected(WATCH,packet(5)));
            assertFalse(budget.isRecentlyDisconnected(ANDROID,packet(99)));
            assertThrows(IllegalArgumentException.class,()->budget.isRecentlyDisconnected(ANDROID,new byte[]{5,0,9,0,0}));
            budget.connected(WATCH,5,true);
            assertFalse(budget.isRecentlyDisconnected(ANDROID,packet(5)));
            assertFalse(budget.isRecentlyDisconnected(WATCH,packet(5)));
        }

    // --- SharedHciCommandQueueTest ---

    private static byte[] command(int opcode) { return new byte[]{(byte)opcode,(byte)(opcode>>8),0}; }

    private static byte[] complete(int opcode,int credits) { return new byte[]{0x0e,4,(byte)credits,(byte)opcode,(byte)(opcode>>8),0}; }

    @Test public void sameOpcodeFromBothStacksIsSerializedAndRepliesCannotCross() {
            var queue=new SharedHciCommandQueue();
            byte[] input=command(0x1005);queue.offer(ANDROID,input);queue.offer(WATCH,input);Arrays.fill(input,(byte)0);
            var first=queue.next();assertEquals(ANDROID,first.client());assertEquals(0x1005,first.opcode());assertNull(queue.next());
            assertEquals(ANDROID,queue.response(complete(0x1005,4)));assertArrayEquals(new byte[3],first.bytes());
            assertEquals(WATCH,queue.next().client());assertNull(queue.next());
            assertEquals(WATCH,queue.response(complete(0x1005,1)));assertNull(queue.next());
        }

    @Test public void burstTrafficDoesNotStarveEitherStack() {
            var queue=new SharedHciCommandQueue();
            for(int i=0;i<64;i++) { queue.offer(ANDROID,command(0x1005));queue.offer(WATCH,command(0x2002)); }
            for(int i=0;i<128;i++) {
                var next=queue.next();assertEquals(i%2==0?ANDROID:WATCH,next.client());
                int opcode=next.opcode();assertEquals(next.client(),queue.response(complete(opcode,1)));
            }
            assertNull(queue.next());
        }

    @Test public void asynchronousStatusReleasesTheCommandSlotButZeroCreditsDoNot() {
            var queue=new SharedHciCommandQueue();queue.offer(WATCH,command(0x200d));queue.offer(ANDROID,command(0x1001));
            // Android is chosen first when both queues were initially nonempty.
            assertEquals(ANDROID,queue.next().client());queue.response(complete(0x1001,1));
            assertEquals(WATCH,queue.next().client());
            assertEquals(WATCH,queue.response(new byte[]{0x0f,4,0,0,0x0d,0x20}));
            queue.offer(ANDROID,command(0x1009));assertNull(queue.next());
            assertNull(queue.response(complete(0,1)));assertEquals(ANDROID,queue.next().client());
        }

    @Test public void mismatchedReplyAndMalformedInputDoNotConsumeThePendingCommand() {
            var queue=new SharedHciCommandQueue();queue.offer(WATCH,command(0x2019));queue.next();
            assertThrows(IllegalStateException.class,()->queue.response(complete(0x1005,1)));
            assertThrows(IllegalArgumentException.class,()->queue.response(new byte[]{0x0e,5,1,0x19,0x20,0}));
            assertEquals(WATCH,queue.response(complete(0x2019,1)));
            assertThrows(IllegalArgumentException.class,()->queue.offer(WATCH,new byte[]{1,0,2}));
        }

    @Test public void shutdownAndClientDetachWipeQueuedKeyBearingCommands() {
            var queue=new SharedHciCommandQueue();queue.offer(WATCH,command(0x2019));var inFlight=queue.next();
            queue.offer(ANDROID,command(0x1001));queue.offer(WATCH,command(0x200d));queue.removeQueued(WATCH);
            queue.response(complete(0x2019,1));assertEquals(ANDROID,queue.next().client());
            queue.close();assertArrayEquals(new byte[3],inFlight.bytes());assertNull(queue.next());
        }

    @Test public void radioControlCommandsDoNotBelongToOrGetCancelledWithEitherClient() {
            var queue=new SharedHciCommandQueue();queue.offer(ANDROID,command(0x1001));
            queue.offerInternal(command(0x2027));queue.offer(WATCH,command(0x200d));queue.removeQueued(WATCH);
            var control=queue.next();assertNull(control.client());assertEquals(0x2027,control.opcode());
            assertNull(queue.next());assertSame(control,queue.pending());
            assertNull(queue.response(complete(0x2027,1)));assertArrayEquals(new byte[3],control.bytes());
            assertEquals(ANDROID,queue.next().client());
        }

    @Test public void oneBlockedLeInitiationDoesNotBlockTheOtherClientsCancellation() {
            var queue=new SharedHciCommandQueue();queue.offer(ANDROID,command(0x200d));queue.offer(WATCH,command(0x200e));
            assertEquals(WATCH,queue.peek(c->c.opcode()!=0x200d).client());
            assertEquals(WATCH,queue.next(c->c.opcode()!=0x200d).client());queue.response(complete(0x200e,1));
            assertNull(queue.next(c->c.opcode()!=0x200d));assertEquals(ANDROID,queue.next().client());
        }

    // --- SharedHciEventRouterTest ---

    private static final byte[] TARGET={1,2,3,4,5,(byte)0xc0};

    private static byte[] connection(int handle,int role,int sub) {
            byte[] event=new byte[sub==1?21:33];event[0]=0x3e;event[1]=(byte)(event.length-2);event[2]=(byte)sub;
            event[4]=(byte)handle;event[5]=(byte)(handle>>8);event[6]=(byte)role;event[7]=3;
            for(int i=8;i<event.length;i++)event[i]=(byte)(i+1);
            return event;
        }

    private static byte[] acl(int handle) { return new byte[]{(byte)handle,(byte)((handle>>8)|0x20),1,0,7}; }

    @Test public void androidPeripheralCannotStealPendingWatchConnectionAndWatchEventIsNormalized() {
            var budget=new SharedHciAclBudget(50,16);var router=new SharedHciEventRouter(budget);
            router.initiating(WATCH,1,TARGET);
            assertEquals(ANDROID,router.event(connection(1,1,0x0a)).get(0).client());assertTrue(router.initiating());
            byte[] enhanced=connection(2,0,0x0a);var delivery=router.event(enhanced).get(0);
            assertEquals(WATCH,delivery.client());assertFalse(router.initiating());
            HciCodec.LeConnectionComplete parsed=HciCodec.parseLeConnectionComplete(delivery.bytes());
            assertNotNull(parsed);assertEquals(2,parsed.connectionHandle);assertEquals(1,parsed.peerAddressType);assertArrayEquals(TARGET,parsed.peerAddress);
            assertArrayEquals(Arrays.copyOfRange(enhanced,26,33),Arrays.copyOfRange(delivery.bytes(),14,21));
            assertEquals(ANDROID,router.acl(acl(1)).get(0).client());assertEquals(WATCH,router.acl(acl(2)).get(0).client());
            assertEquals(WATCH,budget.client(2));assertEquals(ANDROID,budget.client(1));
        }

    @Test public void mixedCompletedPacketVectorReturnsOnlyEachStacksOwnHandlesAndCredits() {
            var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);
            budget.connected(ANDROID,1,false);budget.connected(ANDROID,2,true);budget.connected(WATCH,3,true);
            for(int i=0;i<3;i++) { assertTrue(budget.claim(ANDROID,acl(1)));assertTrue(budget.claim(ANDROID,acl(2)));assertTrue(budget.claim(WATCH,acl(3))); }
            var result=router.event(new byte[]{0x13,13,3,3,0,2,0,1,0,1,0,2,0,3,0});
            assertEquals(2,result.size());assertEquals(ANDROID,result.get(0).client());assertEquals(WATCH,result.get(1).client());
            assertArrayEquals(new byte[]{0x13,9,2,1,0,1,0,2,0,3,0},result.get(0).bytes());
            assertArrayEquals(new byte[]{0x13,5,1,3,0,2,0},result.get(1).bytes());
            assertTrue(budget.claim(WATCH,acl(3)));assertTrue(budget.claim(WATCH,acl(3)));assertFalse(budget.claim(WATCH,acl(3)));
        }

    @Test public void watchEncryptionAndDisconnectAreNotExposedToAndroid() {
            var budget=new SharedHciAclBudget(50,8);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,0x123,true);
            for(byte[] event:new byte[][]{{8,4,0,0x23,1,1},{0x30,3,0,0x23,1},{0x3e,13,5,0x23,1,0,0,0,0,0,0,0,0,0,0}})
                assertEquals(WATCH,router.event(event).get(0).client());
            assertEquals(WATCH,router.event(new byte[]{5,4,0,0x23,1,0x13}).get(0).client());assertNull(budget.client(0x123));
            assertEquals(ANDROID,router.event(new byte[]{8,4,0,0x23,1,1}).get(0).client());
        }

    @Test public void extendedScanFeedsExistingWatchAdvertisementParserWithoutChangingAndroidReport() {
            var router=new SharedHciEventRouter(new SharedHciAclBudget(50,8));byte[] extended=new byte[31];
            extended[0]=0x3e;extended[1]=29;extended[2]=0x0d;extended[3]=1;extended[4]=0x13;extended[6]=1;
            System.arraycopy(TARGET,0,extended,7,6);extended[17]=-45;extended[27]=3;extended[28]=2;extended[29]=1;extended[30]=6;
            var result=router.event(extended);assertEquals(2,result.size());assertArrayEquals(extended,result.get(0).bytes());
            var reports=HciCodec.parseLegacyAdvertisingReports(result.get(1).bytes());assertEquals(1,reports.size());
            var report=reports.get(0);assertArrayEquals(TARGET,report.address);assertEquals(0,report.eventType);assertEquals(-45,report.rssi);
            assertArrayEquals(new byte[]{2,1,6},report.data);
            extended[4]=0x33;assertEquals(1,router.event(extended).size()); // Incomplete data is not synthesized as a complete advertisement.
        }

    @Test public void malformedVectorsDoNotConsumeCreditsAndFailedConnectionsReleaseInitiation() {
            var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,1,true);
            for(int i=0;i<3;i++)assertTrue(budget.claim(WATCH,acl(1)));
            assertThrows(IllegalArgumentException.class,()->router.event(new byte[]{0x13,5,2,1,0,3,0}));
            assertFalse(budget.claim(WATCH,acl(1)));
            router.initiating(WATCH,1,TARGET);assertThrows(IllegalStateException.class,()->router.initiating(ANDROID,1,TARGET));
            var failure=router.event(new byte[]{0x3e,2,0x0a,0x3e}).get(0);assertEquals(WATCH,failure.client());assertFalse(router.initiating());
            assertEquals(0x3e,HciCodec.parseLeConnectionComplete(failure.bytes()).status);
        }

    @Test public void scoOwnershipDoesNotConsumeAclCreditsAndIsClearedOnDisconnect() {
            var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,1,true);
            for(int n=0;n<3;n++)assertTrue(budget.claim(WATCH,acl(1)));
            byte[] audio=new byte[19];audio[0]=0x2c;audio[1]=17;audio[3]=2;audio[4]=1;audio[11]=2;
            assertEquals(ANDROID,router.event(audio).get(0).client());assertEquals(ANDROID,router.client(0x102));assertNull(budget.client(0x102));
            assertArrayEquals(new byte[]{0x13,5,1,2,1,4,0},router.event(new byte[]{0x13,5,1,2,1,4,0}).get(0).bytes());
            assertFalse(budget.claim(WATCH,acl(1))); // SCO completions cannot return Watch ACL credits.
            router.event(new byte[]{5,4,0,2,1,0x13});assertNull(router.client(0x102));
            budget.connected(WATCH,0x102,true);assertEquals(WATCH,router.client(0x102));
        }

    @Test public void failedOrConflictingSynchronousConnectionsCannotClaimWatchHandles() {
            var budget=new SharedHciAclBudget(12,0);var router=new SharedHciEventRouter(budget);budget.connected(WATCH,1,true);
            byte[] audio=new byte[19];audio[0]=0x2c;audio[1]=17;audio[2]=0x1f;audio[3]=2;
            assertEquals(ANDROID,router.event(audio).get(0).client());assertNull(router.client(2));
            audio[2]=0;audio[3]=1;assertThrows(IllegalArgumentException.class,()->router.event(audio));
            assertEquals(WATCH,router.client(1));
        }

    // --- SharedHciPeerIdentityTest ---

    private static final byte[] LOCAL={1,2,3,4,5,(byte)0xc0}

    ,PEER={6,7,8,9,10,(byte)0xc0}

    ,PREVIOUS={11,12,13,14,15,0x40};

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

    // --- SharedHciRadioStateTest ---

    @Test public void eachStacksMasksSurviveTheOtherStacksChangesAndLogicalReset() {
            var state=new SharedHciRadioState();
            byte[] watch={3,0,0,0,0,0,0,0},android={0,4,0,0,0,0,0,0};
            state.eventMask(WATCH,1,watch);assertArrayEquals(new byte[]{3,4,0,0,0,0,0,0},state.eventMask(ANDROID,1,android));
            state.reset(ANDROID);assertArrayEquals(watch,state.eventMask(1));
            state.eventMask(ANDROID,1,android);state.reset(WATCH);assertArrayEquals(android,state.eventMask(1));
        }

    @Test public void stoppingWatchScanPreservesAndroidCodedAnd1mParameters() {
            var state=new SharedHciRadioState();
            byte[] android={3,1,5,0,0x60,0,0x10,0,0,0x60,0,0x10,0};
            state.scanParameters(ANDROID,android,true);state.scanEnabled(ANDROID,true);
            state.scanParameters(WATCH,new byte[]{1,0x30,0,0x20,0,1,0},false);state.scanEnabled(WATCH,true);
            assertArrayEquals(new byte[]{3,0,5,1,0x30,0,0x20,0,0,0x60,0,0x10,0},state.scanParameters());
            state.scanEnabled(WATCH,false);assertTrue(state.scanEnabled());assertArrayEquals(android,state.scanParameters());
            state.reset(WATCH);assertTrue(state.scanEnabled());assertArrayEquals(android,state.scanParameters());
        }

    @Test public void stoppingAndroidScanPreservesWatchScannerAndTimingIsValidForBoth() {
            var state=new SharedHciRadioState();
            state.scanParameters(WATCH,new byte[]{0,0x60,0,0x60,0,1,0},false);state.scanEnabled(WATCH,true);
            state.scanParameters(ANDROID,new byte[]{0,0,1,1,0x20,0,0x10,0},true);state.scanEnabled(ANDROID,true);
            assertArrayEquals(new byte[]{0,0,1,1,0x20,0,0x20,0},state.scanParameters());
            state.reset(ANDROID);assertTrue(state.scanEnabled());assertArrayEquals(new byte[]{1,0,1,0,0x60,0,0x60,0},state.scanParameters());
        }

    @Test public void invalidUpdatesDoNotReplaceAnExistingScanner() {
            var state=new SharedHciRadioState();state.scanEnabled(WATCH,true);byte[] before=state.scanParameters();
            for(byte[] invalid:new byte[][]{{0,0,2},{0,0,1,0,4,0,5,0},{0,0,5,0,4,0,4,0},{0,0,1,2,4,0,4,0}})
                assertThrows(IllegalArgumentException.class,()->state.scanParameters(WATCH,invalid,true));
            assertArrayEquals(before,state.scanParameters());
        }
}
