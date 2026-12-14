package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Shared two-peer packet-pump test rig for {@link IdsModernSessionCoordinator} and
 * {@link IdsServiceConnectorCoordinator} suites.
 */
final class IdsModernTestRig {
    static final byte[] PHONE_D = address(0x10);
    static final byte[] WATCH_D = address(0x20);
    static final byte[] PHONE_C = address(0x30);
    static final byte[] WATCH_C = address(0x40);

    private IdsModernTestRig() { }

    static byte[] address(int suffix) {
        byte[] value = new byte[16];
        value[0] = (byte) 0xfd;
        value[1] = 0x74;
        value[2] = 0x65;
        value[3] = 0x72;
        value[4] = 0x6d;
        value[5] = 0x6e;
        value[6] = 0x75;
        value[7] = 0x73;
        value[15] = (byte) suffix;
        return value;
    }

    static byte[] classDPrivateKey(byte[] address) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("IDS-CLASS-D".getBytes(StandardCharsets.UTF_8));
            digest.update(address);
            return digest.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    // -------------------------------------------------------------------------
    // IdsModernSessionCoordinator rig
    // -------------------------------------------------------------------------

    static ModernSide phone() {
        return phone(true);
    }

    static ModernSide phone(boolean directMessagingSupported) {
        return new ModernSide(
                "phone",
                new IdsModernSessionCoordinator(
                        new SecureRandom(),
                        100,
                        PHONE_D,
                        WATCH_D,
                        PHONE_C,
                        WATCH_C,
                        "00000000-0000-4000-8000-000000000001",
                        directMessagingSupported));
    }

    static ModernSide watch() {
        return new ModernSide(
                "watch",
                new IdsModernSessionCoordinator(
                        new SecureRandom(),
                        300,
                        WATCH_D,
                        PHONE_D,
                        WATCH_C,
                        PHONE_C,
                        "00000000-0000-4000-8000-000000000002",
                        true));
    }

    static IdsModernSessionCoordinator modernCoordinator(
            int seqStart,
            byte[] localD,
            byte[] remoteD,
            byte[] localC,
            byte[] remoteC,
            String deviceUuid) {
        return new IdsModernSessionCoordinator(
                new SecureRandom(), seqStart, localD, remoteD, localC, remoteC, deviceUuid, true);
    }

    static ModernPumpResult pump(
            ModernSide source,
            ModernSide target,
            IdsModernSessionCoordinator.Output initial) {
        Deque<ModernTransit> queue = new ArrayDeque<>();
        List<ModernObservedEvent> events = new ArrayList<>();
        List<OrdinaryIkeAuth.DataClass> dataClasses = new ArrayList<>();
        captureModernOutput(source, target, initial, queue, events);
        int steps = 0;
        try {
            while (!queue.isEmpty()) {
                if (++steps > 4096) {
                    throw new IllegalStateException("IDS modern-session packet pump did not quiesce");
                }
                ModernTransit transit = queue.removeFirst();
                dataClasses.add(transit.dataClass);
                byte[] packet = transit.packet.clone();
                try (IdsModernSessionCoordinator.Output accepted =
                             transit.target.coordinator.accept(transit.dataClass, packet)) {
                    captureModernOutput(transit.target, transit.source, accepted, queue, events);
                } finally {
                    BridgeTestBytes.wipe(packet);
                    transit.close();
                }
            }
            return new ModernPumpResult(events, dataClasses);
        } catch (RuntimeException failure) {
            closeModernObserved(events);
            throw failure;
        } finally {
            while (!queue.isEmpty()) {
                queue.removeFirst().close();
            }
        }
    }

    static ModernPumpResult pumpByIpv6(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsModernSessionCoordinator.Output initialFromSource) {
        Deque<WirePacket> queue = new ArrayDeque<>();
        List<ModernObservedEvent> events = new ArrayList<>();
        List<OrdinaryIkeAuth.DataClass> dataClasses = new ArrayList<>();
        for (IdsModernSessionCoordinator.RoutedPacket p : initialFromSource.packets()) {
            byte[] raw = p.clearIpv6Packet();
            String target = isFromPhone(raw) ? "watch" : "phone";
            queue.add(new WirePacket(target, p.dataClass, raw));
        }
        for (IdsModernSessionCoordinator.SessionEvent e : initialFromSource.events()) {
            String owner = e.type == IdsModernSessionCoordinator.EventType.RAW_STREAM_SENT
                    || e.type == IdsModernSessionCoordinator.EventType.CONTROL_CONNECT_STARTED
                    ? "phone" : "source";
            events.add(new ModernObservedEvent(owner, e));
        }
        return drainWireQueue(phone, watch, queue, events, dataClasses);
    }

    static ModernPumpResult pumpTransportPacket(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsServiceConnectorCoordinator.RoutedPacket packet) {
        Deque<WirePacket> queue = new ArrayDeque<>();
        byte[] raw = packet.clearIpv6Packet();
        queue.add(new WirePacket(isFromPhone(raw) ? "watch" : "phone", packet.dataClass, raw));
        return drainWireQueue(phone, watch, queue, new ArrayList<>(), new ArrayList<>());
    }

    static ModernPumpResult pumpTransportBatch(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsServiceConnectorCoordinator.PacketBatch batch) {
        Deque<WirePacket> queue = new ArrayDeque<>();
        for (IdsServiceConnectorCoordinator.RoutedPacket p : batch.packets()) {
            byte[] raw = p.clearIpv6Packet();
            queue.add(new WirePacket(isFromPhone(raw) ? "watch" : "phone", p.dataClass, raw));
        }
        return drainWireQueue(phone, watch, queue, new ArrayList<>(), new ArrayList<>());
    }

    static void establishControl(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch) {
        try (var start = phone.startControl();
             var pumped = pumpByIpv6(phone, watch, start)) {
            assertEquals(1, pumped.count("phone", IdsModernSessionCoordinator.EventType.CONTROL_READY));
            assertEquals(1, pumped.count("watch", IdsModernSessionCoordinator.EventType.CONTROL_READY));
        }
    }

    static IdsModernSessionCoordinator.Output sendControlFrame(
            IdsModernSessionCoordinator sender,
            byte[] framed) {
        try (var batch = sender.transport.sendApplication(sender.controlConnectionId, framed)) {
            IdsModernSessionCoordinator.OutputBuilder builder = new IdsModernSessionCoordinator.OutputBuilder();
            for (IdsServiceConnectorCoordinator.RoutedPacket pkt : batch.packets()) {
                builder.packets.add(IdsModernSessionCoordinator.routedPacket(pkt));
            }
            return builder.build();
        }
    }

    static int countEvents(
            IdsModernSessionCoordinator.Output output,
            IdsModernSessionCoordinator.EventType type) {
        int count = 0;
        for (IdsModernSessionCoordinator.SessionEvent event : output.events()) {
            if (event.type == type) {
                count++;
            }
        }
        return count;
    }

    static int protobufSentFlags(IdsModernSessionCoordinator.Output output) {
        for (IdsModernSessionCoordinator.SessionEvent event : output.events()) {
            if (event.type == IdsModernSessionCoordinator.EventType.PROTOBUF_SENT) {
                return event.flags;
            }
        }
        throw new AssertionError("PROTOBUF_SENT is absent");
    }

    private static void captureModernOutput(
            ModernSide owner,
            ModernSide peer,
            IdsModernSessionCoordinator.Output output,
            Deque<ModernTransit> queue,
            List<ModernObservedEvent> events) {
        for (IdsModernSessionCoordinator.SessionEvent event : output.events()) {
            events.add(new ModernObservedEvent(owner.name, event));
        }
        for (IdsModernSessionCoordinator.RoutedPacket packet : output.packets()) {
            byte[] bytes = packet.clearIpv6Packet();
            try {
                queue.addLast(new ModernTransit(owner, peer, packet.dataClass, bytes));
            } finally {
                BridgeTestBytes.wipe(bytes);
            }
        }
    }

    private static ModernPumpResult drainWireQueue(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            Deque<WirePacket> queue,
            List<ModernObservedEvent> events,
            List<OrdinaryIkeAuth.DataClass> dataClasses) {
        int steps = 0;
        try {
            while (!queue.isEmpty()) {
                if (++steps > 512) {
                    throw new AssertionError("IDS pump exceeded 512 packet budget");
                }
                WirePacket next = queue.removeFirst();
                dataClasses.add(next.dataClass);
                IdsModernSessionCoordinator receiver = "phone".equals(next.target) ? phone : watch;
                String receiverName = next.target;
                String otherName = "phone".equals(next.target) ? "watch" : "phone";
                try (IdsModernSessionCoordinator.Output out = receiver.accept(next.dataClass, next.ipPacket)) {
                    for (IdsModernSessionCoordinator.SessionEvent ev : out.events()) {
                        events.add(new ModernObservedEvent(receiverName, ev));
                    }
                    for (IdsModernSessionCoordinator.RoutedPacket p : out.packets()) {
                        queue.add(new WirePacket(otherName, p.dataClass, p.clearIpv6Packet()));
                    }
                } finally {
                    BridgeTestBytes.wipe(next.ipPacket);
                }
            }
            return new ModernPumpResult(events, dataClasses);
        } catch (RuntimeException failure) {
            closeModernObserved(events);
            throw failure;
        } finally {
            while (!queue.isEmpty()) {
                BridgeTestBytes.wipe(queue.removeFirst().ipPacket);
            }
        }
    }

    private static boolean isFromPhone(byte[] ipv6) {
        if (ipv6.length < 24) {
            return false;
        }
        int lastByte = ipv6[23] & 0xff;
        return lastByte == 0x10 || lastByte == 0x30;
    }

    private static void closeModernObserved(List<ModernObservedEvent> events) {
        for (ModernObservedEvent event : events) {
            event.close();
        }
        events.clear();
    }

    private record WirePacket(String target, OrdinaryIkeAuth.DataClass dataClass, byte[] ipPacket) { }

    static final class ModernSide implements AutoCloseable {
        final String name;
        final IdsModernSessionCoordinator coordinator;

        ModernSide(String name, IdsModernSessionCoordinator coordinator) {
            this.name = name;
            this.coordinator = coordinator;
        }

        @Override
        public void close() {
            coordinator.close();
        }
    }

    private static final class ModernTransit implements AutoCloseable {
        final ModernSide source;
        final ModernSide target;
        final OrdinaryIkeAuth.DataClass dataClass;
        byte[] packet;
        boolean closed;

        ModernTransit(
                ModernSide source,
                ModernSide target,
                OrdinaryIkeAuth.DataClass dataClass,
                byte[] packet) {
            this.source = source;
            this.target = target;
            this.dataClass = dataClass;
            this.packet = packet.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            BridgeTestBytes.wipe(packet);
            packet = new byte[0];
        }
    }

    static final class ModernObservedEvent implements AutoCloseable {
        final String owner;
        final IdsModernSessionCoordinator.EventType type;
        final IdsServiceConnectorCoordinator.EventType transportEvent;
        final String service;
        final String topic;
        final int command;
        final long sequence;
        final int flags;
        final int protobufType;
        final boolean response;
        final String messageUuid;
        final String peerResponseIdentifier;
        final String outgoingResponseIdentifier;
        byte[] payload;

        ModernObservedEvent(String owner, IdsModernSessionCoordinator.SessionEvent event) {
            this.owner = owner;
            this.type = event.type;
            this.command = event.command;
            this.transportEvent = event.transportEvent;
            this.service = event.service;
            this.topic = event.topic;
            this.sequence = event.sequence;
            this.flags = event.flags;
            this.protobufType = event.protobufType;
            this.response = event.response;
            this.messageUuid = event.messageUuid;
            this.peerResponseIdentifier = event.peerResponseIdentifier;
            this.outgoingResponseIdentifier =
                    (event.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                            && !event.response
                            || event.type == IdsModernSessionCoordinator.EventType.DATA_RECEIVED
                            && (event.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0)
                            ? event.outgoingResponseIdentifier()
                            : null;
            this.payload = event.payload();
        }

        @Override
        public void close() {
            BridgeTestBytes.wipe(payload);
            payload = new byte[0];
        }
    }

    static final class ModernPumpResult implements AutoCloseable {
        final List<ModernObservedEvent> events;
        final List<OrdinaryIkeAuth.DataClass> dataClasses;

        ModernPumpResult(
                List<ModernObservedEvent> events,
                List<OrdinaryIkeAuth.DataClass> dataClasses) {
            this.events = new ArrayList<>(events);
            this.dataClasses = List.copyOf(dataClasses);
        }

        int count(String owner, IdsModernSessionCoordinator.EventType type) {
            int count = 0;
            for (ModernObservedEvent event : events) {
                if ((owner == null || owner.equals(event.owner)) && type == event.type) {
                    count++;
                }
            }
            return count;
        }

        ModernObservedEvent first(
                String owner,
                IdsModernSessionCoordinator.EventType type,
                String topic) {
            for (ModernObservedEvent event : events) {
                if ((owner == null || owner.equals(event.owner))
                        && type == event.type
                        && (topic == null || topic.equals(event.topic))) {
                    return event;
                }
            }
            throw new AssertionError("Missing IDS event " + owner + "/" + type + "/" + topic);
        }

        boolean sawDataClass(OrdinaryIkeAuth.DataClass dataClass) {
            return dataClasses.contains(dataClass);
        }

        @Override
        public void close() {
            closeModernObserved(events);
        }
    }

    // -------------------------------------------------------------------------
    // IdsServiceConnectorCoordinator rig
    // -------------------------------------------------------------------------

    static ConnectorSide connectorPhone() {
        return new ConnectorSide(
                "phone",
                new IdsServiceConnectorCoordinator(
                        new SecureRandom(), 100, PHONE_D, WATCH_D, PHONE_C, WATCH_C));
    }

    static ConnectorSide connectorWatch() {
        return new ConnectorSide(
                "watch",
                new IdsServiceConnectorCoordinator(
                        new SecureRandom(), 300, WATCH_D, PHONE_D, WATCH_C, PHONE_C));
    }

    static IdsIpv6TcpRouter rawPhone() {
        return new IdsIpv6TcpRouter(new SecureRandom(), PHONE_D, WATCH_D, PHONE_C, WATCH_C);
    }

    static ConnectorTransit transit(
            ConnectorSide source,
            ConnectorSide target,
            IdsServiceConnectorCoordinator.RoutedPacket packet) {
        byte[] bytes = packet.clearIpv6Packet();
        try {
            return new ConnectorTransit(source, target, packet.dataClass, bytes);
        } finally {
            BridgeTestBytes.wipe(bytes);
            packet.close();
        }
    }

    static ConnectorPumpResult pump(
            ConnectorSide source,
            ConnectorSide target,
            List<IdsServiceConnectorCoordinator.RoutedPacket> packets) {
        List<ConnectorTransit> initial = new ArrayList<>(packets.size());
        try {
            for (IdsServiceConnectorCoordinator.RoutedPacket packet : packets) {
                initial.add(transit(source, target, packet));
            }
            return pumpTransits(initial, false);
        } finally {
            for (ConnectorTransit transit : initial) {
                transit.close();
            }
            closePackets(packets);
        }
    }

    static ConnectorPumpResult pumpTransits(List<ConnectorTransit> initial) {
        return pumpTransits(initial, false);
    }

    static ConnectorPumpResult pumpTransits(
            List<ConnectorTransit> initial,
            boolean dropStaleCollisionPackets) {
        Deque<ConnectorTransit> queue = new ArrayDeque<>();
        for (ConnectorTransit transit : initial) {
            queue.addLast(transit.copy());
            transit.close();
        }
        List<ConnectorObservedEvent> events = new ArrayList<>();
        List<OrdinaryIkeAuth.DataClass> dataClasses = new ArrayList<>();
        int steps = 0;
        try {
            while (!queue.isEmpty()) {
                if (++steps > 512) {
                    throw new IllegalStateException("IDS coordinator packet pump did not quiesce");
                }
                ConnectorTransit transit = queue.removeFirst();
                dataClasses.add(transit.dataClass);
                try (IdsServiceConnectorCoordinator.AcceptResult result =
                             acceptOrDropStale(transit, dropStaleCollisionPackets)) {
                    if (result == null) {
                        continue;
                    }
                    for (IdsServiceConnectorCoordinator.ConnectionEvent event : result.events()) {
                        events.add(new ConnectorObservedEvent(transit.target.name, event));
                    }
                    List<IdsServiceConnectorCoordinator.RoutedPacket> outbound = result.outboundPackets();
                    try {
                        for (IdsServiceConnectorCoordinator.RoutedPacket packet : outbound) {
                            queue.addLast(transit(transit.target, transit.source, packet));
                        }
                    } finally {
                        closePackets(outbound);
                    }
                } finally {
                    transit.close();
                }
            }
            return new ConnectorPumpResult(events, dataClasses);
        } catch (RuntimeException failure) {
            closeConnectorObserved(events);
            throw failure;
        } finally {
            while (!queue.isEmpty()) {
                queue.removeFirst().close();
            }
        }
    }

    private static IdsServiceConnectorCoordinator.AcceptResult acceptOrDropStale(
            ConnectorTransit transit,
            boolean dropStaleCollisionPackets) {
        try {
            return transit.target.coordinator.accept(transit.dataClass, transit.packet);
        } catch (IllegalArgumentException failure) {
            boolean stale = "Inbound IDS TCP SYN targets no listener".equals(failure.getMessage())
                    || "Unknown IDS TCP tuple did not start with a SYN".equals(failure.getMessage());
            if (dropStaleCollisionPackets && stale) {
                return null;
            }
            throw failure;
        }
    }

    static byte[] copySynToPort(
            List<IdsServiceConnectorCoordinator.RoutedPacket> packets,
            int destinationPort) {
        for (IdsServiceConnectorCoordinator.RoutedPacket packet : packets) {
            Ipv6TcpPacketCodec.Packet decoded = Ipv6TcpPacketCodec.decode(packet.clearIpv6Packet());
            try {
                if (decoded.hasFlag(Ipv6TcpPacketCodec.FLAG_SYN)
                        && decoded.destinationPort == destinationPort) {
                    return packet.clearIpv6Packet();
                }
            } finally {
                decoded.close();
            }
        }
        return null;
    }

    static int countCoordinatorEvents(
            IdsServiceConnectorCoordinator.AcceptResult result,
            IdsServiceConnectorCoordinator.EventType type) {
        int count = 0;
        for (IdsServiceConnectorCoordinator.ConnectionEvent event : result.events()) {
            if (event.type == type) {
                count++;
            }
        }
        return count;
    }

    static void closePackets(List<IdsServiceConnectorCoordinator.RoutedPacket> packets) {
        for (IdsServiceConnectorCoordinator.RoutedPacket packet : packets) {
            packet.close();
        }
    }

    private static void closeConnectorObserved(List<ConnectorObservedEvent> events) {
        for (ConnectorObservedEvent event : events) {
            event.close();
        }
    }

    static final class ConnectorSide implements AutoCloseable {
        final String name;
        final IdsServiceConnectorCoordinator coordinator;

        ConnectorSide(String name, IdsServiceConnectorCoordinator coordinator) {
            this.name = name;
            this.coordinator = coordinator;
        }

        @Override
        public void close() {
            coordinator.close();
        }
    }

    static final class ConnectorTransit implements AutoCloseable {
        final ConnectorSide source;
        final ConnectorSide target;
        final OrdinaryIkeAuth.DataClass dataClass;
        byte[] packet;
        boolean closed;

        ConnectorTransit(
                ConnectorSide source,
                ConnectorSide target,
                OrdinaryIkeAuth.DataClass dataClass,
                byte[] packet) {
            this.source = source;
            this.target = target;
            this.dataClass = dataClass;
            this.packet = packet.clone();
        }

        ConnectorTransit copy() {
            return new ConnectorTransit(source, target, dataClass, packet);
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            BridgeTestBytes.wipe(packet);
            packet = new byte[0];
        }
    }

    static final class ConnectorObservedEvent implements AutoCloseable {
        final String owner;
        final IdsServiceConnectorCoordinator.EventType type;
        final long connectionId;
        final long relatedConnectionId;
        final String serviceName;
        final IdsIpsecServiceRoute route;
        byte[] applicationBytes;

        ConnectorObservedEvent(
                String owner,
                IdsServiceConnectorCoordinator.ConnectionEvent event) {
            this.owner = owner;
            this.type = event.type;
            this.connectionId = event.connectionId;
            this.relatedConnectionId = event.relatedConnectionId;
            this.serviceName = event.serviceName;
            this.route = event.route;
            this.applicationBytes = event.applicationBytes();
        }

        @Override
        public void close() {
            BridgeTestBytes.wipe(applicationBytes);
            applicationBytes = new byte[0];
        }
    }

    static final class ConnectorPumpResult implements AutoCloseable {
        final List<ConnectorObservedEvent> events;
        final List<OrdinaryIkeAuth.DataClass> dataClasses;

        ConnectorPumpResult(
                List<ConnectorObservedEvent> events,
                List<OrdinaryIkeAuth.DataClass> dataClasses) {
            this.events = new ArrayList<>(events);
            this.dataClasses = List.copyOf(dataClasses);
        }

        int count(String owner, IdsServiceConnectorCoordinator.EventType type) {
            int count = 0;
            for (ConnectorObservedEvent event : events) {
                if ((owner == null || owner.equals(event.owner)) && type == event.type) {
                    count++;
                }
            }
            return count;
        }

        ConnectorObservedEvent first(String owner, IdsServiceConnectorCoordinator.EventType type) {
            for (ConnectorObservedEvent event : events) {
                if ((owner == null || owner.equals(event.owner)) && type == event.type) {
                    return event;
                }
            }
            throw new AssertionError("Missing event " + owner + "/" + type);
        }

        boolean onlyDataClass(OrdinaryIkeAuth.DataClass dataClass) {
            assertFalse(dataClasses.isEmpty());
            for (OrdinaryIkeAuth.DataClass seen : dataClasses) {
                if (seen != dataClass) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public void close() {
            closeConnectorObserved(events);
        }
    }
}
