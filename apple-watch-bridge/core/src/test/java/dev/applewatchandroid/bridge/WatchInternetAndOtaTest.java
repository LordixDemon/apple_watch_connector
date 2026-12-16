package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class WatchInternetAndOtaTest {

    // --- ShoesProxyCodecTest ---

    @Test
        public void roundTripsShoesHeaderAndTrailingTlsBytes() {
            byte[] header = ShoesProxyCodec.encodeHeader("gsa.apple.com", 443, "com.apple.mobileassetd");
            byte[] trailing = new byte[]{0x16, 0x03, 0x01, 0x00, 0x05};
            byte[] combined = new byte[header.length + trailing.length];
            System.arraycopy(header, 0, combined, 0, header.length);
            System.arraycopy(trailing, 0, combined, header.length, trailing.length);

            ShoesProxyCodec.ParseResult result = ShoesProxyCodec.parse(combined);
            assertEquals(ShoesProxyCodec.ParseStatus.COMPLETE, result.status);
            try (ShoesProxyCodec.Header parsed = result.header) {
                assertEquals("gsa.apple.com", parsed.host);
                assertEquals(443, parsed.port);
                assertEquals("com.apple.mobileassetd", parsed.service);
                assertArrayEquals(trailing, parsed.trailingBytes());
            }
        }

    @Test
        public void returnsNeedMoreForFragmentedHeadersAndRejectsMalformedOnes() {
            byte[] header = ShoesProxyCodec.encodeHeader("mesu.apple.com", 443, "com.apple.nsurlsessiond");
            assertEquals(ShoesProxyCodec.ParseStatus.NEED_MORE, ShoesProxyCodec.parse(new byte[0]).status);
            assertEquals(ShoesProxyCodec.ParseStatus.NEED_MORE, ShoesProxyCodec.parse(Arrays.copyOf(header, 1)).status);
            assertEquals(ShoesProxyCodec.ParseStatus.NEED_MORE, ShoesProxyCodec.parse(Arrays.copyOf(header, 6)).status);
            assertEquals(ShoesProxyCodec.ParseStatus.NEED_MORE,
                    ShoesProxyCodec.parse(Arrays.copyOf(header, header.length - 1)).status);

            byte[] wrongVersion = header.clone();
            wrongVersion[2] = 2;
            assertEquals(ShoesProxyCodec.ParseStatus.INVALID, ShoesProxyCodec.parse(wrongVersion).status);

            byte[] wrongKind = header.clone();
            wrongKind[6 + "mesu.apple.com".length()] = 4;
            assertEquals(ShoesProxyCodec.ParseStatus.INVALID, ShoesProxyCodec.parse(wrongKind).status);

            byte[] oversized = new byte[]{0x08, 0x01, 0x01, 0x01, (byte) 0xbb};
            assertEquals(ShoesProxyCodec.ParseStatus.INVALID, ShoesProxyCodec.parse(oversized).status);
        }

    @Test
        public void blocksPrivateLoopbackLinkLocalAndAllowsPublicTargets() throws Exception {
            for (String blocked : new String[]{
                    "127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1",
                    "169.254.1.1", "100.64.0.1", "0.0.0.0", "224.0.0.1",
                    "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1"}) {
                assertFalse("Expected blocked: " + blocked,
                        ShoesProxyCodec.isSafePublicTarget(InetAddress.getByName(blocked)));
            }
            for (String allowed : new String[]{"17.253.144.10", "1.1.1.1", "2606:4700:4700::1111"}) {
                assertTrue("Expected allowed: " + allowed,
                        ShoesProxyCodec.isSafePublicTarget(InetAddress.getByName(allowed)));
            }
        }

    @Test
        public void flowOpenMatchesCapturedWireAck() {
            assertArrayEquals(
                    new byte[]{0x00, 0x06, 0x00, 0x00, 0x04, 0x00, 0x01, 0x20},
                    ShoesProxyCodec.flowOpenBytes());
            assertEquals(62742, ShoesProxyCodec.PROXY_PORT);
            assertEquals("com.apple.private.alloy.appsyncconduit.v2",
                    AppSyncConduitCodec.TOPIC);
        }

    @Test
        public void parsesMultiTlvShoesHeaderAndDescribesInvalidWithoutLeakingNames() {
            byte[] base = ShoesProxyCodec.encodeHeader("updates.cdn-apple.com", 443, "com.apple.mobileassetd");
            byte[] extraTlv = new byte[]{0x04, 0x00, 0x02, 0x01, 0x02};
            int newHeaderLen = (((base[0] & 0xff) << 8) | (base[1] & 0xff)) + extraTlv.length;
            byte[] extended = new byte[base.length + extraTlv.length];
            System.arraycopy(base, 0, extended, 0, base.length);
            System.arraycopy(extraTlv, 0, extended, base.length, extraTlv.length);
            extended[0] = (byte) ((newHeaderLen >>> 8) & 0xff);
            extended[1] = (byte) (newHeaderLen & 0xff);

            ShoesProxyCodec.ParseResult result = ShoesProxyCodec.parse(extended);
            assertEquals(ShoesProxyCodec.ParseStatus.COMPLETE, result.status);
            try (ShoesProxyCodec.Header parsed = result.header) {
                assertEquals("updates.cdn-apple.com", parsed.host);
                assertEquals(443, parsed.port);
                assertEquals("com.apple.mobileassetd", parsed.service);
            }

            byte[] wrongVersion = base.clone();
            wrongVersion[2] = 9;
            String summary = ShoesProxyCodec.describeInvalid(wrongVersion);
            assertTrue(summary.contains("ver=9"));
            assertFalse(summary.contains("apple"));
            assertFalse(summary.contains("mobileassetd"));
        }

    // --- WatchInternetRelaySessionTest ---

    private static final byte[] LOCAL_D = new byte[]{
                (byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1};

    private static final byte[] REMOTE_D = new byte[]{
                (byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2};

    private static final byte[] LOCAL_C = new byte[]{
                (byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1};

    private static final byte[] REMOTE_C = new byte[]{
                (byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 2};

    @Test
        public void relaysTcpFlowBidirectionallyWithFlowOpenAndHalfClose() throws Exception {
            byte[] expectedReply = "HELLO-FROM-APPLE-SERVER".getBytes(StandardCharsets.US_ASCII);
            byte[] expectedRequest = "CLIENT-HELLO-PAYLOAD".getBytes(StandardCharsets.US_ASCII);
            ByteArrayOutputStream serverReceived = new ByteArrayOutputStream();

            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                int serverPort = server.getLocalPort();
                Thread serverThread = new Thread(() -> {
                    try (Socket client = server.accept()) {
                        InputStream in = client.getInputStream();
                        byte[] buf = new byte[256];
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            serverReceived.write(buf, 0, n);
                        }
                        OutputStream out = client.getOutputStream();
                        out.write(expectedReply);
                        out.flush();
                    } catch (IOException ignored) {
                    }
                }, "relay-test-server");
                serverThread.setDaemon(true);
                serverThread.start();

                List<String> logs = new ArrayList<>();
                WatchInternetRelaySession.UpstreamDialer localDialer = (host, port, timeoutMs) -> {
                    assertEquals("mesu.apple.com", host);
                    assertEquals(443, port);
                    Socket s = new Socket(InetAddress.getLoopbackAddress(), serverPort);
                    s.setTcpNoDelay(true);
                    return s;
                };

                try (WatchInternetRelaySession relay = new WatchInternetRelaySession(
                        LOCAL_D, REMOTE_D, LOCAL_C, REMOTE_C,
                        ShoesProxyCodec.PROXY_PORT, new SecureRandom(), localDialer, logs::add);
                     Ipv6TcpStream watchClient = Ipv6TcpStream.active(
                             REMOTE_D, LOCAL_D, 50123, ShoesProxyCodec.PROXY_PORT, 1000L)) {

                    ByteArrayOutputStream watchReceived = new ByteArrayOutputStream();
                    // 1. Watch SYN -> Relay SYN-ACK -> Watch ACK
                    assertTrue(relay.accept(deliveredD(watchClient.startActiveOpen())));
                    pumpRelayToWatch(relay, watchClient, watchReceived);
                    assertEquals(Ipv6TcpStream.State.ESTABLISHED, watchClient.state());

                    // 2. Watch sends fragmented Shoes header + trailing payload + FIN (half-close)
                    byte[] header = ShoesProxyCodec.encodeHeader("mesu.apple.com", 443, "com.apple.mobileassetd");
                    byte[] firstHalf = Arrays.copyOfRange(header, 0, 7);
                    byte[] secondHalf = new byte[(header.length - 7) + expectedRequest.length];
                    System.arraycopy(header, 7, secondHalf, 0, header.length - 7);
                    System.arraycopy(expectedRequest, 0, secondHalf, header.length - 7, expectedRequest.length);

                    sendWatchPackets(relay, watchClient.send(firstHalf));
                    pumpRelayToWatch(relay, watchClient, watchReceived);
                    sendWatchPackets(relay, watchClient.send(secondHalf));
                    sendWatchPackets(relay, List.of(watchClient.closeOutput()));

                    // 3. Poll until server replies, relay sends FLOW_OPEN + reply + FIN, and Watch finishes
                    long deadline = System.currentTimeMillis() + 5_000L;
                    while (System.currentTimeMillis() < deadline
                            && (watchClient.state() != Ipv6TcpStream.State.TIME_WAIT || relay.activeFlowCount() > 0)) {
                        pumpRelayToWatch(relay, watchClient, watchReceived);
                        Thread.sleep(10L);
                    }

                    serverThread.join(2_000L);
                    assertArrayEquals(expectedRequest, serverReceived.toByteArray());
                    byte[] received = watchReceived.toByteArray();
                    assertTrue("Expected FLOW_OPEN + reply", received.length == 8 + expectedReply.length);
                    assertArrayEquals(ShoesProxyCodec.flowOpenBytes(), Arrays.copyOfRange(received, 0, 8));
                    assertArrayEquals(expectedReply, Arrays.copyOfRange(received, 8, received.length));
                    assertEquals(0, relay.activeFlowCount());
                    assertTrue(logs.stream().anyMatch(l -> l.contains("INTERNET RELAY CONNECTED: service=com.apple.mobileassetd")));
                }
            }
        }

    @Test
        public void sendsTcpResetWhenUpstreamConnectFails() throws Exception {
            List<String> logs = new ArrayList<>();
            WatchInternetRelaySession.UpstreamDialer failingDialer = (host, port, timeoutMs) -> {
                throw new IOException("No route to host");
            };
            try (WatchInternetRelaySession relay = new WatchInternetRelaySession(
                    LOCAL_D, REMOTE_D, LOCAL_C, REMOTE_C,
                    ShoesProxyCodec.PROXY_PORT, new SecureRandom(), failingDialer, logs::add);
                 Ipv6TcpStream watchClient = Ipv6TcpStream.active(
                         REMOTE_C, LOCAL_C, 50456, ShoesProxyCodec.PROXY_PORT, 2000L)) {

                ByteArrayOutputStream watchReceived = new ByteArrayOutputStream();
                assertTrue(relay.accept(deliveredC(watchClient.startActiveOpen())));
                pumpRelayToWatch(relay, watchClient, watchReceived, OrdinaryIkeAuth.DataClass.CLASS_C);
                assertEquals(Ipv6TcpStream.State.ESTABLISHED, watchClient.state());

                byte[] header = ShoesProxyCodec.encodeHeader("gsa.apple.com", 443, "com.apple.akd");
                for (byte[] pkt : watchClient.send(header)) {
                    assertTrue(relay.accept(deliveredC(pkt)));
                }

                long deadline = System.currentTimeMillis() + 5_000L;
                while (System.currentTimeMillis() < deadline && watchClient.state() != Ipv6TcpStream.State.RESET) {
                    pumpRelayToWatch(relay, watchClient, watchReceived, OrdinaryIkeAuth.DataClass.CLASS_C);
                    Thread.sleep(10L);
                }
                assertEquals(Ipv6TcpStream.State.RESET, watchClient.state());
                assertEquals(0, relay.activeFlowCount());
                assertTrue(logs.stream().anyMatch(l -> l.contains("INTERNET RELAY FAILED: phase=connect")));
            }
        }

    @Test
        public void socksProxyHostSyntaxBlocksNonPublicLiteralsAndLocalNamesWithoutDns() {
            for (String allowed : new String[]{
                    "bag.itunes.apple.com",
                    "BAG.ITUNES.APPLE.COM.",
                    "is1-ssl.mzstatic.com",
                    "updates.cdn-apple.com",
                    "17.253.144.10",
                    "2606:4700:4700::1111",
                    "[2606:4700:4700::1111]"}) {
                assertTrue("Expected safe public proxy host: " + allowed,
                        ShoesProxyCodec.isSafePublicProxyHost(allowed));
            }
            for (String blocked : new String[]{
                    "", " ", "localhost", "sub.localhost", "watch.local",
                    "metadata.google.internal", "router.home.arpa", "nas.lan", "intranet",
                    "127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1", "169.254.169.254",
                    "100.64.0.1", "0.0.0.0", "224.0.0.1",
                    "0177.0.0.1", "2130706433", "0x7f000001", "127.1",
                    "::1", "[::1]", "::", "::ffff:127.0.0.1", "64:ff9b::127.0.0.1",
                    "fc00::1", "fd12:3456::1", "fe80::1", "fe80::1%en0", "2001:db8::1",
                    "hidden.onion", "private.alt", "1.0x", "a.b_c",
                    "bag.itunes.apple.com..", "bag.itunes.apple.com:443",
                    "bad..apple.com", "-bad.apple.com", "foo.123"}) {
                assertFalse("Expected blocked proxy host: " + blocked,
                        ShoesProxyCodec.isSafePublicProxyHost(blocked));
            }
        }

    @Test
        public void socksProxyConfigParsesRulesWildcardsIpv6AndRejectsInvalidSpecs() {
            WatchInternetRelaySession.SocksProxyConfig cfg =
                    WatchInternetRelaySession.SocksProxyConfig.parse(
                            "socks5://127.0.0.1:1080",
                            "bag.itunes.apple.com, *.mzstatic.com, .cdn-apple.com");
            assertTrue(cfg.isEnabled());
            assertEquals("127.0.0.1", cfg.proxyHost());
            assertEquals(1080, cfg.proxyPort());
            assertTrue(cfg.matchesHost("bag.itunes.apple.com"));
            assertTrue(cfg.matchesHost("BAG.ITUNES.APPLE.COM."));
            assertTrue(cfg.matchesHost("sub.bag.itunes.apple.com"));
            assertTrue(cfg.matchesHost("is1-ssl.mzstatic.com"));
            assertTrue(cfg.matchesHost("updates.cdn-apple.com"));
            assertFalse(cfg.matchesHost("mzstatic.com"));
            assertFalse(cfg.matchesHost("evilmzstatic.com"));
            assertFalse(cfg.matchesHost("gsa.apple.com"));

            WatchInternetRelaySession.SocksProxyConfig bareSuffix =
                    WatchInternetRelaySession.SocksProxyConfig.parse("127.0.0.1:1080", "mzstatic.com");
            assertTrue(bareSuffix.matchesHost("mzstatic.com"));
            assertTrue(bareSuffix.matchesHost("is1-ssl.mzstatic.com"));
            assertFalse(bareSuffix.matchesHost("evilmzstatic.com"));

            WatchInternetRelaySession.SocksProxyConfig ipv6Proxy =
                    WatchInternetRelaySession.SocksProxyConfig.parse("socks5h://[::1]:1080", "*");
            assertTrue(ipv6Proxy.isEnabled());
            assertEquals("::1", ipv6Proxy.proxyHost());
            assertEquals(1080, ipv6Proxy.proxyPort());
            assertTrue(ipv6Proxy.matchesHost("anything.example.com"));

            for (String badProxy : new String[]{
                    "", " ", ":1080", " :1080", "127.0.0.1", "127.0.0.1:0", "127.0.0.1:65536",
                    "127.0.0.1:-1", "127.0.0.1:abc", "127.0.0.1:01080", "http://127.0.0.1:8080",
                    "socks4://127.0.0.1:1080", "user:pass@127.0.0.1:1080",
                    "foo[bar]:1080", "127.0.0.1]:1080", "...:1080", "-bad:1080",
                    "::1:1080", "[not-ipv6]:1080", "[::1]"}) {
                assertFalse("Expected disabled proxy for: " + badProxy,
                        WatchInternetRelaySession.SocksProxyConfig.parse(badProxy, "bag.itunes.apple.com").isEnabled());
            }
            assertFalse(WatchInternetRelaySession.SocksProxyConfig.parse("127.0.0.1:1080", ".,*.,..").isEnabled());
        }

    @Test
        public void publicDialerRoutesMatchingHostsThroughSocks5WithRemoteDnsAndBlocksNonPublicTargets()
                throws Exception {
            List<String> socksRequests = new ArrayList<>();
            java.util.concurrent.atomic.AtomicInteger acceptedCount = new java.util.concurrent.atomic.AtomicInteger();
            try (ServerSocket mockSocks = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
                int proxyPort = mockSocks.getLocalPort();
                Thread serverThread = new Thread(() -> {
                    while (!mockSocks.isClosed()) {
                        try (Socket client = mockSocks.accept()) {
                            acceptedCount.incrementAndGet();
                            InputStream in = client.getInputStream();
                            OutputStream out = client.getOutputStream();
                            int ver = in.read();
                            int nMethods = in.read();
                            if (ver != 5 || nMethods <= 0) {
                                continue;
                            }
                            in.readNBytes(nMethods);
                            out.write(new byte[]{5, 0});
                            out.flush();

                            byte[] req = in.readNBytes(4);
                            if (req.length < 4 || req[0] != 5 || req[1] != 1) {
                                continue;
                            }
                            int atyp = req[3] & 0xff;
                            String target;
                            if (atyp == 3) {
                                int len = in.read();
                                target = new String(in.readNBytes(len), StandardCharsets.US_ASCII);
                            } else if (atyp == 1) {
                                target = InetAddress.getByAddress(in.readNBytes(4)).getHostAddress();
                            } else if (atyp == 4) {
                                target = InetAddress.getByAddress(in.readNBytes(16)).getHostAddress();
                            } else {
                                target = "atyp=" + atyp;
                            }
                            byte[] portBytes = in.readNBytes(2);
                            int dstPort = ((portBytes[0] & 0xff) << 8) | (portBytes[1] & 0xff);
                            synchronized (socksRequests) {
                                socksRequests.add("atyp=" + atyp + ":" + target + ":" + dstPort);
                            }
                            out.write(new byte[]{5, 0, 0, 1, 127, 0, 0, 1, 0, 80});
                            out.flush();
                            out.write(("PROXIED:" + target).getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        } catch (IOException ignored) {
                        }
                    }
                }, "mock-socks5-server");
                serverThread.setDaemon(true);
                serverThread.start();

                WatchInternetRelaySession.SocksProxyConfig wildcardConfig =
                        WatchInternetRelaySession.SocksProxyConfig.parse("127.0.0.1:" + proxyPort, "*");
                WatchInternetRelaySession.UpstreamDialer wildcardDialer =
                        WatchInternetRelaySession.publicDialer(wildcardConfig);

                // Even with proxyHosts=*, non-public targets MUST be blocked before touching SOCKS!
                for (String blocked : new String[]{
                        "127.0.0.1", "169.254.169.254", "0177.0.0.1", "::1", "localhost", "metadata.google.internal"}) {
                    IOException err = assertThrows("Expected SSRF block for " + blocked,
                            IOException.class, () -> wildcardDialer.connect(blocked, 443, 2_000));
                    assertTrue(err.getMessage().contains("Blocked non-public"));
                }
                assertEquals(0, acceptedCount.get());

                // Matching hosts (exact + trailing dot + *.mzstatic.com) use SOCKS5 ATYP=3 (remote DNS).
                WatchInternetRelaySession.SocksProxyConfig selectiveConfig =
                        WatchInternetRelaySession.SocksProxyConfig.parse(
                                "127.0.0.1:" + proxyPort,
                                "bag.itunes.apple.com,*.mzstatic.com");
                WatchInternetRelaySession.UpstreamDialer selectiveDialer =
                        WatchInternetRelaySession.publicDialer(selectiveConfig);

                try (Socket s1 = selectiveDialer.connect("bag.itunes.apple.com.", 443, 2_000)) {
                    assertEquals("PROXIED:bag.itunes.apple.com",
                            new String(s1.getInputStream().readAllBytes(), StandardCharsets.US_ASCII));
                }
                try (Socket s2 = selectiveDialer.connect("is1-ssl.mzstatic.com", 443, 2_000)) {
                    assertEquals("PROXIED:is1-ssl.mzstatic.com",
                            new String(s2.getInputStream().readAllBytes(), StandardCharsets.US_ASCII));
                }
                // Public IPv4 literal under wildcard uses ATYP=1 (no pointless remote DNS lookup).
                try (Socket s3 = wildcardDialer.connect("17.253.144.10", 443, 2_000)) {
                    assertEquals("PROXIED:17.253.144.10",
                            new String(s3.getInputStream().readAllBytes(), StandardCharsets.US_ASCII));
                }
                // Public IPv6 literal under wildcard uses ATYP=4.
                try (Socket s4 = wildcardDialer.connect("[2606:4700:4700::1111]", 443, 2_000)) {
                    assertEquals("PROXIED:2606:4700:4700:0:0:0:0:1111",
                            new String(s4.getInputStream().readAllBytes(), StandardCharsets.US_ASCII));
                }
                // Non-matching host bypasses SOCKS and hits direct public check.
                IOException directBlocked = assertThrows(IOException.class,
                        () -> selectiveDialer.connect("127.0.0.1", 443, 2_000));
                assertTrue(directBlocked.getMessage().contains("Blocked non-public"));

                assertEquals(4, acceptedCount.get());
                synchronized (socksRequests) {
                    assertEquals(List.of(
                            "atyp=3:bag.itunes.apple.com:443",
                            "atyp=3:is1-ssl.mzstatic.com:443",
                            "atyp=1:17.253.144.10:443",
                            "atyp=4:2606:4700:4700:0:0:0:0:1111:443"), socksRequests);
                }
            }
        }

    private static NormalLinkPipeSession.DeliveredIp deliveredD(byte[] packet) {
            return new NormalLinkPipeSession.DeliveredIp(
                    OrdinaryIkeAuth.DataClass.CLASS_D, true, packet);
        }

    private static NormalLinkPipeSession.DeliveredIp deliveredC(byte[] packet) {
            return new NormalLinkPipeSession.DeliveredIp(
                    OrdinaryIkeAuth.DataClass.CLASS_C, true, packet);
        }

    private static void sendWatchPackets(WatchInternetRelaySession relay, List<byte[]> packets) {
            for (byte[] pkt : packets) {
                assertTrue(relay.accept(deliveredD(pkt)));
            }
        }

    private static void pumpRelayToWatch(
                WatchInternetRelaySession relay,
                Ipv6TcpStream watchClient,
                ByteArrayOutputStream watchReceived) {
            pumpRelayToWatch(relay, watchClient, watchReceived, OrdinaryIkeAuth.DataClass.CLASS_D);
        }

    private static void pumpRelayToWatch(
                WatchInternetRelaySession relay,
                Ipv6TcpStream watchClient,
                ByteArrayOutputStream watchReceived,
                OrdinaryIkeAuth.DataClass expectedClass) {
            List<byte[]> fromRelay = new ArrayList<>();
            relay.pollPackets((dc, clearIpv6) -> {
                assertEquals(expectedClass, dc);
                fromRelay.add(clearIpv6.clone());
                return true;
            });
            for (byte[] pkt : fromRelay) {
                if (watchClient.state() == Ipv6TcpStream.State.CLOSED
                        || watchClient.state() == Ipv6TcpStream.State.RESET
                        || watchClient.state() == Ipv6TcpStream.State.TIME_WAIT) {
                    continue;
                }
                try (Ipv6TcpStream.InboundResult res = watchClient.accept(pkt)) {
                    for (byte[] chunk : res.deliveredBytes()) {
                        watchReceived.writeBytes(chunk);
                    }
                    for (byte[] reply : res.outboundPackets()) {
                        NormalLinkPipeSession.DeliveredIp delivered =
                                expectedClass == OrdinaryIkeAuth.DataClass.CLASS_D
                                        ? deliveredD(reply) : deliveredC(reply);
                        assertTrue(relay.accept(delivered));
                    }
                }
            }
        }

    // --- SoftwareUpdateSessionTest ---

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final UUID PAIR = UUID.fromString("11111111-1111-4111-8111-111111111111");

    private static final UUID EPOCH = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private static final long NOW = 100_000;

    static byte[] archive(String className, Map<String, Object> fields, Object... values) {
            List<Object> objects = new ArrayList<>(List.of("$null"));
            Map<String, Object> root = new LinkedHashMap<>(fields);
            root.put("$class", new AppleBinaryPropertyList.Uid(2));
            objects.add(root);
            objects.add(Map.of("$classname", className, "$classes", List.of(className, "NSObject")));
            objects.addAll(List.of(values));
            return AppleBinaryPropertyList.encode(Map.of("$archiver", "NSKeyedArchiver", "$version", 100000L,
                    "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
        }

    static byte[] descriptor(String build, boolean terms) {
            return archive("SUBDescriptor", Map.of("productVersion", new AppleBinaryPropertyList.Uid(3),
                    "productBuildVersion", new AppleBinaryPropertyList.Uid(4),
                    "downloadSize", 1000000L, "TotalRequiredFreeSpace", 2000000L,
                    "userDidAcceptTermsAndConditions", terms), "27.0.1", build);
        }

    static byte[] nil() { return archive("NSNull", Map.of()); }

    private SoftwareUpdateSession session(Path dir, String build) throws Exception {
            return new SoftwareUpdateSession(PAIR, EPOCH, "26.2", build, dir);
        }

    private static void state(SoftwareUpdateSession session, int nativeState, byte[] descriptor, long now) throws Exception {
            String id = UUID.randomUUID().toString();
            session.queued(id, session.prepare("UPDATE_QUERY", now));
            assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", (long) nativeState,
                    "Descriptor", descriptor)), id, now));
        }

    private static Map<?, ?> snapshot(SoftwareUpdateSession session) {
            return (Map<?, ?>) BoundedJson.decode(session.json().getBytes(java.nio.charset.StandardCharsets.UTF_8), 8192);
        }

    @Test public void nativeDescriptorBytesArePreservedWithoutInventingPasscode() {
            byte[] source = descriptor("24R365", true);
            Map<?, ?> request = SoftwareUpdateCodec.message(SoftwareUpdateCodec.request(SoftwareUpdateCodec.INSTALL, source));
            assertArrayEquals(source, (byte[]) request.get("Descriptor"));
            assertEquals("InstallUpdate", request.get("MessageType"));
            assertFalse(request.containsKey("Passcode"));
        }

    @Test public void archiveRejectsOtherClassesAndBadReferences() {
            assertThrows(IllegalArgumentException.class, () -> SoftwareUpdateCodec.descriptor(archive("NSObject", Map.of())));
            assertThrows(IllegalArgumentException.class, () -> SoftwareUpdateCodec.descriptor(archive("SUBDescriptor",
                    Map.of("productVersion", new AppleBinaryPropertyList.Uid(9000)))));
            assertThrows(IllegalArgumentException.class, () -> SoftwareUpdateCodec.errorCode("not an archive"));
            assertNull(SoftwareUpdateCodec.progress(nil()));
        }

    @Test public void queryRequiresCorrelatedNewestResponse() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                byte[] reply = AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L, "Descriptor", nil()));
                assertFalse(session.receive(reply, null, NOW));
                String old = UUID.randomUUID().toString(), current = UUID.randomUUID().toString();
                session.queued(old, session.prepare("UPDATE_QUERY", NOW));
                session.queued(current, session.prepare("UPDATE_QUERY", NOW));
                assertFalse(session.receive(reply, old, NOW));
                assertTrue(session.receive(reply, current, NOW));
                assertFalse(session.receive(reply, current, NOW));
            }
        }

    @Test public void unsolicitedScanSupersedesOlderQuery() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                String old = UUID.randomUUID().toString();
                session.queued(old, session.prepare("UPDATE_QUERY", NOW));
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("MessageType", "ScanResult",
                        "Descriptor", descriptor("24R365", true), "Error", nil())), null, NOW));
                assertFalse(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L,
                        "Descriptor", nil())), old, NOW + 1));
                assertEquals("AVAILABLE", snapshot(session).get("phase"));
            }
        }

    @Test public void downloadRequiresFreshMatchingDescriptorAndNativeTerms() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R365", NOW));
                state(session, 3, descriptor("24R365", false), NOW);
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R365", NOW));
                state(session, 3, descriptor("24R365", true), NOW);
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R366", NOW));
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_DOWNLOAD:24R365", NOW + 60001));
                assertEquals("StartDownload", SoftwareUpdateCodec.message(session.prepare("UPDATE_DOWNLOAD:24R365", NOW)).get("MessageType"));
                assertEquals("AVAILABLE", snapshot(session).get("phase")); // Queue preparation isn't native progress.
            }
        }

    @Test public void installRequiresPreparedAndCannotBeRepeatedAfterAmbiguousSubmission() throws Exception {
            Path dir = temporary.newFolder().toPath();
            try (var session = session(dir, "23S303")) {
                state(session, 3, descriptor("24R365", true), NOW);
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW));
                state(session, 6, descriptor("24R365", true), NOW);
                session.prepare("UPDATE_INSTALL:24R365", NOW);
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW));
                assertEquals(Boolean.TRUE, snapshot(session).get("installAttempted"));
            }
            try (var resumed = session(dir, "23S303")) {
                state(resumed, 6, descriptor("24R365", true), NOW);
                assertThrows(IllegalStateException.class, () -> resumed.prepare("UPDATE_INSTALL:24R365", NOW));
                assertFalse(Files.readString(dir.resolve("watch-update-checkpoint.json")).contains("Descriptor"));
            }
        }

    @Test public void installedStateTenDoesNotMeanBootedSuccess() throws Exception {
            Path dir = temporary.newFolder().toPath();
            try (var session = session(dir, "23S303")) {
                state(session, 6, descriptor("24R365", true), NOW);
                session.prepare("UPDATE_INSTALL:24R365", NOW);
                state(session, 10, descriptor("24R365", true), NOW);
                assertEquals("VERIFYING_RESTART", snapshot(session).get("phase"));
            }
            try (var resumed = session(dir, "23S303")) {
                state(resumed, 1, nil(), NOW);
                assertNotEquals("COMPLETE", snapshot(resumed).get("phase"));
            }
            try (var resumed = session(dir, "24R365")) {
                state(resumed, 1, nil(), NOW);
                assertEquals("COMPLETE", snapshot(resumed).get("phase"));
                assertFalse(Files.exists(dir.resolve("watch-update-checkpoint.json")));
            }
        }

    @Test public void anotherNativeTargetCannotReplacePendingInstallTarget() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                state(session, 6, descriptor("24R365", true), NOW);
                session.prepare("UPDATE_INSTALL:24R365", NOW);
                state(session, 1, descriptor("23S303", true), NOW);
                assertEquals("24R365", snapshot(session).get("targetBuild"));
                assertNotEquals("COMPLETE", snapshot(session).get("phase"));
            }
        }

    @Test public void emptyScanClearsOldDescriptorAndUnknownStatesDoNotCommit() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                state(session, 3, descriptor("24R365", true), NOW);
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("MessageType", "ScanResult",
                        "Descriptor", nil(), "Error", nil())), null, NOW));
                assertNull(snapshot(session).get("targetBuild"));
                assertEquals(Boolean.TRUE, snapshot(session).get("scanCompleted"));
                String before = session.json();
                String id = UUID.randomUUID().toString();
                session.queued(id, session.prepare("UPDATE_QUERY", NOW));
                assertThrows(IllegalArgumentException.class, () -> session.receive(
                        AppleBinaryPropertyList.encode(Map.of("ManagerState", 99L)), id, NOW));
                assertEquals(before, session.json());
            }
        }

    @Test public void corruptCheckpointFailsClosedAndNoAgreementIsAcceptedBlindly() throws Exception {
            Path dir = temporary.newFolder().toPath();
            Files.writeString(dir.resolve("watch-update-checkpoint.json"), "{invalid");
            assertThrows(java.io.IOException.class, () -> session(dir, "23S303"));
            assertFalse(SoftwareUpdateSession.allows("UPDATE_TERMS:24R365\nSTOP"));
            assertFalse(SoftwareUpdateSession.allows("UPDATE_INSTALL:24R365\nSTOP"));
            // Without agreement text to show, acceptance is never sent.
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                state(session, 3, descriptor("24R365", false), NOW);
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_TERMS:24R365", NOW + 1));
            }
        }

    @Test public void malformedDescriptorCannotRefreshAStalePreparedArchive() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                state(session, 6, descriptor("24R365", true), NOW);
                String id = UUID.randomUUID().toString();
                session.queued(id, session.prepare("UPDATE_QUERY", NOW));
                assertThrows(IllegalArgumentException.class, () -> session.receive(AppleBinaryPropertyList.encode(
                        Map.of("ManagerState", 6L, "Descriptor", "invalid")), id, NOW + 1));
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW + 60001));
                state(session, 6, nil(), NOW + 60002);
                assertNull(snapshot(session).get("targetBuild"));
                assertThrows(IllegalStateException.class, () -> session.prepare("UPDATE_INSTALL:24R365", NOW + 60002));
            }
        }

    @Test public void extractsSubDocumentationLicenseTermsAndClassifiesNativeErrors() throws Exception {
            byte[] htmlBytes = ("\uFEFF<!doctype html><html><head><title>Ignored</title><style>body{}</style></head>"
                    + "<body><script>bad()</script><h1>Apple Watch Terms</h1>"
                    + "<p>Read <a href=\"https://www.apple.com/legal\">Legal &amp; Terms</a> carefully. Validità.</p></body></html>")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            List<Object> objects = new ArrayList<>();
            objects.add("$null");
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("$class", new AppleBinaryPropertyList.Uid(2));
            root.put("productVersion", new AppleBinaryPropertyList.Uid(3));
            root.put("productBuildVersion", new AppleBinaryPropertyList.Uid(4));
            root.put("downloadSize", 1000000L);
            root.put("TotalRequiredFreeSpace", 2000000L);
            root.put("userDidAcceptTermsAndConditions", false);
            root.put("documentation", new AppleBinaryPropertyList.Uid(5));
            objects.add(root);
            objects.add(Map.of("$classname", "SUBDescriptor", "$classes", List.of("SUBDescriptor", "NSObject")));
            objects.add("27.0.1");
            objects.add("24R365");
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("$class", new AppleBinaryPropertyList.Uid(6));
            doc.put("licenseAgreement", new AppleBinaryPropertyList.Uid(7));
            objects.add(doc);
            objects.add(Map.of("$classname", "SUBDocumentation", "$classes", List.of("SUBDocumentation", "NSObject")));
            objects.add(htmlBytes);
            byte[] descriptorWithTerms = AppleBinaryPropertyList.encode(Map.of(
                    "$archiver", "NSKeyedArchiver", "$version", 100000L,
                    "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));

            Path dir = temporary.newFolder().toPath();
            try (var session = session(dir, "23S303")) {
                state(session, 3, descriptorWithTerms, NOW);
                Map<?, ?> snap = snapshot(session);
                assertEquals(Boolean.TRUE, snap.get("termsAvailable"));
                String terms = session.currentTermsText();
                assertNotNull(terms);
                assertTrue(terms.contains("Apple Watch Terms"));
                assertTrue(terms.contains("Legal & Terms (https://www.apple.com/legal)"));
                assertFalse(terms.contains("bad()"));
                assertFalse(terms.contains("Ignored"));
                assertTrue(terms.contains("Validità."));
                assertEquals(terms, Files.readString(dir.resolve("watch-update-terms-24R365.txt")));
                assertFalse(Files.exists(dir.resolve("watch-update-terms-24R365.tmp")));

                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("MessageType", "DisplayTerms")), null, NOW + 1));
                assertEquals(1.0, ((Number) snapshot(session).get("termsRequests")).doubleValue(), 0.0);

                byte[] subErr34 = archive("NSError", Map.of(
                        "NSCode", 34L, "NSDomain", new AppleBinaryPropertyList.Uid(3)), "SUBError");
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                        "MessageType", "ShowDownloadandPrepareError", "Error", subErr34)), null, NOW + 2));
                Map<?, ?> errSnap = snapshot(session);
                assertEquals("FAILED", errSnap.get("phase"));
                assertEquals("SUBError", errSnap.get("errorDomain"));
                assertEquals("Update requires companion update", errSnap.get("errorDiagnostic"));

                byte[] maErr65 = archive("NSError", Map.of(
                        "NSCode", 65L, "NSDomain", new AppleBinaryPropertyList.Uid(3)),
                        "com.apple.MobileAssetError.Download");
                var maInfo = SoftwareUpdateCodec.errorInfo(maErr65);
                assertEquals("com.apple.MobileAssetError.Download", maInfo.domain());
                assertEquals(65L, maInfo.code());
                assertEquals("MADownloadNotConnectedToInternet", maInfo.diagnostic());
            }
        }

    @Test public void stateReplyWithoutDescriptorKeyClearsDescriptorAndReportsIdle() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                state(session, 3, descriptor("24R365", true), NOW);
                String id = UUID.randomUUID().toString();
                session.queued(id, session.prepare("UPDATE_QUERY", NOW + 1));
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L)), id, NOW + 1));
                assertEquals("IDLE", snapshot(session).get("phase"));
                assertNull(snapshot(session).get("targetBuild"));
            }
        }

    @Test public void describeLogsDeepUnderlyingErrorsScalarsAndRedactsIdentifiers() {
            List<Object> objects = new ArrayList<>();
            objects.add("$null");
            // 1: root NSError (SUBError 12)
            Map<String, Object> rootErr = new LinkedHashMap<>();
            rootErr.put("$class", new AppleBinaryPropertyList.Uid(2));
            rootErr.put("NSDomain", new AppleBinaryPropertyList.Uid(3));
            rootErr.put("NSCode", 12L);
            rootErr.put("NSUserInfo", new AppleBinaryPropertyList.Uid(4));
            objects.add(rootErr);
            // 2: NSError class
            objects.add(Map.of("$classname", "NSError", "$classes", List.of("NSError", "NSObject")));
            // 3: SUBError
            objects.add("SUBError");
            // 4: root NSUserInfo
            Map<String, Object> rootInfo = new LinkedHashMap<>();
            rootInfo.put("$class", new AppleBinaryPropertyList.Uid(5));
            rootInfo.put("NS.keys", List.of(
                    new AppleBinaryPropertyList.Uid(6),
                    new AppleBinaryPropertyList.Uid(7)));
            rootInfo.put("NS.objects", List.of(
                    new AppleBinaryPropertyList.Uid(8),
                    new AppleBinaryPropertyList.Uid(9)));
            objects.add(rootInfo);
            // 5: NSDictionary class
            objects.add(Map.of("$classname", "NSDictionary", "$classes", List.of("NSDictionary", "NSObject")));
            // 6,7: keys
            objects.add("NSUnderlyingError");
            objects.add("DeviceIdentifier");
            // 8: nested NSError (MobileSoftwareUpdateErrorDomain 2)
            Map<String, Object> innerErr = new LinkedHashMap<>();
            innerErr.put("$class", new AppleBinaryPropertyList.Uid(2));
            innerErr.put("NSDomain", new AppleBinaryPropertyList.Uid(10));
            innerErr.put("NSCode", 2L);
            innerErr.put("NSUserInfo", new AppleBinaryPropertyList.Uid(11));
            objects.add(innerErr);
            // 9: sensitive string that must NOT be logged
            objects.add("SECRET-ECID-12345");
            // 10: MobileSoftwareUpdateErrorDomain
            objects.add("MobileSoftwareUpdateErrorDomain");
            // 11: inner NSUserInfo
            Map<String, Object> innerInfo = new LinkedHashMap<>();
            innerInfo.put("$class", new AppleBinaryPropertyList.Uid(5));
            innerInfo.put("NS.keys", List.of(
                    new AppleBinaryPropertyList.Uid(12),
                    new AppleBinaryPropertyList.Uid(13),
                    new AppleBinaryPropertyList.Uid(14)));
            innerInfo.put("NS.objects", List.of(
                    Boolean.TRUE,
                    new AppleBinaryPropertyList.Uid(15),
                    new AppleBinaryPropertyList.Uid(16)));
            objects.add(innerInfo);
            // 12,13,14: keys
            objects.add("target_update");
            objects.add("NSLocalizedDescription");
            objects.add("NSMultipleUnderlyingErrorsKey");
            // 15: description string
            objects.add("could not obtain device identity information");
            // 16: NSArray of deep leaf error
            Map<String, Object> arr = new LinkedHashMap<>();
            arr.put("$class", new AppleBinaryPropertyList.Uid(17));
            arr.put("NS.objects", List.of(new AppleBinaryPropertyList.Uid(18)));
            objects.add(arr);
            // 17: NSArray class
            objects.add(Map.of("$classname", "NSArray", "$classes", List.of("NSArray", "NSObject")));
            // 18: deep NSError (depth 2)
            Map<String, Object> deepErr = new LinkedHashMap<>();
            deepErr.put("$class", new AppleBinaryPropertyList.Uid(2));
            deepErr.put("NSDomain", new AppleBinaryPropertyList.Uid(19));
            deepErr.put("NSCode", 77L);
            objects.add(deepErr);
            // 19: deep domain
            objects.add("AMAuthInstallErrorDomain");

            byte[] errBytes = AppleBinaryPropertyList.encode(Map.of(
                    "$archiver", "NSKeyedArchiver", "$version", 100000L,
                    "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
            byte[] msg = AppleBinaryPropertyList.encode(Map.of("MessageType", "ShowInstallError", "Error", errBytes));

            String described = SoftwareUpdateCodec.describe(msg);
            assertTrue(described.contains("error SUBError 12"));
            assertTrue(described.contains("error MobileSoftwareUpdateErrorDomain 2"));
            assertTrue(described.contains("target_update=true"));
            assertTrue(described.contains("NSLocalizedDescription=\"could not obtain device identity information\""));
            assertTrue(described.contains("NSMultipleUnderlyingErrorsKey[1]"));
            assertTrue(described.contains("error AMAuthInstallErrorDomain 77"));
            assertFalse(described.contains("SECRET-ECID-12345"));
        }

    @Test public void addClientPayloadAndCorrelatedScanRepliesUpdateState() throws Exception {
            try (var session = session(temporary.newFolder().toPath(), "16U569")) {
                byte[] addClient = session.prepareAddClient();
                assertEquals("AddClient", SoftwareUpdateCodec.message(addClient).get("MessageType"));

                // Correlated synchronous ManagerState=2 reply to ScanForUpdates -> CHECKING
                String scanId1 = UUID.randomUUID().toString();
                byte[] scanReq1 = session.prepare("UPDATE_SCAN", NOW);
                assertEquals("ScanForUpdates", SoftwareUpdateCodec.message(scanReq1).get("MessageType"));
                session.queued(scanId1, scanReq1);
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("ManagerState", 2L)), scanId1, NOW + 10));
                assertEquals("CHECKING", snapshot(session).get("phase"));

                // Correlated synchronous Descriptor=nil, Error=nil reply (without MessageType) completes scan
                String scanId2 = UUID.randomUUID().toString();
                session.queued(scanId2, session.prepare("UPDATE_SCAN", NOW + 20));
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                        "Descriptor", nil(), "Error", nil())), scanId2, NOW + 30));
                assertEquals(Boolean.TRUE, snapshot(session).get("scanCompleted"));
                assertEquals("IDLE", snapshot(session).get("phase"));

                // Correlated synchronous Descriptor reply without MessageType surfaces AVAILABLE
                String scanId3 = UUID.randomUUID().toString();
                session.queued(scanId3, session.prepare("UPDATE_SCAN", NOW + 40));
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                        "Descriptor", descriptor("16U599", true), "Error", nil())), scanId3, NOW + 50));
                assertEquals(Boolean.TRUE, snapshot(session).get("scanCompleted"));
                assertEquals("AVAILABLE", snapshot(session).get("phase"));
                assertEquals("16U599", snapshot(session).get("targetBuild"));
            }
        }

    @Test public void saveTermsInvokesPluggableFilePreparerAndTermsCommandPreparesAcceptance() throws Exception {
            byte[] htmlBytes = "<p>Apple Watch Software License Agreement</p>".getBytes(StandardCharsets.UTF_8);
            List<Object> objects = new ArrayList<>();
            objects.add("$null");
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("$class", new AppleBinaryPropertyList.Uid(2));
            root.put("productVersion", new AppleBinaryPropertyList.Uid(3));
            root.put("productBuildVersion", new AppleBinaryPropertyList.Uid(4));
            root.put("downloadSize", 1000000L);
            root.put("TotalRequiredFreeSpace", 2000000L);
            root.put("userDidAcceptTermsAndConditions", false);
            root.put("documentation", new AppleBinaryPropertyList.Uid(5));
            objects.add(root);
            objects.add(Map.of("$classname", "SUBDescriptor", "$classes", List.of("SUBDescriptor", "NSObject")));
            objects.add("27.0.1");
            objects.add("24R365");
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("$class", new AppleBinaryPropertyList.Uid(6));
            doc.put("licenseAgreement", new AppleBinaryPropertyList.Uid(7));
            objects.add(doc);
            objects.add(Map.of("$classname", "SUBDocumentation", "$classes", List.of("SUBDocumentation", "NSObject")));
            objects.add(htmlBytes);
            byte[] descWithTerms = AppleBinaryPropertyList.encode(Map.of(
                    "$archiver", "NSKeyedArchiver", "$version", 100000L,
                    "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));

            List<Path> preparedPaths = new ArrayList<>();
            SoftwareUpdateSession.installTermsFilePreparer(preparedPaths::add);
            Path dir = temporary.newFolder().toPath();
            try (var session = session(dir, "23S303")) {
                state(session, 3, descWithTerms, NOW);
                assertEquals(1, preparedPaths.size());
                assertEquals(dir.resolve("watch-update-terms-24R365.txt"), preparedPaths.get(0));
                assertTrue(Files.isRegularFile(preparedPaths.get(0)));
                assertTrue(SoftwareUpdateSession.allows("UPDATE_TERMS:24R365"));
                assertTrue(SoftwareUpdateSession.validBuild("24R365"));
                assertFalse(SoftwareUpdateSession.validBuild("../24R365"));
                Map<?, ?> req = SoftwareUpdateCodec.message(session.prepare("UPDATE_TERMS:24R365", NOW + 1));
                assertEquals(SoftwareUpdateCodec.TERMS, req.get("MessageType"));
                assertArrayEquals(descWithTerms, (byte[]) req.get("Descriptor"));
            } finally {
                SoftwareUpdateSession.installTermsFilePreparer(ignored -> { });
            }

            // A failing preparer must never abort receiving an update observation.
            SoftwareUpdateSession.installTermsFilePreparer(path -> {
                throw new IllegalStateException("simulated chown failure");
            });
            try (var session = session(temporary.newFolder().toPath(), "23S303")) {
                state(session, 3, descWithTerms, NOW);
                assertEquals("AVAILABLE", snapshot(session).get("phase"));
                assertEquals(Boolean.TRUE, snapshot(session).get("termsAvailable"));
            } finally {
                SoftwareUpdateSession.installTermsFilePreparer(ignored -> { });
            }
        }

    @Test public void watchOs53DescriptorDocumentationIdSupportsCompanionFetchedTermsAndWireReplies()
            throws Exception {
            // Simulate Watch3,4 / watchOS 5.3 sending a 1,325B-style SUBDescriptor with documentationID
            // and unloaded SUBDocumentation (licenseAgreement == null).
            List<Object> objects = new ArrayList<>();
            objects.add("$null");
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("$class", new AppleBinaryPropertyList.Uid(2));
            root.put("productVersion", new AppleBinaryPropertyList.Uid(3));
            root.put("productBuildVersion", new AppleBinaryPropertyList.Uid(4));
            root.put("documentationID", new AppleBinaryPropertyList.Uid(5));
            root.put("downloadSize", 540_000_000L);
            root.put("TotalRequiredFreeSpace", 1_200_000_000L);
            root.put("userDidAcceptTermsAndConditions", false);
            root.put("displayTermsRequested", false);
            objects.add(root);
            objects.add(Map.of("$classname", "SUBDescriptor", "$classes", List.of("SUBDescriptor", "NSObject")));
            objects.add("5.3.10");
            objects.add("16U711");
            objects.add("watchOS5310GM");
            byte[] rawWatchDesc = AppleBinaryPropertyList.encode(Map.of(
                    "$archiver", "NSKeyedArchiver", "$version", 100000L,
                    "$objects", objects, "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));

            String described = SoftwareUpdateCodec.describe(
                    AppleBinaryPropertyList.encode(Map.of("ManagerState", 3L, "Descriptor", rawWatchDesc)));
            assertTrue(described.contains("ver=5.3.10"));
            assertTrue(described.contains("build=16U711"));
            assertTrue(described.contains("docId=watchOS5310GM"));
            assertTrue(described.contains("termsAccepted=false"));
            assertTrue(described.contains("inlineTerms=false"));

            Path dir = temporary.newFolder().toPath();
            try (var session = session(dir, "16U569")) {
                state(session, 3, rawWatchDesc, NOW);
                assertEquals("AVAILABLE", snapshot(session).get("phase"));
                assertEquals(Boolean.FALSE, snapshot(session).get("termsAccepted"));
                assertEquals(Boolean.FALSE, snapshot(session).get("termsAvailable"));

                SoftwareUpdateSession.TermsFetchRequest req = session.pendingTermsFetch();
                assertNotNull(req);
                assertEquals("16U711", req.build());
                assertEquals("watchOS5310GM", req.documentationId());

                // Attach companion-fetched SLA text -> unlocks Read Terms & persists watch-update-terms-16U711.txt.
                assertTrue(session.attachFetchedTerms("16U711", "watchOS5310GM",
                        "APPLE INC. WATCHOS 5.3.10 SOFTWARE LICENSE AGREEMENT"));
                assertNull(session.pendingTermsFetch());
                assertEquals(Boolean.TRUE, snapshot(session).get("termsAvailable"));
                assertEquals("APPLE INC. WATCHOS 5.3.10 SOFTWARE LICENSE AGREEMENT",
                        Files.readString(dir.resolve("watch-update-terms-16U711.txt"), StandardCharsets.UTF_8));

                // Subsequent QueryManagerState refresh returning same descriptor without inline terms MUST preserve fetched terms.
                state(session, 3, rawWatchDesc, NOW + 500);
                assertEquals(Boolean.TRUE, snapshot(session).get("termsAvailable"));
                assertEquals(Boolean.FALSE, snapshot(session).get("termsAccepted"));

                // Preparing UPDATE_TERMS MUST transmit the exact unmodified Watch archive (userDidAcceptTermsAndConditions=NO).
                byte[] termsPayload = session.prepare("UPDATE_TERMS:16U711", NOW + 1000);
                Map<?, ?> termsMsg = SoftwareUpdateCodec.message(termsPayload);
                assertEquals(SoftwareUpdateCodec.TERMS, termsMsg.get("MessageType"));
                assertArrayEquals(rawWatchDesc, (byte[]) termsMsg.get("Descriptor"));

                // Watch replies {"Error": NSNull} (no MessageType, no ManagerState) -> marks termsAccepted=true.
                String termsUuid = UUID.randomUUID().toString();
                session.queued(termsUuid, termsPayload);
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("Error", nil())), termsUuid, NOW + 1200));
                assertEquals(Boolean.TRUE, snapshot(session).get("termsAccepted"));
                assertEquals("AVAILABLE", snapshot(session).get("phase"));

                // Download is now unlocked and still carries the original Watch descriptor.
                byte[] dlPayload = session.prepare("UPDATE_DOWNLOAD:16U711", NOW + 1300);
                assertEquals(SoftwareUpdateCodec.DOWNLOAD, SoftwareUpdateCodec.message(dlPayload).get("MessageType"));

                // Unsolicited UserDidAcceptTermsAndConditionsChanged with archived NSNumber bool updates state without Descriptor.
                byte[] archivedNo = AppleBinaryPropertyList.encode(Map.of(
                        "$archiver", "NSKeyedArchiver", "$version", 100000L,
                        "$objects", List.of("$null", Boolean.FALSE),
                        "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
                byte[] archivedYes = AppleBinaryPropertyList.encode(Map.of(
                        "$archiver", "NSKeyedArchiver", "$version", 100000L,
                        "$objects", List.of("$null", Boolean.TRUE),
                        "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                        "MessageType", "UserDidAcceptTermsAndConditionsChanged",
                        "UserDidAcceptTermsAndConditionsKey", archivedNo)), null, NOW + 1400));
                assertEquals(Boolean.FALSE, snapshot(session).get("termsAccepted"));
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of(
                        "MessageType", "UserDidAcceptTermsAndConditionsChanged",
                        "UserDidAcceptTermsAndConditionsKey", archivedYes)), null, NOW + 1500));
                assertEquals(Boolean.TRUE, snapshot(session).get("termsAccepted"));

                // Cross-build safety: late terms reply for build 16U711 must NOT accept a newer build 16U799,
                // and a closed session must refuse further publishes/prepares.
                byte[] newerDesc = descriptor("16U799", false);
                String oldTermsUuid = UUID.randomUUID().toString();
                state(session, 3, rawWatchDesc, NOW + 1600);
                session.queued(oldTermsUuid, session.prepare("UPDATE_TERMS:16U711", NOW + 1610));
                state(session, 3, newerDesc, NOW + 1620);
                assertFalse(session.receive(AppleBinaryPropertyList.encode(Map.of("Error", nil())), oldTermsUuid, NOW + 1630));
                assertEquals(Boolean.FALSE, snapshot(session).get("termsAccepted"));

                // Stale QueryManagerState cannot roll back freshly accepted terms.
                String staleQueryId = UUID.randomUUID().toString();
                session.queued(staleQueryId, session.prepare("UPDATE_QUERY", NOW + 1640));
                state(session, 3, rawWatchDesc, NOW + 1650);
                assertTrue(session.attachFetchedTerms("16U711", "watchOS5310GM",
                        "APPLE INC. WATCHOS 5.3.10 SOFTWARE LICENSE AGREEMENT"));
                String freshTermsUuid = UUID.randomUUID().toString();
                session.queued(freshTermsUuid, session.prepare("UPDATE_TERMS:16U711", NOW + 1660));
                assertTrue(session.receive(AppleBinaryPropertyList.encode(Map.of("Error", nil())), freshTermsUuid, NOW + 1670));
                assertEquals(Boolean.TRUE, snapshot(session).get("termsAccepted"));
                assertFalse(session.receive(AppleBinaryPropertyList.encode(Map.of(
                        "ManagerState", 3L, "Descriptor", rawWatchDesc)), staleQueryId, NOW + 1680));
                assertEquals(Boolean.TRUE, snapshot(session).get("termsAccepted"));

                session.close();
                assertTrue(session.isClosed());
                assertNull(session.jsonIfOpen());
                assertFalse(session.attachFetchedTerms("16U711", "watchOS5310GM", "Late terms"));
            }
        }

    @Test public void documentationFetcherParsesCatalogVerifiesDigestBlocksXxeAndSelectsLocale()
            throws Exception {
            ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(zipOut)) {
                zos.putNextEntry(new java.util.zip.ZipEntry("__MACOSX/AssetData/zh_HK.lproj/License.html"));
                zos.write("ignored macosx metadata".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("AssetData/en.lproj/License.html"));
                zos.write("<html><body><p>English Apple Watch SLA</p></body></html>".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("AssetData/ru.lproj/License.html"));
                zos.write("<html><body><p>Лицензионное соглашение Apple Watch</p></body></html>".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("AssetData/zh_TW.lproj/License.html"));
                zos.write("<html><body><p>TW SLA</p></body></html>".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("AssetData/zh_HK.lproj/License.html"));
                zos.write("<html><body><p>HK SLA</p></body></html>".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            byte[] validZip = zipOut.toByteArray();
            String sha1B64 = java.util.Base64.getEncoder().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-1").digest(validZip));
            String catalogXml = "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                    + "<plist version=\"1.0\"><dict><key>Assets</key><array><dict>"
                    + "<key>Device</key><string><![CDATA[Watch]]></string>"
                    + "<key>SUDocumentationID</key><string>watchOS5310GM</string>"
                    + "<key>_Measurement</key><data>" + sha1B64 + "</data>"
                    + "<key>_MeasurementAlgorithm</key><string>SHA-1</string>"
                    + "<key>__BaseURL</key><string>http://updates-http.cdn-apple.com/2026/docs%20v1/</string>"
                    + "<key>__RelativePath</key><string>doc.zip</string>"
                    + "</dict ></array ></dict ></plist >";

            List<java.net.URI> requested = new ArrayList<>();
            WatchSoftwareUpdateDocumentationFetcher fetcher = new WatchSoftwareUpdateDocumentationFetcher(
                    WatchSoftwareUpdateDocumentationFetcher.DEFAULT_CATALOG_URI,
                    (uri, maxBytes) -> {
                        requested.add(uri);
                        if (uri.equals(WatchSoftwareUpdateDocumentationFetcher.DEFAULT_CATALOG_URI)) {
                            return catalogXml.getBytes(StandardCharsets.UTF_8);
                        }
                        return validZip;
                    });

            assertEquals("Лицензионное соглашение Apple Watch",
                    fetcher.fetchLicenseTerms("watchOS5310GM", java.util.Locale.forLanguageTag("ru-RU")));
            assertEquals("HK SLA",
                    fetcher.fetchLicenseTerms("watchOS5310GM", java.util.Locale.forLanguageTag("zh-HK")));
            assertEquals("English Apple Watch SLA",
                    fetcher.fetchLicenseTerms("watchOS5310GM", java.util.Locale.forLanguageTag("ja-JP")));
            // Legacy http://updates-http.cdn-apple.com/ upgraded to HTTPS without double-encoding %20.
            assertEquals(java.net.URI.create("https://updates.cdn-apple.com/2026/docs%20v1/doc.zip"), requested.get(1));
            // Non-80 port or userInfo on legacy HTTP host must fail closed.
            assertNull(WatchSoftwareUpdateDocumentationFetcher.resolveSafeAppleAssetUri(
                    "http://updates-http.cdn-apple.com:8080/docs/", "doc.zip"));
            assertNull(WatchSoftwareUpdateDocumentationFetcher.resolveSafeAppleAssetUri(
                    "http://user@updates-http.cdn-apple.com/docs/", "doc.zip"));

            // Digest mismatch fails closed.
            byte[] tamperedZip = validZip.clone();
            tamperedZip[tamperedZip.length - 1] ^= 0x01;
            WatchSoftwareUpdateDocumentationFetcher tamperedFetcher = new WatchSoftwareUpdateDocumentationFetcher(
                    WatchSoftwareUpdateDocumentationFetcher.DEFAULT_CATALOG_URI,
                    (uri, maxBytes) -> uri.equals(WatchSoftwareUpdateDocumentationFetcher.DEFAULT_CATALOG_URI)
                            ? catalogXml.getBytes(StandardCharsets.UTF_8) : tamperedZip);
            assertThrows(IOException.class, () -> tamperedFetcher.fetchLicenseTerms("watchOS5310GM", java.util.Locale.US));

            // Internal DTD subset (XXE) and missing </plist> fail closed.
            String xxeXml = "<?xml version=\"1.0\"?><!DOCTYPE plist [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                    + "<plist version=\"1.0\"><dict/></plist>";
            assertThrows(IOException.class, () -> WatchSoftwareUpdateDocumentationFetcher.parseXmlPlist(
                    xxeXml.getBytes(StandardCharsets.UTF_8)));
            assertThrows(IOException.class, () -> WatchSoftwareUpdateDocumentationFetcher.parseXmlPlist(
                    "<plist version=\"1.0\"><dict/>".getBytes(StandardCharsets.UTF_8)));

            // Non-Apple host and zip-slip fail closed.
            assertNull(WatchSoftwareUpdateDocumentationFetcher.resolveSafeAppleAssetUri(
                    "https://evil.example.com/", "doc.zip"));
            assertNull(WatchSoftwareUpdateDocumentationFetcher.resolveSafeAppleAssetUri(
                    "https://updates.cdn-apple.com/", "../secret.zip"));
            ByteArrayOutputStream slipZip = new ByteArrayOutputStream();
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(slipZip)) {
                zos.putNextEntry(new java.util.zip.ZipEntry("../AssetData/en.lproj/License.html"));
                zos.write("x".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            assertThrows(IOException.class, () -> WatchSoftwareUpdateDocumentationFetcher.extractLicenseTermsFromZip(
                    slipZip.toByteArray(), java.util.Locale.US));
        }
}
