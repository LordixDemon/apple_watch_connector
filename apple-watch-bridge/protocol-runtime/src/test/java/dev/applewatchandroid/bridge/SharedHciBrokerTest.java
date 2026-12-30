package dev.applewatchandroid.bridge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.Test;
import static org.junit.Assert.*;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client.*;

public class SharedHciBrokerTest {
    private static final class Serial implements Executor {
        final ArrayDeque<Runnable> work=new ArrayDeque<>();
        public void execute(Runnable action) { work.add(action); }
        void drain() { for(int i=0;!work.isEmpty();i++) { if(i>1000)throw new AssertionError("Actor did not quiesce");work.remove().run(); } }
    }
    private static final class Physical implements BluetoothController {
        int initializations,closes,sco,iso;final List<byte[]> commands=new ArrayList<>(),acl=new ArrayList<>();
        public void initialize(Callbacks callbacks) { initializations++; }
        public void sendHciCommand(byte[] bytes) { commands.add(bytes.clone()); }
        public void sendAclData(byte[] bytes) { acl.add(bytes.clone()); }
        public void sendScoData(byte[] bytes) { sco++; }
        public void sendIsoData(byte[] bytes) { iso++; }
        public void close() { closes++; }
    }
    private static final class Client implements BluetoothController.Callbacks {
        int initialized,failed,sco,iso;final List<byte[]> events=new ArrayList<>(),acl=new ArrayList<>();
        public void initializationComplete(int status) { assertEquals(0,status);initialized++; }
        public void hciEventReceived(byte[] bytes) { events.add(bytes.clone()); }
        public void aclDataReceived(byte[] bytes) { acl.add(bytes.clone()); }
        public void scoDataReceived(byte[] bytes) { sco++; }
        public void isoDataReceived(byte[] bytes) { iso++; }
        public void transportFailed(java.io.IOException failure) { failed++; }
    }
    private static final class Fixture {
        final Serial actor=new Serial();final Physical physical=new Physical();
        final SharedHciBroker broker;
        final BluetoothController android,watch;
        final Client a=new Client(),w=new Client();
        Fixture() throws Exception { this(null); }
        Fixture(SharedHciPeerIdentity peer) throws Exception {
            broker=new SharedHciBroker(physical,actor,50,16,peer);android=broker.port(ANDROID);watch=broker.port(WATCH);
            android.initialize(a);watch.initialize(w);actor.drain();
        }
        void response(byte[] bytes) { broker.hciEventReceived(bytes);actor.drain(); }
    }
    private static byte[] command(int opcode) { return HciCodec.buildCommand(opcode,new byte[0]); }
    private static byte[] complete(int opcode) { return new byte[]{0x0e,4,1,(byte)opcode,(byte)(opcode>>8),0}; }
    private static byte[] connected(int handle) { byte[] event=new byte[21];event[0]=0x3e;event[1]=19;event[2]=1;event[4]=(byte)handle;event[7]=1;return event; }
    private static byte[] acl(int handle) { return new byte[]{(byte)handle,0x20,1,0,9}; }
    private static byte[] status(int opcode,int result) { return new byte[]{0x0f,4,(byte)result,1,(byte)opcode,(byte)(opcode>>8)}; }
    private static byte[] failure(int result) { byte[] event=new byte[33];event[0]=0x3e;event[1]=31;event[2]=0x0a;event[3]=(byte)result;return event; }
    private static byte[] nativeCreate(boolean background) {
        byte[] parameters=new byte[26];parameters[0]=(byte)(background?1:0);parameters[1]=3;parameters[9]=1;
        parameters[3]=42;return HciCodec.buildCommand(0x2043,parameters);
    }
    private static void background(Fixture f) throws Exception {
        f.android.sendHciCommand(nativeCreate(true));f.actor.drain();f.response(status(0x2043,0));
    }
    private static void requestWatch(Fixture f) throws Exception {
        f.watch.sendHciCommand(HciCodec.buildCommand(0x200d,HciCodec.buildLeCreateConnectionParameters(PREVIOUS,1,1)));f.actor.drain();
    }
    private static final byte[] LOCAL={1,2,3,4,5,(byte)0xc0},PEER={6,7,8,9,10,(byte)0xc0},PREVIOUS={11,12,13,14,15,0x40};
    private static SharedHciPeerIdentity identity() { return new SharedHciPeerIdentity(BluetoothBondSecretRecord.encode(1,LOCAL,1,PREVIOUS,1,PEER,new byte[16],new byte[16],new byte[16],16)); }
    private static void connectWatch(Fixture f) throws Exception {
        f.watch.sendHciCommand(HciCodec.buildCommand(0x200d,HciCodec.buildLeCreateConnectionParameters(PREVIOUS,1,1)));f.actor.drain();
        f.response(new byte[]{0x0f,4,0,1,0x43,0x20});f.response(connected(1));
    }
    @Test public void logicalInitializeAndResetNeverInitializeOrResetThePhysicalController() throws Exception {
        var f=new Fixture();f.android.sendHciCommand(command(0x0c03));f.watch.sendHciCommand(command(0x0c03));f.actor.drain();
        assertEquals(0,f.physical.initializations);assertEquals(0,f.physical.commands.size());assertEquals(0,f.physical.closes);
        assertArrayEquals(complete(0x0c03),f.a.events.get(0));assertArrayEquals(complete(0x0c03),f.w.events.get(0));
    }
    @Test public void androidRestartDoesNotRepeatAnAlreadyAppliedGlobalHostFeatureWithWatchConnected() throws Exception {
        var f=new Fixture(identity());byte[] feature=HciCodec.buildCommand(0x2074,new byte[]{32,1});
        f.android.sendHciCommand(feature);f.actor.drain();f.response(complete(0x2074));connectWatch(f);
        int sent=f.physical.commands.size();f.android.close();f.actor.drain();
        var replacement=new Client();var port=f.broker.port(ANDROID);port.initialize(replacement);f.actor.drain();
        port.sendHciCommand(command(0x0c03));port.sendHciCommand(feature);f.actor.drain();
        assertEquals(sent,f.physical.commands.size());
        assertArrayEquals(complete(0x2074),replacement.events.get(1));
        f.watch.sendAclData(acl(1));f.actor.drain();
        assertEquals(1,f.physical.acl.size());assertEquals(0,f.physical.closes);assertEquals(0,f.w.failed);
    }
    @Test public void failedOrChangedHostFeatureWritesAreNeverReportedAsAlreadyApplied() throws Exception {
        var f=new Fixture();byte[] enabled=HciCodec.buildCommand(0x2074,new byte[]{32,1});
        byte[] disabled=HciCodec.buildCommand(0x2074,new byte[]{32,0});byte[] refused=complete(0x2074);refused[5]=0x0c;
        f.android.sendHciCommand(enabled);f.actor.drain();f.response(refused);
        f.android.sendHciCommand(enabled);f.actor.drain();assertEquals(2,f.physical.commands.size());f.response(complete(0x2074));
        f.android.sendHciCommand(disabled);f.actor.drain();assertEquals(3,f.physical.commands.size());f.response(refused);
        f.android.sendHciCommand(disabled);f.actor.drain();assertEquals(4,f.physical.commands.size());f.response(complete(0x2074));
        f.android.sendHciCommand(disabled);f.actor.drain();assertEquals(4,f.physical.commands.size());
        assertArrayEquals(complete(0x2074),f.a.events.get(4));
    }
    @Test public void sameCommandRepliesAndPhysicalPacketCapacityAreSeparatedBetweenClients() throws Exception {
        var f=new Fixture();f.android.sendHciCommand(command(0x2002));f.watch.sendHciCommand(command(0x2002));f.actor.drain();
        assertEquals(1,f.physical.commands.size());
        f.response(new byte[]{0x0e,7,1,2,0x20,0,0,(byte)1,16});
        assertEquals(1,f.a.events.size());assertEquals(0,f.w.events.size());assertEquals(12,f.a.events.get(0)[8]);assertEquals(2,f.physical.commands.size());
        f.response(new byte[]{0x0e,7,1,2,0x20,0,0,(byte)1,16});assertEquals(4,f.w.events.get(0)[8]);
    }
    @Test public void aclOwnershipFailureDetachesOnlyTheOffendingClientWhileAndroidAudioKeepsFlowing() throws Exception {
        var f=new Fixture();f.response(connected(1));f.android.sendAclData(acl(1));f.watch.sendAclData(acl(1));f.actor.drain();
        assertEquals(1,f.w.failed);assertEquals(0,f.a.failed);assertEquals(0,f.physical.closes);assertEquals(1,f.physical.acl.size());
        f.android.sendScoData(new byte[]{1});f.android.sendIsoData(new byte[]{2});f.actor.drain();assertEquals(1,f.physical.sco);assertEquals(1,f.physical.iso);
        f.broker.scoDataReceived(new byte[]{3});f.broker.isoDataReceived(new byte[]{4});f.actor.drain();assertEquals(1,f.a.sco);assertEquals(1,f.a.iso);assertEquals(0,f.w.sco);
    }
    @Test public void lateReplyFromAClosedClientCannotReachItsReplacementOrBreakTheWatchPort() throws Exception {
        var f=new Fixture();f.android.sendHciCommand(command(0x1001));f.actor.drain();f.android.close();f.actor.drain();
        var replacement=new Client();f.broker.port(ANDROID).initialize(replacement);f.actor.drain();
        f.response(complete(0x1001));assertEquals(0,replacement.events.size());assertEquals(0,f.physical.closes);
        f.watch.sendHciCommand(command(0x1009));f.actor.drain();f.response(complete(0x1009));assertEquals(1,f.w.events.size());
    }
    @Test public void stalePortCannotCloseOrSendCommandsThroughItsReplacement() throws Exception {
        var f=new Fixture();f.watch.close();f.actor.drain();var replacement=new Client();var newPort=f.broker.port(WATCH);
        newPort.initialize(replacement);f.actor.drain();
        f.watch.close();f.watch.sendHciCommand(command(0x1001));f.actor.drain();
        assertEquals(0,replacement.failed);assertEquals(0,f.physical.commands.size());
        newPort.sendHciCommand(command(0x1009));f.actor.drain();f.response(complete(0x1009));assertEquals(1,replacement.events.size());
    }
    @Test public void closingAndroidDisconnectsItsHandlesAndKeepsTheSharedControllerAlive() throws Exception {
        var f=new Fixture();f.response(connected(1));f.android.close();f.actor.drain();
        assertArrayEquals(HciCodec.buildCommand(0x0406,HciCodec.buildDisconnectParameters(1)),f.physical.commands.get(0));
        f.response(new byte[]{0x0f,4,0,1,6,4});f.response(new byte[]{5,4,0,1,0,0x13});
        assertEquals(0,f.physical.closes);assertEquals(0,f.w.failed);assertEquals(1,f.a.failed);
    }
    @Test public void rapidAndroidOffOnWaitsForOldLinksBeforeInitializingTheNewStack() throws Exception {
        var f=new Fixture(identity());connectWatch(f);
        byte[] androidConnection=connected(2);androidConnection[6]=1;f.response(androidConnection);
        f.android.close();var replacement=new Client();var newPort=f.broker.port(ANDROID);
        newPort.initialize(replacement);f.actor.drain();
        assertEquals(0,replacement.initialized);
        f.response(status(0x0406,0));assertEquals(0,replacement.initialized);
        f.response(new byte[]{5,4,0,2,0,0x13});assertEquals(1,replacement.initialized);
        assertTrue(replacement.events.isEmpty());
        newPort.sendHciCommand(command(0x0c03));f.actor.drain();
        assertArrayEquals(complete(0x0c03),replacement.events.get(0));
        f.watch.sendAclData(acl(1));f.actor.drain();
        assertEquals(1,f.physical.acl.size());assertEquals(0,f.physical.closes);assertEquals(0,f.w.failed);
    }
    @Test public void androidOffOnAlsoDrainsItsOldHandsFreeAudioHandle() throws Exception {
        var f=new Fixture(identity());connectWatch(f);f.physical.commands.clear();
        byte[] audio=new byte[19];audio[0]=0x2c;audio[1]=17;audio[3]=2;audio[4]=1;audio[11]=2;
        f.response(audio);f.android.close();
        var replacement=new Client();f.broker.port(ANDROID).initialize(replacement);f.actor.drain();
        assertEquals(0,replacement.initialized);
        assertArrayEquals(HciCodec.buildCommand(0x0406,HciCodec.buildDisconnectParameters(0x102)),f.physical.commands.get(0));
        f.response(status(0x0406,0));f.response(new byte[]{5,4,0,2,1,0x13});
        assertEquals(1,replacement.initialized);assertTrue(replacement.events.isEmpty());
        assertEquals(0,f.physical.closes);assertEquals(0,f.w.failed);
    }
    @Test public void androidRestartWaitsForItsCancelledBackgroundInitiation() throws Exception {
        var f=new Fixture(identity());background(f);f.android.close();
        var replacement=new Client();f.broker.port(ANDROID).initialize(replacement);f.actor.drain();
        assertEquals(0,replacement.initialized);
        assertArrayEquals(command(0x200e),f.physical.commands.get(1));
        f.response(complete(0x200e));assertEquals(0,replacement.initialized);
        f.response(failure(2));assertEquals(1,replacement.initialized);assertTrue(replacement.events.isEmpty());
        assertEquals(0,f.physical.closes);assertEquals(0,f.w.failed);
    }
    @Test public void lateConnectionWinningAndroidShutdownRaceIsDrainedBeforeRestart() throws Exception {
        var f=new Fixture(identity());background(f);f.android.close();
        var replacement=new Client();f.broker.port(ANDROID).initialize(replacement);f.actor.drain();
        f.response(connected(2));assertEquals(0,replacement.initialized);assertTrue(replacement.events.isEmpty());
        byte[] rejected=complete(0x200e);rejected[5]=0x0c;f.response(rejected);
        assertArrayEquals(HciCodec.buildCommand(0x0406,HciCodec.buildDisconnectParameters(2)),f.physical.commands.get(2));
        f.response(status(0x0406,0));f.response(new byte[]{5,4,0,2,0,0x13});
        assertEquals(1,replacement.initialized);assertTrue(replacement.events.isEmpty());
        assertEquals(0,f.physical.closes);assertEquals(0,f.w.failed);
    }
    @Test public void malformedPhysicalReplyFailsBothClientsInsteadOfMisroutingACommand() throws Exception {
        var f=new Fixture();f.android.sendHciCommand(command(0x1001));f.actor.drain();f.response(complete(0x1009));
        assertEquals(1,f.physical.closes);assertEquals(1,f.a.failed);assertEquals(1,f.w.failed);
    }
    @Test public void watchUsesPerPeerPrivacyAndItsDataSurvivesAndroidLogicalReset() throws Exception {
        var f=new Fixture(identity());
        f.watch.sendHciCommand(HciCodec.buildCommand(0x2005,LOCAL));f.actor.drain();assertEquals(0,f.physical.commands.size());
        connectWatch(f);byte[] physical=f.physical.commands.get(0);
        assertArrayEquals(PEER,java.util.Arrays.copyOfRange(physical,6,12));assertEquals(3,physical[4]);assertEquals(0,f.a.events.size());
        var connection=HciCodec.parseLeConnectionComplete(f.w.events.get(2));assertArrayEquals(PREVIOUS,connection.peerAddress);
        f.android.sendHciCommand(command(0x0c03));f.actor.drain();assertEquals(1,f.physical.commands.size());
        f.watch.sendAclData(acl(1));f.actor.drain();assertEquals(1,f.physical.acl.size());assertEquals(0,f.w.failed);
    }
    @Test public void androidClearResolvingListCannotRemoveWatchsReservedEntry() throws Exception {
        var f=new Fixture(identity());byte[] reserved=new byte[39];reserved[0]=1;System.arraycopy(PEER,0,reserved,1,6);
        f.android.sendHciCommand(HciCodec.buildCommand(0x2027,reserved));f.actor.drain();assertEquals(0,f.physical.commands.size());
        byte[] other=new byte[39];other[0]=1;other[1]=42;other[6]=(byte)0xc0;
        f.android.sendHciCommand(HciCodec.buildCommand(0x2027,other));f.actor.drain();f.response(complete(0x2027));
        f.android.sendHciCommand(command(0x2029));f.actor.drain();
        byte[] removed=f.physical.commands.get(1);assertArrayEquals(HciCodec.buildCommand(0x2028,java.util.Arrays.copyOf(other,7)),removed);
        f.response(complete(0x2028));assertArrayEquals(complete(0x2029),f.a.events.get(f.a.events.size()-1));
        assertEquals(2,f.physical.commands.size());
    }
    @Test public void watchClientReconnectDoesNotCloseAndroidsLinkOrItsAudioPath() throws Exception {
        var f=new Fixture(identity());connectWatch(f);
        byte[] androidConnection=connected(2);androidConnection[6]=1;f.response(androidConnection);
        f.watch.close();f.actor.drain();
        assertArrayEquals(HciCodec.buildCommand(0x0406,HciCodec.buildDisconnectParameters(1)),f.physical.commands.get(1));
        f.response(new byte[]{0x0f,4,0,1,6,4});f.response(new byte[]{5,4,0,1,0,0x13});
        f.android.sendAclData(acl(2));f.android.sendScoData(new byte[]{8});f.actor.drain();
        assertEquals(1,f.physical.acl.size());assertEquals(1,f.physical.sco);assertEquals(0,f.physical.closes);assertEquals(0,f.a.failed);
    }
    @Test public void backgroundInitiationIsPausedForWatchThenResumedWithoutExposingItsCancellation() throws Exception {
        var f=new Fixture(identity());background(f);requestWatch(f);
        assertArrayEquals(command(0x200e),f.physical.commands.get(1));assertEquals(1,f.a.events.size());assertEquals(0,f.w.events.size());
        f.response(complete(0x200e));f.response(failure(2));
        assertEquals(0x43,f.physical.commands.get(2)[0]);assertEquals(1,f.a.events.size());
        f.response(status(0x2043,0));f.response(connected(1));
        assertArrayEquals(nativeCreate(true),f.physical.commands.get(3));f.response(status(0x2043,0));
        assertEquals(1,f.a.events.size());assertEquals(2,f.w.events.size());
        f.response(connected(2));assertEquals(2,f.a.events.size());f.watch.sendAclData(acl(1));f.android.sendAclData(acl(2));f.actor.drain();
        assertEquals(2,f.physical.acl.size());assertEquals(0,f.physical.closes);
    }
    @Test public void androidConnectionWinningTheCancelRaceIsDeliveredNormallyAndNotResumed() throws Exception {
        var f=new Fixture(identity());background(f);requestWatch(f);f.response(connected(2));
        byte[] rejected=complete(0x200e);rejected[5]=0x0c;f.response(rejected);
        assertEquals(2,f.a.events.size());assertEquals(0x43,f.physical.commands.get(2)[0]);
        f.response(status(0x2043,0));f.response(connected(1));assertEquals(3,f.physical.commands.size());
    }
    @Test public void androidCanCancelItsPausedBackgroundRequestWithoutCancellingAConnectedDevice() throws Exception {
        var f=new Fixture(identity());background(f);requestWatch(f);
        f.android.sendHciCommand(command(0x200e));f.actor.drain();f.response(complete(0x200e));f.response(failure(2));
        assertEquals(2,f.physical.commands.size());assertArrayEquals(complete(0x200e),f.a.events.get(1));assertArrayEquals(failure(2),f.a.events.get(2));
        assertEquals(0x0c,f.w.events.get(0)[2]);assertEquals(0,f.physical.closes);
    }
    @Test public void foregroundAndroidConnectionGetsTheInitiatorBeforeAWatchThatIsStillConnecting() throws Exception {
        var f=new Fixture(identity());requestWatch(f);f.response(status(0x2043,0));
        f.android.sendHciCommand(nativeCreate(false));f.actor.drain();assertArrayEquals(command(0x200e),f.physical.commands.get(1));assertEquals(0,f.a.events.size());
        f.response(complete(0x200e));f.response(failure(2));assertArrayEquals(nativeCreate(false),f.physical.commands.get(2));
        f.response(status(0x2043,0));f.response(connected(2));assertEquals(2,f.a.events.size());assertEquals(2,f.w.events.size());assertEquals(0,f.physical.closes);
    }
    @Test public void watchOutOfRangeYieldsAfterThreeSecondsAndRestoresAndroidBackgroundDiscovery() throws Exception {
        var f=new Fixture(identity());background(f);requestWatch(f);f.response(complete(0x200e));f.response(failure(2));f.response(status(0x2043,0));
        f.broker.tick(BridgeClock.elapsedRealtime()+3001);f.actor.drain();assertArrayEquals(command(0x200e),f.physical.commands.get(3));
        f.watch.close();f.actor.drain();assertEquals(4,f.physical.commands.size()); // Closing cannot enqueue a second physical cancellation.
        f.response(complete(0x200e));f.response(failure(2));assertArrayEquals(nativeCreate(true),f.physical.commands.get(4));f.response(status(0x2043,0));
        assertEquals(1,f.a.events.size());assertEquals(0,f.physical.closes);
    }
    @Test public void watchInitiationArmsOneDeadlineInsteadOfAPeriodicTick() throws Exception {
        var f=new Fixture(identity());var armed=new java.util.ArrayList<Long>();f.broker.initiationTimer(armed::add);
        f.broker.tick(BridgeClock.elapsedRealtime());f.actor.drain();assertTrue("Idle broker must not re-arm",armed.isEmpty());
        background(f);requestWatch(f);f.response(complete(0x200e));f.response(failure(2));f.response(status(0x2043,0));
        assertEquals(java.util.List.of(SharedHciBroker.WATCH_INITIATION_MS),armed);
        f.broker.tick(BridgeClock.elapsedRealtime());f.actor.drain(); // Early wakeup re-arms for the remainder only.
        assertEquals(2,armed.size());assertTrue(armed.get(1)>0 && armed.get(1)<=SharedHciBroker.WATCH_INITIATION_MS);
        assertEquals(3,f.physical.commands.size());
        f.broker.tick(BridgeClock.elapsedRealtime()+3001);f.actor.drain();assertArrayEquals(command(0x200e),f.physical.commands.get(3));
    }
    @Test public void closingTheWatchWhileAndroidIsPausingRestoresTheOriginalInitiation() throws Exception {
        var f=new Fixture(identity());background(f);requestWatch(f);f.watch.close();f.actor.drain();f.response(complete(0x200e));f.response(failure(2));
        assertArrayEquals(nativeCreate(true),f.physical.commands.get(2));f.response(status(0x2043,0));assertEquals(1,f.a.events.size());assertEquals(0,f.physical.closes);
    }
    @Test public void androidCanDisconnectItsScoAudioWithoutResettingWatchOrAclCredits() throws Exception {
        var f=new Fixture(identity());connectWatch(f);f.physical.commands.clear();
        byte[] audio=new byte[19];audio[0]=0x2c;audio[1]=17;audio[3]=2;audio[4]=1;audio[11]=2;
        f.response(audio);int watchEvents=f.w.events.size();
        byte[] disconnect=HciCodec.buildCommand(0x0406,HciCodec.buildDisconnectParameters(0x102));
        f.watch.sendHciCommand(disconnect);f.actor.drain();
        assertTrue(f.physical.commands.isEmpty());assertArrayEquals(status(0x0406,2),f.w.events.get(watchEvents));
        f.android.sendHciCommand(disconnect);f.actor.drain();
        assertEquals(1,f.physical.commands.size());assertArrayEquals(disconnect,f.physical.commands.get(0));
        f.response(status(0x0406,0));f.response(new byte[]{5,4,0,2,1,0x13});
        assertArrayEquals(new byte[]{5,4,0,2,1,0x13},f.a.events.get(f.a.events.size()-1));
        f.watch.sendAclData(acl(1));f.actor.drain();assertEquals(1,f.physical.acl.size());
        assertEquals(0,f.a.failed);assertEquals(0,f.w.failed);assertEquals(0,f.physical.closes);
    }
    @Test public void lateInFlightAclAfterDisconnectIsDroppedWithoutDetachingAndroid() throws Exception {
        var f=new Fixture(identity());connectWatch(f);
        byte[] androidConnection=connected(2);androidConnection[6]=1;f.response(androidConnection);
        f.response(new byte[]{5,4,0,2,0,0x13});
        f.android.sendAclData(acl(2));f.actor.drain();
        assertEquals(0,f.a.failed);assertEquals(0,f.w.failed);assertEquals(0,f.physical.acl.size());
        assertEquals(0,f.physical.closes);
        f.watch.sendAclData(acl(2));f.actor.drain();
        assertEquals(1,f.w.failed);assertEquals(0,f.a.failed);
    }
    @Test public void androidDisablingAddressResolutionDoesNotBreakWatchPrivacyInitiation() throws Exception {
        var f=new Fixture(identity());
        f.android.sendHciCommand(HciCodec.buildCommand(0x202d,new byte[]{0}));f.actor.drain();
        assertTrue(f.physical.commands.isEmpty());
        assertArrayEquals(complete(0x202d),f.a.events.get(0));
        connectWatch(f);
        assertEquals(1,f.physical.commands.size());
        assertEquals(0x43,f.physical.commands.get(0)[0]);
        assertEquals(0,f.w.failed);assertEquals(0,f.a.failed);
    }
    @Test public void legacyLeCreateConnectionUsesByteSevenForInitiatorFilterPolicy() throws Exception {
        var f=new Fixture(identity());
        byte[] foregroundWithScanIntervalLowByteOne=new byte[25];
        foregroundWithScanIntervalLowByteOne[0]=1; // LE_Scan_Interval LSB == 1 (NOT filter policy!)
        foregroundWithScanIntervalLowByteOne[4]=0; // Initiator_Filter_Policy == 0 (foreground)
        f.android.sendHciCommand(HciCodec.buildCommand(0x200d,foregroundWithScanIntervalLowByteOne));f.actor.drain();
        f.response(status(0x200d,0));
        requestWatch(f);
        assertEquals(1,f.physical.commands.size()); // Must NOT preempt foreground legacy 0x200d!
        assertArrayEquals(status(0x200d,0x0c),f.w.events.get(0));
        f.response(failure(2));

        byte[] legacyBackground=new byte[25];
        legacyBackground[0]=0x60;legacyBackground[4]=1; // Initiator_Filter_Policy == 1 (background) at cmd[7]
        f.android.sendHciCommand(HciCodec.buildCommand(0x200d,legacyBackground));f.actor.drain();
        f.response(status(0x200d,0));
        requestWatch(f);
        assertArrayEquals(command(0x200e),f.physical.commands.get(2)); // Background legacy 0x200d IS paused for Watch.
    }

    @Test public void watchGlobalLeHostAndDefaultWritesAreSyntheticallyCompletedWithoutMutatingPhysicalController()
            throws Exception {
        var f = new Fixture(identity());
        f.watch.sendHciCommand(HciCodec.buildCommand(
                HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT,
                HciCodec.buildWriteLeHostSupportParameters()));
        f.watch.sendHciCommand(HciCodec.buildCommand(
                HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH,
                HciCodec.buildLeWriteSuggestedDefaultDataLengthParameters(251, 2120)));
        f.watch.sendHciCommand(HciCodec.buildCommand(
                HciCodec.OPCODE_LE_SET_DEFAULT_PHY,
                HciCodec.buildLeSetDefaultPhyParameters(0, 0x03, 0x03)));
        f.actor.drain();

        assertTrue("Watch global LE host/default writes must not reach physical controller",
                f.physical.commands.isEmpty());
        assertEquals(3, f.w.events.size());
        assertArrayEquals(complete(HciCodec.OPCODE_WRITE_LE_HOST_SUPPORT), f.w.events.get(0));
        assertArrayEquals(complete(HciCodec.OPCODE_LE_WRITE_SUGGESTED_DEFAULT_DATA_LENGTH), f.w.events.get(1));
        assertArrayEquals(complete(HciCodec.OPCODE_LE_SET_DEFAULT_PHY), f.w.events.get(2));
        assertEquals(0, f.w.failed);
        assertEquals(0, f.a.failed);

        // Read-only 0x202F and per-handle commands still pass through cleanly to the physical controller.
        f.watch.sendHciCommand(command(HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH));
        f.actor.drain();
        assertEquals(1, f.physical.commands.size());
        assertArrayEquals(command(HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH), f.physical.commands.get(0));
        f.response(complete(HciCodec.OPCODE_LE_READ_MAXIMUM_DATA_LENGTH));
        assertEquals(4, f.w.events.size());
    }

}
