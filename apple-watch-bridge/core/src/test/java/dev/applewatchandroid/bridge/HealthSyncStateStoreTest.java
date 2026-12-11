package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.nio.file.*;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class HealthSyncStateStoreTest {
    private static final UUID PAIR=UUID.fromString("11223344-5566-4777-8899-aabbccddeeff"), LOCAL=UUID.randomUUID(), PEER=UUID.randomUUID();
    private static final UUID NATIVE=UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"), HEALTH=UUID.randomUUID();
    private static HealthSyncStateStore store() throws Exception {
        var store=new HealthSyncStateStore(Files.createTempDirectory("health-state"));
        store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","23S303",()->HEALTH);return store;
    }
    private static HealthSyncStateStore.State prepared(HealthSyncStateStore store) throws Exception {
        return store.prepare(PAIR,LOCAL,PEER,UUID.randomUUID(),60000,UUID.randomUUID(),UUID.randomUUID());
    }
    private static NativeHealthRestoreCodec.Header header(HealthSyncStateStore.State state,int code,long seq) {
        var status=switch(code) { case 1 -> NativeHealthRestoreCodec.Status.START;case 2 -> NativeHealthRestoreCodec.Status.FINISHED;
            case 3 -> NativeHealthRestoreCodec.Status.ABORT;default -> NativeHealthRestoreCodec.Status.UNKNOWN; };
        return new NativeHealthRestoreCodec.Header(state.session(),seq,code,status,List.of());
    }
    private static HealthSyncStateStore.State response(HealthSyncStateStore store,HealthSyncStateStore.State state,int code,long sequence) throws Exception {
        return store.response(PAIR,LOCAL,PEER,state.epoch(),state.message(),100,state.identity(),header(state,code,sequence));
    }
    @Test public void durableIdentityReloadNeverRegeneratesOrSubstitutesOwnerPair() throws Exception {
        Path root=Files.createTempDirectory("health-state-reload");var store=new HealthSyncStateStore(root);
        var first=store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","23S303",()->HEALTH);
        assertEquals(NATIVE,first.persistent());assertNotEquals(PAIR,first.persistent());assertEquals(HEALTH,first.health());
        assertEquals("com.apple.health.AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE",first.source());
        assertEquals(first,new HealthSyncStateStore(root).initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","23S303",()->{fail("Identity regenerated");return null;}));
        assertThrows(java.io.IOException.class,()->store.initialize(PAIR,LOCAL,PEER,UUID.randomUUID(),"Watch7,5","23S303",()->{fail("Registry mismatch regenerated");return null;}));
        assertEquals(first,store.read(PAIR,LOCAL,PEER));assertEquals(NATIVE,first.registry());
        assertThrows(java.io.IOException.class,()->store.read(PAIR,UUID.randomUUID(),PEER));
        assertThrows(java.io.IOException.class,()->store.read(PAIR,LOCAL,UUID.randomUUID()));
    }
    @Test public void invalidContextAndUnknownTargetDoNotInvokeUuidSupplier() throws Exception {
        var store=new HealthSyncStateStore(Files.createTempDirectory("health-unsupported"));
        java.util.function.Supplier<UUID> unused=()->{fail("Generated before validating context");return null;};
        assertThrows(IllegalArgumentException.class,()->store.initialize(null,LOCAL,PEER,NATIVE,"Watch7,5","23S303",unused));
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,LOCAL,NATIVE,"Watch7,5","23S303",unused));
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch3,4","23S303",unused));
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","24R365",unused));
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","20R361",unused));
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","23S303 ",unused));
        assertNull(store.read(PAIR,LOCAL,PEER));
        // Watch6,9 / 23S620 and Watch7,13 / 23S620 are verified watchOS 26 Health profiles.
        var w69=store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch6,9","23S620",()->HEALTH);
        assertEquals(NATIVE,w69.persistent());
        var w713Store=new HealthSyncStateStore(Files.createTempDirectory("health-w713"));
        // Cross-generation hardware/OS combinations remain strictly rejected.
        assertThrows(IllegalArgumentException.class,()->w713Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,13","22R349",unused));
        assertThrows(IllegalArgumentException.class,()->w713Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,17","22R349",unused));
        assertThrows(IllegalArgumentException.class,()->w713Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,17","16U569",unused));
        assertThrows(IllegalArgumentException.class,()->w713Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch5,1","22R349",unused));
        var w713=w713Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,13","23S620",()->HEALTH);
        assertEquals(NATIVE,w713.persistent());
        assertNotNull(NativeHealthTypeCatalog.lookup("23S620",5L));
    }
    @Test public void watchOs1011UsesProtocolVersion15AndKeepsItsExistingIdentity() throws Exception {
        var store=new HealthSyncStateStore(Files.createTempDirectory("health-watchos10"));
        java.util.function.Supplier<UUID> unused=()->{fail("Generated before validating profile");return null;};
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch3,4","21S71",unused));
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch5,10","20R361",unused));
        assertThrows(IllegalArgumentException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch5,10","21S1",unused));
        var state=store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch5,10","21S71",()->HEALTH);
        assertEquals(15,state.identity().version());
        assertEquals(state,store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch5,10","21S71",unused));
        assertThrows(java.io.IOException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","23S303",unused));
    }
    @Test public void universalWatchOs10And11And26ProfilesUseVerifiedProtocolVersions() throws Exception {
        var se40Store=new HealthSyncStateStore(Files.createTempDirectory("health-w59-1011"));
        assertEquals(15,se40Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch5,9","21S71",()->HEALTH).version());
        var s6Store=new HealthSyncStateStore(Files.createTempDirectory("health-w61-1031"));
        assertEquals(15,s6Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch6,1","21S651",()->HEALTH).version());
        assertNotNull(NativeHealthTypeCatalog.lookup("21S651",292L));
        assertNull(NativeHealthTypeCatalog.lookup("21S651",294L));
        var s10Store=new HealthSyncStateStore(Files.createTempDirectory("health-w78-11"));
        assertEquals(16,s10Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,8","22R349",()->HEALTH).version());
        assertNotNull(NativeHealthTypeCatalog.lookup("22R349",314L));
        assertNull(NativeHealthTypeCatalog.lookup("22R349",341L));
        var w26Store=new HealthSyncStateStore(Files.createTempDirectory("health-w61-26"));
        assertEquals(17,w26Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch6,1","23U95",()->HEALTH).version());
        assertNotNull(NativeHealthTypeCatalog.lookup("23U95",341L));

        // SE 3 (Watch7,13-7,16) and Series 11 (Watch7,17-7,20) across watchOS 26 trains
        for (String product : new String[]{"Watch7,14","Watch7,15","Watch7,16","Watch7,17","Watch7,18","Watch7,19","Watch7,20"}) {
            for (String build : new String[]{"23R350","23S303","23S620","23U67","23U95","23V100"}) {
                assertTrue(product + " on " + build, HealthSyncStateStore.isSupportedProfile(product, build));
                assertEquals(17, HealthSyncStateStore.protocolVersionForBuild(build));
            }
        }
        var s11Store=new HealthSyncStateStore(Files.createTempDirectory("health-w717-26"));
        assertEquals(17,s11Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,17","23U67",()->HEALTH).version());
        var se3Store=new HealthSyncStateStore(Files.createTempDirectory("health-w715-26"));
        assertEquals(17,se3Store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,15","23R350",()->HEALTH).version());

        // Unverified watchOS trains and malformed builds always return -1 and false
        for (String badBuild : new String[]{"17S84","18R382","19R346","20R361","24R365",null,"","23S303 "," 23S303","23S","23S1","99Z999"}) {
            assertEquals(-1, HealthSyncStateStore.protocolVersionForBuild(badBuild));
            assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,5", badBuild));
        }
        // Impossible cross-generation hardware/OS combinations
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch3,4", "23S620"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,17", "16U569"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,17", "22R349"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch5,1", "22R349"));
        assertFalse(HealthSyncStateStore.isSupportedProfile(null, "23S620"));
    }
    @Test public void corruptOversizedSymlinkAndTruncatedFilesNeverRegenerate() throws Exception {
        for(int kind=0;kind<4;kind++) {
            Path root=Files.createTempDirectory("health-corrupt"),file=root.resolve(PAIR+".state");var store=new HealthSyncStateStore(root);
            store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","23S303",()->HEALTH);
            byte[] valid=Files.readAllBytes(file);
            if(kind==0) { valid[15]^=1;Files.write(file,valid); }
            if(kind==1)Files.write(file,new byte[1025]);
            if(kind==2) { Path target=root.resolve("original");Files.move(file,target);Files.createSymbolicLink(file,target); }
            if(kind==3)Files.write(file,new byte[31]);
            assertThrows(java.io.IOException.class,()->store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch7,5","23S303",()->{fail("Corruption regenerated");return null;}));
        }
    }
    @Test public void preparedSessionSurvivesRestartAndCannotBeReissuedWithinEpoch() throws Exception {
        var store=store();var state=prepared(store);assertEquals(state,store.read(PAIR,LOCAL,PEER));
        assertEquals(1,state.sequence());assertEquals(1,state.revision());
        assertThrows(IllegalStateException.class,()->store.prepare(PAIR,LOCAL,PEER,state.epoch(),60001,UUID.randomUUID(),UUID.randomUUID()));
        assertEquals(state,store.read(PAIR,LOCAL,PEER));
    }
    @Test public void ackNeverFinishesAndDuplicateQueueCannotRollBackNativeStart() throws Exception {
        var store=store();var state=prepared(store);
        assertEquals(state,store.receipt(PAIR,LOCAL,PEER,new BridgeCommandCodec.Status(state.message(),state.epoch(),BridgeCommandCodec.Stage.APP_ACK_RECEIVED)));
        var queued=store.receipt(PAIR,LOCAL,PEER,new BridgeCommandCodec.Status(state.message(),state.epoch(),BridgeCommandCodec.Stage.IDS_QUEUED));
        assertEquals(HealthSyncStateStore.Phase.IDS_QUEUED,queued.phase());
        assertEquals(queued,store.receipt(PAIR,LOCAL,PEER,new BridgeCommandCodec.Status(state.message(),state.epoch(),BridgeCommandCodec.Stage.IDS_QUEUED)));
        var started=response(store,state,1,123456789012L);assertEquals(1,started.sequence());
        assertEquals(started,store.receipt(PAIR,LOCAL,PEER,new BridgeCommandCodec.Status(state.message(),state.epoch(),BridgeCommandCodec.Stage.IDS_QUEUED)));
        assertEquals(HealthSyncStateStore.Phase.REMOTE_FINISHED,response(store,state,2,1).phase());
        assertThrows(IllegalStateException.class,()->store.prepare(PAIR,LOCAL,PEER,UUID.randomUUID(),60001,UUID.randomUUID(),UUID.randomUUID()));
    }
    @Test public void everyNativeResponseOwnerMustMatchBeforeAnyTransition() throws Exception {
        var store=store();var state=prepared(store);var good=header(state,2,1);
        assertEquals(state,store.response(PAIR,LOCAL,PEER,UUID.randomUUID(),state.message(),100,state.identity(),good));
        assertEquals(state,store.response(PAIR,LOCAL,PEER,state.epoch(),UUID.randomUUID(),100,state.identity(),good));
        for(var identity:List.of(new NativeHealthSyncCodec.Identity(16,NATIVE,HEALTH),
                new NativeHealthSyncCodec.Identity(17,UUID.randomUUID(),HEALTH),new NativeHealthSyncCodec.Identity(17,NATIVE,UUID.randomUUID()))) {
            assertEquals(state,store.response(PAIR,LOCAL,PEER,state.epoch(),state.message(),100,identity,good));
        }
        var foreign=new NativeHealthRestoreCodec.Header(UUID.randomUUID(),1,2,NativeHealthRestoreCodec.Status.FINISHED,List.of());
        assertEquals(state,store.response(PAIR,LOCAL,PEER,state.epoch(),state.message(),100,state.identity(),foreign));
    }
    @Test public void unknownDeletionAndOutOfSequenceResultsDoNotFinish() throws Exception {
        var store=store();var state=prepared(store);
        assertEquals(state,response(store,state,55,1));
        var deleting=new NativeHealthRestoreCodec.Header(state.session(),1,2,NativeHealthRestoreCodec.Status.FINISHED,List.of(HEALTH));
        assertEquals(state,store.response(PAIR,LOCAL,PEER,state.epoch(),state.message(),100,state.identity(),deleting));
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN,response(store,state,2,2).phase());
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN,response(store,state,2,1).phase());
    }
    @Test public void expiredAndDisconnectedSessionsNeverReviveAndReconnectRetainsHealthIds() throws Exception {
        var store=store();var state=prepared(store);
        assertEquals(HealthSyncStateStore.Phase.EXPIRED,store.response(PAIR,LOCAL,PEER,state.epoch(),state.message(),60000,state.identity(),header(state,2,1)).phase());
        assertEquals(HealthSyncStateStore.Phase.EXPIRED,response(store,state,2,1).phase());
        var renewed=prepared(store);assertNotEquals(state.message(),renewed.message());assertEquals(state.identity(),renewed.identity());
        assertEquals(renewed,store.disconnected(PAIR,LOCAL,PEER,state.epoch()));
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN,store.disconnected(PAIR,LOCAL,PEER,renewed.epoch()).phase());
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN,response(store,renewed,2,1).phase());
    }
    @Test public void abortAndSendFailureAreDurableTerminalStates() throws Exception {
        var store=store();var state=prepared(store);assertEquals(HealthSyncStateStore.Phase.REMOTE_ABORT,response(store,state,3,1).phase());
        assertEquals(HealthSyncStateStore.Phase.REMOTE_ABORT,store.read(PAIR,LOCAL,PEER).phase());
        var retry=prepared(store);
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN,store.receipt(PAIR,LOCAL,PEER,new BridgeCommandCodec.Status(retry.message(),retry.epoch(),BridgeCommandCodec.Stage.FAILED)).phase());
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN,response(store,retry,2,1).phase());
    }
    @Test public void deadlineTaskExpiresOnlyItsPendingSessionWithoutChangingFinishedOrNewerSession() throws Exception {
        var store=store();var state=prepared(store);
        assertEquals(state,store.expire(PAIR,LOCAL,PEER,state.epoch(),state.message(),59999));
        assertEquals(state,store.expire(PAIR,LOCAL,PEER,UUID.randomUUID(),state.message(),60000));
        assertEquals(state,store.expire(PAIR,LOCAL,PEER,state.epoch(),UUID.randomUUID(),60000));
        assertEquals(HealthSyncStateStore.Phase.EXPIRED,store.expire(PAIR,LOCAL,PEER,state.epoch(),state.message(),60000).phase());
        var current=prepared(store);
        assertEquals(current,store.expire(PAIR,LOCAL,PEER,state.epoch(),state.message(),100000));
        var finished=response(store,current,2,1);
        assertEquals(finished,store.expire(PAIR,LOCAL,PEER,current.epoch(),current.message(),100000));
    }
    @Test public void nativeEmptyOutgoingRestoreHasExactHeaderIdentitiesAndNoDeletionOrSyncIdentity() throws Exception {
        var store=store();var state=prepared(store);byte[] wire=NativeHealthInitialRestoreCodec.encode(state);
        assertEquals(1,wire[0]);assertEquals(0,wire[1]);assertEquals(0,wire[2]);
        try(var frame=NativeHealthSyncCodec.decodePlaintext(wire,false);var envelope=frame.envelope();var restore=envelope.restore()) {
            assertEquals(state.identity(),envelope.requireIdentity());assertFalse(envelope.has(7));assertFalse(envelope.has(8));assertFalse(envelope.has(11));
            var header=NativeHealthRestoreCodec.requireHeader(restore);assertEquals(state.session(),header.identifier());
            assertEquals(1,header.sequence());assertEquals(2,header.statusCode());assertTrue(header.obliterated().isEmpty());
            assertEquals(state.source(),new String(restore.bytes(4),java.nio.charset.StandardCharsets.UTF_8));
        }
        assertThrows(IllegalArgumentException.class,()->NativeHealthInitialRestoreCodec.encode(state.phase(HealthSyncStateStore.Phase.IDS_QUEUED)));
    }
    @Test public void manualRetryInSameEpochRecoversFromExpiredAndRefusesPendingOrFinished() throws Exception {
        var store=store();var first=prepared(store);
        assertThrows(IllegalStateException.class,()->store.prepareRetry(PAIR,LOCAL,PEER,first.epoch(),120000,UUID.randomUUID(),UUID.randomUUID()));
        var expired=store.expire(PAIR,LOCAL,PEER,first.epoch(),first.message(),60000);
        assertEquals(HealthSyncStateStore.Phase.EXPIRED,expired.phase());
        var retried=store.prepareRetry(PAIR,LOCAL,PEER,first.epoch(),180000,UUID.randomUUID(),UUID.randomUUID());
        assertEquals(first.epoch(),retried.epoch());
        assertEquals(first.identity(),retried.identity());
        assertNotEquals(first.message(),retried.message());
        assertEquals(HealthSyncStateStore.Phase.PREPARED,retried.phase());
        var finished=response(store,retried,2,1);
        assertEquals(HealthSyncStateStore.Phase.REMOTE_FINISHED,finished.phase());
        assertThrows(IllegalStateException.class,()->store.prepareRetry(PAIR,LOCAL,PEER,first.epoch(),240000,UUID.randomUUID(),UUID.randomUUID()));
    }
    @Test public void watchOs53Series3UsesProtocolVersion10AndLegacyObjectTypeAnchors() throws Exception {
        Path root=Files.createTempDirectory("health-state-s3-16u569");
        var store=new HealthSyncStateStore(root);
        var state=store.initialize(PAIR,LOCAL,PEER,NATIVE,"Watch3,4","16U569",()->HEALTH);
        assertEquals(10,state.version());
        assertEquals(state,new HealthSyncStateStore(root).read(PAIR,LOCAL,PEER));
        assertNotNull(NativeHealthTypeCatalog.lookup("16U569",5L));

        var prepared=store.prepare(PAIR,LOCAL,PEER,UUID.randomUUID(),60000,UUID.randomUUID(),UUID.randomUUID());
        byte[] restoreWire=NativeHealthInitialRestoreCodec.encode(prepared);
        try(var frame=NativeHealthSyncCodec.decodePlaintext(restoreWire,false);
            var env=frame.envelope()) {
            assertEquals(10,env.requireIdentity().version());
            assertEquals(prepared.identity(),env.requireIdentity());
        }

        var finished=response(store,prepared,2,1);
        assertEquals(HealthSyncStateStore.Phase.REMOTE_FINISHED,finished.phase());
        var changesState=new HealthChangesSessionStore.State(
                PAIR,LOCAL,PEER,finished.identity(),UUID.randomUUID(),UUID.randomUUID(),
                finished.epoch(),1000.0,120000L,HealthChangesSessionStore.Phase.PREPARED,null,0);
        var anchors=new java.util.LinkedHashMap<Long,Long>();
        anchors.put(1L,7L);
        anchors.put(4L,42L);
        anchors.put(19L,3L);
        byte[] changesWire=NativeHealthInitialChangesCodec.encodeWithAnchors(
                changesState,anchors,NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED);
        try(var frame=NativeHealthSyncCodec.decodePlaintext(changesWire,false);
            var env=frame.envelope();
            var status=env.status()) {
            assertEquals(10,env.requireIdentity().version());
            assertEquals(Integer.valueOf(NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED),status.int32(1));
            var encodedAnchors=status.children(2);
            assertEquals(3,encodedAnchors.size());
            assertEquals(Integer.valueOf(4),encodedAnchors.get(0).int32(1));
            assertEquals(Long.valueOf(7L),encodedAnchors.get(0).int64(2));
            assertEquals(Long.valueOf(1L),encodedAnchors.get(0).children(3).get(0).int64(2));
            assertEquals(Integer.valueOf(2),encodedAnchors.get(1).int32(1));
            assertEquals(Long.valueOf(42L),encodedAnchors.get(1).int64(2));
            assertEquals(Long.valueOf(4L),encodedAnchors.get(1).children(3).get(0).int64(2));
            assertEquals(Integer.valueOf(19),encodedAnchors.get(2).int32(1));
            assertEquals(Long.valueOf(3L),encodedAnchors.get(2).int64(2));
            assertEquals(Long.valueOf(19L),encodedAnchors.get(2).children(3).get(0).int64(2));
        }

        for(int[] pair:new int[][]{{4,1},{18,18},{19,19}}) {
            byte[] legacyChange=new byte[]{0x08,(byte)pair[0]};
            try(var node=NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE,legacyChange)) {
                assertEquals(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION,NativeHealthObjectCodec.schemaFor(node));
                assertEquals(Long.valueOf(pair[1]),HealthSyncAnchorStore.entityCode(node));
            }
        }
    }
}
