package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared NWSC + IPv6 TCP Fast Open + bidirectional key-bootstrap test harness for IDS
 * transport integration tests.
 */
final class IdsTransportTestRig {

    private IdsTransportTestRig() { }

    interface ByteConsumer {
        void accept(byte[] bytes);
    }

    static final class TcpPair implements AutoCloseable {
        final Ipv6TcpStream phone;
        final Ipv6TcpStream watch;
        private boolean closed;

        TcpPair(Ipv6TcpStream phone, Ipv6TcpStream watch) {
            this.phone = phone;
            this.watch = watch;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            phone.close();
            watch.close();
        }
    }

    static TcpPair openAcceptedConnection(
            byte[] phoneAddress,
            byte[] watchAddress,
            int sourcePort,
            int destinationPort,
            String service) {
        try (NwServiceConnectorHandshake phoneHandshake = handshake(destinationPort, 0x10, 100);
             NwServiceConnectorHandshake watchHandshake = handshake(destinationPort, 0x50, 200)) {
            bootstrapRemoteKeys(phoneHandshake, watchHandshake);
            try (NwServiceConnectorHandshake.OutgoingStart start =
                         phoneHandshake.startNormalRequest(BridgeTestBytes.uuidBytes(0x80), service)) {
                byte[] nwscFrame = start.frame();
                Ipv6TcpStream phone = Ipv6TcpStream.active(
                        phoneAddress, watchAddress, sourcePort, destinationPort, 0xffff_ff90L);
                Ipv6TcpStream watch = null;
                Ipv6TcpStream.PassiveOpen passive = null;
                byte[] syn = null;
                byte[] synAck = null;
                byte[] acceptedFrame = null;
                List<byte[]> finalAck = new ArrayList<>();
                List<byte[]> watchDelivery = new ArrayList<>();
                boolean transferred = false;
                try {
                    syn = phone.startActiveOpen(nwscFrame);
                    passive = Ipv6TcpStream.acceptPassive(syn, 0x1020_3040L);
                    watch = passive.takeStream();
                    synAck = passive.synAcknowledgement();

                    try (Ipv6TcpStream.InboundResult result = phone.accept(synAck)) {
                        finalAck.addAll(result.outboundPackets());
                    }
                    try (Ipv6TcpStream.InboundResult result = watch.accept(finalAck.get(0))) {
                        watchDelivery.addAll(result.deliveredBytes());
                    }
                    assertEquals(1, watchDelivery.size());
                    assertArrayEquals(nwscFrame, watchDelivery.get(0));

                    NwServiceConnectorCodec.NormalStartRequest request =
                            (NwServiceConnectorCodec.NormalStartRequest)
                                    NwServiceConnectorCodec.decode(watchDelivery.get(0));
                    try (NwServiceConnectorHandshake.IncomingResult accepted =
                                 watchHandshake.receiveIncomingRequest(request, true)) {
                        assertEquals(
                                NwServiceConnectorHandshake.IncomingDisposition.ACCEPTED,
                                accepted.disposition);
                        acceptedFrame = accepted.feedbackFrame();
                    } finally {
                        request.destroy();
                    }

                    byte[] finalAcceptedFrame = acceptedFrame;
                    exchange(watch, phone, finalAcceptedFrame, bytes -> {
                        NwServiceConnectorCodec.Feedback feedback =
                                (NwServiceConnectorCodec.Feedback) NwServiceConnectorCodec.decode(bytes);
                        try {
                            assertEquals(
                                    NwServiceConnectorHandshake.OutgoingDisposition.ACCEPTED,
                                    phoneHandshake.receiveNormalFeedback(feedback));
                        } finally {
                            feedback.destroy();
                        }
                    });

                    TcpPair pair = new TcpPair(phone, watch);
                    transferred = true;
                    return pair;
                } finally {
                    if (!transferred) {
                        phone.close();
                        if (watch != null) {
                            watch.close();
                        }
                    }
                    if (passive != null) {
                        passive.close();
                    }
                    BridgeTestBytes.wipeAll(nwscFrame, syn, synAck, acceptedFrame);
                    BridgeTestBytes.wipeAll(finalAck);
                    BridgeTestBytes.wipeAll(watchDelivery);
                }
            }
        }
    }

    static void exchange(
            Ipv6TcpStream sender,
            Ipv6TcpStream receiver,
            byte[] bytes,
            ByteConsumer consumer) {
        List<byte[]> packets = new ArrayList<>(sender.send(bytes));
        List<byte[]> acknowledgements = new ArrayList<>();
        List<byte[]> deliveries = new ArrayList<>();
        byte[] combined = null;
        try {
            for (byte[] packet : packets) {
                try (Ipv6TcpStream.InboundResult result = receiver.accept(packet)) {
                    acknowledgements.addAll(result.outboundPackets());
                    deliveries.addAll(result.deliveredBytes());
                }
            }
            for (byte[] acknowledgement : acknowledgements) {
                try (Ipv6TcpStream.InboundResult ignored = sender.accept(acknowledgement)) {
                    assertTrue(ignored.deliveredBytes().isEmpty());
                }
            }
            combined = BridgeTestBytes.concat(deliveries);
            consumer.accept(combined);
        } finally {
            BridgeTestBytes.wipe(combined);
            BridgeTestBytes.wipeAll(packets);
            BridgeTestBytes.wipeAll(acknowledgements);
            BridgeTestBytes.wipeAll(deliveries);
        }
    }

    static void bootstrapRemoteKeys(
            NwServiceConnectorHandshake first,
            NwServiceConnectorHandshake second) {
        bootstrapOneDirection(first, second);
        bootstrapOneDirection(second, first);
    }

    static void bootstrapOneDirection(
            NwServiceConnectorHandshake requester,
            NwServiceConnectorHandshake responder) {
        try (NwServiceConnectorHandshake.OutgoingStart probe = requester.startKeyProbe()) {
            byte[] requestFrame = probe.frame();
            NwServiceConnectorCodec.OperationRequest request =
                    (NwServiceConnectorCodec.OperationRequest) NwServiceConnectorCodec.decode(requestFrame);
            byte[] feedbackFrame = null;
            try (NwServiceConnectorHandshake.IncomingResult response =
                         responder.receiveIncomingRequest(request, true)) {
                feedbackFrame = response.feedbackFrame();
            } finally {
                request.destroy();
                BridgeTestBytes.wipe(requestFrame);
            }
            NwServiceConnectorCodec.Feedback feedback =
                    (NwServiceConnectorCodec.Feedback) NwServiceConnectorCodec.decode(feedbackFrame);
            try (NwServiceConnectorHandshake.IncomingBatch ignored =
                         requester.receiveKeyProbeFeedback(feedback)) {
                assertEquals(0, ignored.size());
            } finally {
                feedback.destroy();
                BridgeTestBytes.wipe(feedbackFrame);
            }
        }
    }

    static NwServiceConnectorHandshake handshake(int port, int firstPrivateByte, long sequence) {
        byte[] privateKey = BridgeTestBytes.sequence(firstPrivateByte, 32);
        try {
            return NwServiceConnectorHandshake.withPrivateKeyForTest(
                    "class-c-peer", port, privateKey, sequence);
        } finally {
            BridgeTestBytes.wipe(privateKey);
        }
    }

    static void destroyMessages(List<IdsControlChannelCodec.Message> messages) {
        for (IdsControlChannelCodec.Message message : messages) {
            message.destroy();
        }
    }
}
