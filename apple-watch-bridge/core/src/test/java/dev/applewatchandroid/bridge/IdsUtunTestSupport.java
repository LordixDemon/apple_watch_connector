package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Shared UTun TCP, control-channel, and OTR fixture helpers for the split {@code IdsUtun*} test suites. */
final class IdsUtunTestSupport {

    private IdsUtunTestSupport() { }

    static LegacyOtrUrgentFixture openWatchOs53UrgentFixture(
                int urgentLocalPort, long ctrlIsn, long urgentIsn) {
            SecureRandom rng = new SecureRandom();
            byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
            IdsUtunSession session = IdsUtunSession.create(rng, UUID.randomUUID(), null, false, 1000L);
            Ipv6TcpStream watchCtrl = Ipv6TcpStream.active(zero, zero, 1024, 1024, ctrlIsn);
            IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
            Ipv6TcpStream watchUrg = null;
            IdsSocketPairCodec.StreamDecoder watchSp = null;
            try {
                List<byte[]> synAck;
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchCtrl.startActiveOpen()), 1050L)) {
                    synAck = s.outboundPayloads();
                }
                for (byte[] p : feedWireToPeerTcp(watchCtrl, synAck)) {
                    try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(p, 1060L)) { }
                }
                IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                        "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                        12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
                try {
                    for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(watchHello))) {
                        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                                IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                            feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                        }
                    }
                } finally {
                    watchHello.destroy();
                }

                IdsControlChannelCodec.SetupChannelMessage setupUrg = new IdsControlChannelCodec.SetupChannelMessage(
                        IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                        IdsControlChannelCodec.PROTOCOL_TCP,
                        urgentLocalPort, 1025, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                        "idstest", "localdelivery", "UTunDelivery-Default-Urgent", null);
                try {
                    for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(setupUrg))) {
                        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                                IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                            feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                        }
                    }
                } finally {
                    setupUrg.destroy();
                }

                watchUrg = Ipv6TcpStream.active(zero, zero, urgentLocalPort, 1025, urgentIsn);
                watchSp = new IdsSocketPairCodec.StreamDecoder();
                List<byte[]> synAckUrg;
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchUrg.startActiveOpen()), 1150L)) {
                    synAckUrg = s.outboundPayloads();
                }
                List<byte[]> initOut = new ArrayList<>();
                for (byte[] p : feedWireToPeerTcp(watchUrg, synAckUrg)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1160L)) {
                        initOut.addAll(s.outboundPayloads());
                    }
                }
                for (byte[] seg : watchUrg.send(IdsSocketPairCodec.encodeHandshake(4L))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1170L)) {
                        initOut.addAll(s.outboundPayloads());
                    }
                }
                decodeSocketPairFromWire(watchUrg, watchSp, initOut)
                        .forEach(IdsSocketPairCodec.Message::destroy);
                return new LegacyOtrUrgentFixture(session, watchCtrl, watchCtrlDec, watchUrg, watchSp);
            } catch (RuntimeException failure) {
                if (watchSp != null) watchSp.close();
                if (watchUrg != null) watchUrg.close();
                watchCtrlDec.close();
                watchCtrl.close();
                session.close();
                throw failure;
            }
        }

    static final class OtrWrappedProtobuf {
        final int protectionClass;
        final int priorityCode;
        final IdsSocketPairCodec.ProtobufMessage pb;

        OtrWrappedProtobuf(int protectionClass, int priorityCode, IdsSocketPairCodec.ProtobufMessage pb) {
            this.protectionClass = protectionClass;
            this.priorityCode = priorityCode;
            this.pb = pb;
        }
    }

    static LegacyOtrUrgentFixture openWatchOs53OtrFixture(
                SecureRandom rng,
                UUID phoneIdsUuid,
                byte[] phoneBtAddr,
                byte[] realBundle,
                boolean reconnectMode,
                boolean commitAuthorized,
                boolean resumePostActivationSync) {
            byte[] zero = IdsUtunPacketCodec.zeroIpv6Address();
            IdsUtunSession session = IdsUtunSession.create(
                    rng, phoneIdsUuid, phoneBtAddr, realBundle,
                    reconnectMode, commitAuthorized, resumePostActivationSync, 1000L);
            Ipv6TcpStream watchCtrl = Ipv6TcpStream.active(zero, zero, 1024, 1024, 51000L);
            IdsControlChannelCodec.StreamDecoder watchCtrlDec = IdsControlChannelCodec.StreamDecoder.legacyLenient();
            Ipv6TcpStream watchUrg = null;
            IdsSocketPairCodec.StreamDecoder watchSp = null;
            try {
                List<byte[]> synAck;
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchCtrl.startActiveOpen()), 1050L)) {
                    synAck = s.outboundPayloads();
                }
                for (byte[] p : feedWireToPeerTcp(watchCtrl, synAck)) {
                    try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(p, 1060L)) {
                    }
                }
                IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                        "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                        12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
                try {
                    for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(watchHello))) {
                        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                                IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1100L)) {
                            feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                        }
                    }
                } finally {
                    watchHello.destroy();
                }
                IdsControlChannelCodec.SetupChannelMessage setupUrg = new IdsControlChannelCodec.SetupChannelMessage(
                        IdsControlChannelCodec.TYPE_SETUP_CHANNEL, IdsControlChannelCodec.PROTOCOL_TCP,
                        14221, 1025, UUID.randomUUID().toString().toUpperCase(Locale.ROOT), null,
                        "idstest", "localdelivery", "UTunDelivery-Default-Urgent", null);
                try {
                    for (byte[] seg : watchCtrl.send(IdsControlChannelCodec.encodeFramed(setupUrg))) {
                        try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                                IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1120L)) {
                            feedWireAndDecodeControl(watchCtrl, watchCtrlDec, s.outboundPayloads(), new ArrayList<>());
                        }
                    }
                } finally {
                    setupUrg.destroy();
                }
                watchUrg = Ipv6TcpStream.active(zero, zero, 14221, 1025, 61000L);
                watchSp = new IdsSocketPairCodec.StreamDecoder();
                List<byte[]> synAckUrg;
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchUrg.startActiveOpen()), 1150L)) {
                    synAckUrg = s.outboundPayloads();
                }
                List<byte[]> initOut = new ArrayList<>();
                for (byte[] p : feedWireToPeerTcp(watchUrg, synAckUrg)) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, 1160L)) {
                        initOut.addAll(s.outboundPayloads());
                    }
                }
                for (byte[] seg : watchUrg.send(IdsSocketPairCodec.encodeHandshake(4L))) {
                    try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                            IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), 1170L)) {
                        initOut.addAll(s.outboundPayloads());
                    }
                }
                decodeSocketPairFromWire(watchUrg, watchSp, initOut)
                        .forEach(IdsSocketPairCodec.Message::destroy);
                return new LegacyOtrUrgentFixture(session, watchCtrl, watchCtrlDec, watchUrg, watchSp);
            } catch (RuntimeException failure) {
                if (watchSp != null) watchSp.close();
                if (watchUrg != null) watchUrg.close();
                watchCtrlDec.close();
                watchCtrl.close();
                session.close();
                throw failure;
            }
        }

    static List<IdsSocketPairCodec.Message> sendWatchOtrAndDecode(
                LegacyOtrUrgentFixture fx,
                int protClass,
                int streamId,
                long seq,
                byte[] innerSocketPairFrame,
                long nowMs) {
            byte[] otr = buildOtrMessageFrame(1, false, false, protClass, 3, streamId, seq, innerSocketPairFrame);
            return sendWatchAndDecode(fx.session, fx.watchUrg, fx.watchSp, otr, nowMs);
        }

    static List<OtrWrappedProtobuf> findAllOtrWrappedProtobufs(
                List<IdsSocketPairCodec.Message> frames, int protobufType) {
            List<OtrWrappedProtobuf> found = new ArrayList<>();
            for (IdsSocketPairCodec.Message m : frames) {
                if (m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18) {
                    byte[] body = unk.copyBody();
                    if (body.length > 8 && (body[0] & 0x80) == 0) {
                        int protClass = body[1] & 0x03;
                        int prioCode = (body[1] >>> 6) & 0x03;
                        IdsSocketPairCodec.Message inner = IdsSocketPairCodec.decode(Arrays.copyOfRange(body, 8, body.length));
                        if (inner instanceof IdsSocketPairCodec.ProtobufMessage pb && pb.protobufType == protobufType) {
                            found.add(new OtrWrappedProtobuf(protClass, prioCode, pb));
                        } else if (inner != null) {
                            inner.destroy();
                        }
                    }
                }
            }
            return found;
        }

    static OtrWrappedProtobuf findOtrWrappedProtobuf(
                List<IdsSocketPairCodec.Message> frames, int protobufType) {
            List<OtrWrappedProtobuf> all = findAllOtrWrappedProtobufs(frames, protobufType);
            if (all.isEmpty()) {
                return null;
            }
            for (int i = 1; i < all.size(); i++) {
                all.get(i).pb.destroy();
            }
            return all.get(0);
        }

    static IdsSocketPairCodec.ProtobufMessage findOtrInnerProtobuf(
                List<IdsSocketPairCodec.Message> frames, int protobufType, boolean response) {
            for (IdsSocketPairCodec.Message m : frames) {
                IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
                if (inner instanceof IdsSocketPairCodec.ProtobufMessage pb
                        && pb.protobufType == protobufType
                        && pb.response == response) {
                    return pb;
                }
                if (inner != null && inner != m) {
                    inner.destroy();
                }
            }
            return null;
        }

    static long countOtrAcks(
                List<IdsSocketPairCodec.Message> frames, long expectedSeq, boolean requireOtr0x18) {
            return frames.stream().filter(m -> {
                if (requireOtr0x18 && !(m instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18)) {
                    return false;
                }
                IdsSocketPairCodec.Message inner = unwrapPlaintextOtrIfWrapped(m);
                try {
                    return inner instanceof IdsSocketPairCodec.AckMessage ack && ack.sequence == expectedSeq;
                } finally {
                    if (inner != m && inner != null) inner.destroy();
                }
            }).count();
        }

    static final class LegacyOtrUrgentFixture implements AutoCloseable {
            final IdsUtunSession session;
            final Ipv6TcpStream watchCtrl;
            final IdsControlChannelCodec.StreamDecoder watchCtrlDec;
            final Ipv6TcpStream watchUrg;
            final IdsSocketPairCodec.StreamDecoder watchSp;

            LegacyOtrUrgentFixture(
                    IdsUtunSession session,
                    Ipv6TcpStream watchCtrl,
                    IdsControlChannelCodec.StreamDecoder watchCtrlDec,
                    Ipv6TcpStream watchUrg,
                    IdsSocketPairCodec.StreamDecoder watchSp) {
                this.session = session;
                this.watchCtrl = watchCtrl;
                this.watchCtrlDec = watchCtrlDec;
                this.watchUrg = watchUrg;
                this.watchSp = watchSp;
            }

            @Override
            public void close() {
                watchSp.close();
                watchUrg.close();
                watchCtrlDec.close();
                watchCtrl.close();
                session.close();
            }
        }

    static IdsSocketPairCodec.Message unwrapPlaintextOtr(IdsSocketPairCodec.UnknownMessage unk) {
            if (unk == null || unk.command != 0x18) {
                return null;
            }
            byte[] body = unk.copyBody();
            if (body.length <= 8 || (body[0] & 0x80) != 0) {
                return null;
            }
            return IdsSocketPairCodec.decode(java.util.Arrays.copyOfRange(body, 8, body.length));
        }

    static IdsSocketPairCodec.Message unwrapPlaintextOtrIfWrapped(IdsSocketPairCodec.Message msg) {
            if (msg instanceof IdsSocketPairCodec.UnknownMessage unk && unk.command == 0x18) {
                return unwrapPlaintextOtr(unk);
            }
            return msg;
        }

    static byte[] buildCompressionRequest(
                int unk, int remoteCid, long seq, long ack,
                String remoteGuid, String localGuid, String account, String service, String name) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(IdsControlChannelCodec.TYPE_COMPRESSION_REQUEST);
            byte[] r = remoteGuid.getBytes(StandardCharsets.UTF_8);
            byte[] l = localGuid.getBytes(StandardCharsets.UTF_8);
            byte[] a = account.getBytes(StandardCharsets.UTF_8);
            byte[] s = service.getBytes(StandardCharsets.UTF_8);
            byte[] n = name.getBytes(StandardCharsets.UTF_8);
            writeU16(out, r.length);
            writeU16(out, l.length);
            writeU16(out, a.length);
            writeU16(out, s.length);
            writeU16(out, n.length);
            writeU16(out, unk);
            writeU16(out, remoteCid);
            writeU32(out, seq);
            writeU32(out, ack);
            out.writeBytes(r);
            out.writeBytes(l);
            out.writeBytes(a);
            out.writeBytes(s);
            out.writeBytes(n);
            return out.toByteArray();
        }

    static byte[] buildOtrMessageFrame(
                int version, boolean encrypted, boolean shouldEncrypt,
                int protectionClass, int priorityCode, int streamId, long sequence, byte[] payload) {
            ByteArrayOutputStream body = new ByteArrayOutputStream(8 + payload.length);
            int v = (version & 0x0F) | (shouldEncrypt ? 0x40 : 0) | (encrypted ? 0x80 : 0);
            int p = (protectionClass & 0x03) | ((priorityCode & 0x03) << 6);
            body.write(v);
            body.write(p);
            writeU16(body, streamId);
            writeU32(body, sequence);
            body.writeBytes(payload);
            return buildRawSocketPairFrame(0x18, body.toByteArray());
        }

    static byte[] buildOtrEncryptedMessageFrame(
                int version, boolean encrypted, boolean fileTransfer,
                int streamId, int priority, long sequence, byte[] payload) {
            ByteArrayOutputStream body = new ByteArrayOutputStream(10 + payload.length);
            body.write((version & 0x7F) | (encrypted ? 0x80 : 0));
            body.write(fileTransfer ? 1 : 0);
            writeU16(body, streamId);
            writeU16(body, priority);
            writeU32(body, sequence);
            body.writeBytes(payload);
            return buildRawSocketPairFrame(0x17, body.toByteArray());
        }

    static byte[] buildRawSocketPairFrame(int cmd, byte[] body) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(5 + body.length);
            out.write(cmd & 0xFF);
            writeU32(out, body.length);
            out.writeBytes(body);
            return out.toByteArray();
        }

    static byte[] concatU32(long v, byte[] tail) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4 + tail.length);
            writeU32(out, v);
            out.writeBytes(tail);
            return out.toByteArray();
        }

    static void writeU16(ByteArrayOutputStream out, int v) {
            out.write((v >>> 8) & 0xFF);
            out.write(v & 0xFF);
        }

    static void writeU32(ByteArrayOutputStream out, long v) {
            out.write((int) ((v >>> 24) & 0xFF));
            out.write((int) ((v >>> 16) & 0xFF));
            out.write((int) ((v >>> 8) & 0xFF));
            out.write((int) (v & 0xFF));
        }

    static List<IdsSocketPairCodec.Message> sendWatchAndDecode(
                IdsUtunSession session,
                Ipv6TcpStream watchTcp,
                IdsSocketPairCodec.StreamDecoder watchDecoder,
                byte[] socketPairFrame,
                long nowMs) {
            List<byte[]> out = new ArrayList<>();
            for (byte[] seg : watchTcp.send(socketPairFrame)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs)) {
                    out.addAll(s.outboundPayloads());
                }
            }
            return decodeSocketPairFromWire(watchTcp, watchDecoder, out);
        }

    static List<byte[]> establishDataTcpAndSendWatchHandshake(
                IdsUtunSession session, Ipv6TcpStream watchData, long nowMs) {
            byte[] synWire = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchData.startActiveOpen());
            List<byte[]> phoneSynAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(synWire, nowMs)) {
                phoneSynAck = s.outboundPayloads();
            }
            List<byte[]> watchAck = feedWireToPeerTcp(watchData, phoneSynAck);
            List<byte[]> out = new ArrayList<>();
            for (byte[] p : watchAck) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(p, nowMs + 10)) {
                    out.addAll(s.outboundPayloads());
                }
            }
            byte[] watchHs = IdsSocketPairCodec.encodeHandshake(1L);
            for (byte[] seg : watchData.send(watchHs)) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs + 20)) {
                    out.addAll(s.outboundPayloads());
                }
            }
            return out;
        }

    static List<byte[]> feedWireToPeerTcp(Ipv6TcpStream peer, List<byte[]> wirePackets) {
            List<byte[]> replies = new ArrayList<>();
            for (byte[] wire : wirePackets) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                    assertEquals(IdsUtunPacketCodec.Kind.TCP, pkt.kind);
                    assertTrue(pkt.checksumValid);
                    try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                        for (byte[] ipv6 : res.outboundPackets()) {
                            replies.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ipv6));
                        }
                    }
                }
            }
            return replies;
        }

    static void feedWireAndDecodeControl(
                Ipv6TcpStream peer,
                IdsControlChannelCodec.StreamDecoder decoder,
                List<byte[]> wirePackets,
                List<IdsControlChannelCodec.Message> outMessages) {
            for (byte[] wire : wirePackets) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                    assertEquals(IdsUtunPacketCodec.Kind.TCP, pkt.kind);
                    assertTrue(pkt.checksumValid);
                    try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                        for (byte[] chunk : res.deliveredBytes()) {
                            outMessages.addAll(decoder.push(chunk));
                        }
                    }
                }
            }
        }

    static List<IdsSocketPairCodec.Message> decodeSocketPairFromWire(
                Ipv6TcpStream peer,
                IdsSocketPairCodec.StreamDecoder decoder,
                List<byte[]> wirePackets) {
            List<IdsSocketPairCodec.Message> messages = new ArrayList<>();
            for (byte[] wire : wirePackets) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                    if (pkt.kind != IdsUtunPacketCodec.Kind.TCP) {
                        continue;
                    }
                    if (pkt.destinationPort != peer.remotePort() && pkt.sourcePort != peer.remotePort()) {
                        continue;
                    }
                    try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                        for (byte[] chunk : res.deliveredBytes()) {
                            messages.addAll(decoder.push(chunk));
                        }
                    }
                }
            }
            return messages;
        }

    static byte[] frameControlPayload(byte[] payload) {
            byte[] framed = new byte[2 + payload.length];
            framed[0] = (byte) ((payload.length >>> 8) & 0xFF);
            framed[1] = (byte) (payload.length & 0xFF);
            System.arraycopy(payload, 0, framed, 2, payload.length);
            return framed;
        }

    static byte[] buildMinimalWatchOsHello(
                String productVersion, String buildVersion, String model, int pairingProto) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(IdsControlChannelCodec.TYPE_HELLO);
            writeU16String(out, "1");
            writeU16String(out, "Watch OS");
            writeU16String(out, productVersion);
            writeU16String(out, buildVersion);
            writeU16String(out, model);
            out.write(0); out.write(0); out.write(0); out.write(pairingProto);
            out.write(0); out.write(0); out.write(4); out.write(0); out.write(0); out.write(0); out.write(1);
            out.write(1); out.write(0); out.write(4); out.write(0); out.write(0); out.write(0); out.write(pairingProto);
            UUID inst = UUID.randomUUID();
            out.write(2); out.write(0); out.write(16);
            long msb = inst.getMostSignificantBits();
            long lsb = inst.getLeastSignificantBits();
            for (int i = 56; i >= 0; i -= 8) out.write((int) (msb >>> i));
            for (int i = 56; i >= 0; i -= 8) out.write((int) (lsb >>> i));
            return out.toByteArray();
        }

    static byte[] wrapEncryptedOtr0x18(
                int version, int protectionClass, int priorityCode, int streamId, long seq, byte[] encryptedPayload) {
            int bodyLen = 8 + encryptedPayload.length;
            byte[] out = new byte[5 + bodyLen];
            out[0] = 0x18;
            out[1] = (byte) ((bodyLen >>> 24) & 0xFF);
            out[2] = (byte) ((bodyLen >>> 16) & 0xFF);
            out[3] = (byte) ((bodyLen >>> 8) & 0xFF);
            out[4] = (byte) (bodyLen & 0xFF);
            out[5] = (byte) ((version & 0x0F) | 0xC0);
            out[6] = (byte) ((protectionClass & 0x03) | ((priorityCode & 0x03) << 6));
            out[7] = (byte) ((streamId >>> 8) & 0xFF);
            out[8] = (byte) (streamId & 0xFF);
            out[9] = (byte) ((seq >>> 24) & 0xFF);
            out[10] = (byte) ((seq >>> 16) & 0xFF);
            out[11] = (byte) ((seq >>> 8) & 0xFF);
            out[12] = (byte) (seq & 0xFF);
            System.arraycopy(encryptedPayload, 0, out, 13, encryptedPayload.length);
            return out;
        }

    static byte[] extractDecryptedOtrNegotiationData(
                Ipv6TcpStream watchControl,
                IdsControlChannelCodec.StreamDecoder watchCtrlRawDec,
                IdsMessageProtectionIdentity watchId,
                byte[] phoneClassDPub,
                List<byte[]> phoneUtunPkts,
                String expectedToken) throws Exception {
            for (byte[] utunPkt : phoneUtunPkts) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                        try (Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] bytes : inRes.deliveredBytes()) {
                                for (byte[] encFrame : watchCtrlRawDec.pushRawFrames(bytes)) {
                                    byte[] plain = watchId.decryptClassD(encFrame, phoneClassDPub);
                                    if (plain.length >= 10 && (plain[0] & 0xFF) == IdsControlChannelCodec.TYPE_OTR_NEGOTIATION) {
                                        assertEquals(1, plain[1] & 0xFF);
                                        int tokLen = ((plain[2] & 0xFF) << 8) | (plain[3] & 0xFF);
                                        String tok = new String(plain, 4, tokLen, StandardCharsets.UTF_8);
                                        assertEquals(expectedToken, tok);
                                        int dataLen = ((plain[4 + tokLen + 4] & 0xFF) << 8) | (plain[4 + tokLen + 5] & 0xFF);
                                        return Arrays.copyOfRange(plain, 4 + tokLen + 6, 4 + tokLen + 6 + dataLen);
                                    }
                                }
                            }
                        }
                    }
                }
            }
            throw new AssertionError("No encrypted TYPE_OTR_NEGOTIATION (0x0A) frame found for token=" + expectedToken);
        }

    static int countControlChannelTcpDataPackets(List<byte[]> wirePackets) {
            int count = 0;
            for (byte[] wire : wirePackets) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP
                            && pkt.sourcePort == 1024
                            && pkt.destinationPort == 1024) {
                        Ipv6TcpPacketCodec.Packet seg = Ipv6TcpPacketCodec.decode(pkt.syntheticIpv6Packet(), false);
                        if (seg.payload.length > 0) {
                            count++;
                        }
                    }
                }
            }
            return count;
        }

    static List<byte[]> feedWireToPeerTcpForPort(
                Ipv6TcpStream peer, List<byte[]> wirePackets, int destinationPort) {
            List<byte[]> replies = new ArrayList<>();
            for (byte[] wire : wirePackets) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(wire)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.destinationPort == destinationPort) {
                        assertTrue(pkt.checksumValid);
                        try (Ipv6TcpStream.InboundResult res = peer.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] ipv6 : res.outboundPackets()) {
                                replies.add(IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(ipv6));
                            }
                        }
                    }
                }
            }
            return replies;
        }

    static IdsSecOtrSession createWatchOtrSession(
                SecureRandom rng,
                IdsMessageProtectionIdentity watchId,
                byte[] phoneClassPublicKey,
                int protectionClass) throws Exception {
            return new IdsSecOtrSession(
                    rng,
                    new IdsSecOtrSession.LocalIdentitySigner() {
                        @Override public byte[] copyLocalSigningPoint65() {
                            return watchId.copyOtrSigningPoint65(protectionClass);
                        }
                        @Override public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                            return watchId.signOtrAkeHash(protectionClass, mbHash32, rng);
                        }
                    },
                    IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(phoneClassPublicKey),
                    true);
        }

    static void establishEncryptedWatchOs53Lanes(
                IdsUtunSession session,
                Ipv6TcpStream watchControl,
                IdsControlChannelCodec.StreamDecoder watchCtrlRawDec,
                IdsMessageProtectionIdentity watchId,
                IdsMessageProtectionIdentity phoneId,
                SecureRandom rng,
                String[] laneNames,
                int[] watchPorts,
                long nowMs) throws Exception {
            byte[] syn = IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(watchControl.startActiveOpen());
            List<byte[]> synAck;
            try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(syn, nowMs)) {
                synAck = s.outboundPayloads();
            }
            for (byte[] ack : feedWireToPeerTcp(watchControl, synAck)) {
                try (IdsUtunSession.StepResult ignored = session.acceptIdsBtLinkPayload(ack, nowMs + 10L)) { }
            }
            IdsControlChannelCodec.HelloMessage watchHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "5.3", "16U569", "Watch3,4",
                    12L, 0L, 12L, UUID.randomUUID(), UUID.randomUUID(), 0xFFL, 7);
            byte[] helloEnc = watchId.encryptClassD(
                    IdsControlChannelCodec.encodePayload(watchHello), phoneId.publicClassD(), rng);
            watchHello.destroy();

            ByteArrayOutputStream initCtrl = new ByteArrayOutputStream();
            initCtrl.write(IdsControlChannelCodec.framePayload(helloEnc));
            for (int i = 0; i < laneNames.length; i++) {
                IdsControlChannelCodec.SetupChannelMessage setup = new IdsControlChannelCodec.SetupChannelMessage(
                        IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                        IdsControlChannelCodec.PROTOCOL_TCP,
                        watchPorts[i], 0, UUID.randomUUID().toString(), null,
                        "localdelivery", "localdelivery", laneNames[i], null);
                byte[] setupEnc = watchId.encryptClassD(
                        IdsControlChannelCodec.encodePayload(setup), phoneId.publicClassD(), rng);
                setup.destroy();
                initCtrl.write(IdsControlChannelCodec.framePayload(setupEnc));
            }
            List<byte[]> initReplies = new ArrayList<>();
            for (byte[] seg : watchControl.send(initCtrl.toByteArray())) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs + 50L)) {
                    initReplies.addAll(s.outboundPayloads());
                }
            }
            for (byte[] utunPkt : initReplies) {
                try (IdsUtunPacketCodec.DecodedPacket pkt = IdsUtunPacketCodec.decode(utunPkt)) {
                    if (pkt.kind == IdsUtunPacketCodec.Kind.TCP && pkt.sourcePort == 1024 && pkt.destinationPort == 1024) {
                        try (Ipv6TcpStream.InboundResult inRes = watchControl.accept(pkt.syntheticIpv6Packet())) {
                            for (byte[] bytes : inRes.deliveredBytes()) {
                                watchCtrlRawDec.pushRawFrames(bytes);
                            }
                        }
                    }
                }
            }
        }

    static void completeWatchInitiatedOtrAke(
                IdsUtunSession session,
                Ipv6TcpStream watchControl,
                IdsControlChannelCodec.StreamDecoder watchCtrlRawDec,
                IdsMessageProtectionIdentity watchId,
                IdsMessageProtectionIdentity phoneId,
                SecureRandom rng,
                IdsSecOtrSession watchOtr,
                String otrToken,
                long count,
                long nowMs) throws Exception {
            byte[] watchStart = watchOtr.createStartPacket();
            byte[] neg1Enc = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, count, watchStart),
                    phoneId.publicClassD(), rng);
            List<byte[]> neg1Replies = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg1Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs)) {
                    neg1Replies.addAll(s.outboundPayloads());
                }
            }
            byte[] phoneDhKey = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), neg1Replies, otrToken);
            byte[] watchReveal = watchOtr.processNegotiationPacket(phoneDhKey);
            byte[] neg3Enc = watchId.encryptClassD(
                    IdsUtunSession.encodeOtrNegotiationControlMessage(otrToken, count, watchReveal),
                    phoneId.publicClassD(), rng);
            List<byte[]> neg3Replies = new ArrayList<>();
            for (byte[] seg : watchControl.send(IdsControlChannelCodec.framePayload(neg3Enc))) {
                try (IdsUtunSession.StepResult s = session.acceptIdsBtLinkPayload(
                        IdsUtunPacketCodec.encodeTcpFromSyntheticIpv6(seg), nowMs + 20L)) {
                    neg3Replies.addAll(s.outboundPayloads());
                }
            }
            byte[] phoneSig = extractDecryptedOtrNegotiationData(
                    watchControl, watchCtrlRawDec, watchId, phoneId.publicClassD(), neg3Replies, otrToken);
            byte[] done = watchOtr.processNegotiationPacket(phoneSig);
            assertEquals(0, done.length);
        }

    static IdsControlChannelCrypto controlCryptoFor(
                IdsMessageProtectionIdentity identity, SecureRandom rng) {
            return new IdsControlChannelCrypto() {
                @Override
                public byte[] encryptControlMessage(byte[] plaintext, byte[] peerClassDPublicKey) throws Exception {
                    return identity.encryptClassD(plaintext, peerClassDPublicKey, rng);
                }

                @Override
                public byte[] decryptControlMessage(byte[] encrypted, byte[] peerClassDPublicKey) throws Exception {
                    return identity.decryptClassD(encrypted, peerClassDPublicKey);
                }

                @Override
                public byte[] decryptControlMessageUnverified(byte[] encrypted) throws Exception {
                    return identity.decryptClassDWithoutPeerKey(encrypted);
                }

                @Override
                public byte[] copyLocalOtrSigningPoint(int wireProtectionClass) {
                    return identity.copyOtrSigningPoint65(wireProtectionClass);
                }

                @Override
                public byte[] signOtrAkeHash(int wireProtectionClass, byte[] mbHash32) throws Exception {
                    return identity.signOtrAkeHash(wireProtectionClass, mbHash32, rng);
                }
            };
        }

    static void writeU16String(ByteArrayOutputStream out, String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            out.write((b.length >> 8) & 0xFF);
            out.write(b.length & 0xFF);
            out.writeBytes(b);
        }
}
