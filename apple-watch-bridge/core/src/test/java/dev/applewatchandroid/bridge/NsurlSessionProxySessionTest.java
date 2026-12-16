package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.OkHttpClient;
import org.junit.Test;

public final class NsurlSessionProxySessionTest {

    private static final NsurlSessionProxySession.UrlPolicy TEST_LOOPBACK_POLICY = uri -> {
        if (uri == null || !uri.isAbsolute() || uri.getScheme() == null) {
            throw new NsurlSessionProxySession.ProxyTaskException(
                    NsurlSessionProxySession.NSURL_ERROR_BAD_URL, "bad URL", null);
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new NsurlSessionProxySession.ProxyTaskException(
                    NsurlSessionProxySession.NSURL_ERROR_UNSUPPORTED_URL, "unsupported URL", null);
        }
    };

    private static OkHttpClient testHttpClient() {
        return new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .build();
    }

    @Test
    public void endToEndWatchOs5FlowWithWillSendRedirectCrossOriginStripAnd40KiBChunkedStream() throws Exception {
        String watchLaunch = "11111111-2222-3333-4444-555555555555";
        String sessionId = "com.apple.mobileassetd.background";
        String sessionUuid = "AAAAAAAA-1111-2222-3333-444444444444";

        // Build exact 40,960-byte (40 KiB) XML catalog payload -> 6 * 6144 + 4096 = 7 single-frame chunks.
        byte[] catalogBody = buildXmlPayload(40_960);

        AtomicReference<String> hop1Auth = new AtomicReference<>();
        AtomicReference<String> hop1Cookie = new AtomicReference<>();
        AtomicReference<String> hop1Additional = new AtomicReference<>();
        AtomicReference<String> hop2Auth = new AtomicReference<>();
        AtomicReference<String> hop2Cookie = new AtomicReference<>();
        AtomicReference<String> hop2ProxyAuth = new AtomicReference<>();
        AtomicReference<String> hop2Method = new AtomicReference<>();
        AtomicReference<String> hop2Additional = new AtomicReference<>();

        HttpServer targetServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        targetServer.setExecutor(Executors.newCachedThreadPool());
        targetServer.createContext("/catalog.xml", exchange -> {
            hop2Method.set(exchange.getRequestMethod());
            hop2Auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            hop2Cookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
            hop2ProxyAuth.set(exchange.getRequestHeaders().getFirst("Proxy-Authorization"));
            hop2Additional.set(exchange.getRequestHeaders().getFirst("X-Session-Header"));
            exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
            exchange.getResponseHeaders().set("X-Catalog-Version", "watchOS-5.3");
            exchange.sendResponseHeaders(200, catalogBody.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(catalogBody);
            }
        });
        targetServer.start();
        int targetPort = targetServer.getAddress().getPort();

        HttpServer originServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        originServer.setExecutor(Executors.newCachedThreadPool());
        originServer.createContext("/start", exchange -> {
            hop1Auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            hop1Cookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
            hop1Additional.set(exchange.getRequestHeaders().getFirst("X-Session-Header"));
            // Cross-origin redirect (different port on 127.0.0.1)
            exchange.getResponseHeaders().set("Location", "http://127.0.0.1:" + targetPort + "/catalog.xml");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        originServer.start();
        int originPort = originServer.getAddress().getPort();

        List<String> logs = new CopyOnWriteArrayList<>();
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, logs::add)) {

            // 0. StartedUp (10000) emitted on construction
            try (NsurlSessionProxySession.OutboundMessage startedUpMsg = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_STARTED_UP, startedUpMsg.pbType());
                assertFalse(startedUpMsg.isResponse());
                assertFalse(startedUpMsg.expectsPeerResponse());
                assertFalse(startedUpMsg.wantsAppAck());
                assertEquals(Integer.valueOf(IdsControlChannelCrypto.PROTECTION_CLASS_D),
                        startedUpMsg.protectionClass());
                NsurlSessionProxyCodec.StartedUp su =
                        NsurlSessionProxyCodec.decodeStartedUp(startedUpMsg.copyPayload());
                assertEquals(proxy.localLaunchUuid(), su.launchUUID());
            }

            // 1. Watch -> Phone: CreateSession (pbType=1) with OMITTED fields 4..8 (watchOS 5 defaults!)
            //    and background session config (discretionary=true) + supportsRedirects = true so both
            //    WillSendRequest (1002) and WillPerformRedirection (1012) are exercised.
            byte[] configArchive = encodeSessionConfigArchive(
                    sessionId, true, false, Map.of("X-Session-Header", "watch-cfg", "Authorization", "Bearer CFG-SECRET"));
            NsurlSessionProxyCodec.SessionMessage sm1 = new NsurlSessionProxyCodec.SessionMessage(
                    sessionId, sessionUuid, 1L, 200L, watchLaunch);
            byte[] createPayload = NsurlSessionProxyCodec.encodeCreateSession(
                    new NsurlSessionProxyCodec.CreateSession(
                            sm1, configArchive, Boolean.TRUE, null, null, null, null, null));
            String createUuid = "C0000001-0000-0000-0000-000000000001";
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                    false,
                    null,
                    createUuid,
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    createPayload);

            try (NsurlSessionProxySession.OutboundMessage createReply = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, createReply.pbType());
                assertTrue(createReply.isResponse());
                assertEquals(createUuid, createReply.peerResponseIdentifier());
                assertFalse(createReply.wantsAppAck());
                assertEquals("UTunDelivery-Default-Default", createReply.laneName());
                assertEquals(Integer.valueOf(IdsControlChannelCrypto.PROTECTION_CLASS_D),
                        createReply.protectionClass());
                assertArrayEquals(createPayload, createReply.copyPayload());
            }

            // 2. Watch -> Phone: DataTaskWithRequest (pbType=2)
            URI startUri = URI.create("http://127.0.0.1:" + originPort + "/start?v=1");
            NsurlSessionArchiveCodec.ArchivedRequest initialReq = new NsurlSessionArchiveCodec.ArchivedRequest(
                    startUri,
                    "POST",
                    Map.of(
                            "Authorization", "Bearer SECRET-HOP1-TOKEN",
                            "Proxy-Authorization", "Basic SECRET-PROXY",
                            "Cookie", "sid=SECRET-COOKIE"),
                    "hello".getBytes(StandardCharsets.UTF_8),
                    30.0,
                    0);
            byte[] reqArchive = NsurlSessionArchiveCodec.encodeRequest(initialReq);
            NsurlSessionProxyCodec.TaskMessage tm2 = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage(sessionId, sessionUuid, 2L, 200L, watchLaunch),
                    1L);
            byte[] dtPayload = NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                    new NsurlSessionProxyCodec.DataTaskWithRequest(
                            tm2,
                            new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                            new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                            1L));
            String dtUuid = "C0000002-0000-0000-0000-000000000002";
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                    false,
                    null,
                    dtUuid,
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    dtPayload);

            try (NsurlSessionProxySession.OutboundMessage dtReply = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST, dtReply.pbType());
                assertTrue(dtReply.isResponse());
                assertEquals(dtUuid, dtReply.peerResponseIdentifier());
                assertFalse(dtReply.wantsAppAck());
                NsurlSessionProxyCodec.DataTaskWithRequestReply parsed =
                        NsurlSessionProxyCodec.decodeDataTaskWithRequestReply(dtReply.copyPayload());
                assertNotNull(parsed.task());
                assertEquals(Long.valueOf(1L), parsed.task().taskIdentifier());
                assertNotNull(parsed.task().session());
                assertNull("DataTaskWithRequestReply must omit sequenceNumber",
                        parsed.task().session().sequenceNumber());
                assertNull("DataTaskWithRequestReply must omit idsPriority",
                        parsed.task().session().idsPriority());
                assertNull("DataTaskWithRequestReply must omit launchUUID",
                        parsed.task().session().launchUUID());
                Map<String, Object> rootTaskInfo = decodeKeyedArchiveRootDict(parsed.taskInfo());
                assertEquals(Long.valueOf(NsurlSessionArchiveCodec.TASK_KIND_DATA), rootTaskInfo.get("taskKind"));
                assertEquals(Long.valueOf(NsurlSessionArchiveCodec.TASK_STATE_SUSPENDED), rootTaskInfo.get("state"));
                assertEquals(Long.valueOf(1L), rootTaskInfo.get("suspendCount"));
                assertEquals(Long.valueOf(1L), rootTaskInfo.get("identifier"));
            }

            // 3. Watch -> Phone: ResumeTask (pbType=5) -> immediate echo reply
            NsurlSessionProxyCodec.TaskMessage tm3 = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage(sessionId, sessionUuid, 3L, 200L, watchLaunch),
                    1L);
            byte[] resumePayload = NsurlSessionProxyCodec.encodeResumeTask(
                    new NsurlSessionProxyCodec.ResumeTask(tm3, null));
            String resumeUuid = "C0000003-0000-0000-0000-000000000003";
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_RESUME_TASK,
                    false,
                    null,
                    resumeUuid,
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    resumePayload);

            try (NsurlSessionProxySession.OutboundMessage resumeReply = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_RESUME_TASK, resumeReply.pbType());
                assertTrue(resumeReply.isResponse());
                assertEquals(resumeUuid, resumeReply.peerResponseIdentifier());
                assertFalse(resumeReply.wantsAppAck());
                assertArrayEquals(resumePayload, resumeReply.copyPayload());
            }

            long lastOutboundSeq = 0L;

            // 4. Phone -> Watch: WillSendRequest (1002) (proves omitted watchOS 5 field 4 defaults to true!)
            String willSendMsgUuid;
            byte[] willSendBytes;
            try (NsurlSessionProxySession.OutboundMessage willSend = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST, willSend.pbType());
                assertFalse(willSend.isResponse());
                assertTrue(willSend.expectsPeerResponse());
                willSendMsgUuid = willSend.messageUuid();
                willSendBytes = willSend.copyPayload();
                NsurlSessionProxyCodec.WillSendRequest parsed =
                        NsurlSessionProxyCodec.decodeWillSendRequest(willSendBytes);
                lastOutboundSeq = assertMonotonicOutboundSession(
                        parsed.task().session(), proxy.localLaunchUuid(), 200L, lastOutboundSeq);
            }
            // Watch replies to WillSendRequest (isResponse=true bypasses sequence check)
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST,
                    true,
                    willSendMsgUuid,
                    "R0000001-0000-0000-0000-000000000001",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    willSendBytes);

            // 5. Phone -> Watch: WillPerformRedirection (1012) on 302 cross-origin redirect
            String redirMsgUuid;
            byte[] proposedRedirectArchive;
            try (NsurlSessionProxySession.OutboundMessage redir = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_WILL_PERFORM_REDIRECTION, redir.pbType());
                assertFalse(redir.isResponse());
                assertTrue(redir.expectsPeerResponse());
                redirMsgUuid = redir.messageUuid();
                NsurlSessionProxyCodec.WillPerformRedirection parsed =
                        NsurlSessionProxyCodec.decodeWillPerformRedirection(redir.copyPayload());
                lastOutboundSeq = assertMonotonicOutboundSession(
                        parsed.task().session(), proxy.localLaunchUuid(), 200L, lastOutboundSeq);
                NsurlSessionArchiveCodec.ArchivedHttpResponse resp302 =
                        NsurlSessionArchiveCodec.decodeHttpResponse(parsed.response().archiveList());
                assertEquals(302, resp302.statusCode());
                proposedRedirectArchive = parsed.request().archiveList();
                NsurlSessionArchiveCodec.ArchivedRequest proposedReq =
                        NsurlSessionArchiveCodec.decodeRequest(proposedRedirectArchive);
                assertEquals("GET", proposedReq.method()); // POST->GET on 302
                assertNull("Authorization must be stripped on cross-origin redirect",
                        proposedReq.headers().get("Authorization"));
                assertNull("Proxy-Authorization must be stripped on cross-origin redirect",
                        proposedReq.headers().get("Proxy-Authorization"));
                assertNull("Cookie must be stripped on cross-origin redirect",
                        proposedReq.headers().get("Cookie"));
            }
            // Watch allows redirect
            byte[] redirReply = NsurlSessionProxyCodec.encodeWillPerformRedirectionReply(
                    new NsurlSessionProxyCodec.WillPerformRedirectionReply(
                            tm3, new NsurlSessionProxyCodec.ProxyRequest(proposedRedirectArchive)));
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_WILL_PERFORM_REDIRECTION,
                    true,
                    redirMsgUuid,
                    "R0000002-0000-0000-0000-000000000002",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    redirReply);

            // 6. Phone -> Watch: DidReceiveResponse (1003) for 200 OK XML catalog
            String didRespUuid;
            try (NsurlSessionProxySession.OutboundMessage didResp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, didResp.pbType());
                assertFalse(didResp.isResponse());
                assertTrue(didResp.expectsPeerResponse());
                didRespUuid = didResp.messageUuid();
                NsurlSessionProxyCodec.DidReceiveResponse parsed =
                        NsurlSessionProxyCodec.decodeDidReceiveResponse(didResp.copyPayload());
                lastOutboundSeq = assertMonotonicOutboundSession(
                        parsed.task().session(), proxy.localLaunchUuid(), 200L, lastOutboundSeq);
                NsurlSessionArchiveCodec.ArchivedHttpResponse httpResp =
                        NsurlSessionArchiveCodec.decodeHttpResponse(parsed.response().archiveList());
                assertEquals(200, httpResp.statusCode());
                assertEquals("application/xml", httpResp.mimeType());
                assertEquals(40_960L, httpResp.expectedContentLength());
                assertEquals("watchOS-5.3", findHeaderIgnoreCase(httpResp.headers(), "X-Catalog-Version"));
            }
            // Verify server saw stripped cross-origin credentials on hop 2 and original credentials on hop 1
            assertEquals("Bearer SECRET-HOP1-TOKEN", hop1Auth.get());
            assertEquals("sid=SECRET-COOKIE", hop1Cookie.get());
            assertEquals("watch-cfg", hop1Additional.get());
            assertEquals("GET", hop2Method.get());
            assertNull("Cross-origin Authorization (including session default) must be stripped", hop2Auth.get());
            assertNull("Cross-origin Cookie must be stripped", hop2Cookie.get());
            assertNull("Cross-origin Proxy-Authorization must be stripped", hop2ProxyAuth.get());
            assertEquals("watch-cfg", hop2Additional.get());

            // Watch replies DidReceiveResponseReply(disposition = ALLOW(1))
            byte[] respReply = NsurlSessionProxyCodec.encodeDidReceiveResponseReply(
                    new NsurlSessionProxyCodec.DidReceiveResponseReply(
                            tm3, NsurlSessionProxyCodec.DISPOSITION_ALLOW));
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE,
                    true,
                    didRespUuid,
                    "R0000003-0000-0000-0000-000000000003",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    respReply);

            // 7. Phone -> Watch: 7 sliding-window DidReceiveData (1006) single-frame chunks
            //    (6 * 6144 + 4096 = 40 KiB <= MAX_IN_FLIGHT_DATA_BYTES = 96 KiB, so all 7 pipeline
            //    immediately while TaskCompleted MUST wait until every chunk is ACKed).
            ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
            int[] expectedChunkSizes = {6_144, 6_144, 6_144, 6_144, 6_144, 6_144, 4_096};
            List<String> chunkUuids = new ArrayList<>(expectedChunkSizes.length);
            for (int i = 0; i < expectedChunkSizes.length; i++) {
                try (NsurlSessionProxySession.OutboundMessage dataMsg = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, dataMsg.pbType());
                    assertFalse(dataMsg.isResponse());
                    assertTrue(dataMsg.expectsPeerResponse());
                    chunkUuids.add(dataMsg.messageUuid());
                    NsurlSessionProxyCodec.DidReceiveData parsed =
                            NsurlSessionProxyCodec.decodeDidReceiveData(dataMsg.copyPayload());
                    lastOutboundSeq = assertMonotonicOutboundSession(
                            parsed.task().session(), proxy.localLaunchUuid(), 200L, lastOutboundSeq);
                    byte[] chunk = parsed.receivedData();
                    assertEquals("Chunk " + i + " size", expectedChunkSizes[i], chunk.length);
                    reassembled.write(chunk);
                }
            }
            // TaskCompleted MUST NOT arrive before Watch acknowledges all pipelined chunks!
            Thread.sleep(40L);
            assertNull("TaskCompleted must wait until all in-flight DidReceiveDataReply ACKs arrive",
                    proxy.pollOutbound());

            for (int i = 0; i < chunkUuids.size(); i++) {
                byte[] dataReply = NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                        new NsurlSessionProxyCodec.DidReceiveDataReply(tm3));
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true,
                        chunkUuids.get(i),
                        "R000001" + i + "-0000-0000-0000-000000000000",
                        "UTunDelivery-Default-Default",
                        200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        dataReply);
            }
            assertArrayEquals("Reassembled 40 KiB body must match exactly",
                    catalogBody, reassembled.toByteArray());

            // 8. Phone -> Watch: TaskCompleted (1005) with countOfBytesReceived == 40960 and zero error!
            try (NsurlSessionProxySession.OutboundMessage completed = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, completed.pbType());
                assertFalse(completed.isResponse());
                assertFalse(completed.expectsPeerResponse());
                NsurlSessionProxyCodec.TaskCompleted parsed =
                        NsurlSessionProxyCodec.decodeTaskCompleted(completed.copyPayload());
                assertNull("Successful task must have null error", parsed.error());
                lastOutboundSeq = assertMonotonicOutboundSession(
                        parsed.task().session(), proxy.localLaunchUuid(), 200L, lastOutboundSeq);
                Map<String, Object> taskInfoRoot = decodeKeyedArchiveRootDict(parsed.taskInfo());
                assertEquals(Long.valueOf(NsurlSessionArchiveCodec.TASK_STATE_COMPLETED), taskInfoRoot.get("state"));
                assertEquals(Long.valueOf(40_960L), taskInfoRoot.get("countOfBytesReceived"));
                assertEquals(Long.valueOf(40_960L), taskInfoRoot.get("countOfBytesExpectedToReceive"));
            }
            assertEquals(0, proxy.activeTaskCount());
        } finally {
            originServer.stop(0);
            targetServer.stop(0);
        }
    }

    @Test
    public void cancelTaskCancelsInFlightHttpCallAndEmitsExactlyOneCancelledCompletion() throws Exception {
        CountDownLatch requestArrived = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        HttpServer slowServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slowServer.setExecutor(Executors.newCachedThreadPool());
        slowServer.createContext("/hang", exchange -> {
            requestArrived.countDown();
            try {
                releaseServer.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        slowServer.start();
        int port = slowServer.getAddress().getPort();

        String watchLaunch = "22222222-3333-4444-5555-666666666666";
        String sessionId = "com.apple.cancel.test";
        String sessionUuid = "BBBBBBBB-1111-2222-3333-444444444444";

        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp

            sendCreateSession(proxy, sessionId, sessionUuid, watchLaunch, 1L, false, false, false, false);
            drainOne(proxy); // CreateSession reply

            sendDataTask(proxy, sessionId, sessionUuid, watchLaunch, 2L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/hang"));
            drainOne(proxy); // DataTaskWithRequestReply

            sendResumeTask(proxy, sessionId, sessionUuid, watchLaunch, 3L, 1L);
            drainOne(proxy); // ResumeTask reply

            assertTrue("HTTP request must reach slow server", requestArrived.await(5, TimeUnit.SECONDS));

            // Send CancelTask (3) while HTTP call is blocked in-flight
            NsurlSessionProxyCodec.TaskMessage cancelTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage(sessionId, sessionUuid, 4L, 200L, watchLaunch),
                    1L);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_CANCEL_TASK,
                    false,
                    null,
                    "CANC-0001",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeCancelTask(new NsurlSessionProxyCodec.CancelTask(cancelTm)));

            try (NsurlSessionProxySession.OutboundMessage completed = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, completed.pbType());
                NsurlSessionProxyCodec.TaskCompleted parsed =
                        NsurlSessionProxyCodec.decodeTaskCompleted(completed.copyPayload());
                assertNotNull(parsed.error());
                assertEquals(NsurlSessionProxySession.NSURL_ERROR_DOMAIN, parsed.error().domain());
                assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANCELLED), parsed.error().code());
            }

            releaseServer.countDown();
            Thread.sleep(150L);
            assertNull("Must emit TaskCompleted EXACTLY ONCE on cancel", proxy.pollOutbound());
            assertEquals(0, proxy.activeTaskCount());
        } finally {
            releaseServer.countDown();
            slowServer.stop(0);
        }
    }

    @Test
    public void invalidateSessionShouldCancelFinishGracefullyAndUnknownSession() throws Exception {
        CountDownLatch allowResponse = new CountDownLatch(1);
        CountDownLatch serverHit = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/slow-ok", exchange -> {
            serverHit.countDown();
            try {
                allowResponse.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "33333333-4444-5555-6666-777777777777";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp

            // 1. Unknown session -> immediate SessionBecameInvalid (1008)
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_INVALIDATE_SESSION,
                    false,
                    null,
                    "INV-UNK",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeInvalidateSession(
                            new NsurlSessionProxyCodec.InvalidateSession(
                                    new NsurlSessionProxyCodec.SessionMessage(
                                            "unknown-session", "UUUU", 1L, 200L, watchLaunch),
                                    Boolean.FALSE)));
            try (NsurlSessionProxySession.OutboundMessage invUnk = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID, invUnk.pbType());
                NsurlSessionProxyCodec.SessionBecameInvalid sbi =
                        NsurlSessionProxyCodec.decodeSessionBecameInvalid(invUnk.copyPayload());
                assertEquals("unknown-session", sbi.session().sessionIdentifier());
            }

            // 2. shouldCancel = true -> cancels active task (-999) + emits SessionBecameInvalid (1008)
            sendCreateSession(proxy, "sess-cancel", "UUID-C", watchLaunch, 2L, false, false, false, false);
            drainOne(proxy);
            sendDataTask(proxy, "sess-cancel", "UUID-C", watchLaunch, 3L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/slow-ok"));
            drainOne(proxy);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_INVALIDATE_SESSION,
                    false,
                    null,
                    "INV-CANCEL",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeInvalidateSession(
                            new NsurlSessionProxyCodec.InvalidateSession(
                                    new NsurlSessionProxyCodec.SessionMessage(
                                            "sess-cancel", "UUID-C", 4L, 200L, watchLaunch),
                                    Boolean.TRUE)));
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                NsurlSessionProxyCodec.TaskCompleted parsed =
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload());
                assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANCELLED), parsed.error().code());
            }
            try (NsurlSessionProxySession.OutboundMessage sbi = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID, sbi.pbType());
            }

            // 3. shouldCancel = false -> waits until active task finishes, then emits SessionBecameInvalid
            sendCreateSession(proxy, "sess-finish", "UUID-F", watchLaunch, 5L, false, false, false, false);
            drainOne(proxy);
            sendDataTask(proxy, "sess-finish", "UUID-F", watchLaunch, 6L, 2L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/slow-ok"));
            drainOne(proxy);
            sendResumeTask(proxy, "sess-finish", "UUID-F", watchLaunch, 7L, 2L);
            drainOne(proxy);
            assertTrue(serverHit.await(5, TimeUnit.SECONDS));

            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_INVALIDATE_SESSION,
                    false,
                    null,
                    "INV-FIN",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeInvalidateSession(
                            new NsurlSessionProxyCodec.InvalidateSession(
                                    new NsurlSessionProxyCodec.SessionMessage(
                                            "sess-finish", "UUID-F", 8L, 200L, watchLaunch),
                                    Boolean.FALSE)));
            Thread.sleep(60L);
            assertNull("SessionBecameInvalid must wait until running task completes", proxy.pollOutbound());

            allowResponse.countDown();
            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
                assertFalse(resp.expectsPeerResponse());
            }
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("sess-finish", "UUID-F", null, 200L, watchLaunch),
                        2L);
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true,
                        data.messageUuid(),
                        "ACK-DATA",
                        "UTunDelivery-Default-Default",
                        200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }
            try (NsurlSessionProxySession.OutboundMessage done = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, done.pbType());
                assertNull(NsurlSessionProxyCodec.decodeTaskCompleted(done.copyPayload()).error());
            }
            try (NsurlSessionProxySession.OutboundMessage invalid = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID, invalid.pbType());
                assertEquals("sess-finish",
                        NsurlSessionProxyCodec.decodeSessionBecameInvalid(invalid.copyPayload())
                                .session().sessionIdentifier());
            }
        } finally {
            allowResponse.countDown();
            server.stop(0);
        }
    }

    @Test
    public void launchUuidResetStaleDropAndPerPrioritySequenceMonotonicity() throws Exception {
        String launch1 = "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA";
        String launch2 = "BBBBBBBB-BBBB-BBBB-BBBB-BBBBBBBBBBBB";

        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp

            // seq=1 accepted on priority 200
            sendCreateSession(proxy, "s1", "u1", launch1, 1L, false, false, false, false);
            assertNotNull(proxy.pollOutbound());
            assertEquals(1, proxy.activeSessionCount());

            // Duplicate seq=1 on priority 200 -> DROPPED
            sendCreateSession(proxy, "s-dup", "u-dup", launch1, 1L, false, false, false, false);
            assertNull("Duplicate sequenceNumber must be dropped", proxy.pollOutbound());
            assertEquals(1, proxy.activeSessionCount());

            // seq=0 accepted per Apple unsigned underflow behavior (does not regress last seq=1)
            sendCreateSession(proxy, "s-zero", "u-zero", launch1, 0L, false, false, false, false);
            assertNotNull("Sequence 0 must be accepted", proxy.pollOutbound());
            assertEquals(2, proxy.activeSessionCount());

            // seq=1 after seq=0 STILL dropped because last seq on priority 200 is still 1
            sendCreateSession(proxy, "s-dup2", "u-dup2", launch1, 1L, false, false, false, false);
            assertNull("Sequence 0 must not regress sequence tracking", proxy.pollOutbound());

            // seq=1 on different priority 300 -> ACCEPTED
            byte[] p300 = NsurlSessionProxyCodec.encodeCreateSession(
                    NsurlSessionProxyCodec.CreateSession.of(
                            new NsurlSessionProxyCodec.SessionMessage("s-p300", "u-p300", 1L, 300L, launch1),
                            null, false, false, false, false, false, false));
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                    false, null, "P300-1", "UTunDelivery-Default-Urgent", 300,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D, p300);
            assertNotNull("Independent priority must accept seq=1", proxy.pollOutbound());
            assertEquals(3, proxy.activeSessionCount());

            // New launchUUID L2 via StartedUp -> resets all active sessions & incoming sequences
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_STARTED_UP,
                    false, null, "SU-2", "UTunDelivery-Default-Default", 200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeStartedUp(new NsurlSessionProxyCodec.StartedUp(launch2)));
            assertEquals("New launchUUID must wipe old sessions", 0, proxy.activeSessionCount());

            // Stale launchUUID L1 message -> DROPPED!
            sendCreateSession(proxy, "s-stale", "u-stale", launch1, 99L, false, false, false, false);
            assertNull("Stale launchUUID must be dropped", proxy.pollOutbound());
            assertEquals(0, proxy.activeSessionCount());

            // Fresh launchUUID L2 seq=1 -> ACCEPTED!
            sendCreateSession(proxy, "s-fresh", "u-fresh", launch2, 1L, false, false, false, false);
            assertNotNull("Fresh launchUUID seq=1 must be accepted after reset", proxy.pollOutbound());
            assertEquals(1, proxy.activeSessionCount());
        }
    }

    @Test
    public void productionSsrfAndSchemePolicyFailClosedWithoutDialingAndAllowAppleHttp() throws Exception {
        // Real listening local socket to prove ZERO TCP dials occur for 127.0.0.1!
        AtomicInteger acceptedConnections = new AtomicInteger(0);
        AtomicBoolean keepAccepting = new AtomicBoolean(true);
        ServerSocket trapSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        int trapPort = trapSocket.getLocalPort();
        Thread trapThread = new Thread(() -> {
            while (keepAccepting.get()) {
                try {
                    var sock = trapSocket.accept();
                    acceptedConnections.incrementAndGet();
                    sock.close();
                } catch (IOException ignored) {
                    break;
                }
            }
        }, "ssrf-trap-listener");
        trapThread.setDaemon(true);
        trapThread.start();

        String watchLaunch = "44444444-5555-6666-7777-888888888888";
        // Real PRODUCTION constructor — zero loopback override!
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession()) {
            drainOne(proxy); // StartedUp

            sendCreateSession(proxy, "prod-ssrf", "UUID-PROD", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy); // CreateSession reply

            String[] blockedHttpUrls = {
                    "https://127.0.0.1:" + trapPort + "/secret",
                    "https://127.0.0.1/secret",
                    "https://169.254.169.254/latest/meta-data/",
                    "https://10.0.0.1/admin",
                    "https://[::1]/",
                    "https://[64:ff9b::127.0.0.1]/",
                    "https://[::ffff:127.0.0.1]/",
                    "http://example.com/file"
            };
            long seq = 2L;
            long taskId = 1L;
            for (String url : blockedHttpUrls) {
                sendDataTask(proxy, "prod-ssrf", "UUID-PROD", watchLaunch, seq++, taskId, 1L, URI.create(url));
                drainOne(proxy); // DataTaskWithRequestReply
                sendResumeTask(proxy, "prod-ssrf", "UUID-PROD", watchLaunch, seq++, taskId);
                drainOne(proxy); // ResumeTask echo

                try (NsurlSessionProxySession.OutboundMessage completed = awaitOutbound(proxy)) {
                    assertEquals("Blocked URL must emit TaskCompleted: " + url,
                            NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, completed.pbType());
                    NsurlSessionProxyCodec.TaskCompleted tc =
                            NsurlSessionProxyCodec.decodeTaskCompleted(completed.copyPayload());
                    assertNotNull("Blocked URL must carry ProxyError: " + url, tc.error());
                    assertEquals(NsurlSessionProxySession.NSURL_ERROR_DOMAIN, tc.error().domain());
                    if ("http://example.com/file".equals(url)) {
                        assertEquals("Non-Apple HTTP must return ATS error -1022",
                                Long.valueOf(
                                        NsurlSessionProxySession.NSURL_ERROR_APP_TRANSPORT_SECURITY_REQUIRES_SECURE_CONNECTION),
                                tc.error().code());
                    } else {
                        assertEquals("Private/loopback/NAT64 SSRF must fail closed for " + url,
                                Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANNOT_CONNECT_TO_HOST),
                                tc.error().code());
                    }
                }
                taskId++;
            }

            // file:///etc/passwd inside raw NSURLRequest keyed archive -> fails closed with -1002!
            byte[] fileReqArchive = buildRawArchivedRequestWithArbitraryUrl("file:///etc/passwd");
            NsurlSessionProxyCodec.TaskMessage fileTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("prod-ssrf", "UUID-PROD", seq++, 200L, watchLaunch),
                    taskId);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                    false, null, "DT-FILE", "UTunDelivery-Default-Default", 200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                            new NsurlSessionProxyCodec.DataTaskWithRequest(
                                    fileTm,
                                    new NsurlSessionProxyCodec.ProxyRequest(fileReqArchive),
                                    new NsurlSessionProxyCodec.ProxyRequest(fileReqArchive),
                                    1L)));
            drainOne(proxy); // DataTaskWithRequestReply
            sendResumeTask(proxy, "prod-ssrf", "UUID-PROD", watchLaunch, seq++, taskId);
            drainOne(proxy); // ResumeTask echo
            try (NsurlSessionProxySession.OutboundMessage completed = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, completed.pbType());
                NsurlSessionProxyCodec.TaskCompleted tc =
                        NsurlSessionProxyCodec.decodeTaskCompleted(completed.copyPayload());
                assertNotNull(tc.error());
                assertEquals(NsurlSessionProxySession.NSURL_ERROR_DOMAIN, tc.error().domain());
                assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_UNSUPPORTED_URL), tc.error().code());
            }

            assertEquals("Production SSRF checks must NEVER dial local trap socket", 0, acceptedConnections.get());
        } finally {
            keepAccepting.set(false);
            trapSocket.close();
        }

        // Direct policy checks: Apple OTA/MobileAsset HTTP hosts pass scheme policy, non-Apple HTTP rejected
        NsurlSessionProxySession.PRODUCTION_URL_POLICY.validate(
                URI.create("http://mesu.apple.com/assets/watch/com_apple_MobileAsset_SoftwareUpdate.xml"));
        NsurlSessionProxySession.PRODUCTION_URL_POLICY.validate(
                URI.create("http://updates-http.cdn-apple.com/2019/watchos/asset.zip"));
        NsurlSessionProxySession.PRODUCTION_URL_POLICY.validate(
                URI.create("http://appldnld.apple.com/watch/asset.zip"));
        NsurlSessionProxySession.PRODUCTION_URL_POLICY.validate(
                URI.create("http://swcdn.apple.com/content/downloads/catalog"));
        NsurlSessionProxySession.PRODUCTION_URL_POLICY.validate(
                URI.create("http://gdmf.apple.com/v2/pmv"));

        assertFalse(NsurlSessionProxySession.isAllowedAppleHttpHost("evilapple.com"));
        assertFalse(NsurlSessionProxySession.isAllowedAppleHttpHost("apple.com.evil.org"));
        assertFalse(NsurlSessionProxySession.isAllowedAppleHttpHost("127.0.0.1"));

        // Direct public-IP / NAT64 / IPv4-mapped validation checks
        assertFalse("NAT64 64:ff9b::/96 must be rejected",
                NsurlSessionProxySession.isSafePublicAddress(InetAddress.getByName("64:ff9b::127.0.0.1")));
        assertFalse("NAT64 64:ff9b::17.253.144.10 must be rejected",
                NsurlSessionProxySession.isSafePublicAddress(InetAddress.getByName("64:ff9b::17.253.144.10")));
        byte[] rawV4MappedPrivate = new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 10, 0, 0, 1};
        assertFalse("IPv4-mapped private IPv6 must be rejected",
                NsurlSessionProxySession.isSafePublicAddress(
                        Inet6Address.getByAddress(null, rawV4MappedPrivate, -1)));
        assertTrue("Public Apple IPv4 must be allowed",
                NsurlSessionProxySession.isSafePublicAddress(InetAddress.getByName("17.253.144.10")));
        assertTrue("Public IPv6 must be allowed",
                NsurlSessionProxySession.isSafePublicAddress(InetAddress.getByName("2606:4700:4700::1111")));
    }

    @Test
    public void zeroPiiLoggingAcrossSuccessAndErrorPaths() throws Exception {
        String secretQuery = "SUPER_SECRET_QUERY_999";
        String secretAuth = "SUPER_SECRET_AUTH_888";
        String secretCookie = "SUPER_SECRET_COOKIE_777";
        String secretBody = "SUPER_SECRET_BODY_666";
        String secretSessionId = "SECRET_SESSION_ID_555";
        String watchLaunch = "99999999-8888-7777-6666-555555555555";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/pii", exchange -> {
            byte[] resp = secretBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.getResponseHeaders().set("Set-Cookie", "resp=" + secretCookie);
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> logs = new CopyOnWriteArrayList<>();
        String localLaunch;
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, logs::add)) {
            localLaunch = proxy.localLaunchUuid();
            drainOne(proxy); // StartedUp

            sendCreateSession(proxy, secretSessionId, "UUID-PII", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/pii?token=" + secretQuery),
                    "GET",
                    Map.of("Authorization", "Bearer " + secretAuth, "Cookie", "sid=" + secretCookie),
                    null,
                    30.0,
                    0);
            byte[] reqBytes = NsurlSessionArchiveCodec.encodeRequest(req);
            NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage(secretSessionId, "UUID-PII", 2L, 200L, watchLaunch),
                    1L);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                    false, null, "UUID-PII-DT", "UTunDelivery-Default-Default", 200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                            new NsurlSessionProxyCodec.DataTaskWithRequest(
                                    tm,
                                    new NsurlSessionProxyCodec.ProxyRequest(reqBytes),
                                    new NsurlSessionProxyCodec.ProxyRequest(reqBytes),
                                    1L)));
            drainOne(proxy);

            sendResumeTask(proxy, secretSessionId, "UUID-PII", watchLaunch, 3L, 1L);
            drainOne(proxy);

            drainOne(proxy); // DidReceiveResponse
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true, data.messageUuid(), "UUID-PII-ACK",
                        "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(tm)));
            }
            drainOne(proxy); // TaskCompleted
        } finally {
            server.stop(0);
        }

        // Also test production error userInfo does NOT leak raw query string
        List<String> prodLogs = new CopyOnWriteArrayList<>();
        try (NsurlSessionProxySession prod = new NsurlSessionProxySession(prodLogs::add)) {
            drainOne(prod);
            sendCreateSession(prod, secretSessionId, "UUID-PII2", watchLaunch, 1L, false, false, false, false);
            drainOne(prod);
            sendDataTask(prod, secretSessionId, "UUID-PII2", watchLaunch, 2L, 1L, 1L,
                    URI.create("http://example.com/private?secret=" + secretQuery));
            drainOne(prod);
            sendResumeTask(prod, secretSessionId, "UUID-PII2", watchLaunch, 3L, 1L);
            drainOne(prod);
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(prod)) {
                NsurlSessionProxyCodec.TaskCompleted parsed =
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload());
                assertNotNull(parsed.error());
                String rawUserInfo = new String(parsed.error().userInfo(), StandardCharsets.ISO_8859_1);
                assertFalse("Error userInfo must never contain query string", rawUserInfo.contains(secretQuery));
            }
            logs.addAll(prodLogs);
        }

        String joinedLogs = String.join("\n", logs);
        assertFalse("Logs must never leak query string", joinedLogs.contains(secretQuery));
        assertFalse("Logs must never leak Authorization token", joinedLogs.contains(secretAuth));
        assertFalse("Logs must never leak Cookie", joinedLogs.contains(secretCookie));
        assertFalse("Logs must never leak body text", joinedLogs.contains(secretBody));
        assertFalse("Logs must never leak sessionIdentifier", joinedLogs.contains(secretSessionId));
        assertFalse("Logs must never leak peer launchUUID", joinedLogs.contains(watchLaunch));
        assertFalse("Logs must never leak local launchUUID", joinedLogs.contains(localLaunch));
    }

    @Test
    public void uploadBodyDataAndSuspendResumeAndTaskSequenceMonotonicity() throws Exception {
        AtomicReference<byte[]> receivedUpload = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/upload", exchange -> {
            receivedUpload.set(exchange.getRequestBody().readAllBytes());
            byte[] resp = "uploaded".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "55555555-6666-7777-8888-999999999999";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp

            // Create session + deduplicate identical (sessionIdentifier, uuidString)
            sendCreateSession(proxy, "up-sess", "UUID-UP", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            NsurlSessionArchiveCodec.ArchivedRequest postReq = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/upload"),
                    "POST",
                    Map.of("Content-Type", "application/octet-stream"),
                    null,
                    30.0,
                    0);
            byte[] postArchive = NsurlSessionArchiveCodec.encodeRequest(postReq);
            sendRawDataTask(proxy, "up-sess", "UUID-UP", watchLaunch, 2L, 7L, 5L, postArchive);
            drainOne(proxy);

            // Stale taskSequenceNumber (<= 5) must be dropped without cancelling task 7
            sendRawDataTask(proxy, "up-sess", "UUID-UP", watchLaunch, 3L, 7L, 5L, postArchive);
            assertNull("Duplicate taskSequenceNumber must be dropped", proxy.pollOutbound());

            // Identical CreateSession dedup must NOT destroy active task 7
            sendCreateSession(proxy, "up-sess", "UUID-UP", watchLaunch, 4L, false, false, false, false);
            drainOne(proxy);
            assertEquals(1, proxy.activeTaskCount());

            // SetTaskDescription + SetTaskPriority
            NsurlSessionProxyCodec.TaskMessage tmDesc = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("up-sess", "UUID-UP", 5L, 200L, watchLaunch), 7L);
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_SET_TASK_DESCRIPTION, false, null, "DESC-1",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeSetTaskDescription(
                            new NsurlSessionProxyCodec.SetTaskDescription(tmDesc, "catalog-upload")));
            NsurlSessionProxyCodec.TaskMessage tmPrio = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("up-sess", "UUID-UP", 6L, 200L, watchLaunch), 7L);
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_SET_TASK_PRIORITY, false, null, "PRIO-1",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeSetTaskPriority(
                            new NsurlSessionProxyCodec.SetTaskPriority(tmPrio, 50)));

            // UploadBodyData (2001) chunk 1 & chunk 2 -> empty UploadBodyData reply
            NsurlSessionProxyCodec.TaskMessage tmUp1 = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("up-sess", "UUID-UP", 7L, 200L, watchLaunch), 7L);
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_UPLOAD_BODY_DATA, false, null, "UP-1",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeUploadBodyData(
                            new NsurlSessionProxyCodec.UploadBodyData(tmUp1, "part1-".getBytes(StandardCharsets.UTF_8))));
            try (NsurlSessionProxySession.OutboundMessage upReply1 = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_UPLOAD_BODY_DATA, upReply1.pbType());
                assertTrue(upReply1.isResponse());
                assertEquals("UP-1", upReply1.peerResponseIdentifier());
                assertEquals(0, upReply1.copyPayload().length);
            }

            NsurlSessionProxyCodec.TaskMessage tmUp2 = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("up-sess", "UUID-UP", 8L, 200L, watchLaunch), 7L);
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_UPLOAD_BODY_DATA, false, null, "UP-2",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeUploadBodyData(
                            new NsurlSessionProxyCodec.UploadBodyData(tmUp2, "part2".getBytes(StandardCharsets.UTF_8))));
            drainOne(proxy);

            // ResumeTask -> uploads assembled "part1-part2" and completes
            sendResumeTask(proxy, "up-sess", "UUID-UP", watchLaunch, 9L, 7L);
            drainOne(proxy); // ResumeTask echo
            drainOne(proxy); // DidReceiveResponse
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, data.messageUuid(),
                        "UP-DATA-ACK", "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(tmUp2)));
            }
            try (NsurlSessionProxySession.OutboundMessage done = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, done.pbType());
                NsurlSessionProxyCodec.TaskCompleted tc =
                        NsurlSessionProxyCodec.decodeTaskCompleted(done.copyPayload());
                assertNull(tc.error());
                assertArrayEquals("part1-part2".getBytes(StandardCharsets.UTF_8), receivedUpload.get());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void delegateCancellationsAutoRedirectLimitConfigFallbackAndReplyTimeout() throws Exception {
        byte[] twoChunkBody = buildXmlPayload(20_000); // 16384 + 3616 = 2 chunks
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/loop", exchange -> {
            exchange.getResponseHeaders().set("Location", "/loop");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/redir-stop", exchange -> {
            byte[] body = "redirect-body".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Location", "/never-followed");
            exchange.sendResponseHeaders(302, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/two-chunks", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/xml");
            exchange.sendResponseHeaders(200, twoChunkBody.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(twoChunkBody);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "66666666-7777-8888-9999-AAAAAAAAAAAA";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 250L, null)) {
            drainOne(proxy); // StartedUp

            // 1. Malformed CreateSession configuration gracefully falls back to defaults
            NsurlSessionProxyCodec.SessionMessage smCfg = new NsurlSessionProxyCodec.SessionMessage(
                    "cfg-fallback", "UUID-CFG", 1L, 200L, watchLaunch);
            byte[] badCfgCreate = NsurlSessionProxyCodec.encodeCreateSession(
                    NsurlSessionProxyCodec.CreateSession.of(
                            smCfg, new byte[]{0x01, 0x02, 0x03}, false, false, false, false, false, false));
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, false, null, "CFG-1",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D, badCfgCreate);
            try (NsurlSessionProxySession.OutboundMessage echo = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, echo.pbType());
                assertArrayEquals(badCfgCreate, echo.copyPayload());
            }

            // 2. Infinite redirect loop (>10 hops) with supportsRedirects=false -> -1007
            sendDataTask(proxy, "cfg-fallback", "UUID-CFG", watchLaunch, 2L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/loop"));
            drainOne(proxy);
            sendResumeTask(proxy, "cfg-fallback", "UUID-CFG", watchLaunch, 3L, 1L);
            drainOne(proxy);
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                NsurlSessionProxyCodec.TaskCompleted parsed =
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload());
                assertNotNull(parsed.error());
                assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_HTTP_TOO_MANY_REDIRECTS),
                        parsed.error().code());
            }

            // 3. WillSendRequest reply with request==null cancels with -999 (requires background session config)
            sendCreateSessionWithConfig(
                    proxy,
                    "cancel-delegates",
                    "UUID-DEL",
                    watchLaunch,
                    4L,
                    encodeSessionConfigArchive("cancel-delegates", true, false, Map.of()),
                    true,
                    true,
                    true,
                    true);
            drainOne(proxy);
            sendDataTask(proxy, "cancel-delegates", "UUID-DEL", watchLaunch, 5L, 10L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/two-chunks"));
            drainOne(proxy);
            sendResumeTask(proxy, "cancel-delegates", "UUID-DEL", watchLaunch, 6L, 10L);
            drainOne(proxy);
            try (NsurlSessionProxySession.OutboundMessage wsr = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST, wsr.pbType());
                NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("cancel-delegates", "UUID-DEL", null, 200L, watchLaunch),
                        10L);
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST, true, wsr.messageUuid(),
                        "WSR-NULL", "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeWillSendRequest(
                                new NsurlSessionProxyCodec.WillSendRequest(tm, null, null)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANCELLED),
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error().code());
            }

            // 4. WillPerformRedirection reply with request==null delivers 302 directly, then DidReceiveResponseReply(CANCEL=0) -> -999
            sendDataTask(proxy, "cancel-delegates", "UUID-DEL", watchLaunch, 7L, 11L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/redir-stop"));
            drainOne(proxy);
            sendResumeTask(proxy, "cancel-delegates", "UUID-DEL", watchLaunch, 8L, 11L);
            drainOne(proxy);
            try (NsurlSessionProxySession.OutboundMessage wsr = awaitOutbound(proxy)) {
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST, true, wsr.messageUuid(),
                        "WSR-PASS", "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        wsr.copyPayload());
            }
            try (NsurlSessionProxySession.OutboundMessage redir = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_WILL_PERFORM_REDIRECTION, redir.pbType());
                NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("cancel-delegates", "UUID-DEL", null, 200L, watchLaunch),
                        11L);
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_WILL_PERFORM_REDIRECTION, true, redir.messageUuid(),
                        "REDIR-NULL", "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeWillPerformRedirectionReply(
                                new NsurlSessionProxyCodec.WillPerformRedirectionReply(tm, null)));
            }
            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
                NsurlSessionProxyCodec.DidReceiveResponse parsed =
                        NsurlSessionProxyCodec.decodeDidReceiveResponse(resp.copyPayload());
                assertEquals(302,
                        NsurlSessionArchiveCodec.decodeHttpResponse(parsed.response().archiveList()).statusCode());
                NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("cancel-delegates", "UUID-DEL", null, 200L, watchLaunch),
                        11L);
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, true, resp.messageUuid(),
                        "DISP-CANCEL", "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveResponseReply(
                                new NsurlSessionProxyCodec.DidReceiveResponseReply(
                                        tm, NsurlSessionProxyCodec.DISPOSITION_CANCEL)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANCELLED),
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error().code());
            }

            // 5. Missing DidReceiveDataReply triggers -997 (NSURLErrorBackgroundSessionWasDisconnected)
            sendDataTask(proxy, "cfg-fallback", "UUID-CFG", watchLaunch, 9L, 2L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/two-chunks"));
            drainOne(proxy);
            sendResumeTask(proxy, "cfg-fallback", "UUID-CFG", watchLaunch, 10L, 2L);
            drainOne(proxy);
            drainOne(proxy); // DidReceiveResponse (expectsPeerResponse=false)
            int expectedDataChunks = (twoChunkBody.length + NsurlSessionProxySession.CHUNK_SIZE_BYTES - 1)
                    / NsurlSessionProxySession.CHUNK_SIZE_BYTES;
            for (int i = 0; i < expectedDataChunks; i++) {
                try (NsurlSessionProxySession.OutboundMessage chunkMsg = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, chunkMsg.pbType());
                }
            }
            // No Watch reply for chunk 1 -> times out in 250ms and cancels remaining in-flight chunks
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertEquals(
                        Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_BACKGROUND_SESSION_WAS_DISCONNECTED),
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error().code());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void productionClientDisablesProxyAndBlocksTrailingDotLocalHostnamesPreDns() throws Exception {
        assertEquals("Production OkHttpClient must disable system/env HTTP proxies",
                Proxy.NO_PROXY, NsurlSessionProxySession.productionHttpClient().proxy());
        assertEquals("Test OkHttpClient must also disable proxies",
                Proxy.NO_PROXY, testHttpClient().proxy());

        String[] trailingDotUrls = {
                "https://localhost./",
                "https://foo.local./",
                "https://printer.local./status",
                "https://metadata.google.internal./computeMetadata/v1/"
        };
        for (String url : trailingDotUrls) {
            try {
                NsurlSessionProxySession.PRODUCTION_URL_POLICY.validate(URI.create(url));
                fail("Expected pre-DNS SSRF rejection for " + url);
            } catch (NsurlSessionProxySession.ProxyTaskException expected) {
                assertEquals("Trailing-dot local hostname must fail closed with -1004 for " + url,
                        NsurlSessionProxySession.NSURL_ERROR_CANNOT_CONNECT_TO_HOST,
                        expected.errorCode);
            }
        }
        assertTrue(NsurlSessionProxySession.isBlockedLocalHostname("localhost..."));
        assertTrue(NsurlSessionProxySession.isBlockedLocalHostname("printer.local.."));
        assertTrue(NsurlSessionProxySession.isBlockedLocalHostname("metadata.google.internal."));

        String watchLaunch = "77777777-1111-2222-3333-444444444444";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession()) {
            drainOne(proxy); // StartedUp
            sendCreateSession(proxy, "trailing-dot-ssrf", "UUID-TD", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy); // CreateSession reply

            long seq = 2L;
            long taskId = 1L;
            for (String url : new String[]{
                    "https://localhost./",
                    "https://foo.local./",
                    "https://metadata.google.internal./"}) {
                sendDataTask(proxy, "trailing-dot-ssrf", "UUID-TD", watchLaunch, seq++, taskId, 1L, URI.create(url));
                drainOne(proxy); // DataTaskWithRequestReply
                sendResumeTask(proxy, "trailing-dot-ssrf", "UUID-TD", watchLaunch, seq++, taskId);
                drainOne(proxy); // ResumeTask reply

                try (NsurlSessionProxySession.OutboundMessage completed = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, completed.pbType());
                    NsurlSessionProxyCodec.TaskCompleted tc =
                            NsurlSessionProxyCodec.decodeTaskCompleted(completed.copyPayload());
                    assertNotNull("Blocked trailing-dot host must fail closed: " + url, tc.error());
                    assertEquals(NsurlSessionProxySession.NSURL_ERROR_DOMAIN, tc.error().domain());
                    assertEquals("Trailing-dot host must return -1004 pre-DNS: " + url,
                            Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANNOT_CONNECT_TO_HOST),
                            tc.error().code());
                }
                taskId++;
            }
        }
    }

    @Test
    public void watchSuppliedAcceptEncodingGzipIsTransparentlyDecompressedByOkHttp() throws Exception {
        byte[] plaintextXml = buildXmlPayload(20_480);
        ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(gzOut)) {
            gzip.write(plaintextXml);
        }
        byte[] gzippedXml = gzOut.toByteArray();

        AtomicReference<String> seenGzipAcceptEncoding = new AtomicReference<>();
        AtomicReference<String> seenIdentityAcceptEncoding = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/gzip-catalog", exchange -> {
            seenGzipAcceptEncoding.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, gzippedXml.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(gzippedXml);
            }
        });
        server.createContext("/identity-catalog", exchange -> {
            seenIdentityAcceptEncoding.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            byte[] plain = "plain-identity".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, plain.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(plain);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "88888888-1111-2222-3333-444444444444";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp
            sendCreateSession(proxy, "gzip-sess", "UUID-GZ", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            // Watch explicitly supplies Accept-Encoding: gzip -> stripped so OkHttp transparently decompresses.
            NsurlSessionArchiveCodec.ArchivedRequest gzipReq = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/gzip-catalog"),
                    "GET",
                    Map.of("Accept-Encoding", "gzip, deflate"),
                    null,
                    30.0,
                    0);
            sendRawDataTask(proxy, "gzip-sess", "UUID-GZ", watchLaunch, 2L, 1L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(gzipReq));
            drainOne(proxy);
            sendResumeTask(proxy, "gzip-sess", "UUID-GZ", watchLaunch, 3L, 1L);
            drainOne(proxy);

            try (NsurlSessionProxySession.OutboundMessage respMsg = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, respMsg.pbType());
                NsurlSessionProxyCodec.DidReceiveResponse drr =
                        NsurlSessionProxyCodec.decodeDidReceiveResponse(respMsg.copyPayload());
                NsurlSessionArchiveCodec.ArchivedHttpResponse httpResp =
                        NsurlSessionArchiveCodec.decodeHttpResponse(drr.response().archiveList());
                assertEquals(200, httpResp.statusCode());
                assertEquals("application/xml", httpResp.mimeType());
                assertNull("OkHttp must strip Content-Encoding after transparent decompression",
                        findHeaderIgnoreCase(httpResp.headers(), "Content-Encoding"));
            }

            ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
            NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("gzip-sess", "UUID-GZ", null, 200L, watchLaunch), 1L);
            while (true) {
                try (NsurlSessionProxySession.OutboundMessage next = awaitOutbound(proxy)) {
                    if (next.pbType() == NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA) {
                        NsurlSessionProxyCodec.DidReceiveData data =
                                NsurlSessionProxyCodec.decodeDidReceiveData(next.copyPayload());
                        reassembled.write(data.receivedData());
                        proxy.onInboundMessage(
                                NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                                true,
                                next.messageUuid(),
                                "GZ-ACK-" + UUID.randomUUID(),
                                "UTunDelivery-Default-Default",
                                200,
                                IdsControlChannelCrypto.PROTECTION_CLASS_D,
                                NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                        new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
                    } else {
                        assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, next.pbType());
                        assertNull(NsurlSessionProxyCodec.decodeTaskCompleted(next.copyPayload()).error());
                        break;
                    }
                }
            }
            assertEquals("gzip", seenGzipAcceptEncoding.get());
            assertArrayEquals("Watch must receive decompressed plaintext XML", plaintextXml, reassembled.toByteArray());

            // Explicit Accept-Encoding: identity is preserved as requested.
            NsurlSessionArchiveCodec.ArchivedRequest idReq = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/identity-catalog"),
                    "GET",
                    Map.of("Accept-Encoding", "identity"),
                    null,
                    30.0,
                    0);
            sendRawDataTask(proxy, "gzip-sess", "UUID-GZ", watchLaunch, 4L, 2L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(idReq));
            drainOne(proxy);
            sendResumeTask(proxy, "gzip-sess", "UUID-GZ", watchLaunch, 5L, 2L);
            drainOne(proxy);
            drainOne(proxy); // DidReceiveResponse
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                NsurlSessionProxyCodec.TaskMessage ackTm2 = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("gzip-sess", "UUID-GZ", null, 200L, watchLaunch), 2L);
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, data.messageUuid(),
                        "ID-ACK", "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm2)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertNull(NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
            }
            assertEquals("identity", seenIdentityAcceptEncoding.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void concurrentMultiTaskStreamingMaintainsStrictMonotonicSequenceAndNeverEmitsAfterCompleted()
            throws Exception {
        final int normalTasks = 4;
        final int cancelTasks = 2;
        final int totalTasks = normalTasks + cancelTasks;
        byte[] payloadBytes = buildXmlPayload(36_000); // 3 chunks per task

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/stream", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/xml");
            exchange.sendResponseHeaders(200, payloadBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(payloadBytes);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "99999999-1111-2222-3333-444444444444";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp
            sendCreateSession(proxy, "conc-sess", "UUID-CONC", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            long inSeq = 2L;
            for (long taskId = 1L; taskId <= totalTasks; taskId++) {
                sendDataTask(proxy, "conc-sess", "UUID-CONC", watchLaunch, inSeq++, taskId, 1L,
                        URI.create("http://127.0.0.1:" + port + "/stream?t=" + taskId));
                drainOne(proxy);
            }
            // Resume all tasks concurrently on the same priority 200
            for (long taskId = 1L; taskId <= totalTasks; taskId++) {
                sendResumeTask(proxy, "conc-sess", "UUID-CONC", watchLaunch, inSeq++, taskId);
            }

            long lastSeq = 0L;
            Set<Long> completedTaskIds = new HashSet<>();
            Set<Long> cancelSent = new HashSet<>();
            Map<Long, ByteArrayOutputStream> bodies = new HashMap<>();
            for (long taskId = 1L; taskId <= totalTasks; taskId++) {
                bodies.put(taskId, new ByteArrayOutputStream());
            }

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (completedTaskIds.size() < totalTasks) {
                assertTrue("Timed out waiting for concurrent tasks to complete", System.nanoTime() < deadline);
                NsurlSessionProxySession.OutboundMessage msg = proxy.pollOutbound();
                if (msg == null) {
                    Thread.sleep(2L);
                    continue;
                }
                try (msg) {
                    if (msg.isResponse()) {
                        continue; // ResumeTask echo reply (unsequenced)
                    }
                    int pbType = msg.pbType();
                    if (pbType == NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE) {
                        NsurlSessionProxyCodec.DidReceiveResponse parsed =
                                NsurlSessionProxyCodec.decodeDidReceiveResponse(msg.copyPayload());
                        long tid = parsed.task().taskIdentifier();
                        assertFalse("DidReceiveResponse emitted AFTER TaskCompleted for task " + tid,
                                completedTaskIds.contains(tid));
                        lastSeq = assertMonotonicOutboundSession(
                                parsed.task().session(), proxy.localLaunchUuid(), 200L, lastSeq);
                    } else if (pbType == NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA) {
                        NsurlSessionProxyCodec.DidReceiveData parsed =
                                NsurlSessionProxyCodec.decodeDidReceiveData(msg.copyPayload());
                        long tid = parsed.task().taskIdentifier();
                        assertFalse("DidReceiveData emitted AFTER TaskCompleted for task " + tid,
                                completedTaskIds.contains(tid));
                        lastSeq = assertMonotonicOutboundSession(
                                parsed.task().session(), proxy.localLaunchUuid(), 200L, lastSeq);
                        bodies.get(tid).write(parsed.receivedData());

                        if (tid > normalTasks && cancelSent.add(tid)) {
                            // Race CancelTask against active streaming worker!
                            NsurlSessionProxyCodec.TaskMessage cancelTm = new NsurlSessionProxyCodec.TaskMessage(
                                    new NsurlSessionProxyCodec.SessionMessage(
                                            "conc-sess", "UUID-CONC", inSeq++, 200L, watchLaunch),
                                    tid);
                            proxy.onInboundMessage(
                                    NsurlSessionProxyCodec.TYPE_CANCEL_TASK,
                                    false, null, "CANC-CONC-" + tid, "UTunDelivery-Default-Default",
                                    200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                                    NsurlSessionProxyCodec.encodeCancelTask(
                                            new NsurlSessionProxyCodec.CancelTask(cancelTm)));
                        } else {
                            NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                                    new NsurlSessionProxyCodec.SessionMessage(
                                            "conc-sess", "UUID-CONC", null, 200L, watchLaunch),
                                    tid);
                            proxy.onInboundMessage(
                                    NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                                    true, msg.messageUuid(), "ACK-CONC-" + UUID.randomUUID(),
                                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                                    NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                            new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
                        }
                    } else if (pbType == NsurlSessionProxyCodec.TYPE_TASK_COMPLETED) {
                        NsurlSessionProxyCodec.TaskCompleted parsed =
                                NsurlSessionProxyCodec.decodeTaskCompleted(msg.copyPayload());
                        long tid = parsed.task().taskIdentifier();
                        assertTrue("Duplicate TaskCompleted emitted for task " + tid,
                                completedTaskIds.add(tid));
                        lastSeq = assertMonotonicOutboundSession(
                                parsed.task().session(), proxy.localLaunchUuid(), 200L, lastSeq);
                        if (tid <= normalTasks) {
                            assertNull("Normal streaming task " + tid + " must succeed", parsed.error());
                        } else {
                            assertNotNull("Cancelled task " + tid + " must report error", parsed.error());
                            assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANCELLED),
                                    parsed.error().code());
                        }
                    } else {
                        fail("Unexpected outbound pbType=" + pbType);
                    }
                }
            }

            // Verify zero trailing callbacks arrive after all TaskCompleted messages.
            Thread.sleep(100L);
            assertNull("No outbound callback may ever appear after TaskCompleted", proxy.pollOutbound());
            for (long tid = 1L; tid <= normalTasks; tid++) {
                assertArrayEquals("Reassembled payload mismatch for task " + tid,
                        payloadBytes, bodies.get(tid).toByteArray());
            }
            assertEquals(0, proxy.activeTaskCount());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void cancelTaskMidBodyStreamImmediatelyAbortsBlockedSocketReadAndEmitsSingleCancelled() throws Exception {
        CountDownLatch partialBodyFlushed = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        CountDownLatch callTerminated = new CountDownLatch(1);

        HttpServer stallServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stallServer.setExecutor(Executors.newCachedThreadPool());
        stallServer.createContext("/stall-body", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.sendResponseHeaders(200, 32_768);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(new byte[1024]);
                os.flush();
                partialBodyFlushed.countDown();
                releaseServer.await(15, TimeUnit.SECONDS);
            } catch (IOException | InterruptedException ignored) {
                // Expected when client aborts socket on CancelTask
            }
        });
        stallServer.start();
        int port = stallServer.getAddress().getPort();

        OkHttpClient longTimeoutClient = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .eventListener(new EventListener() {
                    @Override
                    public void callFailed(Call call, IOException ioe) {
                        callTerminated.countDown();
                    }

                    @Override
                    public void callEnd(Call call) {
                        callTerminated.countDown();
                    }
                })
                .build();

        String watchLaunch = "AAAAAAAA-1111-2222-3333-555555555555";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                longTimeoutClient, TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp
            sendCreateSession(proxy, "stall-sess", "UUID-STALL", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);
            sendDataTask(proxy, "stall-sess", "UUID-STALL", watchLaunch, 2L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/stall-body"));
            drainOne(proxy);
            sendResumeTask(proxy, "stall-sess", "UUID-STALL", watchLaunch, 3L, 1L);
            drainOne(proxy);

            // Wait until headers arrived (DidReceiveResponse) and server flushed partial body then stalled.
            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
            }
            assertTrue("Server must flush partial body", partialBodyFlushed.await(5, TimeUnit.SECONDS));
            Thread.sleep(60L); // Let worker block in SocketInputStream.read(...) waiting for full 16 KiB chunk

            long cancelStartNs = System.nanoTime();
            NsurlSessionProxyCodec.TaskMessage cancelTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("stall-sess", "UUID-STALL", 4L, 200L, watchLaunch),
                    1L);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_CANCEL_TASK,
                    false, null, "CANC-BODY", "UTunDelivery-Default-Default",
                    200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeCancelTask(new NsurlSessionProxyCodec.CancelTask(cancelTm)));

            try (NsurlSessionProxySession.OutboundMessage completed = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, completed.pbType());
                NsurlSessionProxyCodec.TaskCompleted tc =
                        NsurlSessionProxyCodec.decodeTaskCompleted(completed.copyPayload());
                assertNotNull(tc.error());
                assertEquals(NsurlSessionProxySession.NSURL_ERROR_DOMAIN, tc.error().domain());
                assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANCELLED), tc.error().code());
            }

            assertTrue("Blocked socket read must be aborted by call.cancel() in < 2s (not 60s readTimeout)",
                    callTerminated.await(2, TimeUnit.SECONDS));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStartNs);
            assertTrue("Mid-body cancel took too long: " + elapsedMs + "ms", elapsedMs < 2_000L);

            releaseServer.countDown();
            Thread.sleep(100L);
            assertNull("Must emit TaskCompleted EXACTLY ONCE after mid-body cancel", proxy.pollOutbound());
            assertEquals(0, proxy.activeTaskCount());
        } finally {
            releaseServer.countDown();
            stallServer.stop(0);
        }
    }

    @Test
    public void dataTaskOnFinishingSessionIsRejectedWithSessionBecameInvalidAndAllowsInvalidation() throws Exception {
        CountDownLatch serverHit = new CountDownLatch(1);
        CountDownLatch allowResponse = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/finishing", exchange -> {
            serverHit.countDown();
            try {
                allowResponse.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "fin".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "BBBBBBBB-1111-2222-3333-555555555555";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp
            sendCreateSession(proxy, "fin-reject", "UUID-FR", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            sendDataTask(proxy, "fin-reject", "UUID-FR", watchLaunch, 2L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/finishing"));
            drainOne(proxy);
            sendResumeTask(proxy, "fin-reject", "UUID-FR", watchLaunch, 3L, 1L);
            drainOne(proxy);
            assertTrue(serverHit.await(5, TimeUnit.SECONDS));

            // Mark session finishing (shouldCancel = false) while task 1 is in flight.
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_INVALIDATE_SESSION,
                    false, null, "INV-FR", "UTunDelivery-Default-Default",
                    200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeInvalidateSession(
                            new NsurlSessionProxyCodec.InvalidateSession(
                                    new NsurlSessionProxyCodec.SessionMessage(
                                            "fin-reject", "UUID-FR", 4L, 200L, watchLaunch),
                                    Boolean.FALSE)));
            Thread.sleep(40L);
            assertNull("Session must stay finishing while task 1 runs", proxy.pollOutbound());

            // Submit a new DataTaskWithRequest (task 2) on the finishing session -> must reject with 1008!
            sendDataTask(proxy, "fin-reject", "UUID-FR", watchLaunch, 5L, 2L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/finishing"));
            try (NsurlSessionProxySession.OutboundMessage rejected = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID, rejected.pbType());
                assertFalse(rejected.isResponse());
                NsurlSessionProxyCodec.SessionBecameInvalid sbi =
                        NsurlSessionProxyCodec.decodeSessionBecameInvalid(rejected.copyPayload());
                assertEquals("fin-reject", sbi.session().sessionIdentifier());
            }
            assertEquals("Rejected task must NOT be inserted into finishing session", 1, proxy.activeTaskCount());

            // Let task 1 finish -> session must complete invalidation cleanly!
            allowResponse.countDown();
            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
            }
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("fin-reject", "UUID-FR", null, 200L, watchLaunch),
                        1L);
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true, data.messageUuid(), "ACK-FR", "UTunDelivery-Default-Default",
                        200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertNull(NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
            }
            try (NsurlSessionProxySession.OutboundMessage inv = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID, inv.pbType());
                assertEquals("fin-reject",
                        NsurlSessionProxyCodec.decodeSessionBecameInvalid(inv.copyPayload())
                                .session().sessionIdentifier());
            }
            assertEquals(0, proxy.activeTaskCount());
            assertEquals(0, proxy.activeSessionCount());
        } finally {
            allowResponse.countDown();
            server.stop(0);
        }
    }

    @Test
    public void nonAsciiRequestHeaderOversizedContentTypeAnd307RedirectUploadBodyPreservation() throws Exception {
        AtomicReference<String> seenSmartQuoteHeader = new AtomicReference<>("UNSET");
        AtomicReference<String> seenDelHeader = new AtomicReference<>("UNSET");
        AtomicReference<String> seenCleanHeader = new AtomicReference<>();
        AtomicReference<String> redir307TargetMethod = new AtomicReference<>();
        AtomicReference<byte[]> redir307TargetBody = new AtomicReference<>();

        String oversizedContentType = "application/" + "a".repeat(20_000) + "; charset=" + "b".repeat(20_000);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/headers-ct", exchange -> {
            seenSmartQuoteHeader.set(exchange.getRequestHeaders().getFirst("X-Device-Name"));
            seenDelHeader.set(exchange.getRequestHeaders().getFirst("X-Del-Test"));
            seenCleanHeader.set(exchange.getRequestHeaders().getFirst("X-Clean-Header"));
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", oversizedContentType);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/redir-307", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Location", "/redir-307-target");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.createContext("/redir-307-target", exchange -> {
            redir307TargetMethod.set(exchange.getRequestMethod());
            redir307TargetBody.set(exchange.getRequestBody().readAllBytes());
            byte[] body = "preserved".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "CCCCCCCC-1111-2222-3333-555555555555";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp
            sendCreateSession(proxy, "edge-sess", "UUID-EDGE", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            // 1. Non-ASCII ("Watch’s Name") and DEL (0x7F) request headers skipped safely;
            //    oversized Content-Type (> 16 KiB) mimeType & charset capped to null without crashing.
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Device-Name", "Watch\u2019s Name");
            headers.put("X-Del-Test", "bad\u007fchar");
            headers.put("X-Tab-Allowed", "tab\tvalue");
            headers.put("X-Clean-Header", "ascii-ok-value");
            NsurlSessionArchiveCodec.ArchivedRequest hdrReq = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/headers-ct"),
                    "GET",
                    headers,
                    null,
                    30.0,
                    0);
            sendRawDataTask(proxy, "edge-sess", "UUID-EDGE", watchLaunch, 2L, 1L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(hdrReq));
            drainOne(proxy);
            sendResumeTask(proxy, "edge-sess", "UUID-EDGE", watchLaunch, 3L, 1L);
            drainOne(proxy);

            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
                NsurlSessionProxyCodec.DidReceiveResponse parsed =
                        NsurlSessionProxyCodec.decodeDidReceiveResponse(resp.copyPayload());
                NsurlSessionArchiveCodec.ArchivedHttpResponse httpResp =
                        NsurlSessionArchiveCodec.decodeHttpResponse(parsed.response().archiveList());
                assertEquals(200, httpResp.statusCode());
                assertNull("Oversized mimeType must be capped to null", httpResp.mimeType());
                assertNull("Oversized charset must be capped to null", httpResp.textEncodingName());
            }
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("edge-sess", "UUID-EDGE", null, 200L, watchLaunch),
                        1L);
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, data.messageUuid(),
                        "HDR-ACK", "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertNull("Non-ASCII header / oversized Content-Type must not fail task",
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
            }
            assertNull("Non-ASCII request header must be skipped", seenSmartQuoteHeader.get());
            assertNull("DEL request header must be skipped", seenDelHeader.get());
            assertEquals("ascii-ok-value", seenCleanHeader.get());

            // 2. 307 redirect preserves UploadBodyData POST body
            NsurlSessionArchiveCodec.ArchivedRequest post307 = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/redir-307"),
                    "POST",
                    Map.of("Content-Type", "application/octet-stream"),
                    null,
                    30.0,
                    0);
            sendRawDataTask(proxy, "edge-sess", "UUID-EDGE", watchLaunch, 4L, 2L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(post307));
            drainOne(proxy);

            byte[] uploadBytes = "uploaded-307-body-payload".getBytes(StandardCharsets.UTF_8);
            NsurlSessionProxyCodec.TaskMessage upTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("edge-sess", "UUID-EDGE", 5L, 200L, watchLaunch), 2L);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_UPLOAD_BODY_DATA,
                    false, null, "UP-307", "UTunDelivery-Default-Default",
                    200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeUploadBodyData(
                            new NsurlSessionProxyCodec.UploadBodyData(upTm, uploadBytes)));
            drainOne(proxy); // UploadBodyData reply

            sendResumeTask(proxy, "edge-sess", "UUID-EDGE", watchLaunch, 6L, 2L);
            drainOne(proxy); // ResumeTask reply
            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
            }
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, data.messageUuid(),
                        "R307-ACK", "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(upTm)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertNull("307 redirected POST upload must succeed",
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
            }
            assertEquals("POST", redir307TargetMethod.get());
            assertArrayEquals("307 redirect must preserve UploadBodyData body",
                    uploadBytes, redir307TargetBody.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void fullOutboundQueueFailsFastInsteadOfWaitingForReplyTimeout() throws Exception {
        String watchLaunch = "DDDDDDDD-1111-2222-3333-555555555555";
        // Use a long 30s reply timeout; queue-full must fail fast in < 2s instead of waiting 30s!
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 30_000L, null)) {
            // StartedUp already occupies slot 1 of 512.
            byte[] bgCfg = encodeSessionConfigArchive("qfull", true, false, Map.of());
            sendCreateSessionWithConfig(proxy, "qfull", "UUID-QF", watchLaunch, 1L, bgCfg, false, true, false, false);
            // Slot 2 = CreateSession reply. Create task 1 (slot 3 = DataTaskWithRequestReply).
            sendDataTask(proxy, "qfull", "UUID-QF", watchLaunch, 2L, 1L, 1L,
                    URI.create("http://127.0.0.1:1/never-dialed"));

            // Fill remaining 509 slots (total 512) with duplicate CreateSession echo replies without polling.
            long seq = 3L;
            for (int i = 0; i < 509; i++) {
                sendCreateSessionWithConfig(proxy, "qfull", "UUID-QF", watchLaunch, seq++, bgCfg, false, true, false, false);
            }

            // Now ResumeTask triggers WillSendRequest (expectsPeerResponse=true) while outboundQueue is at 512!
            long startNs = System.nanoTime();
            sendResumeTask(proxy, "qfull", "UUID-QF", watchLaunch, seq++, 1L);

            // Worker must fail fast with NSURL_ERROR_RESOURCE_UNAVAILABLE and remove task 1 well under 2s!
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (proxy.activeTaskCount() > 0 && System.nanoTime() < deadline) {
                Thread.sleep(10L);
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            assertEquals("Full outbound queue must fail fast without hanging for 30s timeout",
                    0, proxy.activeTaskCount());
            assertTrue("Queue-full fail-fast took too long: " + elapsedMs + "ms", elapsedMs < 2_000L);
        }
    }

    @Test
    public void nonBackgroundSessionSkipsWillSendRequestEvenWhenDelegateFlagTrueAndBackgroundSessionInvokesIt()
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/ok", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "12121212-3434-5656-7878-909090909090";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, null)) {
            drainOne(proxy); // StartedUp

            // 1. Non-background session with watchOS 5 omitted delegate flags (delegateImplementsWillSendRequest defaults true):
            //    MUST skip WillSendRequest (1002) and go straight to DidReceiveResponse (1003)!
            byte[] fgCfg = encodeSessionConfigArchive("fg-sess", false, true, Map.of());
            byte[] fgCreate = NsurlSessionProxyCodec.encodeCreateSession(
                    new NsurlSessionProxyCodec.CreateSession(
                            new NsurlSessionProxyCodec.SessionMessage("fg-sess", "UUID-FG", 1L, 200L, watchLaunch),
                            fgCfg, null, null, null, null, null, null));
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, false, null, "FG-1",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D, fgCreate);
            drainOne(proxy); // CreateSession reply

            sendDataTask(proxy, "fg-sess", "UUID-FG", watchLaunch, 2L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/ok"));
            drainOne(proxy); // DataTaskWithRequestReply
            sendResumeTask(proxy, "fg-sess", "UUID-FG", watchLaunch, 3L, 1L);
            drainOne(proxy); // ResumeTask reply

            try (NsurlSessionProxySession.OutboundMessage next = awaitOutbound(proxy)) {
                assertEquals("Non-background session must skip WillSendRequest (1002) and emit DidReceiveResponse",
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, next.pbType());
                assertFalse("ignoreDidReceiveResponseDisposition=true must not wait for disposition reply",
                        next.expectsPeerResponse());
            }
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("fg-sess", "UUID-FG", null, 200L, watchLaunch), 1L);
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, data.messageUuid(),
                        "FG-DATA-ACK", "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertNull(NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
            }

            // 2. Background session (_allowsRetryForBackgroundDataTasks=true) with omitted delegate flags:
            //    MUST send WillSendRequest (1002)!
            byte[] bgRetryCfg = encodeSessionConfigArchiveWithCustomFlag(
                    "bg-retry", "_allowsRetryForBackgroundDataTasks", true, true);
            byte[] bgCreate = NsurlSessionProxyCodec.encodeCreateSession(
                    new NsurlSessionProxyCodec.CreateSession(
                            new NsurlSessionProxyCodec.SessionMessage("bg-retry", "UUID-BG", 4L, 200L, watchLaunch),
                            bgRetryCfg, null, null, null, null, null, null));
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, false, null, "BG-1",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D, bgCreate);
            drainOne(proxy);

            sendDataTask(proxy, "bg-retry", "UUID-BG", watchLaunch, 5L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/ok"));
            drainOne(proxy);
            sendResumeTask(proxy, "bg-retry", "UUID-BG", watchLaunch, 6L, 1L);
            drainOne(proxy);

            try (NsurlSessionProxySession.OutboundMessage wsr = awaitOutbound(proxy)) {
                assertEquals("Background session (_allowsRetryForBackgroundDataTasks) must send WillSendRequest",
                        NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST, wsr.pbType());
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST, true, wsr.messageUuid(),
                        "BG-WSR-ACK", "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D, wsr.copyPayload());
            }
            drainOne(proxy); // DidReceiveResponse
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("bg-retry", "UUID-BG", null, 200L, watchLaunch), 1L);
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, data.messageUuid(),
                        "BG-DATA-ACK", "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertNull(NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void replyTimeoutUsesAppleTwoTPlusFiveFormulaClampedAndChunkSizeFitsSingleOtrFrame() {
        // Apple nsurlsessiond internal reply timer: 2 * _IDSMessageTimeout + 5 seconds, clamped [15s, 180s].
        assertEquals(105_000L, NsurlSessionProxySession.DEFAULT_REPLY_TIMEOUT_MS);
        assertEquals(105_000L, NsurlSessionProxySession.computeReplyTimeoutMs(0L));
        assertEquals(105_000L, NsurlSessionProxySession.computeReplyTimeoutMs(50L));
        assertEquals(15_000L, NsurlSessionProxySession.computeReplyTimeoutMs(1L));
        assertEquals(15_000L, NsurlSessionProxySession.computeReplyTimeoutMs(5L));
        assertEquals(25_000L, NsurlSessionProxySession.computeReplyTimeoutMs(10L));
        assertEquals(180_000L, NsurlSessionProxySession.computeReplyTimeoutMs(90L));
        assertEquals(180_000L, NsurlSessionProxySession.computeReplyTimeoutMs(120L));
        assertEquals(180_000L, NsurlSessionProxySession.computeReplyTimeoutMs(Long.MAX_VALUE));

        // 6 KiB chunk must fit cleanly inside one unfragmented 0x18 frame (< FRAGMENT_FRAME_LIMIT = 8000).
        assertEquals(6_144, NsurlSessionProxySession.CHUNK_SIZE_BYTES);
        NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                new NsurlSessionProxyCodec.SessionMessage(
                        "com.apple.mobileassetd.background.softwareupdate",
                        "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE",
                        999L,
                        200L,
                        "11111111-2222-3333-4444-555555555555"),
                12L);
        byte[] pbPayload = NsurlSessionProxyCodec.encodeDidReceiveData(
                new NsurlSessionProxyCodec.DidReceiveData(tm, new byte[NsurlSessionProxySession.CHUNK_SIZE_BYTES]));
        IdsSocketPairCodec.ProtobufMessage frame = new IdsSocketPairCodec.ProtobufMessage(
                100L,
                1,
                IdsSocketPairCodec.FLAG_HAS_TOPIC | IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE,
                null,
                "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE",
                NsurlSessionProxySession.TOPIC,
                NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                false,
                pbPayload,
                null);
        try {
            byte[] encoded = IdsSocketPairCodec.encodeProtobuf(frame);
            assertTrue("6 KiB DidReceiveData frame (" + encoded.length + " B) must stay under FRAGMENT_FRAME_LIMIT ("
                            + IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT + " B)",
                    encoded.length <= IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT);
        } finally {
            frame.destroy();
        }
    }

    @Test
    public void strictLanePriorityBindingConcurrentSessionsSameIdentifierDuplicateCreateAndNullTaskSeqReuse()
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/echo", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "34343434-5656-7878-9090-ABABABABABAB";
        List<String> logs = new CopyOnWriteArrayList<>();
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, logs::add)) {
            drainOne(proxy); // StartedUp

            // 1. Two concurrent sessions sharing sessionIdentifier="shared-id" with distinct uuidStrings:
            //    Session A on prio=200 (even if arriving on mismatched Urgent lane -> bound to Default/200!)
            //    Session B on prio=300 (Urgent/300). Neither may cancel the other!
            byte[] createA = NsurlSessionProxyCodec.encodeCreateSession(
                    NsurlSessionProxyCodec.CreateSession.of(
                            new NsurlSessionProxyCodec.SessionMessage("shared-id", "UUID-A", 1L, 200L, watchLaunch),
                            null, false, false, false, false, false, false));
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, false, null, "CSA-1",
                    "UTunDelivery-Default-Urgent", 300, IdsControlChannelCrypto.PROTECTION_CLASS_D, createA);
            try (NsurlSessionProxySession.OutboundMessage replyA = awaitOutbound(proxy)) {
                assertEquals("prio=200 must bind to Default lane even when inbound lane mismatched",
                        "UTunDelivery-Default-Default", replyA.laneName());
                assertEquals(200, replyA.idsPriority());
            }

            byte[] createB = NsurlSessionProxyCodec.encodeCreateSession(
                    NsurlSessionProxyCodec.CreateSession.of(
                            new NsurlSessionProxyCodec.SessionMessage("shared-id", "UUID-B", 1L, 300L, watchLaunch),
                            null, false, false, false, false, false, false));
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, false, null, "CSB-1",
                    "UTunDelivery-Default-Urgent", 300, IdsControlChannelCrypto.PROTECTION_CLASS_D, createB);
            try (NsurlSessionProxySession.OutboundMessage replyB = awaitOutbound(proxy)) {
                assertEquals("UTunDelivery-Default-Urgent", replyB.laneName());
                assertEquals(300, replyB.idsPriority());
            }
            assertEquals("Concurrent sessions with distinct uuidString must coexist", 2, proxy.activeSessionCount());

            // 2. Duplicate CreateSession with IDENTICAL (sessionIdentifier, uuidString) AND SAME seq=1:
            //    Must NOT be rejected on sequenceNumber and must safely re-echo CreateSessionReply!
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, false, null, "CSA-1-RETRY",
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D, createA);
            try (NsurlSessionProxySession.OutboundMessage retryReply = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_CREATE_SESSION, retryReply.pbType());
                assertTrue(retryReply.isResponse());
                assertEquals("CSA-1-RETRY", retryReply.peerResponseIdentifier());
                assertEquals("UTunDelivery-Default-Default", retryReply.laneName());
                assertEquals(200, retryReply.idsPriority());
            }
            assertEquals(2, proxy.activeSessionCount());

            // 3. Task on Session A with taskSequenceNumber == null -> completes, then REUSES taskId=1 with null taskSeq!
            NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/echo"), "GET", Map.of(), null, 30.0, 0);
            byte[] reqArchive = NsurlSessionArchiveCodec.encodeRequest(req);
            long seqA = 2L;
            for (int run = 1; run <= 2; run++) {
                NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("shared-id", "UUID-A", seqA++, 200L, watchLaunch),
                        1L);
                byte[] dtPayload = NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                        new NsurlSessionProxyCodec.DataTaskWithRequest(
                                tm,
                                new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                                new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                                null)); // Watch omitted taskSequenceNumber!
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST, false, null,
                        "DT-NULL-" + run, "UTunDelivery-Default-Urgent", 300,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D, dtPayload);
                try (NsurlSessionProxySession.OutboundMessage dtReply = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST, dtReply.pbType());
                    assertEquals("UTunDelivery-Default-Default", dtReply.laneName());
                    assertEquals(200, dtReply.idsPriority());
                    NsurlSessionProxyCodec.DataTaskWithRequestReply parsed =
                            NsurlSessionProxyCodec.decodeDataTaskWithRequestReply(dtReply.copyPayload());
                    assertNull(parsed.task().session().sequenceNumber());
                    assertNull(parsed.task().session().idsPriority());
                    assertNull(parsed.task().session().launchUUID());
                }

                sendResumeTask(proxy, "shared-id", "UUID-A", watchLaunch, seqA++, 1L);
                drainOne(proxy); // ResumeTask echo
                try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
                    assertEquals("UTunDelivery-Default-Default", resp.laneName());
                    assertEquals(200, resp.idsPriority());
                }
                try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                    assertEquals("UTunDelivery-Default-Default", data.laneName());
                    assertEquals(200, data.idsPriority());
                    NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                            new NsurlSessionProxyCodec.SessionMessage("shared-id", "UUID-A", null, 200L, watchLaunch), 1L);
                    proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, data.messageUuid(),
                            "ACK-NULL-" + run, "UTunDelivery-Default-Default", 200,
                            IdsControlChannelCrypto.PROTECTION_CLASS_D,
                            NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                    new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
                }
                try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                    assertEquals("UTunDelivery-Default-Default", tc.laneName());
                    assertEquals(200, tc.idsPriority());
                    assertNull("Null taskSeq reuse run " + run + " must succeed",
                            NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
                }
            }

            // 4. Session B is STILL alive on prio=300 / Urgent lane!
            NsurlSessionProxyCodec.TaskMessage tmB = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("shared-id", "UUID-B", 2L, 300L, watchLaunch), 1L);
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST, false, null, "DT-B",
                    "UTunDelivery-Default-Urgent", 300, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                            new NsurlSessionProxyCodec.DataTaskWithRequest(
                                    tmB,
                                    new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                                    new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                                    1L)));
            try (NsurlSessionProxySession.OutboundMessage dtB = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST, dtB.pbType());
                assertEquals("UTunDelivery-Default-Urgent", dtB.laneName());
                assertEquals(300, dtB.idsPriority());
            }

            String joinedLogs = String.join("\n", logs);
            assertTrue("Must assign distinct sessionTags s1 and s2",
                    joinedLogs.contains("CreateSession s1 ") && joinedLogs.contains("CreateSession s2 "));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void diagnosticLogsEmitStagePbTypeSessionTagOriginAndUnmatchedMismatchedRepliesWithoutPii()
            throws Exception {
        String secretPath = "/very-secret-path-XYZ";
        String secretQuery = "SECRET_QUERY_TOKEN_42";
        String secretHeader = "Bearer SECRET_HEADER_99";
        String secretSessionId = "com.apple.secret.session.diag";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext(secretPath, exchange -> {
            byte[] body = "payload".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        String watchLaunch = "56565656-7878-9090-1212-343434343434";
        List<String> logs = new CopyOnWriteArrayList<>();
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 150L, logs::add)) {
            drainOne(proxy); // StartedUp

            sendCreateSession(proxy, secretSessionId, "UUID-DIAG", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            // 1. Trigger TimeoutException -> -997 on DidReceiveData (1006)
            NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + secretPath + "?token=" + secretQuery),
                    "GET",
                    Map.of("Authorization", secretHeader),
                    null,
                    30.0,
                    0);
            sendRawDataTask(proxy, secretSessionId, "UUID-DIAG", watchLaunch, 2L, 11L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(req));
            drainOne(proxy);
            sendResumeTask(proxy, secretSessionId, "UUID-DIAG", watchLaunch, 3L, 11L);
            drainOne(proxy);
            drainOne(proxy); // DidReceiveResponse
            drainOne(proxy); // DidReceiveData -> no reply, times out in 150ms
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertEquals(
                        Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_BACKGROUND_SESSION_WAS_DISCONNECTED),
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error().code());
            }

            // 2. Unmatched callback reply -> logged cleanly with 8-char prefix only
            String unknownCorrUuid = "DEAD1234-5678-90AB-CDEF-112233445566";
            proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, true, unknownCorrUuid,
                    "UNMATCHED-MSG", "UTunDelivery-Default-Default", 200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D, new byte[0]);

            // 3. Mismatched callback reply pbType -> triggers ExecutionException -> -997 with stage & cause logged!
            sendRawDataTask(proxy, secretSessionId, "UUID-DIAG", watchLaunch, 4L, 12L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(req));
            drainOne(proxy);
            sendResumeTask(proxy, secretSessionId, "UUID-DIAG", watchLaunch, 5L, 12L);
            drainOne(proxy);
            drainOne(proxy); // DidReceiveResponse
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                // Reply with wrong pbType (1003 instead of 1006)!
                proxy.onInboundMessage(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, true, data.messageUuid(),
                        "MISMATCH-MSG", "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D, new byte[0]);
            }
            try (NsurlSessionProxySession.OutboundMessage tc2 = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc2.pbType());
                assertEquals(
                        Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_BACKGROUND_SESSION_WAS_DISCONNECTED),
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc2.copyPayload()).error().code());
            }

            String joined = String.join("\n", logs);
            assertTrue("Timeout log must include sessionTag/taskId/pbType/stage/lane/prio/timeoutMs",
                    joined.contains("callback timeout s1 taskId=11 pbType=1006 stage=DidReceiveData")
                            && joined.contains("lane=UTunDelivery-Default-Default prio=200 timeoutMs=150 cause=TimeoutException"));
            assertTrue("TaskCompleted log must include sessionTag, origin, code=-997, stage=DidReceiveData",
                    joined.contains("TaskCompleted s1 taskId=11 origin=http://127.0.0.1:" + port
                            + " domain=NSURLErrorDomain code=-997 stage=DidReceiveData"));
            assertTrue("Unmatched reply must be logged with 8-char prefix",
                    joined.contains("unmatched callback reply pbType=1006 corr=DEAD1234"));
            assertTrue("Mismatched reply must be logged with expected/actual pbType",
                    joined.contains("mismatched callback reply s1 taskId=12 expectedPbType=1006 actualPbType=1003"));
            assertTrue("ExecutionException must be logged before -997",
                    joined.contains("callback execution failure s1 taskId=12 pbType=1006 stage=DidReceiveData"));

            // Strict PII-free assertions:
            assertFalse("Logs must never leak path", joined.contains(secretPath));
            assertFalse("Logs must never leak query", joined.contains(secretQuery));
            assertFalse("Logs must never leak Authorization header", joined.contains(secretHeader));
            assertFalse("Logs must never leak sessionIdentifier", joined.contains(secretSessionId));
            assertFalse("Logs must never leak full correlation UUID", joined.contains(unknownCorrUuid));
            assertFalse("Logs must never leak watch launchUUID", joined.contains(watchLaunch));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void replacingActiveNullTaskSeqTaskCancelsPriorTaskSanitizesCorrPrefixAndAlignsLanePriority()
            throws Exception {
        // 1. Unit-check corrPrefix interior control-char sanitization (prevents log newline injection).
        assertEquals("AAFAKE", NsurlSessionProxySession.corrPrefix("AA\nFAKE"));
        assertEquals("AAFAKE12", NsurlSessionProxySession.corrPrefix("aa\r\nfake\t123456"));
        assertEquals("ABCD-123", NsurlSessionProxySession.corrPrefix("  ab\0cd-123456  "));
        assertEquals("none", NsurlSessionProxySession.corrPrefix("\r\n\t"));
        assertEquals("none", NsurlSessionProxySession.corrPrefix("!!!\n!!!"));

        CountDownLatch serverHit = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        CountDownLatch firstCallTerminated = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/stall", exchange -> {
            serverHit.countDown();
            try {
                releaseServer.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "late".getBytes(StandardCharsets.UTF_8);
            try {
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            } catch (IOException ignored) {
                // Expected when prior task is cancelled on replacement.
            }
        });
        server.createContext("/ok", exchange -> {
            byte[] body = "replaced-ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        OkHttpClient client = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .eventListener(new EventListener() {
                    @Override
                    public void callFailed(Call call, IOException ioe) {
                        if (call.request().url().encodedPath().equals("/stall")) {
                            firstCallTerminated.countDown();
                        }
                    }

                    @Override
                    public void callEnd(Call call) {
                        if (call.request().url().encodedPath().equals("/stall")) {
                            firstCallTerminated.countDown();
                        }
                    }
                })
                .build();

        String watchLaunch = "78787878-9090-1212-3434-565656565656";
        List<String> logs = new CopyOnWriteArrayList<>();
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                client, TEST_LOOPBACK_POLICY, 5_000L, logs::add)) {
            drainOne(proxy); // StartedUp
            sendCreateSession(proxy, "null-replace", "UUID-NR", watchLaunch, 1L, false, false, false, false);
            drainOne(proxy);

            // 2. Create active taskId=1 with taskSequenceNumber == null and resume it so it's in flight on /stall.
            byte[] stallArchive = NsurlSessionArchiveCodec.encodeRequest(
                    new NsurlSessionArchiveCodec.ArchivedRequest(
                            URI.create("http://127.0.0.1:" + port + "/stall"), "GET", Map.of(), null, 30.0, 0));
            NsurlSessionProxyCodec.TaskMessage tmNull = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("null-replace", "UUID-NR", 2L, 200L, watchLaunch), 1L);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                    false,
                    null,
                    "DT-NULL-ACTIVE",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                            new NsurlSessionProxyCodec.DataTaskWithRequest(
                                    tmNull,
                                    new NsurlSessionProxyCodec.ProxyRequest(stallArchive),
                                    new NsurlSessionProxyCodec.ProxyRequest(stallArchive),
                                    null)));
            drainOne(proxy); // DataTaskWithRequestReply for null-taskSeq task
            sendResumeTask(proxy, "null-replace", "UUID-NR", watchLaunch, 3L, 1L);
            drainOne(proxy); // ResumeTask echo
            assertTrue("First task must hit /stall server", serverHit.await(5, TimeUnit.SECONDS));

            // Replace the SAME taskId=1 with a non-null taskSequenceNumber=1L -> MUST cancel prior task (-999)!
            sendDataTask(proxy, "null-replace", "UUID-NR", watchLaunch, 4L, 1L, 1L,
                    URI.create("http://127.0.0.1:" + port + "/ok"));

            boolean sawPriorCancelled = false;
            boolean sawReplacementReply = false;
            for (int i = 0; i < 2; i++) {
                try (NsurlSessionProxySession.OutboundMessage out = awaitOutbound(proxy)) {
                    if (out.pbType() == NsurlSessionProxyCodec.TYPE_TASK_COMPLETED) {
                        NsurlSessionProxyCodec.TaskCompleted tc =
                                NsurlSessionProxyCodec.decodeTaskCompleted(out.copyPayload());
                        assertEquals(Long.valueOf(1L), tc.task().taskIdentifier());
                        assertNotNull("Replaced null-taskSeq task must complete with -999 cancelled", tc.error());
                        assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_CANCELLED), tc.error().code());
                        sawPriorCancelled = true;
                    } else if (out.pbType() == NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST && out.isResponse()) {
                        sawReplacementReply = true;
                    } else {
                        fail("Unexpected outbound pbType=" + out.pbType() + " resp=" + out.isResponse());
                    }
                }
            }
            assertTrue("Prior active task (taskSeq=null) must be cancelled with -999", sawPriorCancelled);
            assertTrue("Replacement DataTaskWithRequestReply must be emitted", sawReplacementReply);
            assertTrue("Prior HTTP call must be aborted promptly via call.cancel()",
                    firstCallTerminated.await(2, TimeUnit.SECONDS));

            // Replacement task completes normally on /ok.
            sendResumeTask(proxy, "null-replace", "UUID-NR", watchLaunch, 5L, 1L);
            drainOne(proxy); // ResumeTask echo
            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
            }
            try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                NsurlSessionProxyCodec.DidReceiveData parsed =
                        NsurlSessionProxyCodec.decodeDidReceiveData(data.copyPayload());
                assertEquals("replaced-ok", new String(parsed.receivedData(), StandardCharsets.UTF_8));
                NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("null-replace", "UUID-NR", null, 200L, watchLaunch), 1L);
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true,
                        data.messageUuid(),
                        "ACK-REPL",
                        "UTunDelivery-Default-Default",
                        200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertNull("Replacement task must succeed",
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload()).error());
            }
            assertEquals(0, proxy.activeTaskCount());

            // 3. Inbound unmatched reply with crafted newline in peerResponseIdentifier must not inject newline into logs.
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                    true,
                    "AA\nFAKE",
                    "MSG\r\nINJ",
                    "UTunDelivery-Default-Default",
                    200,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    new byte[0]);
            assertTrue("Unmatched reply log must sanitize newline in corrPrefix",
                    logs.stream().anyMatch(line -> line.contains("unmatched callback reply pbType=1006 corr=AAFAKE")
                            && line.indexOf('\n') < 0
                            && line.indexOf('\r') < 0));

            // 4. Priority alignment when BOTH sm.idsPriority and inboundPriority are absent:
            //    handleCreateSession dedup and acceptInboundSessionMessage must both resolve prio=300 from Urgent lane.
            byte[] createUrgentSeq10 = NsurlSessionProxyCodec.encodeCreateSession(
                    NsurlSessionProxyCodec.CreateSession.of(
                            new NsurlSessionProxyCodec.SessionMessage("lane-prio-sess", "UUID-LP", 10L, null, watchLaunch),
                            null, false, false, false, false, false, false));
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                    false,
                    null,
                    "LP-10",
                    "UTunDelivery-Default-Urgent",
                    -1,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    createUrgentSeq10);
            try (NsurlSessionProxySession.OutboundMessage rep10 = awaitOutbound(proxy)) {
                assertEquals("UTunDelivery-Default-Urgent", rep10.laneName());
                assertEquals(300, rep10.idsPriority());
            }

            // Dedup CreateSession with seq=12 advances incomingSeqByPriority[300] to 12.
            byte[] createUrgentSeq12 = NsurlSessionProxyCodec.encodeCreateSession(
                    NsurlSessionProxyCodec.CreateSession.of(
                            new NsurlSessionProxyCodec.SessionMessage("lane-prio-sess", "UUID-LP", 12L, null, watchLaunch),
                            null, false, false, false, false, false, false));
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                    false,
                    null,
                    "LP-12",
                    "UTunDelivery-Default-Urgent",
                    -1,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    createUrgentSeq12);
            drainOne(proxy); // dedup CreateSessionReply

            // Stale DataTaskWithRequest with seq=11 (idsPriority=null, inboundPriority=-1) on Urgent lane
            // MUST be rejected on prio=300 (not accepted under prio=200)!
            byte[] okArchive = NsurlSessionArchiveCodec.encodeRequest(
                    new NsurlSessionArchiveCodec.ArchivedRequest(
                            URI.create("http://127.0.0.1:" + port + "/ok"), "GET", Map.of(), null, 30.0, 0));
            NsurlSessionProxyCodec.TaskMessage staleTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("lane-prio-sess", "UUID-LP", 11L, null, watchLaunch), 1L);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                    false,
                    null,
                    "LP-STALE-11",
                    "UTunDelivery-Default-Urgent",
                    -1,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                            new NsurlSessionProxyCodec.DataTaskWithRequest(
                                    staleTm,
                                    new NsurlSessionProxyCodec.ProxyRequest(okArchive),
                                    new NsurlSessionProxyCodec.ProxyRequest(okArchive),
                                    1L)));
            assertNull("Stale seq=11 on Urgent lane (absent msg/wire prio) must be dropped on prio=300",
                    proxy.pollOutbound());
            assertTrue("Drop log must report out-of-order sequence on prio=300",
                    logs.stream().anyMatch(line -> line.contains("dropped out-of-order sequence prio=300")));

            // Fresh seq=13 on Urgent lane (idsPriority=null, inboundPriority=-1) succeeds on prio=300.
            NsurlSessionProxyCodec.TaskMessage freshTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("lane-prio-sess", "UUID-LP", 13L, null, watchLaunch), 1L);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                    false,
                    null,
                    "LP-FRESH-13",
                    "UTunDelivery-Default-Urgent",
                    -1,
                    IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                            new NsurlSessionProxyCodec.DataTaskWithRequest(
                                    freshTm,
                                    new NsurlSessionProxyCodec.ProxyRequest(okArchive),
                                    new NsurlSessionProxyCodec.ProxyRequest(okArchive),
                                    1L)));
            try (NsurlSessionProxySession.OutboundMessage freshReply = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST, freshReply.pbType());
                assertEquals("UTunDelivery-Default-Urgent", freshReply.laneName());
                assertEquals(300, freshReply.idsPriority());
            }
        } finally {
            releaseServer.countDown();
            server.stop(0);
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static NsurlSessionProxySession.OutboundMessage awaitOutbound(NsurlSessionProxySession proxy)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            NsurlSessionProxySession.OutboundMessage msg = proxy.pollOutbound();
            if (msg != null) {
                return msg;
            }
            Thread.sleep(5L);
        }
        fail("Timed out waiting for outbound NsurlSessionProxySession message");
        return null;
    }

    private static void drainOne(NsurlSessionProxySession proxy) throws InterruptedException {
        try (NsurlSessionProxySession.OutboundMessage msg = awaitOutbound(proxy)) {
            assertNotNull(msg);
        }
    }

    private static long assertMonotonicOutboundSession(
            NsurlSessionProxyCodec.SessionMessage sm,
            String expectedLocalLaunch,
            long expectedPriority,
            long previousSeq) {
        assertNotNull(sm);
        assertEquals(expectedLocalLaunch, sm.launchUUID());
        assertEquals(Long.valueOf(expectedPriority), sm.idsPriority());
        assertNotNull("Outbound non-reply must carry sequenceNumber", sm.sequenceNumber());
        assertTrue("Outbound sequenceNumber must be strictly monotonic",
                sm.sequenceNumber() > previousSeq);
        return sm.sequenceNumber();
    }

    private static void sendCreateSession(
            NsurlSessionProxySession proxy,
            String sessionId,
            String uuidString,
            String launchUuid,
            long seq,
            boolean supportsRedirects,
            boolean willSend,
            boolean willRedirect,
            boolean didReceiveResponse) {
        sendCreateSessionWithConfig(
                proxy, sessionId, uuidString, launchUuid, seq, null,
                supportsRedirects, willSend, willRedirect, didReceiveResponse);
    }

    private static void sendCreateSessionWithConfig(
            NsurlSessionProxySession proxy,
            String sessionId,
            String uuidString,
            String launchUuid,
            long seq,
            byte[] configArchive,
            boolean supportsRedirects,
            boolean willSend,
            boolean willRedirect,
            boolean didReceiveResponse) {
        NsurlSessionProxyCodec.SessionMessage sm = new NsurlSessionProxyCodec.SessionMessage(
                sessionId, uuidString, seq, 200L, launchUuid);
        byte[] payload = NsurlSessionProxyCodec.encodeCreateSession(
                NsurlSessionProxyCodec.CreateSession.of(
                        sm, configArchive, supportsRedirects, willSend, false, false, willRedirect, didReceiveResponse));
        proxy.onInboundMessage(
                NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                false,
                null,
                "CS-" + seq + "-" + UUID.randomUUID(),
                "UTunDelivery-Default-Default",
                200,
                IdsControlChannelCrypto.PROTECTION_CLASS_D,
                payload);
    }

    private static void sendDataTask(
            NsurlSessionProxySession proxy,
            String sessionId,
            String uuidString,
            String launchUuid,
            long seq,
            long taskId,
            long taskSeq,
            URI url) {
        NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                url, "GET", Map.of(), null, 30.0, 0);
        sendRawDataTask(proxy, sessionId, uuidString, launchUuid, seq, taskId, taskSeq,
                NsurlSessionArchiveCodec.encodeRequest(req));
    }

    private static void sendRawDataTask(
            NsurlSessionProxySession proxy,
            String sessionId,
            String uuidString,
            String launchUuid,
            long seq,
            long taskId,
            long taskSeq,
            byte[] reqArchive) {
        NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                new NsurlSessionProxyCodec.SessionMessage(sessionId, uuidString, seq, 200L, launchUuid),
                taskId);
        byte[] payload = NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                new NsurlSessionProxyCodec.DataTaskWithRequest(
                        tm,
                        new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                        new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                        taskSeq));
        proxy.onInboundMessage(
                NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                false,
                null,
                "DT-" + seq + "-" + taskId,
                "UTunDelivery-Default-Default",
                200,
                IdsControlChannelCrypto.PROTECTION_CLASS_D,
                payload);
    }

    private static void sendResumeTask(
            NsurlSessionProxySession proxy,
            String sessionId,
            String uuidString,
            String launchUuid,
            long seq,
            long taskId) {
        NsurlSessionProxyCodec.TaskMessage tm = new NsurlSessionProxyCodec.TaskMessage(
                new NsurlSessionProxyCodec.SessionMessage(sessionId, uuidString, seq, 200L, launchUuid),
                taskId);
        byte[] payload = NsurlSessionProxyCodec.encodeResumeTask(
                new NsurlSessionProxyCodec.ResumeTask(tm, null));
        proxy.onInboundMessage(
                NsurlSessionProxyCodec.TYPE_RESUME_TASK,
                false,
                null,
                "RS-" + seq + "-" + taskId,
                "UTunDelivery-Default-Default",
                200,
                IdsControlChannelCrypto.PROTECTION_CLASS_D,
                payload);
    }

    private static byte[] buildXmlPayload(int exactBytes) {
        String header = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><catalog>";
        String footer = "</catalog>";
        StringBuilder sb = new StringBuilder(exactBytes);
        sb.append(header);
        int fill = exactBytes - header.length() - footer.length();
        for (int i = 0; i < fill; i++) {
            sb.append((char) ('A' + (i % 26)));
        }
        sb.append(footer);
        byte[] out = sb.toString().getBytes(StandardCharsets.US_ASCII);
        assertEquals(exactBytes, out.length);
        return out;
    }

    private static byte[] encodeSessionConfigArchive(
            String identifier, boolean discretionary, boolean ignoreDisposition, Map<String, String> additionalHeaders) {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        // index 1 = root config
        objects.add(null);
        // index 2 = identifier string
        objects.add(identifier);
        // index 3 = header dict
        objects.add(null);
        List<Object> keyRefs = new ArrayList<>();
        List<Object> valRefs = new ArrayList<>();
        for (Map.Entry<String, String> entry : additionalHeaders.entrySet()) {
            keyRefs.add(new AppleBinaryPropertyList.Uid(objects.size()));
            objects.add(entry.getKey());
            valRefs.add(new AppleBinaryPropertyList.Uid(objects.size()));
            objects.add(entry.getValue());
        }
        int dictClassIdx = objects.size();
        objects.add(Map.of("$classname", "NSDictionary", "$classes", List.of("NSDictionary", "NSObject")));
        LinkedHashMap<String, Object> headerDict = new LinkedHashMap<>();
        headerDict.put("NS.keys", keyRefs);
        headerDict.put("NS.objects", valRefs);
        headerDict.put("$class", new AppleBinaryPropertyList.Uid(dictClassIdx));
        objects.set(3, headerDict);

        int cfgClassIdx = objects.size();
        objects.add(Map.of(
                "$classname", "NSURLSessionConfiguration",
                "$classes", List.of("NSURLSessionConfiguration", "NSObject")));

        LinkedHashMap<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("identifier", new AppleBinaryPropertyList.Uid(2));
        cfg.put("discretionary", discretionary);
        cfg.put("_requiresSustainedDataDelivery", Boolean.FALSE);
        cfg.put("_ignoreDidReceiveResponseDisposition", ignoreDisposition);
        cfg.put("_IDSMessageTimeout", 50L);
        cfg.put("timeoutIntervalForRequest", 60.0);
        cfg.put("timeoutIntervalForResource", 604800.0);
        cfg.put("HTTPAdditionalHeaders", new AppleBinaryPropertyList.Uid(3));
        cfg.put("$class", new AppleBinaryPropertyList.Uid(cfgClassIdx));
        objects.set(1, cfg);

        LinkedHashMap<String, Object> archive = new LinkedHashMap<>();
        archive.put("$version", 100000L);
        archive.put("$archiver", "NSKeyedArchiver");
        archive.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        archive.put("$objects", objects);
        return AppleBinaryPropertyList.encode(archive);
    }

    private static byte[] encodeSessionConfigArchiveWithCustomFlag(
            String identifier, String boolKey, boolean boolVal, boolean ignoreDisposition) {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        objects.add(null);
        objects.add(identifier);
        objects.add(Map.of(
                "$classname", "__NSCFBackgroundSessionConfiguration",
                "$classes", List.of("__NSCFBackgroundSessionConfiguration", "NSURLSessionConfiguration", "NSObject")));
        LinkedHashMap<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("identifier", new AppleBinaryPropertyList.Uid(2));
        cfg.put(boolKey, boolVal);
        cfg.put("_ignoreDidReceiveResponseDisposition", ignoreDisposition);
        cfg.put("_IDSMessageTimeout", 50L);
        cfg.put("$class", new AppleBinaryPropertyList.Uid(3));
        objects.set(1, cfg);

        LinkedHashMap<String, Object> archive = new LinkedHashMap<>();
        archive.put("$version", 100000L);
        archive.put("$archiver", "NSKeyedArchiver");
        archive.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        archive.put("$objects", objects);
        return AppleBinaryPropertyList.encode(archive);
    }

    /** Builds a raw NSURLRequest v9 non-HTTP archive containing an arbitrary URL (e.g. file:///etc/passwd). */
    private static byte[] buildRawArchivedRequestWithArbitraryUrl(String rawUrl) {
        List<Object> objects = new ArrayList<>();
        objects.add("$null"); // 0
        objects.add(null);    // 1 = root NSURLRequest
        objects.add(Boolean.TRUE); // 2
        objects.add(null);    // 3 = NSURL
        objects.add(rawUrl);  // 4 = NS.relative
        objects.add(Map.of("$classname", "NSURL", "$classes", List.of("NSURL", "NSObject"))); // 5
        objects.add(60.0);    // 6 = timeout
        objects.add(0L);      // 7 = cachePolicy
        objects.add(Map.of("$classname", "NSURLRequest", "$classes", List.of("NSURLRequest", "NSObject"))); // 8

        LinkedHashMap<String, Object> nsUrl = new LinkedHashMap<>();
        nsUrl.put("NS.base", new AppleBinaryPropertyList.Uid(0));
        nsUrl.put("NS.relative", new AppleBinaryPropertyList.Uid(4));
        nsUrl.put("$class", new AppleBinaryPropertyList.Uid(5));
        objects.set(3, nsUrl);

        LinkedHashMap<String, Object> req = new LinkedHashMap<>();
        req.put("$0", 2L);
        req.put("$1", 9L);
        req.put("$2", 16L);
        req.put("__nsurlrequest_proto_prop_obj_0", new AppleBinaryPropertyList.Uid(2));
        req.put("__nsurlrequest_proto_prop_obj_1", new AppleBinaryPropertyList.Uid(3));
        req.put("__nsurlrequest_proto_prop_obj_2", new AppleBinaryPropertyList.Uid(6));
        req.put("__nsurlrequest_proto_prop_obj_3", new AppleBinaryPropertyList.Uid(7));
        req.put("$class", new AppleBinaryPropertyList.Uid(8));
        objects.set(1, req);

        LinkedHashMap<String, Object> archive = new LinkedHashMap<>();
        archive.put("$version", 100000L);
        archive.put("$archiver", "NSKeyedArchiver");
        archive.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        archive.put("$objects", objects);
        return AppleBinaryPropertyList.encode(archive);
    }

    @Test
    public void willSendRequestOmitsHasBodyStreamAndTimeoutLogsTransportAckAndProxySeq() throws Exception {
        List<String> logs = new ArrayList<>();
        String watchLaunch = "AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 250L, logs::add)) {
            drainOne(proxy); // StartedUp
            byte[] bgCfg = encodeSessionConfigArchive("bg-s4", true, false, Map.of());
            sendCreateSessionWithConfig(proxy, "bg-s4", "UUID-S4", watchLaunch, 1L, bgCfg, true, true, true, true);
            drainOne(proxy); // CreateSession reply

            NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:9/catalog.xml"),
                    "GET", Map.of(), null, 30.0, 0);
            sendRawDataTask(proxy, "bg-s4", "UUID-S4", watchLaunch, 2L, 1L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(req));
            drainOne(proxy); // DataTaskWithRequest reply
            sendResumeTask(proxy, "bg-s4", "UUID-S4", watchLaunch, 3L, 1L);
            drainOne(proxy); // ResumeTask reply

            // Wait for outbound WillSendRequest (1002): must leave rawHasBodyStream unset (null),
            // stamp positive proxySeq, and record IDS SocketPair transport ACK on timeout.
            try (NsurlSessionProxySession.OutboundMessage wsr = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST, wsr.pbType());
                assertTrue("proxySeq must be positive", wsr.proxySeq() > 0L);
                NsurlSessionProxyCodec.WillSendRequest decoded =
                        NsurlSessionProxyCodec.decodeWillSendRequest(wsr.copyPayload());
                assertFalse("WillSendRequest field 3 (hasBodyStream) must remain unset", decoded.hasBodyStreamPresent());
                proxy.onTransportAck(wsr.messageUuid(), false);
            }
            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                assertTrue("TaskCompleted proxySeq must be positive", tc.proxySeq() > 0L);
            }
            assertTrue(logs.stream().anyMatch(l -> l.contains("CreateSession s1")
                    && l.contains("disc=true") && l.contains("retryBg=false")));
            assertTrue(logs.stream().anyMatch(l -> l.contains("callback timeout s1")
                    && l.contains("pbType=1002")
                    && l.contains("proxySeq=")
                    && l.contains("idsAcked=true")));
        }
    }

    @Test
    public void slidingWindowCapsInFlightAt96KiBAndSpoolerDrainsUpstreamBeforeWatchAcks() throws Exception {
        final int bodySize = 320 * 1024; // > 256 KiB disk spill threshold and > 96 KiB window
        byte[] expectedBody = new byte[bodySize];
        for (int i = 0; i < expectedBody.length; i++) {
            expectedBody[i] = (byte) ((i * 31 + 17) & 0xff);
        }
        CountDownLatch upstreamHandlerFinished = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/ota-part.zip", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().set("Content-Range", "bytes 0-" + (bodySize - 1) + "/1048576");
            exchange.sendResponseHeaders(206, expectedBody.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(expectedBody);
            }
            upstreamHandlerFinished.countDown();
        });
        server.start();
        int port = server.getAddress().getPort();

        List<String> logs = new CopyOnWriteArrayList<>();
        String watchLaunch = "11111111-2222-4333-8444-555555555555";
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                testHttpClient(), TEST_LOOPBACK_POLICY, 5_000L, logs::add)) {
            drainOne(proxy); // StartedUp
            byte[] cfg = encodeSessionConfigArchive("ota-sess", false, true, Map.of());
            sendCreateSessionWithConfig(proxy, "ota-sess", "UUID-OTA", watchLaunch, 1L, cfg, false, false, false, false);
            drainOne(proxy); // CreateSession reply

            NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                    URI.create("http://127.0.0.1:" + port + "/ota-part.zip"),
                    "GET", Map.of("Range", "bytes=0-" + (bodySize - 1)), null, 30.0, 0);
            sendRawDataTask(proxy, "ota-sess", "UUID-OTA", watchLaunch, 2L, 1L, 1L,
                    NsurlSessionArchiveCodec.encodeRequest(req));
            drainOne(proxy); // DataTaskWithRequest reply
            sendResumeTask(proxy, "ota-sess", "UUID-OTA", watchLaunch, 3L, 1L);
            drainOne(proxy); // ResumeTask reply

            try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
            }

            // Upstream CDN transfer MUST finish & close before the Watch ACKs even one chunk!
            assertTrue("Spooler must drain full 320 KiB CDN body while Watch is idle",
                    upstreamHandlerFinished.await(5, TimeUnit.SECONDS));

            // Sliding window must pipeline exactly 16 * 6 KiB = 96 KiB, then pause!
            int expectedWindowChunks = NsurlSessionProxySession.MAX_IN_FLIGHT_DATA_BYTES
                    / NsurlSessionProxySession.CHUNK_SIZE_BYTES;
            assertEquals(16, expectedWindowChunks);
            ByteArrayOutputStream reassembled = new ByteArrayOutputStream(bodySize);
            List<String> inFlightUuids = new ArrayList<>();
            long lastSeq = 0L;
            for (int i = 0; i < expectedWindowChunks; i++) {
                try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                    inFlightUuids.add(data.messageUuid());
                    NsurlSessionProxyCodec.DidReceiveData parsed =
                            NsurlSessionProxyCodec.decodeDidReceiveData(data.copyPayload());
                    lastSeq = assertMonotonicOutboundSession(
                            parsed.task().session(), proxy.localLaunchUuid(), 200L, lastSeq);
                    assertEquals(NsurlSessionProxySession.CHUNK_SIZE_BYTES, parsed.receivedData().length);
                    reassembled.write(parsed.receivedData());
                }
            }
            Thread.sleep(60L);
            assertNull("Sliding window violated: 17th chunk sent while 96 KiB already in flight",
                    proxy.pollOutbound());

            // ACK the first 4 chunks -> 4 more chunks must immediately pipeline.
            NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                    new NsurlSessionProxyCodec.SessionMessage("ota-sess", "UUID-OTA", null, 200L, watchLaunch),
                    1L);
            int ackSeq = 0;
            for (int i = 0; i < 4; i++) {
                String uuid = inFlightUuids.remove(0);
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true, uuid, "OTA-ACK-" + (ackSeq++),
                        "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }
            for (int i = 0; i < 4; i++) {
                try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                    inFlightUuids.add(data.messageUuid());
                    NsurlSessionProxyCodec.DidReceiveData parsed =
                            NsurlSessionProxyCodec.decodeDidReceiveData(data.copyPayload());
                    lastSeq = assertMonotonicOutboundSession(
                            parsed.task().session(), proxy.localLaunchUuid(), 200L, lastSeq);
                    reassembled.write(parsed.receivedData());
                }
            }

            // Drain all remaining chunks while ACKing FIFO.
            int totalExpectedChunks = (bodySize + NsurlSessionProxySession.CHUNK_SIZE_BYTES - 1)
                    / NsurlSessionProxySession.CHUNK_SIZE_BYTES;
            int chunksReceived = expectedWindowChunks + 4;
            while (chunksReceived < totalExpectedChunks) {
                String uuid = inFlightUuids.remove(0);
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true, uuid, "OTA-ACK-" + (ackSeq++),
                        "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
                try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                    inFlightUuids.add(data.messageUuid());
                    NsurlSessionProxyCodec.DidReceiveData parsed =
                            NsurlSessionProxyCodec.decodeDidReceiveData(data.copyPayload());
                    lastSeq = assertMonotonicOutboundSession(
                            parsed.task().session(), proxy.localLaunchUuid(), 200L, lastSeq);
                    reassembled.write(parsed.receivedData());
                    chunksReceived++;
                }
            }

            // Still unacked tail chunks -> TaskCompleted MUST NOT arrive yet!
            Thread.sleep(50L);
            assertNull("TaskCompleted must not arrive before remaining in-flight chunks are ACKed",
                    proxy.pollOutbound());

            for (String uuid : inFlightUuids) {
                proxy.onInboundMessage(
                        NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                        true, uuid, "OTA-ACK-" + (ackSeq++),
                        "UTunDelivery-Default-Default", 200,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D,
                        NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
            }

            try (NsurlSessionProxySession.OutboundMessage tc = awaitOutbound(proxy)) {
                assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tc.pbType());
                NsurlSessionProxyCodec.TaskCompleted parsed =
                        NsurlSessionProxyCodec.decodeTaskCompleted(tc.copyPayload());
                assertNull("Successful spooled download must have null error", parsed.error());
                Map<String, Object> root = decodeKeyedArchiveRootDict(parsed.taskInfo());
                assertEquals(Long.valueOf(bodySize), root.get("countOfBytesReceived"));
            }
            assertArrayEquals("320 KiB reassembled payload must match byte-for-byte",
                    expectedBody, reassembled.toByteArray());

            String joined = String.join("\n", logs);
            assertTrue("HTTP response log must include validated contentRange",
                    joined.contains("status=206")
                            && joined.contains("contentRange=0-" + (bodySize - 1) + "/1048576"));
            assertTrue("Streamed summary must confirm disk spool mode",
                    joined.contains("bytes=" + bodySize + " spooled=disk"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void responseBodySpoolerCoversDiskSpillPipeFallbackOverflowAndAbort() throws Exception {
        // 1. Disk spill: upstream closes exactly once upon EOF; consumer reads exact bytes; temp file cleaned.
        byte[] payload = new byte[120 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 73 + 5) & 0xff);
        }
        AtomicInteger upstreamCloseCount = new AtomicInteger(0);
        AtomicReference<Path> createdPath = new AtomicReference<>();
        AtomicBoolean sessionClosed = new AtomicBoolean(false);
        Closeable upstreamMarker = upstreamCloseCount::incrementAndGet;
        try (NsurlSessionProxySession.ResponseBodySpooler spooler =
                new NsurlSessionProxySession.ResponseBodySpooler(
                        new ByteArrayInputStream(payload),
                        upstreamMarker,
                        () -> {},
                        1024 * 1024L,
                        32 * 1024,
                        "https://updates.cdn-apple.com",
                        () -> false,
                        sessionClosed,
                        null,
                        () -> {
                            Path p = NsurlSessionProxySession.ResponseBodySpooler.createPrivateTempFile();
                            createdPath.set(p);
                            return p;
                        })) {
            Thread producer = new Thread(spooler::runProducer, "test-spool-disk");
            producer.start();
            producer.join(5_000L);
            assertTrue("Producer must finish draining upstream immediately", spooler.isProducerFinished());
            assertEquals("Upstream response must be closed exactly once by producer", 1, upstreamCloseCount.get());
            assertEquals("disk", spooler.mode());
            assertNotNull("Temp spill file must have been created", createdPath.get());

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[6_144];
            int n;
            while ((n = spooler.read(buf, 0, buf.length)) >= 0) {
                out.write(buf, 0, n);
            }
            assertArrayEquals(payload, out.toByteArray());
        }
        assertEquals("Consumer close() must not double-close upstream owned by producer",
                1, upstreamCloseCount.get());
        assertFalse("Spill temp file must not remain on disk after close", Files.exists(createdPath.get()));

        // 2. Disk-spill failure (IOException, UnsupportedOperationException, SecurityException)
        //    falls back cleanly to bounded in-memory pipe without losing bytes or split-brain corruption.
        List<NsurlSessionProxySession.TempFileSupplier> failingSuppliers = List.of(
                () -> {
                    throw new IOException("Read-only tmpdir");
                },
                () -> {
                    throw new UnsupportedOperationException("DELETE_ON_CLOSE unsupported");
                },
                () -> {
                    throw new SecurityException("Temp dir access denied");
                });
        for (NsurlSessionProxySession.TempFileSupplier failingSupplier : failingSuppliers) {
            List<String> fallbackLogs = new CopyOnWriteArrayList<>();
            try (NsurlSessionProxySession.ResponseBodySpooler pipeSpooler =
                    new NsurlSessionProxySession.ResponseBodySpooler(
                            new ByteArrayInputStream(payload),
                            () -> {},
                            () -> {},
                            1024 * 1024L,
                            32 * 1024,
                            "https://updates.cdn-apple.com",
                            () -> false,
                            sessionClosed,
                            fallbackLogs::add,
                            failingSupplier)) {
                Thread producer = new Thread(pipeSpooler::runProducer, "test-spool-pipe");
                producer.start();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4_096];
                int n;
                while ((n = pipeSpooler.read(buf, 0, buf.length)) >= 0) {
                    out.write(buf, 0, n);
                }
                producer.join(5_000L);
                assertEquals("pipe", pipeSpooler.mode());
                assertArrayEquals("Pipe fallback must deliver every byte intact", payload, out.toByteArray());
                assertTrue(fallbackLogs.stream().anyMatch(l -> l.contains("spool disk fallback")));
            }
        }

        // 3. Overflow exceeding maxResponseBytes fails fast with NSURL_ERROR_RESOURCE_UNAVAILABLE (-1008)
        //    and close() invokes thread-safe cancelUpstream.
        AtomicBoolean cancelUpstreamCalled = new AtomicBoolean(false);
        try (NsurlSessionProxySession.ResponseBodySpooler overflowSpooler =
                new NsurlSessionProxySession.ResponseBodySpooler(
                        new ByteArrayInputStream(new byte[48 * 1024]),
                        () -> {},
                        () -> cancelUpstreamCalled.set(true),
                        32 * 1024L,
                        16 * 1024,
                        "https://updates.cdn-apple.com",
                        () -> false,
                        sessionClosed,
                        null,
                        NsurlSessionProxySession.ResponseBodySpooler::createPrivateTempFile)) {
            Thread producer = new Thread(overflowSpooler::runProducer, "test-spool-overflow");
            producer.start();
            producer.join(5_000L);
            byte[] buf = new byte[6_144];
            try {
                while (overflowSpooler.read(buf, 0, buf.length) >= 0) {
                    // loop until overflow exception
                }
                fail("Expected ProxyTaskException on response overflow");
            } catch (NsurlSessionProxySession.ProxyTaskException expected) {
                assertEquals(NsurlSessionProxySession.NSURL_ERROR_RESOURCE_UNAVAILABLE, expected.errorCode);
            }
        }
        assertTrue("close() must invoke thread-safe cancelUpstream", cancelUpstreamCalled.get());

        // 4. Close before producer ever starts closes upstream exactly once on consumer thread,
        //    and a late runProducer() exits immediately without touching upstream.
        AtomicInteger neverStartedCloseCount = new AtomicInteger(0);
        NsurlSessionProxySession.ResponseBodySpooler neverStarted =
                new NsurlSessionProxySession.ResponseBodySpooler(
                        new ByteArrayInputStream(new byte[16]),
                        neverStartedCloseCount::incrementAndGet,
                        () -> {},
                        1024 * 1024L,
                        32 * 1024,
                        "https://updates.cdn-apple.com",
                        () -> false,
                        sessionClosed,
                        null,
                        NsurlSessionProxySession.ResponseBodySpooler::createPrivateTempFile);
        neverStarted.close();
        neverStarted.runProducer();
        assertEquals("Unstarted spooler must close upstream exactly once", 1, neverStartedCloseCount.get());

        // 5. Abort wakes a blocked consumer immediately.
        CountDownLatch releaseSource = new CountDownLatch(1);
        InputStream blockingSource = new InputStream() {
            @Override
            public int read() {
                try {
                    releaseSource.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return -1;
            }
        };
        try (NsurlSessionProxySession.ResponseBodySpooler abortSpooler =
                new NsurlSessionProxySession.ResponseBodySpooler(
                        blockingSource,
                        () -> {},
                        releaseSource::countDown,
                        1024 * 1024L,
                        32 * 1024,
                        "https://updates.cdn-apple.com",
                        () -> false,
                        sessionClosed,
                        null,
                        NsurlSessionProxySession.ResponseBodySpooler::createPrivateTempFile)) {
            Thread producer = new Thread(abortSpooler::runProducer, "test-spool-abort");
            producer.start();
            Thread aborter = new Thread(() -> {
                try {
                    Thread.sleep(60L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                abortSpooler.abort();
                releaseSource.countDown();
            });
            aborter.start();
            long startNs = System.nanoTime();
            try {
                abortSpooler.read(new byte[6_144], 0, 6_144);
                fail("Expected abort cancellation exception");
            } catch (Exception expected) {
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
                assertTrue("Abort must wake blocked consumer quickly, took " + elapsedMs + "ms",
                        elapsedMs < 1_500L);
            }
            producer.join(3_000L);
            aborter.join(3_000L);
        }

        // 6. Mid-stream network EOFException drains valid prefix bytes first, then propagates exact EOFException.
        byte[] validPrefix = new byte[8_192];
        Arrays.fill(validPrefix, (byte) 0x3C);
        AtomicBoolean prefixSent = new AtomicBoolean(false);
        InputStream truncatingSource = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new EOFException("Simulated abrupt TLS EOF");
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (prefixSent.compareAndSet(false, true)) {
                    int n = Math.min(len, validPrefix.length);
                    System.arraycopy(validPrefix, 0, b, off, n);
                    return n;
                }
                throw new EOFException("Simulated abrupt TLS EOF");
            }
        };
        try (NsurlSessionProxySession.ResponseBodySpooler eofSpooler =
                new NsurlSessionProxySession.ResponseBodySpooler(
                        truncatingSource,
                        () -> {},
                        () -> {},
                        1024 * 1024L,
                        32 * 1024,
                        "https://updates.cdn-apple.com",
                        () -> false,
                        sessionClosed,
                        null,
                        NsurlSessionProxySession.ResponseBodySpooler::createPrivateTempFile)) {
            Thread producer = new Thread(eofSpooler::runProducer, "test-spool-eof");
            producer.start();
            producer.join(5_000L);
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            byte[] buf = new byte[4_096];
            try {
                int n;
                while ((n = eofSpooler.read(buf, 0, buf.length)) >= 0) {
                    got.write(buf, 0, n);
                }
                fail("Expected EOFException after draining valid prefix");
            } catch (EOFException expected) {
                assertArrayEquals("Valid prefix bytes before EOF must be preserved", validPrefix, got.toByteArray());
            }
        }
    }

    @Test
    public void sanitizeContentRangeAndErrorLogsReportRxBytesAndIoCause() throws Exception {
        // Strict Content-Range validator unit checks
        assertEquals("0-14740070/412345678",
                NsurlSessionProxySession.sanitizeContentRange("bytes 0-14740070/412345678"));
        assertEquals("10-20/*",
                NsurlSessionProxySession.sanitizeContentRange("BYTES 10-20/*"));
        assertEquals("*/4096",
                NsurlSessionProxySession.sanitizeContentRange("bytes */4096"));
        assertNull(NsurlSessionProxySession.sanitizeContentRange(null));
        assertNull(NsurlSessionProxySession.sanitizeContentRange("items 0-10/20"));
        assertNull(NsurlSessionProxySession.sanitizeContentRange("bytes 0-10/20\nINJECT"));
        assertNull(NsurlSessionProxySession.sanitizeContentRange("bytes -1-10/20"));
        assertNull(NsurlSessionProxySession.sanitizeContentRange("bytes 0-10/20 extra"));
        assertNull(NsurlSessionProxySession.sanitizeContentRange("bytes " + "9".repeat(70) + "-1/2"));

        // Truncated HTTP 206 response mid-body (7000 bytes = 6144 + 856 partial tail out of 20000):
        // TaskCompleted MUST wait for BOTH chunk ACKs, report exact countOfBytesReceived=7000,
        // emit zero unmatched callback warnings, and log contentRange + rxBytes=7000 + ioCause=ProtocolException.
        final int sentPartialBytes = 7_000;
        try (ServerSocket rawServer = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            int port = rawServer.getLocalPort();
            Thread serverThread = new Thread(() -> {
                try (Socket client = rawServer.accept()) {
                    InputStream in = client.getInputStream();
                    byte[] reqBuf = new byte[4096];
                    int totalRead = 0;
                    while (totalRead < reqBuf.length) {
                        int n = in.read(reqBuf, totalRead, reqBuf.length - totalRead);
                        if (n < 0) {
                            break;
                        }
                        totalRead += n;
                        String soFar = new String(reqBuf, 0, totalRead, StandardCharsets.US_ASCII);
                        if (soFar.contains("\r\n\r\n")) {
                            break;
                        }
                    }
                    OutputStream out = client.getOutputStream();
                    String headers = "HTTP/1.1 206 Partial Content\r\n"
                            + "Content-Length: 20000\r\n"
                            + "Content-Range: bytes 6144-26143/100000\r\n"
                            + "Connection: close\r\n\r\n";
                    out.write(headers.getBytes(StandardCharsets.US_ASCII));
                    byte[] partial = new byte[sentPartialBytes];
                    Arrays.fill(partial, (byte) 0x5A);
                    out.write(partial);
                    out.flush();
                } catch (IOException ignored) {
                    // Best-effort test server.
                }
            }, "test-truncated-http");
            serverThread.setDaemon(true);
            serverThread.start();

            List<String> logs = new CopyOnWriteArrayList<>();
            String watchLaunch = "99999999-8888-4777-8666-555555555555";
            try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                    testHttpClient(), TEST_LOOPBACK_POLICY, 3_000L, logs::add)) {
                drainOne(proxy); // StartedUp
                byte[] cfg = encodeSessionConfigArchive("trunc-sess", false, true, Map.of());
                sendCreateSessionWithConfig(proxy, "trunc-sess", "UUID-TR", watchLaunch, 1L, cfg, false, false, false, false);
                drainOne(proxy); // CreateSession reply

                NsurlSessionArchiveCodec.ArchivedRequest req = new NsurlSessionArchiveCodec.ArchivedRequest(
                        URI.create("http://127.0.0.1:" + port + "/partial.bin"),
                        "GET", Map.of("Range", "bytes=6144-26143"), null, 30.0, 0);
                sendRawDataTask(proxy, "trunc-sess", "UUID-TR", watchLaunch, 2L, 1L, 1L,
                        NsurlSessionArchiveCodec.encodeRequest(req));
                drainOne(proxy); // DataTaskWithRequest reply
                sendResumeTask(proxy, "trunc-sess", "UUID-TR", watchLaunch, 3L, 1L);
                drainOne(proxy); // ResumeTask reply

                try (NsurlSessionProxySession.OutboundMessage resp = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE, resp.pbType());
                }

                // Collect both pipelined chunks (6144 + 856) BEFORE ACKing -> TaskCompleted must NOT
                // arrive until Watch ACKs both chunks!
                List<String> chunkUuids = new ArrayList<>();
                int receivedChunkBytes = 0;
                for (int i = 0; i < 2; i++) {
                    try (NsurlSessionProxySession.OutboundMessage data = awaitOutbound(proxy)) {
                        assertEquals(NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA, data.pbType());
                        chunkUuids.add(data.messageUuid());
                        receivedChunkBytes += NsurlSessionProxyCodec.decodeDidReceiveData(data.copyPayload())
                                .receivedData().length;
                    }
                }
                assertEquals(sentPartialBytes, receivedChunkBytes);
                Thread.sleep(50L);
                assertNull("TaskCompleted(error) must wait until in-flight DidReceiveData chunks are ACKed",
                        proxy.pollOutbound());

                NsurlSessionProxyCodec.TaskMessage ackTm = new NsurlSessionProxyCodec.TaskMessage(
                        new NsurlSessionProxyCodec.SessionMessage("trunc-sess", "UUID-TR", null, 200L, watchLaunch),
                        1L);
                for (int i = 0; i < chunkUuids.size(); i++) {
                    proxy.onInboundMessage(
                            NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                            true, chunkUuids.get(i), "TR-ACK-" + i,
                            "UTunDelivery-Default-Default", 200,
                            IdsControlChannelCrypto.PROTECTION_CLASS_D,
                            NsurlSessionProxyCodec.encodeDidReceiveDataReply(
                                    new NsurlSessionProxyCodec.DidReceiveDataReply(ackTm)));
                }

                try (NsurlSessionProxySession.OutboundMessage tcMsg = awaitOutbound(proxy)) {
                    assertEquals(NsurlSessionProxyCodec.TYPE_TASK_COMPLETED, tcMsg.pbType());
                    NsurlSessionProxyCodec.TaskCompleted tc =
                            NsurlSessionProxyCodec.decodeTaskCompleted(tcMsg.copyPayload());
                    assertNotNull("Truncated body must fail with error", tc.error());
                    assertEquals(Long.valueOf(NsurlSessionProxySession.NSURL_ERROR_BAD_SERVER_RESPONSE),
                            tc.error().code());
                    Map<String, Object> taskInfo = decodeKeyedArchiveRootDict(tc.taskInfo());
                    assertEquals("TaskInfo must report exact ACKed bytes before truncation",
                            Long.valueOf(sentPartialBytes), taskInfo.get("countOfBytesReceived"));
                }
            }
            serverThread.join(3_000L);

            String joined = String.join("\n", logs);
            assertTrue("HTTP response log must record contentRange",
                    joined.contains("contentRange=6144-26143/100000"));
            assertTrue("Error TaskCompleted log must include code=-1011, rxBytes=7000, and ioCause=ProtocolException",
                    joined.contains("code=-1011")
                            && joined.contains("rxBytes=" + sentPartialBytes)
                            && joined.contains("ioCause=ProtocolException"));
            assertFalse("Draining in-flight ACKs must emit zero unmatched callback reply warnings",
                    joined.contains("unmatched callback reply"));
        }
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decodeKeyedArchiveRootDict(byte[] encoded) {
        Map<String, Object> plist = (Map<String, Object>) AppleBinaryPropertyList.decode(encoded);
        List<Object> objects = (List<Object>) plist.get("$objects");
        Map<String, Object> top = (Map<String, Object>) plist.get("$top");
        AppleBinaryPropertyList.Uid rootUid = (AppleBinaryPropertyList.Uid) top.get("root");
        return (Map<String, Object>) objects.get(rootUid.value());
    }
}
