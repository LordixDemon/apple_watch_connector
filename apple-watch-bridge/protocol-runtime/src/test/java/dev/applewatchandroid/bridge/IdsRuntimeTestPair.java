package dev.applewatchandroid.bridge;

import dev.applewatchandroid.bridge.testing.FakeBluetoothController;

import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertTrue;

/**
 * Shared in-memory IDS runtime loopback harness used by {@link NotificationProtocolRuntimeTest}
 * and {@link WatchOs11ProtocolProfileRuntimeTest}.
 */
final class IdsRuntimeTestPair implements AutoCloseable {
    static final String LOCAL_IDS_UUID = "20314253-6475-8697-a8b9-cadbecfd0e1f";
    static final String PEER_IDS_UUID = "11111111-2222-4333-8444-555555555555";

    final NormalLinkIdsSessionBridge phoneBridge;
    final IdsModernSessionCoordinator watchIds;

    private record Packet(boolean toWatch, OrdinaryIkeAuth.DataClass dataClass, byte[] packet) {}

    private IdsRuntimeTestPair(NormalLinkIdsSessionBridge phoneBridge, IdsModernSessionCoordinator watchIds) {
        this.phoneBridge = phoneBridge;
        this.watchIds = watchIds;
    }

    @Override
    public void close() {
        phoneBridge.close();
        watchIds.close();
    }

    static HalTransportSession newSession(
            LinkedBlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            boolean commitAuthorized) {
        return new HalTransportSession(
                new FakeBluetoothController(),
                new AtomicBoolean(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                new LinkedBlockingQueue<>(),
                outbound != null ? outbound : new LinkedBlockingQueue<>(),
                commitAuthorized,
                null);
    }

    static IdsRuntimeTestPair createReady(CompanionProtocolProfile profile, boolean establishIkePipe) {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        NormalLinkPipeSession pipe = null;
        IdsModernSessionCoordinator phoneIds = null;
        IdsModernSessionCoordinator watchIds = null;
        try {
            pipe = createPipe(random, addresses, establishIkePipe);
            phoneIds = new IdsModernSessionCoordinator(
                    random, 100L, localD, remoteD, localC, remoteC, LOCAL_IDS_UUID, true);
            phoneIds.useProfile(profile);
            watchIds = new IdsModernSessionCoordinator(
                    random, 300L, remoteD, localD, remoteC, localC, PEER_IDS_UUID, true);
            watchIds.useProfile(profile);

            try (IdsModernSessionCoordinator.Output start = phoneIds.startControl()) {
                pumpIds(phoneIds, watchIds, start);
            }
            try (IdsModernSessionCoordinator.Output classD = phoneIds.startInitialLane(
                    NanoRegistryPropertyCodec.CLASS_D_SERVICE)) {
                pumpIds(phoneIds, watchIds, classD);
            }
            try (IdsModernSessionCoordinator.Output classC = phoneIds.startInitialLane(
                    NanoRegistryPropertyCodec.CLASS_C_SERVICE)) {
                pumpIds(phoneIds, watchIds, classC);
            }
            assertTrue(phoneIds.dataLanesReadyForApplication());
            NormalLinkIdsSessionBridge bridge = new NormalLinkIdsSessionBridge(pipe, phoneIds);
            pipe = null;
            phoneIds = null;
            IdsModernSessionCoordinator watch = watchIds;
            watchIds = null;
            return new IdsRuntimeTestPair(bridge, watch);
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
            if (pipe != null) pipe.close();
            if (phoneIds != null) phoneIds.close();
            if (watchIds != null) watchIds.close();
        }
    }

    static NormalLinkIdsSessionBridge createBridgeWithObservedHello(
            CompanionProtocolProfile localProfile,
            int peerMaxVersion,
            String peerProductVersion,
            String peerBuild,
            String peerModel) {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        NormalLinkPipeSession pipe = null;
        IdsModernSessionCoordinator ids = null;
        try {
            pipe = createPipe(random, addresses, false);
            ids = new IdsModernSessionCoordinator(
                    random, 100L, localD, remoteD, localC, remoteC, LOCAL_IDS_UUID, true);
            ids.useProfile(localProfile);
            injectObservedPeerHello(ids, peerMaxVersion, peerProductVersion, peerBuild, peerModel);
            NormalLinkIdsSessionBridge bridge = new NormalLinkIdsSessionBridge(pipe, ids);
            pipe = null;
            ids = null;
            return bridge;
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
            if (pipe != null) pipe.close();
            if (ids != null) ids.close();
        }
    }

    static void injectObservedPeerHello(
            IdsModernSessionCoordinator ids,
            int peerMaxVersion,
            String peerProductVersion,
            String peerBuild,
            String peerModel) {
        if (ids.control == null) {
            ids.control = ids.newControlSession();
        } else {
            ids.control.resetConnection();
        }
        byte[] localHello = ids.control.startHello();
        Arrays.fill(localHello, (byte) 0);
        IdsControlChannelCodec.HelloMessage peerHello = new IdsControlChannelCodec.HelloMessage(
                "5",
                "Watch OS",
                peerProductVersion,
                peerBuild,
                peerModel,
                peerMaxVersion,
                peerMaxVersion,
                peerMaxVersion,
                UUID.randomUUID(),
                UUID.fromString(PEER_IDS_UUID),
                0x3ffL,
                17);
        byte[] framed = null;
        try {
            framed = IdsControlChannelCodec.encodeFramed(peerHello);
            List<IdsControlChannelCodec.Message> decoded = ids.control.acceptTcpBytes(framed);
            for (IdsControlChannelCodec.Message msg : decoded) {
                msg.destroy();
            }
        } finally {
            peerHello.destroy();
            if (framed != null) Arrays.fill(framed, (byte) 0);
        }
    }

    static byte[] sequence(int first, int length) {
        byte[] output = new byte[length];
        for (int i = 0; i < output.length; i++) {
            output[i] = (byte) (first + i);
        }
        return output;
    }

    private static void pumpIds(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsModernSessionCoordinator.Output initial) {
        ArrayDeque<Packet> queue = new ArrayDeque<>();
        enqueue(queue, true, initial);
        int steps = 0;
        while (!queue.isEmpty()) {
            if (++steps > 500) {
                throw new AssertionError("IDS loopback did not converge");
            }
            Packet next = queue.removeFirst();
            IdsModernSessionCoordinator receiver = next.toWatch ? watch : phone;
            try (IdsModernSessionCoordinator.Output reply = receiver.accept(next.dataClass, next.packet)) {
                enqueue(queue, !next.toWatch, reply);
            } finally {
                Arrays.fill(next.packet, (byte) 0);
            }
        }
    }

    private static void enqueue(
            ArrayDeque<Packet> queue,
            boolean toWatch,
            IdsModernSessionCoordinator.Output output) {
        for (IdsModernSessionCoordinator.RoutedPacket routed : output.packets()) {
            queue.addLast(new Packet(toWatch, routed.dataClass, routed.clearIpv6Packet()));
        }
    }

    private static NormalLinkPipeSession createPipe(
            SecureRandom random,
            AppleNetworkRelayInnerAddresses addresses,
            boolean establishIke) {
        AppleNetworkRelayPairingMaterial localMat = AppleNetworkRelayPairingMaterial.generate(random);
        AppleNetworkRelayPairingMaterial peerMat = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] localSnapshot = localMat.privateSnapshot();
        byte[] peerSnapshot = establishIke ? peerMat.privateSnapshot() : null;
        byte[] localIdentity = establishIke ? localMat.identityPayload() : null;
        byte[] localClassDPub = establishIke ? localMat.classDPublicKeysPayload() : null;
        byte[] localClassCPub = establishIke ? localMat.classCPublicKeysPayload() : null;
        byte[] peerIdentity = peerMat.identityPayload();
        byte[] peerClassDPub = peerMat.classDPublicKeysPayload();
        byte[] peerClassCPub = peerMat.classCPublicKeysPayload();
        byte[] localUuid = sequence(40, 16);
        byte[] remoteUuid = sequence(60, 16);
        byte[] localPrelude = NrLinkBluetoothPrelude.encodeFreshModern(localUuid, false, false);
        byte[] remotePrelude = NrLinkBluetoothPrelude.encodeFreshModern(remoteUuid, false, false);
        OrdinaryIkeAuth.PeerMaterial peerForInitiator =
                OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(peerIdentity, peerClassDPub, peerClassCPub);
        OrdinaryIkeAuth.PeerMaterial peerForResponder = establishIke
                ? OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(localIdentity, localClassDPub, localClassCPub)
                : null;
        AppleNetworkRelayPairingMaterial classDInitMat = null, classDRespMat = null;
        AppleNetworkRelayPairingMaterial classCInitMat = null, classCRespMat = null;
        OrdinaryClassDSession classD = null, classDResp = null;
        OrdinaryClassDSession classC = null, classCResp = null;
        AppleNetworkRelayInnerAddresses copy = null;
        try {
            classDInitMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            classCInitMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(localSnapshot);
            OrdinaryIkeAuth.ResponderProfile initProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, localPrelude, "iPhone", "23C54", LOCAL_IDS_UUID, 1, true, true);
            classD = OrdinaryClassDSession.create(
                    random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    classDInitMat, peerForInitiator.copy(), localPrelude, remotePrelude, initProfile);
            classDInitMat = null;
            if (establishIke) {
                classDRespMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot);
                OrdinaryIkeAuth.ResponderProfile respProfile = new OrdinaryIkeAuth.ResponderProfile(
                        addresses, remotePrelude, "Apple Watch", "23S303", PEER_IDS_UUID, 1, true, true);
                classDResp = OrdinaryClassDSession.create(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        classDRespMat, peerForResponder.copy(), remotePrelude, localPrelude, respProfile);
                classDRespMat = null;
                completeIkeHandshake(classD, classDResp);

                classC = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        classCInitMat, peerForInitiator.copy(), localPrelude, remotePrelude, initProfile);
                classCInitMat = null;
                classCRespMat = AppleNetworkRelayPairingMaterial.restorePrivateSnapshot(peerSnapshot);
                classCResp = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                        classCRespMat, peerForResponder.copy(), remotePrelude, localPrelude, respProfile);
                classCRespMat = null;
                completeIkeHandshake(classC, classCResp);
            } else {
                classC = OrdinaryClassDSession.createClassC(
                        random, NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                        classCInitMat, peerForInitiator.copy(), localPrelude, remotePrelude, initProfile);
                classCInitMat = null;
            }

            byte[] id = addresses.initiatorClassD();
            byte[] rd = addresses.responderClassD();
            byte[] ic = addresses.initiatorClassC();
            byte[] rc = addresses.responderClassC();
            try {
                copy = AppleNetworkRelayInnerAddresses.fromAuthoritative(id, rd, ic, rc);
            } finally {
                Arrays.fill(id, (byte) 0);
                Arrays.fill(rd, (byte) 0);
                Arrays.fill(ic, (byte) 0);
                Arrays.fill(rc, (byte) 0);
            }
            NormalLinkPipeSession pipe = new NormalLinkPipeSession(
                    new L2capErtmSession(0x40, 0x41, false),
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    localPrelude,
                    remotePrelude,
                    copy,
                    classD,
                    classC);
            copy = null;
            classD = null;
            classC = null;
            return pipe;
        } finally {
            peerForInitiator.destroy();
            if (peerForResponder != null) peerForResponder.destroy();
            localMat.destroy();
            peerMat.destroy();
            Arrays.fill(localSnapshot, (byte) 0);
            if (peerSnapshot != null) Arrays.fill(peerSnapshot, (byte) 0);
            if (localIdentity != null) Arrays.fill(localIdentity, (byte) 0);
            if (localClassDPub != null) Arrays.fill(localClassDPub, (byte) 0);
            if (localClassCPub != null) Arrays.fill(localClassCPub, (byte) 0);
            Arrays.fill(peerIdentity, (byte) 0);
            Arrays.fill(peerClassDPub, (byte) 0);
            Arrays.fill(peerClassCPub, (byte) 0);
            Arrays.fill(localUuid, (byte) 0);
            Arrays.fill(remoteUuid, (byte) 0);
            Arrays.fill(localPrelude, (byte) 0);
            Arrays.fill(remotePrelude, (byte) 0);
            if (classDInitMat != null) classDInitMat.destroy();
            if (classDRespMat != null) classDRespMat.destroy();
            if (classCInitMat != null) classCInitMat.destroy();
            if (classCRespMat != null) classCRespMat.destroy();
            if (copy != null) copy.destroy();
            if (classD != null) classD.close();
            if (classDResp != null) classDResp.close();
            if (classC != null) classC.close();
            if (classCResp != null) classCResp.close();
        }
    }

    private static void completeIkeHandshake(OrdinaryClassDSession initiator, OrdinaryClassDSession responder) {
        OrdinaryClassDSession.Outbound out = initiator.start();
        boolean toResponder = true;
        int steps = 0;
        try {
            while (out != null) {
                if (++steps > 10) {
                    throw new AssertionError("IKE handshake did not converge");
                }
                OrdinaryClassDSession receiver = toResponder ? responder : initiator;
                OrdinaryClassDSession.Outbound next = receiver.acceptInboundIke(out.ikePacket);
                out.destroy();
                out = next;
                toResponder = !toResponder;
            }
            assertTrue(initiator.established());
            assertTrue(responder.established());
        } finally {
            if (out != null) out.destroy();
        }
    }
}
