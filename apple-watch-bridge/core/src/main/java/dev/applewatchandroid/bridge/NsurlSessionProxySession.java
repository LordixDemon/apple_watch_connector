package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.net.ssl.SSLException;
import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Pure Java 17 SSRF-safe companion session state machine for Apple's
 * {@code com.apple.private.alloy.nsurlsessionproxy} ({@code PDURLSessionProxy*})
 * service over legacy watchOS IDSBTLink (Windows, Linux, and Android).
 *
 * <p>Implements Apple's {@code launchUUID} reset rules, per-priority monotonic
 * {@code sequenceNumber} tracking, watchOS 5 default delegate flags, bounded
 * asynchronous HTTP execution over {@code OkHttpClient 4.12.0} with custom
 * public-IP DNS pinning, explicit redirect validation and cross-origin header
 * stripping, bounded CDN response-body spooling (decoupling fast HTTPS CDN
 * transfers from slow Bluetooth delivery), sliding-window 6 KiB single-frame
 * {@code DidReceiveData} pipelining, and guaranteed exactly-once
 * {@code TaskCompleted} delivery.</p>
 *
 * <p>Security &amp; privacy invariants: zero raw URL queries, headers, cookies,
 * auth tokens, bodies, or UUIDs are logged or embedded in error descriptions;
 * all production HTTP dials fail closed on non-public IP addresses, NAT64
 * {@code 64:ff9b::/96}, IPv4-mapped private addresses, non-HTTP(S) schemes, and
 * non-Apple plaintext {@code http://} origins.</p>
 */
public final class NsurlSessionProxySession implements AutoCloseable {
    public static final String TOPIC = NsurlSessionProxyCodec.TOPIC;

    public static final int MAX_SESSIONS = 64;
    public static final int MAX_CONCURRENT_TASKS = 16;
    public static final int CHUNK_SIZE_BYTES = 6_144;
    /**
     * Maximum unacknowledged {@code DidReceiveData (1006)} bytes pipelined in flight per task.
     *
     * <p>Apple's iOS {@code nsurlsessiond} ({@code PDURLSessionProxyServer}) pipelines up to
     * 512 KiB ({@code 0x7ffff}) before pausing for watch acknowledgements; 96 KiB (16 single-frame
     * 6 KiB chunks) saturates BR/EDR L2CAP ERTM while remaining well below both Apple's limit and
     * {@link #MAX_OUTBOUND_QUEUE_SIZE}.</p>
     */
    public static final int MAX_IN_FLIGHT_DATA_BYTES = 96 * 1024;
    public static final long MAX_RESPONSE_BYTES = 64L * 1024L * 1024L;
    public static final int MAX_UPLOAD_BODY_BYTES = 1024 * 1024;
    public static final int MAX_REDIRECTS = 10;
    public static final long DEFAULT_REPLY_TIMEOUT_MS = 105_000L;
    public static final long DEFAULT_IDS_PRIORITY = 200L;

    public static final String NSURL_ERROR_DOMAIN = "NSURLErrorDomain";
    public static final long NSURL_ERROR_UNKNOWN = -1L;
    public static final long NSURL_ERROR_BACKGROUND_SESSION_WAS_DISCONNECTED = -997L;
    public static final long NSURL_ERROR_CANCELLED = -999L;
    public static final long NSURL_ERROR_BAD_URL = -1000L;
    public static final long NSURL_ERROR_TIMED_OUT = -1001L;
    public static final long NSURL_ERROR_UNSUPPORTED_URL = -1002L;
    public static final long NSURL_ERROR_CANNOT_FIND_HOST = -1003L;
    public static final long NSURL_ERROR_CANNOT_CONNECT_TO_HOST = -1004L;
    public static final long NSURL_ERROR_NETWORK_CONNECTION_LOST = -1005L;
    public static final long NSURL_ERROR_DNS_LOOKUP_FAILED = -1006L;
    public static final long NSURL_ERROR_HTTP_TOO_MANY_REDIRECTS = -1007L;
    public static final long NSURL_ERROR_RESOURCE_UNAVAILABLE = -1008L;
    public static final long NSURL_ERROR_NOT_CONNECTED_TO_INTERNET = -1009L;
    public static final long NSURL_ERROR_BAD_SERVER_RESPONSE = -1011L;
    public static final long NSURL_ERROR_APP_TRANSPORT_SECURITY_REQUIRES_SECURE_CONNECTION = -1022L;
    public static final long NSURL_ERROR_SECURE_CONNECTION_FAILED = -1200L;

    private static final int MAX_TASKS_PER_SESSION = 64;
    private static final int MAX_TASK_SEQ_HISTORY_PER_SESSION = 512;
    private static final int MAX_STALE_LAUNCH_UUIDS = 64;
    private static final int MAX_OUTBOUND_QUEUE_SIZE = 512;
    private static final int MAX_EXECUTOR_QUEUE_SIZE = 128;
    private static final long MIN_PRODUCTION_REPLY_TIMEOUT_MS = 15_000L;
    private static final long MAX_PRODUCTION_REPLY_TIMEOUT_MS = 180_000L;
    private static final int MAX_RESPONSE_HEADERS = 256;
    private static final int MAX_TOTAL_RESPONSE_HEADER_CHARS = 256 * 1024;
    private static final int MAX_RESPONSE_HEADER_COMPONENT_CHARS = 64 * 1024;
    private static final int MAX_PARSED_CONTENT_TYPE_TOKEN_CHARS = 256;
    static final int SPOOL_IN_MEMORY_LIMIT_BYTES = 256 * 1024;
    private static final int SPOOL_READ_BUFFER_BYTES = 64 * 1024;
    private static final int OUTBOUND_PIPELINE_HEADROOM = 32;
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT)
            .contains("win");

    private static final Set<String> HOP_BY_HOP_REQUEST_HEADERS = Set.of(
            "host",
            "connection",
            "keep-alive",
            "proxy-connection",
            "proxy-authenticate",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "content-length");

    private static final AtomicInteger WORKER_THREAD_SEQ = new AtomicInteger(1);
    private static final AtomicInteger SPOOL_THREAD_SEQ = new AtomicInteger(1);

    /** Production DNS resolver pinning every lookup strictly to safe public IPs. */
    static final Dns SAFE_PUBLIC_DNS = hostname -> {
        if (hostname == null || hostname.isEmpty()) {
            throw new UnknownHostException("Empty host");
        }
        InetAddress[] resolved = InetAddress.getAllByName(hostname);
        List<InetAddress> safe = new ArrayList<>(resolved.length);
        for (InetAddress address : resolved) {
            if (isSafePublicAddress(address)) {
                safe.add(address);
            }
        }
        if (safe.isEmpty()) {
            throw new UnknownHostException("Blocked non-public address");
        }
        return Collections.unmodifiableList(safe);
    };

    /** Production fail-closed URL/scheme/SSRF policy. */
    static final UrlPolicy PRODUCTION_URL_POLICY = NsurlSessionProxySession::validateProductionUrl;

    /** Shared production OkHttp client configured with public-IP DNS pinning and manual redirects. */
    private static volatile OkHttpClient sharedProductionClient;

    /** Shared production OkHttp client configured with Apple Root CAs for allowlisted Apple HTTPS hosts. */
    private static volatile OkHttpClient sharedAppleTrustProductionClient;

    private final String localLaunchUuid;
    private final OkHttpClient httpClient;
    private final UrlPolicy urlPolicy;
    private final long replyTimeoutOverrideMs;
    private final Consumer<String> logger;
    private final ExecutorService executor;
    private final ExecutorService spoolExecutor;

    private final Object stateLock = new Object();
    private final LinkedHashMap<SessionKey, ProxySessionState> sessionsById = new LinkedHashMap<>();
    private final LinkedHashSet<String> staleRemoteLaunchUuids = new LinkedHashSet<>();
    private final Map<Long, Long> incomingSeqByPriority = new HashMap<>();
    private final AtomicInteger nextSessionTag = new AtomicInteger(1);
    private String currentRemoteLaunchUuid;

    private final Object outboundLock = new Object();
    private final Map<Long, Long> outgoingSeqByPriority = new HashMap<>();
    private final ConcurrentHashMap<String, PendingCallback> pendingCallbacks = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<OutboundMessage> outboundQueue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger outboundCount = new AtomicInteger(0);
    private final AtomicBoolean startedUpEnqueued = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /** Outbound Alloy protobuf envelope queued by {@link NsurlSessionProxySession}. */
    public static final class OutboundMessage implements AutoCloseable {
        private final int pbType;
        private final boolean response;
        private final String messageUuid;
        private final String peerResponseIdentifier;
        private final boolean wantsAppAck;
        private final boolean expectsPeerResponse;
        private final String laneName;
        private final Integer protectionClass;
        private final int idsPriority;
        private final long proxySeq;
        private byte[] payload;
        private boolean closed;

        OutboundMessage(
                int pbType,
                boolean response,
                String messageUuid,
                String peerResponseIdentifier,
                boolean wantsAppAck,
                boolean expectsPeerResponse,
                String laneName,
                Integer protectionClass,
                byte[] payload) {
            this(
                    pbType,
                    response,
                    messageUuid,
                    peerResponseIdentifier,
                    wantsAppAck,
                    expectsPeerResponse,
                    laneName,
                    protectionClass,
                    -1,
                    -1L,
                    payload);
        }

        OutboundMessage(
                int pbType,
                boolean response,
                String messageUuid,
                String peerResponseIdentifier,
                boolean wantsAppAck,
                boolean expectsPeerResponse,
                String laneName,
                Integer protectionClass,
                int idsPriority,
                byte[] payload) {
            this(
                    pbType,
                    response,
                    messageUuid,
                    peerResponseIdentifier,
                    wantsAppAck,
                    expectsPeerResponse,
                    laneName,
                    protectionClass,
                    idsPriority,
                    -1L,
                    payload);
        }

        OutboundMessage(
                int pbType,
                boolean response,
                String messageUuid,
                String peerResponseIdentifier,
                boolean wantsAppAck,
                boolean expectsPeerResponse,
                String laneName,
                Integer protectionClass,
                int idsPriority,
                long proxySeq,
                byte[] payload) {
            this.pbType = pbType;
            this.response = response;
            this.messageUuid = messageUuid;
            this.peerResponseIdentifier = peerResponseIdentifier;
            this.wantsAppAck = wantsAppAck;
            this.expectsPeerResponse = expectsPeerResponse;
            this.laneName = laneName;
            this.protectionClass = protectionClass;
            this.idsPriority = idsPriority;
            this.proxySeq = proxySeq;
            this.payload = payload == null ? new byte[0] : payload.clone();
        }

        public int pbType() {
            return pbType;
        }

        public boolean isResponse() {
            return response;
        }

        public String messageUuid() {
            return messageUuid;
        }

        public String peerResponseIdentifier() {
            return peerResponseIdentifier;
        }

        public boolean wantsAppAck() {
            return wantsAppAck;
        }

        public boolean expectsPeerResponse() {
            return expectsPeerResponse;
        }

        public String laneName() {
            return laneName;
        }

        public Integer protectionClass() {
            return protectionClass;
        }

        public int idsPriority() {
            return idsPriority;
        }

        public long proxySeq() {
            return proxySeq;
        }

        public byte[] copyPayload() {
            if (closed || payload == null) {
                return new byte[0];
            }
            return payload.clone();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
                payload = null;
            }
        }

        @Override
        public String toString() {
            return "OutboundMessage[pbType=" + pbType
                    + ", isResponse=" + response
                    + ", wantsAppAck=" + wantsAppAck
                    + ", expectsPeerResponse=" + expectsPeerResponse
                    + ", hasLane=" + (laneName != null)
                    + ", protectionClass=" + protectionClass
                    + ", idsPriority=" + idsPriority
                    + ", payloadBytes=" + (closed || payload == null ? 0 : payload.length) + "]";
        }
    }

    @FunctionalInterface
    interface UrlPolicy {
        void validate(URI uri) throws ProxyTaskException;
    }

    static final class ProxyTaskException extends Exception {
        final long errorCode;
        final String safeDescription;
        final String sanitizedOrigin;
        final String stage;
        final String ioCause;

        ProxyTaskException(long errorCode, String safeDescription, String sanitizedOrigin) {
            this(errorCode, safeDescription, sanitizedOrigin, null, null);
        }

        ProxyTaskException(long errorCode, String safeDescription, String sanitizedOrigin, String stage) {
            this(errorCode, safeDescription, sanitizedOrigin, stage, null);
        }

        ProxyTaskException(
                long errorCode,
                String safeDescription,
                String sanitizedOrigin,
                String stage,
                String ioCause) {
            super(safeDescription);
            this.errorCode = errorCode;
            this.safeDescription = safeDescription;
            this.sanitizedOrigin = sanitizedOrigin;
            this.stage = stage;
            this.ioCause = ioCause;
        }
    }

    private static final class CancelledTaskException extends Exception {
    }

    private record CallbackReply(int pbType, byte[] payload) {
    }

    private record PendingCallback(
            ProxyTaskState task,
            int expectedPbType,
            CompletableFuture<CallbackReply> future,
            AtomicBoolean transportAcked,
            AtomicBoolean transportAckExpired) {
        PendingCallback(ProxyTaskState task, int expectedPbType, CompletableFuture<CallbackReply> future) {
            this(task, expectedPbType, future, new AtomicBoolean(false), new AtomicBoolean(false));
        }
    }

    /** Records an inbound IDS SocketPair transport ACK for an outbound proxy callback message UUID. */
    public void onTransportAck(String messageUuid, boolean expired) {
        if (closed.get() || messageUuid == null || messageUuid.isBlank()) {
            return;
        }
        PendingCallback pending = pendingCallbacks.get(messageUuid.trim().toUpperCase(Locale.ROOT));
        if (pending != null) {
            pending.transportAcked().set(true);
            if (expired) {
                pending.transportAckExpired().set(true);
            }
        }
    }

    private record SessionKey(String sessionIdentifier, String uuidString) {
    }

    private record SessionRoute(String laneName, long idsPriority, int protectionClass) {
    }

    private static final class ProxySessionState {
        final SessionKey key;
        final String sessionTag;
        final String sessionIdentifier;
        final String uuidString;
        final NsurlSessionArchiveCodec.ArchivedSessionConfiguration config;
        final boolean supportsRedirects;
        final boolean delegateImplementsWillSendRequest;
        final boolean delegateImplementsWillPerformRedirection;
        final boolean delegateImplementsDidReceiveResponse;
        volatile SessionRoute route;
        boolean finishing;
        boolean invalidated;
        final AtomicBoolean invalidEmitted = new AtomicBoolean(false);
        final Map<Long, ProxyTaskState> tasksById = new LinkedHashMap<>();
        final Map<Long, Long> lastTaskSeqByTaskId = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Long> eldest) {
                return size() > MAX_TASK_SEQ_HISTORY_PER_SESSION;
            }
        };

        ProxySessionState(
                SessionKey key,
                String sessionTag,
                String sessionIdentifier,
                String uuidString,
                NsurlSessionArchiveCodec.ArchivedSessionConfiguration config,
                boolean supportsRedirects,
                boolean delegateImplementsWillSendRequest,
                boolean delegateImplementsWillPerformRedirection,
                boolean delegateImplementsDidReceiveResponse,
                SessionRoute route) {
            this.key = key;
            this.sessionTag = sessionTag;
            this.sessionIdentifier = sessionIdentifier;
            this.uuidString = uuidString;
            this.config = config;
            this.supportsRedirects = supportsRedirects;
            this.delegateImplementsWillSendRequest = delegateImplementsWillSendRequest;
            this.delegateImplementsWillPerformRedirection = delegateImplementsWillPerformRedirection;
            this.delegateImplementsDidReceiveResponse = delegateImplementsDidReceiveResponse;
            this.route = route;
        }
    }

    private static final class ProxyTaskState {
        final ProxySessionState session;
        final long taskId;
        final double creationTime;
        final UUID uniqueIdentifierUUID;
        final NsurlSessionArchiveCodec.ArchivedRequest originalRequest;
        final long initialDecodeErrorCode;
        final String initialDecodeErrorDesc;
        volatile NsurlSessionArchiveCodec.ArchivedRequest currentRequest;
        volatile NsurlSessionArchiveCodec.ArchivedHttpResponse response;
        volatile String taskDescription;
        volatile Integer taskPriority;
        volatile int state = NsurlSessionArchiveCodec.TASK_STATE_SUSPENDED;
        volatile long suspendCount = 1L;
        volatile boolean started;
        volatile boolean suspended = true;
        volatile boolean cancelled;
        volatile long countOfBytesReceived;
        volatile long countOfBytesSent;
        volatile long countOfBytesExpectedToSend;
        volatile long countOfBytesExpectedToReceive = -1L;

        final Object suspendLock = new Object();
        final Object callLock = new Object();
        final Object uploadLock = new Object();
        final AtomicBoolean completedEmitted = new AtomicBoolean(false);

        private Call activeCall;
        private ResponseBodySpooler activeSpooler;
        private final Map<String, CompletableFuture<CallbackReply>> activeCallbacks = new LinkedHashMap<>();
        private ByteArrayOutputStream uploadBodyBuffer;
        private boolean uploadBodyOverflow;

        ProxyTaskState(
                ProxySessionState session,
                long taskId,
                NsurlSessionArchiveCodec.ArchivedRequest originalRequest,
                NsurlSessionArchiveCodec.ArchivedRequest currentRequest,
                long initialDecodeErrorCode,
                String initialDecodeErrorDesc) {
            this.session = session;
            this.taskId = taskId;
            this.creationTime = currentCocoaTime();
            this.uniqueIdentifierUUID = UUID.randomUUID();
            this.originalRequest = originalRequest;
            this.currentRequest = currentRequest;
            this.initialDecodeErrorCode = initialDecodeErrorCode;
            this.initialDecodeErrorDesc = initialDecodeErrorDesc;
            byte[] initialBody = currentRequest != null ? currentRequest.body() : null;
            this.countOfBytesExpectedToSend = initialBody == null ? 0L : initialBody.length;
        }

        void setActiveCall(Call call) {
            boolean cancelNow;
            synchronized (callLock) {
                activeCall = call;
                cancelNow = cancelled;
            }
            if (cancelNow && call != null) {
                call.cancel();
            }
        }

        void clearActiveCall(Call call) {
            synchronized (callLock) {
                if (activeCall == call) {
                    activeCall = null;
                }
            }
        }

        void cancelActiveCall() {
            Call call;
            synchronized (callLock) {
                call = activeCall;
            }
            if (call != null) {
                call.cancel();
            }
        }

        void setActiveSpooler(ResponseBodySpooler spooler) {
            boolean abortNow;
            synchronized (callLock) {
                activeSpooler = spooler;
                abortNow = cancelled;
            }
            if (abortNow && spooler != null) {
                spooler.abort();
            }
        }

        void clearActiveSpooler(ResponseBodySpooler spooler) {
            synchronized (callLock) {
                if (activeSpooler == spooler) {
                    activeSpooler = null;
                }
            }
        }

        void abortActiveSpooler() {
            ResponseBodySpooler spooler;
            synchronized (callLock) {
                spooler = activeSpooler;
            }
            if (spooler != null) {
                spooler.abort();
            }
        }

        boolean addPendingCallback(String id, CompletableFuture<CallbackReply> future) {
            synchronized (callLock) {
                if (cancelled) {
                    return false;
                }
                activeCallbacks.put(id, future);
                return true;
            }
        }

        void clearPendingCallback(String id) {
            synchronized (callLock) {
                activeCallbacks.remove(id);
            }
        }

        void cancelPendingCallbacks(ConcurrentHashMap<String, PendingCallback> registry) {
            List<Map.Entry<String, CompletableFuture<CallbackReply>>> toCancel;
            synchronized (callLock) {
                if (activeCallbacks.isEmpty()) {
                    return;
                }
                toCancel = new ArrayList<>(activeCallbacks.entrySet());
                activeCallbacks.clear();
            }
            for (Map.Entry<String, CompletableFuture<CallbackReply>> entry : toCancel) {
                registry.remove(entry.getKey());
                entry.getValue().cancel(true);
            }
        }

        boolean appendUploadChunk(byte[] chunk) {
            if (chunk == null || chunk.length == 0) {
                return true;
            }
            synchronized (uploadLock) {
                if (uploadBodyOverflow) {
                    return false;
                }
                if (uploadBodyBuffer == null) {
                    uploadBodyBuffer = new ByteArrayOutputStream(Math.min(chunk.length, 4096));
                }
                if ((long) uploadBodyBuffer.size() + chunk.length > MAX_UPLOAD_BODY_BYTES) {
                    uploadBodyOverflow = true;
                    uploadBodyBuffer = null;
                    return false;
                }
                uploadBodyBuffer.write(chunk, 0, chunk.length);
                countOfBytesExpectedToSend = uploadBodyBuffer.size();
                return true;
            }
        }

        byte[] copyUploadedBody() {
            synchronized (uploadLock) {
                if (uploadBodyBuffer == null || uploadBodyBuffer.size() == 0) {
                    return null;
                }
                return uploadBodyBuffer.toByteArray();
            }
        }

        boolean isUploadBodyOverflow() {
            synchronized (uploadLock) {
                return uploadBodyOverflow;
            }
        }

        void wakeSuspend() {
            synchronized (suspendLock) {
                suspendLock.notifyAll();
            }
        }
    }

    /** Creates a production SSRF-safe session and immediately enqueues {@code StartedUp (10000)}. */
    public NsurlSessionProxySession() {
        this(null);
    }

    /** Creates a production SSRF-safe session with a content-free logger and enqueues {@code StartedUp (10000)}. */
    public NsurlSessionProxySession(Consumer<String> logger) {
        this(productionHttpClient(), PRODUCTION_URL_POLICY, -1L, logger);
    }

    /** Package-private constructor for deterministic unit tests with local HTTP servers and short timeouts. */
    NsurlSessionProxySession(
            OkHttpClient httpClient,
            UrlPolicy urlPolicy,
            long replyTimeoutOverrideMs,
            Consumer<String> logger) {
        if (httpClient == null) {
            throw new IllegalArgumentException("OkHttpClient must not be null");
        }
        if (urlPolicy == null) {
            throw new IllegalArgumentException("UrlPolicy must not be null");
        }
        this.localLaunchUuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        this.httpClient = httpClient;
        this.urlPolicy = urlPolicy;
        this.replyTimeoutOverrideMs = replyTimeoutOverrideMs;
        this.logger = logger;
        this.executor = createWorkerExecutor();
        this.spoolExecutor = createSpoolExecutor();
        start();
    }

    /** Idempotently enqueues the initial {@code StartedUp (10000)} announcement for {@link #localLaunchUuid()}. */
    public void start() {
        if (closed.get() || !startedUpEnqueued.compareAndSet(false, true)) {
            return;
        }
        byte[] payload = NsurlSessionProxyCodec.encodeStartedUp(
                new NsurlSessionProxyCodec.StartedUp(localLaunchUuid));
        enqueueOutbound(new OutboundMessage(
                NsurlSessionProxyCodec.TYPE_STARTED_UP,
                false,
                newMessageUuid(),
                null,
                false,
                false,
                null,
                IdsControlChannelCrypto.PROTECTION_CLASS_D,
                (int) DEFAULT_IDS_PRIORITY,
                payload));
        log("NSURLSESSIONPROXY StartedUp queued (prio=" + DEFAULT_IDS_PRIORITY + " protClass=D)");
    }

    public String localLaunchUuid() {
        return localLaunchUuid;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public boolean hasPendingOutbound() {
        return !outboundQueue.isEmpty();
    }

    /** Polls the next outbound {@code PDURLSessionProxy*} message, or {@code null} if empty. */
    public OutboundMessage pollOutbound() {
        OutboundMessage msg = outboundQueue.poll();
        if (msg != null) {
            outboundCount.decrementAndGet();
        }
        return msg;
    }

    int activeSessionCount() {
        synchronized (stateLock) {
            return sessionsById.size();
        }
    }

    int activeTaskCount() {
        synchronized (stateLock) {
            int total = 0;
            for (ProxySessionState s : sessionsById.values()) {
                total += s.tasksById.size();
            }
            return total;
        }
    }

    /**
     * Handles an inbound {@code com.apple.private.alloy.nsurlsessionproxy} protobuf message
     * without blocking the caller's HCI/UTun event loop.
     */
    public void onInboundMessage(
            int pbType,
            boolean isResponse,
            String peerResponseIdentifier,
            String messageUuid,
            String laneName,
            int priority,
            int otrProtectionClass,
            byte[] payload) {
        if (closed.get() || payload == null) {
            return;
        }
        if (isResponse) {
            handleInboundReply(pbType, peerResponseIdentifier, payload);
            return;
        }
        try {
            switch (pbType) {
                case NsurlSessionProxyCodec.TYPE_STARTED_UP -> handleStartedUp(payload);
                case NsurlSessionProxyCodec.TYPE_CREATE_SESSION ->
                        handleCreateSession(messageUuid, laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST ->
                        handleDataTaskWithRequest(messageUuid, laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_CANCEL_TASK ->
                        handleCancelTask(laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_SUSPEND_TASK ->
                        handleSuspendTask(laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_RESUME_TASK ->
                        handleResumeTask(messageUuid, laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_SET_TASK_DESCRIPTION ->
                        handleSetTaskDescription(laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_SET_TASK_PRIORITY ->
                        handleSetTaskPriority(laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_INVALIDATE_SESSION ->
                        handleInvalidateSession(laneName, priority, otrProtectionClass, payload);
                case NsurlSessionProxyCodec.TYPE_UPLOAD_BODY_DATA ->
                        handleUploadBodyData(messageUuid, laneName, priority, otrProtectionClass, payload);
                default -> log("NSURLSESSIONPROXY ignored unsupported inbound pbType=" + pbType);
            }
        } catch (IllegalArgumentException invalid) {
            log("NSURLSESSIONPROXY rejected malformed pbType=" + pbType
                    + " (" + invalid.getClass().getSimpleName() + ")");
        } catch (RuntimeException unexpected) {
            log("NSURLSESSIONPROXY inbound handler error pbType=" + pbType
                    + " (" + unexpected.getClass().getSimpleName() + ")");
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<ProxyTaskState> tasksToCancel = new ArrayList<>();
        synchronized (stateLock) {
            for (ProxySessionState session : sessionsById.values()) {
                session.invalidated = true;
                tasksToCancel.addAll(session.tasksById.values());
                session.tasksById.clear();
            }
            sessionsById.clear();
            incomingSeqByPriority.clear();
        }
        for (ProxyTaskState task : tasksToCancel) {
            task.cancelled = true;
            task.cancelActiveCall();
            task.abortActiveSpooler();
            task.cancelPendingCallbacks(pendingCallbacks);
            task.wakeSuspend();
        }
        synchronized (outboundLock) {
            outgoingSeqByPriority.clear();
            OutboundMessage queued;
            while ((queued = outboundQueue.poll()) != null) {
                outboundCount.decrementAndGet();
                queued.close();
            }
        }
        for (Iterator<Map.Entry<String, PendingCallback>> it = pendingCallbacks.entrySet().iterator();
             it.hasNext(); ) {
            Map.Entry<String, PendingCallback> entry = it.next();
            it.remove();
            entry.getValue().future().cancel(true);
        }
        executor.shutdownNow();
        spoolExecutor.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // Inbound Watch -> Companion handlers
    // -------------------------------------------------------------------------

    private void handleInboundReply(int pbType, String peerResponseIdentifier, byte[] payload) {
        if (peerResponseIdentifier == null || peerResponseIdentifier.isBlank()) {
            log("NSURLSESSIONPROXY dropped reply without peerResponseIdentifier pbType=" + pbType);
            return;
        }
        String key = peerResponseIdentifier.trim().toUpperCase(Locale.ROOT);
        PendingCallback pending = pendingCallbacks.remove(key);
        if (pending == null) {
            log("NSURLSESSIONPROXY unmatched callback reply pbType=" + pbType
                    + " corr=" + corrPrefix(key));
            return;
        }
        if (pending.expectedPbType() != pbType) {
            log("NSURLSESSIONPROXY mismatched callback reply " + pending.task().session.sessionTag
                    + " taskId=" + pending.task().taskId
                    + " expectedPbType=" + pending.expectedPbType()
                    + " actualPbType=" + pbType
                    + " corr=" + corrPrefix(key));
            pending.future().completeExceptionally(
                    new IllegalArgumentException("Unexpected callback reply pbType"));
            return;
        }
        pending.future().complete(new CallbackReply(pbType, payload.clone()));
    }

    private void handleStartedUp(byte[] payload) {
        NsurlSessionProxyCodec.StartedUp startedUp = NsurlSessionProxyCodec.decodeStartedUp(payload);
        String remoteLaunch = normalizeLaunchUuid(startedUp.launchUUID());
        if (remoteLaunch == null) {
            return;
        }
        List<ProxyTaskState> toCancel;
        synchronized (stateLock) {
            if (staleRemoteLaunchUuids.contains(remoteLaunch)) {
                log("NSURLSESSIONPROXY dropped stale StartedUp");
                return;
            }
            if (remoteLaunch.equals(currentRemoteLaunchUuid)) {
                return;
            }
            if (currentRemoteLaunchUuid != null) {
                recordStaleLaunchUuidLocked(currentRemoteLaunchUuid);
            }
            currentRemoteLaunchUuid = remoteLaunch;
            toCancel = resetAllSessionsLocked();
        }
        cancelTasksSilently(toCancel);
        log("NSURLSESSIONPROXY accepted peer StartedUp (resetTasks=" + toCancel.size() + ")");
    }

    private void handleCreateSession(
            String messageUuid,
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.CreateSession msg = NsurlSessionProxyCodec.decodeCreateSession(rawPayload);
        NsurlSessionProxyCodec.SessionMessage sm = msg.session();
        if (sm == null || sm.sessionIdentifier() == null || sm.sessionIdentifier().isEmpty()
                || sm.sessionIdentifier().indexOf('\0') >= 0 || sm.sessionIdentifier().length() > 16_384) {
            log("NSURLSESSIONPROXY dropped CreateSession missing/invalid sessionIdentifier");
            return;
        }

        SessionKey key = sessionKey(sm.sessionIdentifier(), sm.uuidString());
        SessionRoute observedRoute = resolveSessionRoute(
                laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass));
        String msgLaunch = normalizeLaunchUuid(sm.launchUUID());
        long seq = sm.sequenceNumber() != null ? sm.sequenceNumber() : 0L;

        // Deduplicate identical live (sessionIdentifier, uuidString) BEFORE sequenceNumber rejection
        // so retransmitted CreateSession frames (e.g. if Watch missed our CreateSessionReply) are
        // safely re-echoed without destroying active tasks or failing on duplicate seq.
        ProxySessionState dedupedExisting = null;
        synchronized (stateLock) {
            if (msgLaunch != null && staleRemoteLaunchUuids.contains(msgLaunch)) {
                log("NSURLSESSIONPROXY dropped stale launchUUID message");
                return;
            }
            boolean sameLaunchEpoch = msgLaunch == null
                    || (currentRemoteLaunchUuid != null && currentRemoteLaunchUuid.equals(msgLaunch));
            if (sameLaunchEpoch) {
                ProxySessionState candidate = sessionsById.get(key);
                if (candidate != null && !candidate.invalidated) {
                    if (seq != 0L) {
                        Long last = incomingSeqByPriority.get(observedRoute.idsPriority());
                        if (last == null || Long.compareUnsigned(seq, last) > 0) {
                            incomingSeqByPriority.put(observedRoute.idsPriority(), seq);
                        }
                    }
                    dedupedExisting = candidate;
                }
            }
        }
        if (dedupedExisting != null) {
            SessionRoute replyRoute = updateObservedRoute(
                    dedupedExisting, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);
            enqueueOutbound(new OutboundMessage(
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                    true,
                    newMessageUuid(),
                    normalizeResponseId(messageUuid),
                    false,
                    false,
                    replyRoute.laneName(),
                    replyRoute.protectionClass(),
                    (int) replyRoute.idsPriority(),
                    rawPayload));
            log("NSURLSESSIONPROXY CreateSession " + dedupedExisting.sessionTag
                    + " dedup=true cfgClass=" + dedupedExisting.config.archivedClassName()
                    + " bgReq=" + dedupedExisting.config.requiresBackgroundSession()
                    + " ignoreRespDisp=" + dedupedExisting.config.ignoreDidReceiveResponseDisposition()
                    + " idsTimeoutSec=" + dedupedExisting.config.idsMessageTimeout()
                    + " lane=" + replyRoute.laneName()
                    + " prio=" + replyRoute.idsPriority()
                    + " protClass=" + protectionClassLabel(replyRoute.protectionClass()));
            return;
        }

        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }

        NsurlSessionArchiveCodec.ArchivedSessionConfiguration config = defaultSessionConfig(sm.sessionIdentifier());
        boolean cfgFallback = false;
        String cfgFallbackReason = null;
        byte[] rawConfig = msg.configuration();
        if (rawConfig != null && rawConfig.length > 0) {
            try {
                config = NsurlSessionArchiveCodec.decodeSessionConfiguration(rawConfig);
            } catch (RuntimeException fallback) {
                cfgFallback = true;
                cfgFallbackReason = sanitizeShortReason(fallback);
            }
        }

        ProxySessionState session = null;
        boolean rejectedOverCapacity = false;
        synchronized (stateLock) {
            ProxySessionState existing = sessionsById.get(key);
            if (existing != null && !existing.invalidated) {
                session = existing;
            } else {
                if (sessionsById.size() >= MAX_SESSIONS) {
                    evictOneIdleSessionLocked();
                }
                if (sessionsById.size() >= MAX_SESSIONS) {
                    rejectedOverCapacity = true;
                } else {
                    String tag = "s" + nextSessionTag.getAndIncrement();
                    session = new ProxySessionState(
                            key,
                            tag,
                            sm.sessionIdentifier(),
                            normalizeSessionUuid(sm.uuidString()),
                            config,
                            msg.supportsRedirects(),
                            msg.delegateImplementsWillSendRequest(),
                            msg.delegateImplementsWillPerformRedirection(),
                            msg.delegateImplementsDidReceiveResponse(),
                            observedRoute);
                    sessionsById.put(key, session);
                }
            }
        }

        SessionRoute replyRoute = session != null
                ? updateObservedRoute(session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass)
                : observedRoute;

        // Always enqueue echoed CreateSession reply with exact incoming raw bytes.
        enqueueOutbound(new OutboundMessage(
                NsurlSessionProxyCodec.TYPE_CREATE_SESSION,
                true,
                newMessageUuid(),
                normalizeResponseId(messageUuid),
                false,
                false,
                replyRoute.laneName(),
                replyRoute.protectionClass(),
                (int) replyRoute.idsPriority(),
                rawPayload));

        if (rejectedOverCapacity) {
            log("NSURLSESSIONPROXY CreateSession rejected: MAX_SESSIONS reached");
            emitSessionBecameInvalidForUnknown(sm, replyRoute);
        } else {
            log("NSURLSESSIONPROXY CreateSession " + session.sessionTag
                    + " cfgClass=" + session.config.archivedClassName()
                    + " cfgFallback=" + cfgFallback
                    + (cfgFallbackReason != null ? "(" + cfgFallbackReason + ")" : "")
                    + " bgReq=" + session.config.requiresBackgroundSession()
                    + " disc=" + session.config.discretionary()
                    + " retryBg=" + session.config.allowsRetryForBackgroundDataTasks()
                    + " wifi=" + session.config.prefersInfraWiFi()
                    + " preserveBg=" + session.config.shouldPreserveBackgroundSessionDisposition()
                    + " ignoreRespDisp=" + session.config.ignoreDidReceiveResponseDisposition()
                    + " idsTimeoutSec=" + session.config.idsMessageTimeout()
                    + " willSend=" + session.delegateImplementsWillSendRequest
                    + " willRedir=" + session.delegateImplementsWillPerformRedirection
                    + " didRecvResp=" + session.delegateImplementsDidReceiveResponse
                    + " redirects=" + session.supportsRedirects
                    + " lane=" + replyRoute.laneName()
                    + " prio=" + replyRoute.idsPriority()
                    + " protClass=" + protectionClassLabel(replyRoute.protectionClass())
                    + " activeSessions=" + activeSessionCount());
        }
    }

    private void handleDataTaskWithRequest(
            String messageUuid,
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.DataTaskWithRequest msg =
                NsurlSessionProxyCodec.decodeDataTaskWithRequest(rawPayload);
        NsurlSessionProxyCodec.TaskMessage tm = msg.task();
        NsurlSessionProxyCodec.SessionMessage sm = tm != null ? tm.session() : null;
        Long taskId = tm != null ? tm.taskIdentifier() : null;
        if (sm == null || sm.sessionIdentifier() == null || taskId == null || taskId < 0L) {
            log("NSURLSESSIONPROXY dropped DataTaskWithRequest missing session/taskId");
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }

        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        SessionRoute activeRoute = updateObservedRoute(
                session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);

        byte[] currentRaw = extractArchiveList(msg.currentRequest());
        byte[] originalRaw = extractArchiveList(msg.originalRequest());
        if (currentRaw == null) {
            currentRaw = originalRaw;
        }
        if (originalRaw == null) {
            originalRaw = currentRaw;
        }

        NsurlSessionArchiveCodec.ArchivedRequest decodedCurrent = null;
        NsurlSessionArchiveCodec.ArchivedRequest decodedOriginal = null;
        long decodeErrorCode = 0L;
        String decodeErrorDesc = null;

        if (currentRaw == null || currentRaw.length == 0) {
            decodeErrorCode = NSURL_ERROR_BAD_URL;
            decodeErrorDesc = "bad URL";
        } else {
            try {
                decodedCurrent = NsurlSessionArchiveCodec.decodeRequest(currentRaw);
                if (originalRaw != null && originalRaw != currentRaw && originalRaw.length > 0) {
                    try {
                        decodedOriginal = NsurlSessionArchiveCodec.decodeRequest(originalRaw);
                    } catch (IllegalArgumentException ignored) {
                        decodedOriginal = decodedCurrent;
                    }
                } else {
                    decodedOriginal = decodedCurrent;
                }
            } catch (IllegalArgumentException invalidReq) {
                decodeErrorCode = classifyRequestDecodeError(invalidReq);
                decodeErrorDesc = decodeErrorCode == NSURL_ERROR_UNSUPPORTED_URL
                        ? "unsupported URL"
                        : "bad URL";
            }
        }

        ProxyTaskState priorTaskToCancel = null;
        ProxyTaskState newTask = null;
        boolean rejectSessionInvalid = false;
        SessionRoute rejectRoute = null;
        synchronized (stateLock) {
            if (session.invalidated || session.finishing) {
                rejectSessionInvalid = true;
                rejectRoute = session.route;
            } else {
                Long prevTaskSeq = session.lastTaskSeqByTaskId.get(taskId);
                Long rawTaskSeq = msg.taskSequenceNumber();
                boolean activeTaskExists = session.tasksById.containsKey(taskId);
                if (rawTaskSeq != null) {
                    long incomingTaskSeq = rawTaskSeq;
                    if (prevTaskSeq != null && Long.compareUnsigned(incomingTaskSeq, prevTaskSeq) <= 0) {
                        log("NSURLSESSIONPROXY dropped stale DataTaskWithRequest "
                                + session.sessionTag + " taskId=" + taskId
                                + " taskSeq=" + incomingTaskSeq + " prevTaskSeq=" + prevTaskSeq);
                        return;
                    }
                    priorTaskToCancel = session.tasksById.remove(taskId);
                    session.lastTaskSeqByTaskId.put(taskId, incomingTaskSeq);
                } else {
                    if (activeTaskExists) {
                        log("NSURLSESSIONPROXY dropped duplicate active DataTaskWithRequest "
                                + session.sessionTag + " taskId=" + taskId + " taskSeq=absent");
                        return;
                    }
                    session.lastTaskSeqByTaskId.remove(taskId);
                }
                if (session.tasksById.size() >= MAX_TASKS_PER_SESSION) {
                    log("NSURLSESSIONPROXY rejected DataTaskWithRequest "
                            + session.sessionTag + ": session task limit reached");
                    return;
                }
                newTask = new ProxyTaskState(
                        session,
                        taskId,
                        decodedOriginal,
                        decodedCurrent,
                        decodeErrorCode,
                        decodeErrorDesc);
                session.tasksById.put(taskId, newTask);
            }
        }
        if (rejectSessionInvalid) {
            emitSessionBecameInvalidForUnknown(sm, rejectRoute);
            return;
        }

        if (priorTaskToCancel != null) {
            cancelTaskAndEmitOnce(priorTaskToCancel);
        }

        byte[] taskInfoBytes = encodeTaskInfoSnapshot(newTask, null);
        // Apple nsurlsessiond omits sequenceNumber, idsPriority, and launchUUID on isResponse=true replies.
        NsurlSessionProxyCodec.TaskMessage replyTaskMsg = new NsurlSessionProxyCodec.TaskMessage(
                new NsurlSessionProxyCodec.SessionMessage(
                        session.sessionIdentifier,
                        session.uuidString,
                        null,
                        null,
                        null),
                taskId);
        byte[] replyPayload = NsurlSessionProxyCodec.encodeDataTaskWithRequestReply(
                new NsurlSessionProxyCodec.DataTaskWithRequestReply(replyTaskMsg, taskInfoBytes));
        enqueueOutbound(new OutboundMessage(
                NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST,
                true,
                newMessageUuid(),
                normalizeResponseId(messageUuid),
                false,
                false,
                activeRoute.laneName(),
                activeRoute.protectionClass(),
                (int) activeRoute.idsPriority(),
                replyPayload));
        String method = decodedCurrent != null ? decodedCurrent.method() : "none";
        String origin = decodedCurrent != null ? sanitizeOrigin(decodedCurrent.url()) : null;
        log("NSURLSESSIONPROXY DataTaskWithRequest " + session.sessionTag
                + " taskId=" + taskId
                + " method=" + method
                + " origin=" + (origin != null ? origin : "none")
                + " taskSeq=" + (msg.taskSequenceNumber() != null ? msg.taskSequenceNumber() : "absent")
                + (decodeErrorCode != 0L ? " decodeError=" + decodeErrorCode : ""));
    }

    private void handleResumeTask(
            String messageUuid,
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.ResumeTask msg = NsurlSessionProxyCodec.decodeResumeTask(rawPayload);
        NsurlSessionProxyCodec.TaskMessage tm = msg.task();
        NsurlSessionProxyCodec.SessionMessage sm = tm != null ? tm.session() : null;
        Long taskId = tm != null ? tm.taskIdentifier() : null;
        if (sm == null || sm.sessionIdentifier() == null || taskId == null) {
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }

        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        SessionRoute activeRoute = updateObservedRoute(
                session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);

        byte[] addProps = msg.additionalProperties();
        if (addProps != null && addProps.length > 0) {
            try {
                NsurlSessionArchiveCodec.decodeAdditionalProperties(addProps);
            } catch (RuntimeException ignored) {
                log("NSURLSESSIONPROXY ResumeTask " + session.sessionTag
                        + " additionalProperties ignored (" + ignored.getClass().getSimpleName() + ")");
            }
        }

        // Immediately enqueue echoed ResumeTask reply before dispatching async HTTP worker.
        enqueueOutbound(new OutboundMessage(
                NsurlSessionProxyCodec.TYPE_RESUME_TASK,
                true,
                newMessageUuid(),
                normalizeResponseId(messageUuid),
                false,
                false,
                activeRoute.laneName(),
                activeRoute.protectionClass(),
                (int) activeRoute.idsPriority(),
                rawPayload));

        ProxyTaskState task;
        boolean shouldLaunch = false;
        synchronized (stateLock) {
            task = session.tasksById.get(taskId);
            if (task != null && !task.cancelled && !task.completedEmitted.get()) {
                synchronized (task.suspendLock) {
                    task.suspended = false;
                    task.suspendCount = 0L;
                    task.state = NsurlSessionArchiveCodec.TASK_STATE_RUNNING;
                    if (!task.started) {
                        task.started = true;
                        shouldLaunch = true;
                    } else {
                        task.suspendLock.notifyAll();
                    }
                }
            }
        }

        log("NSURLSESSIONPROXY ResumeTask " + session.sessionTag
                + " taskId=" + taskId
                + " found=" + (task != null)
                + " launched=" + shouldLaunch);

        if (shouldLaunch && task != null) {
            final ProxySessionState taskSession = session;
            final ProxyTaskState taskToRun = task;
            try {
                executor.execute(() -> executeTask(taskSession, taskToRun));
            } catch (RejectedExecutionException rejected) {
                if (!closed.get()) {
                    completeTaskOnce(
                            taskSession,
                            taskToRun,
                            new ProxyTaskException(
                                    NSURL_ERROR_RESOURCE_UNAVAILABLE,
                                    "resource unavailable",
                                    null));
                }
            }
        }
    }

    private void handleCancelTask(
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.CancelTask msg = NsurlSessionProxyCodec.decodeCancelTask(rawPayload);
        NsurlSessionProxyCodec.TaskMessage tm = msg.task();
        NsurlSessionProxyCodec.SessionMessage sm = tm != null ? tm.session() : null;
        Long taskId = tm != null ? tm.taskIdentifier() : null;
        if (sm == null || sm.sessionIdentifier() == null || taskId == null) {
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }
        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        updateObservedRoute(session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);

        ProxyTaskState task;
        synchronized (stateLock) {
            task = session.tasksById.get(taskId);
        }
        log("NSURLSESSIONPROXY CancelTask " + session.sessionTag
                + " taskId=" + taskId + " found=" + (task != null));
        if (task != null) {
            cancelTaskAndEmitOnce(task);
        }
    }

    private void handleSuspendTask(
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.SuspendTask msg = NsurlSessionProxyCodec.decodeSuspendTask(rawPayload);
        NsurlSessionProxyCodec.TaskMessage tm = msg.task();
        NsurlSessionProxyCodec.SessionMessage sm = tm != null ? tm.session() : null;
        Long taskId = tm != null ? tm.taskIdentifier() : null;
        if (sm == null || sm.sessionIdentifier() == null || taskId == null) {
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }
        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        updateObservedRoute(session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);

        synchronized (stateLock) {
            ProxyTaskState task = session.tasksById.get(taskId);
            if (task != null && !task.cancelled && !task.completedEmitted.get()) {
                synchronized (task.suspendLock) {
                    task.suspended = true;
                    task.suspendCount++;
                    if (task.state == NsurlSessionArchiveCodec.TASK_STATE_RUNNING) {
                        task.state = NsurlSessionArchiveCodec.TASK_STATE_SUSPENDED;
                    }
                }
            }
        }
    }

    private void handleSetTaskDescription(
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.SetTaskDescription msg =
                NsurlSessionProxyCodec.decodeSetTaskDescription(rawPayload);
        NsurlSessionProxyCodec.TaskMessage tm = msg.task();
        NsurlSessionProxyCodec.SessionMessage sm = tm != null ? tm.session() : null;
        Long taskId = tm != null ? tm.taskIdentifier() : null;
        if (sm == null || sm.sessionIdentifier() == null || taskId == null) {
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }
        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        updateObservedRoute(session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);
        synchronized (stateLock) {
            ProxyTaskState task = session.tasksById.get(taskId);
            if (task != null) {
                task.taskDescription = sanitizeDescription(msg.taskDescription());
            }
        }
    }

    private void handleSetTaskPriority(
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.SetTaskPriority msg =
                NsurlSessionProxyCodec.decodeSetTaskPriority(rawPayload);
        NsurlSessionProxyCodec.TaskMessage tm = msg.task();
        NsurlSessionProxyCodec.SessionMessage sm = tm != null ? tm.session() : null;
        Long taskId = tm != null ? tm.taskIdentifier() : null;
        if (sm == null || sm.sessionIdentifier() == null || taskId == null) {
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }
        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        updateObservedRoute(session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);
        synchronized (stateLock) {
            ProxyTaskState task = session.tasksById.get(taskId);
            if (task != null) {
                task.taskPriority = msg.priority();
            }
        }
    }

    private void handleInvalidateSession(
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.InvalidateSession msg =
                NsurlSessionProxyCodec.decodeInvalidateSession(rawPayload);
        NsurlSessionProxyCodec.SessionMessage sm = msg.session();
        if (sm == null || sm.sessionIdentifier() == null) {
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }

        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        updateObservedRoute(session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);

        if (msg.shouldCancel()) {
            List<ProxyTaskState> toCancel;
            synchronized (stateLock) {
                session.invalidated = true;
                session.finishing = true;
                sessionsById.remove(session.key, session);
                toCancel = new ArrayList<>(session.tasksById.values());
                session.tasksById.clear();
            }
            log("NSURLSESSIONPROXY InvalidateSession " + session.sessionTag
                    + " shouldCancel=true cancelTasks=" + toCancel.size());
            for (ProxyTaskState task : toCancel) {
                cancelTaskAndEmitOnce(task);
            }
            emitSessionBecameInvalidOnce(session);
        } else {
            boolean emptyNow;
            int remainingTasks;
            synchronized (stateLock) {
                session.finishing = true;
                remainingTasks = session.tasksById.size();
                emptyNow = remainingTasks == 0;
                if (emptyNow) {
                    session.invalidated = true;
                    sessionsById.remove(session.key, session);
                }
            }
            log("NSURLSESSIONPROXY InvalidateSession " + session.sessionTag
                    + " shouldCancel=false remainingTasks=" + remainingTasks);
            if (emptyNow) {
                emitSessionBecameInvalidOnce(session);
            }
        }
    }

    private void handleUploadBodyData(
            String messageUuid,
            String laneName,
            int inboundPriority,
            int otrProtectionClass,
            byte[] rawPayload) {
        NsurlSessionProxyCodec.UploadBodyData msg =
                NsurlSessionProxyCodec.decodeUploadBodyData(rawPayload);
        NsurlSessionProxyCodec.TaskMessage tm = msg.task();
        NsurlSessionProxyCodec.SessionMessage sm = tm != null ? tm.session() : null;
        Long taskId = tm != null ? tm.taskIdentifier() : null;
        if (sm == null || sm.sessionIdentifier() == null || taskId == null) {
            return;
        }
        if (!acceptInboundSessionMessage(sm, laneName, inboundPriority)) {
            return;
        }
        ProxySessionState session = findSession(sm.sessionIdentifier(), sm.uuidString());
        if (session == null) {
            emitSessionBecameInvalidForUnknown(
                    sm,
                    resolveSessionRoute(
                            laneName, sm.idsPriority(), inboundPriority, effectiveProtectionClass(otrProtectionClass)));
            return;
        }
        SessionRoute activeRoute = updateObservedRoute(
                session, sm.idsPriority(), laneName, inboundPriority, otrProtectionClass);

        ProxyTaskState task;
        synchronized (stateLock) {
            task = session.tasksById.get(taskId);
        }
        if (task != null && !task.cancelled && !task.completedEmitted.get()) {
            byte[] chunk = msg.bodyData();
            if (chunk != null && !task.appendUploadChunk(chunk)) {
                log("NSURLSESSIONPROXY UploadBodyData " + session.sessionTag
                        + " exceeded 1 MiB cap taskId=" + taskId);
            }
        }

        // Reply with empty UploadBodyData (pbType=2001, isResponse=true).
        enqueueOutbound(new OutboundMessage(
                NsurlSessionProxyCodec.TYPE_UPLOAD_BODY_DATA,
                true,
                newMessageUuid(),
                normalizeResponseId(messageUuid),
                false,
                false,
                activeRoute.laneName(),
                activeRoute.protectionClass(),
                (int) activeRoute.idsPriority(),
                new byte[0]));
    }

    // -------------------------------------------------------------------------
    // Async HTTP Worker Execution (never runs on HCI/UTun event loop)
    // -------------------------------------------------------------------------

    private void executeTask(ProxySessionState session, ProxyTaskState task) {
        try {
            checkNotCancelled(task);
            if (task.initialDecodeErrorCode != 0L) {
                completeTaskOnce(
                        session,
                        task,
                        new ProxyTaskException(
                                task.initialDecodeErrorCode,
                                task.initialDecodeErrorDesc,
                                null));
                return;
            }
            if (task.isUploadBodyOverflow()) {
                completeTaskOnce(
                        session,
                        task,
                        new ProxyTaskException(
                                NSURL_ERROR_RESOURCE_UNAVAILABLE,
                                "upload body exceeds size limit",
                                null));
                return;
            }

            NsurlSessionArchiveCodec.ArchivedRequest currentReq = task.currentRequest;
            if (currentReq == null) {
                completeTaskOnce(
                        session,
                        task,
                        new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", null));
                return;
            }

            // Pre-validate before any delegate round-trip or network dial.
            urlPolicy.validate(currentReq.url());

            // 1. Optional WillSendRequest (1002) — Apple nsurlsessiond only invokes this
            //    for background sessions (_nsurlsessionproxy_requiresBackgroundSession).
            if (session.delegateImplementsWillSendRequest && session.config.requiresBackgroundSession()) {
                currentReq = performWillSendRequest(session, task, currentReq);
                task.currentRequest = currentReq;
                urlPolicy.validate(currentReq.url());
            }

            byte[] uploadedBody = task.copyUploadedBody();
            URI initialUrl = currentReq.url();

            // 2. HTTP Execution + Manual Redirect Loop (up to MAX_REDIRECTS hops)
            Call finalCall = null;
            Response finalResponse = null;
            NsurlSessionArchiveCodec.ArchivedHttpResponse finalArchivedResponse = null;
            int redirectHops = 0;

            try {
                while (true) {
                    checkNotCancelled(task);
                    awaitNotSuspended(task);
                    urlPolicy.validate(currentReq.url());

                    byte[] requestBodyBytes = currentReq.body();
                    if (requestBodyBytes == null
                            && uploadedBody != null
                            && !"GET".equals(currentReq.method())
                            && !"HEAD".equals(currentReq.method())) {
                        requestBodyBytes = uploadedBody;
                    }
                    boolean crossOrigin = redirectHops > 0 && !sameOrigin(initialUrl, currentReq.url());
                    Request okRequest = buildOkHttpRequest(session, currentReq, requestBodyBytes, crossOrigin);
                    long bytesToSend = requestBodyBytes == null ? 0L : requestBodyBytes.length;
                    task.countOfBytesExpectedToSend = bytesToSend;

                    Call call = selectHttpClientFor(okRequest.url()).newCall(okRequest);
                    task.setActiveCall(call);
                    Response response = null;
                    boolean handedOff = false;
                    try {
                        try {
                            checkNotCancelled(task);
                            response = call.execute();
                        } catch (IOException ioEx) {
                            if (closed.get() || task.cancelled) {
                                throw new CancelledTaskException();
                            }
                            throw mapIoException(ioEx, sanitizeOrigin(currentReq.url()));
                        }
                        task.countOfBytesSent = bytesToSend;

                        NsurlSessionArchiveCodec.ArchivedHttpResponse archivedResp =
                                toArchivedHttpResponse(currentReq.url(), response);
                        String location = findHeaderIgnoreCase(archivedResp.headers(), "Location");

                        if (isRedirectStatus(archivedResp.statusCode())
                                && location != null
                                && !location.isBlank()) {
                            if (redirectHops >= MAX_REDIRECTS) {
                                throw new ProxyTaskException(
                                        NSURL_ERROR_HTTP_TOO_MANY_REDIRECTS,
                                        "too many HTTP redirects",
                                        sanitizeOrigin(currentReq.url()));
                            }

                            URI nextUri = resolveRedirectUri(currentReq.url(), location.trim());
                            urlPolicy.validate(nextUri);

                            NsurlSessionArchiveCodec.ArchivedRequest proposedRedirect =
                                    buildRedirectRequest(currentReq, archivedResp.statusCode(), nextUri);

                            if (session.supportsRedirects && session.delegateImplementsWillPerformRedirection) {
                                NsurlSessionArchiveCodec.ArchivedRequest watchNext =
                                        performWillPerformRedirection(session, task, proposedRedirect, archivedResp);
                                if (watchNext == null) {
                                    // Watch declined redirect -> deliver this 3xx response directly.
                                    finalCall = call;
                                    finalResponse = response;
                                    finalArchivedResponse = archivedResp;
                                    handedOff = true;
                                    break;
                                }
                                urlPolicy.validate(watchNext.url());
                                currentReq = watchNext;
                                task.currentRequest = currentReq;
                            } else {
                                currentReq = proposedRedirect;
                                task.currentRequest = currentReq;
                            }
                            redirectHops++;
                            continue;
                        }

                        finalCall = call;
                        finalResponse = response;
                        finalArchivedResponse = archivedResp;
                        handedOff = true;
                        break;
                    } finally {
                        if (!handedOff) {
                            if (response != null) {
                                response.close();
                            }
                            task.clearActiveCall(call);
                        }
                    }
                }

                // 3. DidReceiveResponse (1003)
                task.response = finalArchivedResponse;
                task.countOfBytesExpectedToReceive = finalArchivedResponse.expectedContentLength();
                byte[] encodedResp = NsurlSessionArchiveCodec.encodeHttpResponse(finalArchivedResponse);
                String safeContentRange = sanitizeContentRange(
                        findHeaderIgnoreCase(finalArchivedResponse.headers(), "Content-Range"));
                log("NSURLSESSIONPROXY HTTP response " + session.sessionTag
                        + " taskId=" + task.taskId
                        + " status=" + finalArchivedResponse.statusCode()
                        + " expectedBytes=" + finalArchivedResponse.expectedContentLength()
                        + " respArchiveBytes=" + encodedResp.length
                        + " hdrCount=" + finalArchivedResponse.headers().size()
                        + " hasCL=" + (finalArchivedResponse.expectedContentLength() >= 0L)
                        + (safeContentRange != null ? " contentRange=" + safeContentRange : ""));

                boolean proceed = performDidReceiveResponse(session, task, encodedResp);
                if (!proceed) {
                    throw new CancelledTaskException();
                }

                // 4. DidReceiveData (1006) bounded-spool + sliding-window 6 KiB single-frame chunks
                boolean[] responseOwnedBySpooler = {false};
                try {
                    streamResponseBody(session, task, finalCall, finalResponse, responseOwnedBySpooler);
                } finally {
                    if (responseOwnedBySpooler[0]) {
                        finalResponse = null;
                    }
                }
            } finally {
                if (finalResponse != null) {
                    finalResponse.close();
                }
                if (finalCall != null) {
                    task.clearActiveCall(finalCall);
                }
            }

            // 5. TaskCompleted (1005) — success
            completeTaskOnce(session, task, null);
        } catch (CancelledTaskException cancelled) {
            completeTaskOnce(
                    session,
                    task,
                    new ProxyTaskException(
                            NSURL_ERROR_CANCELLED,
                            "cancelled",
                            sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null)));
        } catch (ProxyTaskException proxyErr) {
            completeTaskOnce(session, task, proxyErr);
            } catch (RuntimeException unexpected) {
            log("NSURLSESSIONPROXY worker failure " + session.sessionTag
                    + " taskId=" + task.taskId
                    + " (" + unexpected.getClass().getSimpleName() + ")");
            completeTaskOnce(
                    session,
                    task,
                    new ProxyTaskException(NSURL_ERROR_UNKNOWN, "request failed", null));
        }
    }

    private NsurlSessionArchiveCodec.ArchivedRequest performWillSendRequest(
            ProxySessionState session,
            ProxyTaskState task,
            NsurlSessionArchiveCodec.ArchivedRequest currentReq)
            throws ProxyTaskException, CancelledTaskException {
        byte[] encodedReq = NsurlSessionArchiveCodec.encodeRequest(currentReq);
        CallbackReply reply = sendAndAwaitCallback(
                session,
                task,
                NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST,
                tm -> NsurlSessionProxyCodec.encodeWillSendRequest(
                        new NsurlSessionProxyCodec.WillSendRequest(
                                tm,
                                new NsurlSessionProxyCodec.ProxyRequest(encodedReq),
                                null)));
        NsurlSessionProxyCodec.WillSendRequest parsed;
        try {
            parsed = NsurlSessionProxyCodec.decodeWillSendRequest(reply.payload());
        } catch (IllegalArgumentException badReply) {
            throw new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", sanitizeOrigin(currentReq.url()));
        }
        byte[] modifiedArchive = extractArchiveList(parsed.request());
        if (modifiedArchive == null || modifiedArchive.length == 0) {
            throw new CancelledTaskException();
        }
        try {
            return NsurlSessionArchiveCodec.decodeRequest(modifiedArchive);
        } catch (IllegalArgumentException invalidMod) {
            long code = classifyRequestDecodeError(invalidMod);
            throw new ProxyTaskException(
                    code,
                    code == NSURL_ERROR_UNSUPPORTED_URL ? "unsupported URL" : "bad URL",
                    null);
        }
    }

    private NsurlSessionArchiveCodec.ArchivedRequest performWillPerformRedirection(
            ProxySessionState session,
            ProxyTaskState task,
            NsurlSessionArchiveCodec.ArchivedRequest proposedReq,
            NsurlSessionArchiveCodec.ArchivedHttpResponse redirectResp)
            throws ProxyTaskException, CancelledTaskException {
        byte[] encodedReq = NsurlSessionArchiveCodec.encodeRequest(proposedReq);
        byte[] encodedResp = NsurlSessionArchiveCodec.encodeHttpResponse(redirectResp);
        CallbackReply reply = sendAndAwaitCallback(
                session,
                task,
                NsurlSessionProxyCodec.TYPE_WILL_PERFORM_REDIRECTION,
                tm -> NsurlSessionProxyCodec.encodeWillPerformRedirection(
                        new NsurlSessionProxyCodec.WillPerformRedirection(
                                tm,
                                new NsurlSessionProxyCodec.ProxyRequest(encodedReq),
                                new NsurlSessionProxyCodec.ProxyResponse(encodedResp))));
        NsurlSessionProxyCodec.WillPerformRedirectionReply parsed;
        try {
            parsed = NsurlSessionProxyCodec.decodeWillPerformRedirectionReply(reply.payload());
        } catch (IllegalArgumentException badReply) {
            throw new ProxyTaskException(
                    NSURL_ERROR_BAD_URL, "bad URL", sanitizeOrigin(proposedReq.url()));
        }
        byte[] nextArchive = extractArchiveList(parsed.request());
        if (nextArchive == null || nextArchive.length == 0) {
            return null;
        }
        try {
            return NsurlSessionArchiveCodec.decodeRequest(nextArchive);
        } catch (IllegalArgumentException invalidMod) {
            long code = classifyRequestDecodeError(invalidMod);
            throw new ProxyTaskException(
                    code,
                    code == NSURL_ERROR_UNSUPPORTED_URL ? "unsupported URL" : "bad URL",
                    null);
        }
    }

    private boolean performDidReceiveResponse(
            ProxySessionState session,
            ProxyTaskState task,
            byte[] encodedResp)
            throws ProxyTaskException, CancelledTaskException {
        boolean waitDisposition = session.delegateImplementsDidReceiveResponse
                && !session.config.ignoreDidReceiveResponseDisposition();
        if (!waitDisposition) {
            boolean enqueued;
            synchronized (outboundLock) {
                if (closed.get() || task.cancelled || task.completedEmitted.get()) {
                    throw new CancelledTaskException();
                }
                if (outboundCount.get() >= MAX_OUTBOUND_QUEUE_SIZE) {
                    log("NSURLSESSIONPROXY outbound queue full; dropped pbType="
                            + NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE);
                    enqueued = false;
                } else {
                    SessionRoute usedRoute = session.route;
                    NsurlSessionProxyCodec.TaskMessage tm = nextOutboundTaskMessageLocked(
                            session, usedRoute.idsPriority(), task.taskId);
                    long proxySeq = tm.session().sequenceNumber() != null ? tm.session().sequenceNumber() : -1L;
                    byte[] payload = NsurlSessionProxyCodec.encodeDidReceiveResponse(
                            new NsurlSessionProxyCodec.DidReceiveResponse(
                                    tm, new NsurlSessionProxyCodec.ProxyResponse(encodedResp)));
                    enqueued = enqueueOutboundLocked(new OutboundMessage(
                            NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE,
                            false,
                            newMessageUuid(),
                            null,
                            false,
                            false,
                            usedRoute.laneName(),
                            usedRoute.protectionClass(),
                            (int) usedRoute.idsPriority(),
                            proxySeq,
                            payload));
                }
            }
            if (!enqueued) {
                if (closed.get() || task.cancelled) {
                    throw new CancelledTaskException();
                }
                throw new ProxyTaskException(
                        NSURL_ERROR_RESOURCE_UNAVAILABLE,
                        "outbound queue full",
                        sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null));
            }
            return true;
        }

        CallbackReply reply = sendAndAwaitCallback(
                session,
                task,
                NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE,
                tm -> NsurlSessionProxyCodec.encodeDidReceiveResponse(
                        new NsurlSessionProxyCodec.DidReceiveResponse(
                                tm, new NsurlSessionProxyCodec.ProxyResponse(encodedResp))));
        NsurlSessionProxyCodec.DidReceiveResponseReply parsed;
        try {
            parsed = NsurlSessionProxyCodec.decodeDidReceiveResponseReply(reply.payload());
        } catch (IllegalArgumentException badReply) {
            return false;
        }
        int disposition = parsed.disposition() != null
                ? parsed.disposition()
                : NsurlSessionProxyCodec.DISPOSITION_ALLOW;
        return disposition != NsurlSessionProxyCodec.DISPOSITION_CANCEL;
    }

    private record InFlightCallback(
            String msgUuid,
            PendingCallback pending,
            CompletableFuture<CallbackReply> future,
            SessionRoute usedRoute,
            long proxySeq,
            int pbType,
            int dataBytes) {
    }

    private void streamResponseBody(
            ProxySessionState session,
            ProxyTaskState task,
            Call finalCall,
            Response finalResponse,
            boolean[] responseOwnedBySpooler)
            throws ProxyTaskException, CancelledTaskException {
        ResponseBody body = finalResponse.body();
        if (body == null) {
            return;
        }
        String origin = sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null);
        InputStream rawStream = body.byteStream();
        Runnable cancelUpstream = finalCall != null ? finalCall::cancel : () -> {};
        ResponseBodySpooler spooler = null;
        boolean spoolerStarted = false;
        try {
            spooler = new ResponseBodySpooler(
                    rawStream,
                    finalResponse,
                    cancelUpstream,
                    MAX_RESPONSE_BYTES,
                    SPOOL_IN_MEMORY_LIMIT_BYTES,
                    origin,
                    () -> task.cancelled || closed.get(),
                    closed,
                    this::log,
                    ResponseBodySpooler::createPrivateTempFile);
            task.setActiveSpooler(spooler);
            try {
                ResponseBodySpooler active = spooler;
                spoolExecutor.execute(active::runProducer);
                spoolerStarted = true;
                responseOwnedBySpooler[0] = true;
            } catch (RejectedExecutionException rejected) {
                task.clearActiveSpooler(spooler);
                spooler.closeWithoutClosingSource();
                spooler = null;
            }

            long totalSent = 0L;
            long totalAcked = 0L;
            int chunkCount = 0;
            int inFlightBytes = 0;
            Deque<InFlightCallback> inFlight = new ArrayDeque<>();
            byte[] buffer = new byte[CHUNK_SIZE_BYTES];
            ProxyTaskException pendingStreamError = null;
            try {
                while (true) {
                    checkNotCancelled(task);
                    // Drain any head chunks already acknowledged by the Watch.
                    while (!inFlight.isEmpty() && inFlight.peekFirst().future().isDone()) {
                        InFlightCallback head = inFlight.pollFirst();
                        awaitCallback(session, task, head, effectiveReplyTimeoutMs(session));
                        inFlightBytes -= head.dataBytes();
                        totalAcked += head.dataBytes();
                        task.countOfBytesReceived = totalAcked;
                    }
                    awaitNotSuspended(task);
                    // Enforce sliding-window ceiling and preserve outbound queue headroom.
                    while (!inFlight.isEmpty()
                            && (inFlightBytes >= MAX_IN_FLIGHT_DATA_BYTES
                                    || outboundCount.get()
                                            >= MAX_OUTBOUND_QUEUE_SIZE - OUTBOUND_PIPELINE_HEADROOM)) {
                        InFlightCallback head = inFlight.pollFirst();
                        awaitCallback(session, task, head, effectiveReplyTimeoutMs(session));
                        inFlightBytes -= head.dataBytes();
                        totalAcked += head.dataBytes();
                        task.countOfBytesReceived = totalAcked;
                    }

                    int read;
                    try {
                        read = spoolerStarted
                                ? readChunkFromSpooler(spooler, buffer, task)
                                : readChunk(rawStream, buffer, task);
                    } catch (IOException ioEx) {
                        if (closed.get() || task.cancelled) {
                            throw new CancelledTaskException();
                        }
                        pendingStreamError = mapIoException(ioEx, origin);
                        break;
                    } catch (ProxyTaskException streamErr) {
                        pendingStreamError = streamErr;
                        break;
                    }
                    if (read <= 0) {
                        break;
                    }
                    if (totalSent + read > MAX_RESPONSE_BYTES) {
                        pendingStreamError = new ProxyTaskException(
                                NSURL_ERROR_RESOURCE_UNAVAILABLE,
                                "response exceeds maximum size",
                                origin);
                        break;
                    }
                    checkNotCancelled(task);
                    byte[] chunk = read == buffer.length ? buffer.clone() : Arrays.copyOf(buffer, read);
                    InFlightCallback enqueued;
                    try {
                        enqueued = enqueueCallback(
                                session,
                                task,
                                NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA,
                                read,
                                tm -> NsurlSessionProxyCodec.encodeDidReceiveData(
                                        new NsurlSessionProxyCodec.DidReceiveData(tm, chunk)));
                    } finally {
                        Arrays.fill(chunk, (byte) 0);
                    }
                    inFlight.addLast(enqueued);
                    inFlightBytes += read;
                    totalSent += read;
                    chunkCount++;
                }

                // Strictly drain EVERY already-enqueued DidReceiveData ACK in FIFO order before
                // emitting TaskCompleted (1005) — on both normal EOF and mid-body stream errors!
                while (!inFlight.isEmpty()) {
                    InFlightCallback head = inFlight.pollFirst();
                    awaitCallback(session, task, head, effectiveReplyTimeoutMs(session));
                    inFlightBytes -= head.dataBytes();
                    totalAcked += head.dataBytes();
                    task.countOfBytesReceived = totalAcked;
                }
                if (pendingStreamError != null) {
                    throw pendingStreamError;
                }
                String spoolMode = spoolerStarted ? spooler.mode() : "direct";
                log("NSURLSESSIONPROXY streamed response " + session.sessionTag
                        + " taskId=" + task.taskId
                        + " chunks=" + chunkCount
                        + " bytes=" + totalAcked
                        + " spooled=" + spoolMode);
            } finally {
                while (!inFlight.isEmpty()) {
                    InFlightCallback remaining = inFlight.pollFirst();
                    pendingCallbacks.remove(remaining.msgUuid(), remaining.pending());
                    task.clearPendingCallback(remaining.msgUuid());
                    remaining.future().cancel(true);
                }
                Arrays.fill(buffer, (byte) 0);
            }
        } finally {
            if (spooler != null) {
                task.clearActiveSpooler(spooler);
                spooler.close();
            } else {
                closeQuietly(rawStream);
            }
        }
    }

    private int readChunkFromSpooler(
            ResponseBodySpooler spooler, byte[] buffer, ProxyTaskState task)
            throws IOException, ProxyTaskException, CancelledTaskException {
        int total = 0;
        while (total < buffer.length) {
            checkNotCancelled(task);
            int n;
            try {
                n = spooler.read(buffer, total, buffer.length - total);
            } catch (IOException ioEx) {
                if (total > 0) {
                    // Deliver already-read valid tail bytes first; spooler retains networkError
                    // and will rethrow it immediately on the next call.
                    break;
                }
                throw ioEx;
            }
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    private int readChunk(InputStream in, byte[] buffer, ProxyTaskState task)
            throws IOException, CancelledTaskException {
        int total = 0;
        while (total < buffer.length) {
            checkNotCancelled(task);
            int n = in.read(buffer, total, buffer.length - total);
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    private CallbackReply sendAndAwaitCallback(
            ProxySessionState session,
            ProxyTaskState task,
            int pbType,
            Function<NsurlSessionProxyCodec.TaskMessage, byte[]> payloadEncoder)
            throws ProxyTaskException, CancelledTaskException {
        InFlightCallback cb = enqueueCallback(session, task, pbType, 0, payloadEncoder);
        return awaitCallback(session, task, cb, effectiveReplyTimeoutMs(session));
    }

    private InFlightCallback enqueueCallback(
            ProxySessionState session,
            ProxyTaskState task,
            int pbType,
            int dataBytes,
            Function<NsurlSessionProxyCodec.TaskMessage, byte[]> payloadEncoder)
            throws ProxyTaskException, CancelledTaskException {
        checkNotCancelled(task);
        String msgUuid = newMessageUuid();
        CompletableFuture<CallbackReply> future = new CompletableFuture<>();
        PendingCallback pending = new PendingCallback(task, pbType, future);
        boolean enqueued;
        SessionRoute usedRoute;
        long proxySeq;
        synchronized (outboundLock) {
            if (closed.get() || task.cancelled || task.completedEmitted.get()) {
                throw new CancelledTaskException();
            }
            if (outboundCount.get() >= MAX_OUTBOUND_QUEUE_SIZE) {
                log("NSURLSESSIONPROXY outbound queue full; dropped " + session.sessionTag
                        + " taskId=" + task.taskId + " pbType=" + pbType);
                throw new ProxyTaskException(
                        NSURL_ERROR_RESOURCE_UNAVAILABLE,
                        "outbound queue full",
                        sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null));
            }
            if (!task.addPendingCallback(msgUuid, future)) {
                throw new CancelledTaskException();
            }
            try {
                usedRoute = session.route;
                NsurlSessionProxyCodec.TaskMessage tm = nextOutboundTaskMessageLocked(
                        session, usedRoute.idsPriority(), task.taskId);
                proxySeq = tm.session().sequenceNumber() != null ? tm.session().sequenceNumber() : -1L;
                byte[] payload = payloadEncoder.apply(tm);
                OutboundMessage message = new OutboundMessage(
                        pbType,
                        false,
                        msgUuid,
                        null,
                        false,
                        true,
                        usedRoute.laneName(),
                        usedRoute.protectionClass(),
                        (int) usedRoute.idsPriority(),
                        proxySeq,
                        payload);
                pendingCallbacks.put(msgUuid, pending);
                enqueued = enqueueOutboundLocked(message);
                if (!enqueued) {
                    pendingCallbacks.remove(msgUuid, pending);
                    task.clearPendingCallback(msgUuid);
                }
            } catch (RuntimeException encodeFailure) {
                pendingCallbacks.remove(msgUuid, pending);
                task.clearPendingCallback(msgUuid);
                throw encodeFailure;
            }
        }
        if (!enqueued) {
            if (closed.get() || task.cancelled) {
                throw new CancelledTaskException();
            }
            throw new ProxyTaskException(
                    NSURL_ERROR_RESOURCE_UNAVAILABLE,
                    "outbound queue full",
                    sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null));
        }
        return new InFlightCallback(msgUuid, pending, future, usedRoute, proxySeq, pbType, dataBytes);
    }

    private CallbackReply awaitCallback(
            ProxySessionState session,
            ProxyTaskState task,
            InFlightCallback cb,
            long timeoutMs)
            throws ProxyTaskException, CancelledTaskException {
        String stage = pbTypeStageName(cb.pbType());
        try {
            return cb.future().get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            log("NSURLSESSIONPROXY callback timeout " + session.sessionTag
                    + " taskId=" + task.taskId
                    + " pbType=" + cb.pbType()
                    + " stage=" + stage
                    + " corr=" + corrPrefix(cb.msgUuid())
                    + " proxySeq=" + cb.proxySeq()
                    + " idsAcked=" + cb.pending().transportAcked().get()
                    + (cb.pending().transportAckExpired().get() ? " ackExpired=true" : "")
                    + " lane=" + cb.usedRoute().laneName()
                    + " prio=" + cb.usedRoute().idsPriority()
                    + " timeoutMs=" + timeoutMs
                    + " cause=TimeoutException");
            throw new ProxyTaskException(
                    NSURL_ERROR_BACKGROUND_SESSION_WAS_DISCONNECTED,
                    "background session was disconnected",
                    sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null),
                    stage);
        } catch (CancellationException cancelled) {
            throw new CancelledTaskException();
        } catch (InterruptedException interrupted) {
            if (closed.get()) {
                Thread.currentThread().interrupt();
            }
            throw new CancelledTaskException();
        } catch (ExecutionException exec) {
            if (closed.get() || task.cancelled) {
                throw new CancelledTaskException();
            }
            Throwable cause = exec.getCause() != null ? exec.getCause() : exec;
            log("NSURLSESSIONPROXY callback execution failure " + session.sessionTag
                    + " taskId=" + task.taskId
                    + " pbType=" + cb.pbType()
                    + " stage=" + stage
                    + " corr=" + corrPrefix(cb.msgUuid())
                    + " proxySeq=" + cb.proxySeq()
                    + " idsAcked=" + cb.pending().transportAcked().get()
                    + (cb.pending().transportAckExpired().get() ? " ackExpired=true" : "")
                    + " lane=" + cb.usedRoute().laneName()
                    + " prio=" + cb.usedRoute().idsPriority()
                    + " timeoutMs=" + timeoutMs
                    + " cause=" + cause.getClass().getSimpleName()
                    + "(" + sanitizeShortReason(cause) + ")");
            throw new ProxyTaskException(
                    NSURL_ERROR_BACKGROUND_SESSION_WAS_DISCONNECTED,
                    "background session was disconnected",
                    sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null),
                    stage);
        } finally {
            pendingCallbacks.remove(cb.msgUuid(), cb.pending());
            task.clearPendingCallback(cb.msgUuid());
        }
    }

    private void awaitNotSuspended(ProxyTaskState task) throws CancelledTaskException {
        synchronized (task.suspendLock) {
            while (task.suspended && !task.cancelled && !closed.get()) {
                try {
                    task.suspendLock.wait(250L);
                } catch (InterruptedException interrupted) {
                    if (closed.get()) {
                        Thread.currentThread().interrupt();
                    }
                    throw new CancelledTaskException();
                }
            }
        }
        checkNotCancelled(task);
    }

    private void checkNotCancelled(ProxyTaskState task) throws CancelledTaskException {
        if (closed.get() || task.cancelled || task.completedEmitted.get()) {
            throw new CancelledTaskException();
        }
    }

    // -------------------------------------------------------------------------
    // Task & Session Completion / Cancellation Helpers
    // -------------------------------------------------------------------------

    private void cancelTaskAndEmitOnce(ProxyTaskState task) {
        task.cancelled = true;
        task.state = NsurlSessionArchiveCodec.TASK_STATE_CANCELING;
        task.cancelActiveCall();
        task.abortActiveSpooler();
        task.cancelPendingCallbacks(pendingCallbacks);
        task.wakeSuspend();
        completeTaskOnce(
                task.session,
                task,
                new ProxyTaskException(
                        NSURL_ERROR_CANCELLED,
                        "cancelled",
                        sanitizeOrigin(task.currentRequest != null ? task.currentRequest.url() : null)));
    }

    private void completeTaskOnce(
            ProxySessionState session,
            ProxyTaskState task,
            ProxyTaskException error) {
        boolean emitted = false;
        synchronized (outboundLock) {
            if (!task.completedEmitted.compareAndSet(false, true)) {
                return;
            }
            task.state = NsurlSessionArchiveCodec.TASK_STATE_COMPLETED;
            task.suspendCount = 0L;
            if (!closed.get()) {
                if (outboundCount.get() >= MAX_OUTBOUND_QUEUE_SIZE) {
                    log("NSURLSESSIONPROXY outbound queue full; dropped pbType="
                            + NsurlSessionProxyCodec.TYPE_TASK_COMPLETED);
                } else {
                    NsurlSessionArchiveCodec.ArchivedError archivedError = null;
                    NsurlSessionProxyCodec.ProxyError proxyError = null;
                    if (error != null) {
                        String desc = error.safeDescription != null ? error.safeDescription : "request failed";
                        archivedError = new NsurlSessionArchiveCodec.ArchivedError(
                                NSURL_ERROR_DOMAIN, error.errorCode, desc, error.sanitizedOrigin);
                        byte[] userInfo = NsurlSessionArchiveCodec.encodeErrorUserInfo(desc, error.sanitizedOrigin);
                        proxyError = new NsurlSessionProxyCodec.ProxyError(
                                NSURL_ERROR_DOMAIN, error.errorCode, userInfo);
                    }
                    SessionRoute usedRoute = session.route;
                    byte[] taskInfoBytes = encodeTaskInfoSnapshot(task, archivedError);
                    NsurlSessionProxyCodec.TaskMessage tm = nextOutboundTaskMessageLocked(
                            session, usedRoute.idsPriority(), task.taskId);
                    long proxySeq = tm.session().sequenceNumber() != null ? tm.session().sequenceNumber() : -1L;
                    byte[] payload = NsurlSessionProxyCodec.encodeTaskCompleted(
                            new NsurlSessionProxyCodec.TaskCompleted(tm, proxyError, taskInfoBytes));
                    emitted = enqueueOutboundLocked(new OutboundMessage(
                            NsurlSessionProxyCodec.TYPE_TASK_COMPLETED,
                            false,
                            newMessageUuid(),
                            null,
                            false,
                            false,
                            usedRoute.laneName(),
                            usedRoute.protectionClass(),
                            (int) usedRoute.idsPriority(),
                            proxySeq,
                            payload));
                }
            }
        }
        task.abortActiveSpooler();
        task.cancelPendingCallbacks(pendingCallbacks);

        boolean emitInvalidNow = false;
        synchronized (stateLock) {
            session.tasksById.remove(task.taskId, task);
            if (session.finishing && !session.invalidated && session.tasksById.isEmpty()) {
                session.invalidated = true;
                sessionsById.remove(session.key, session);
                emitInvalidNow = true;
            }
        }

        if (emitted) {
            String origin = task.currentRequest != null
                    ? sanitizeOrigin(task.currentRequest.url())
                    : (task.originalRequest != null ? sanitizeOrigin(task.originalRequest.url()) : null);
            if (error == null) {
                log("NSURLSESSIONPROXY TaskCompleted " + session.sessionTag
                        + " taskId=" + task.taskId
                        + " origin=" + (origin != null ? origin : "none")
                        + " ok rxBytes=" + task.countOfBytesReceived);
            } else {
                log("NSURLSESSIONPROXY TaskCompleted " + session.sessionTag
                        + " taskId=" + task.taskId
                        + " origin=" + (origin != null ? origin : "none")
                        + " domain=" + NSURL_ERROR_DOMAIN
                        + " code=" + error.errorCode
                        + (error.stage != null ? " stage=" + error.stage : "")
                        + " rxBytes=" + task.countOfBytesReceived
                        + (error.ioCause != null ? " ioCause=" + error.ioCause : ""));
            }
        }

        if (emitInvalidNow) {
            emitSessionBecameInvalidOnce(session);
        }
    }

    private void emitSessionBecameInvalidOnce(ProxySessionState session) {
        boolean emitted;
        synchronized (outboundLock) {
            if (closed.get() || !session.invalidEmitted.compareAndSet(false, true)) {
                return;
            }
            if (outboundCount.get() >= MAX_OUTBOUND_QUEUE_SIZE) {
                log("NSURLSESSIONPROXY outbound queue full; dropped pbType="
                        + NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID);
                return;
            }
            SessionRoute usedRoute = session.route;
            NsurlSessionProxyCodec.SessionMessage sm = nextOutboundSessionMessageLocked(
                    session.sessionIdentifier, session.uuidString, usedRoute.idsPriority());
            byte[] payload = NsurlSessionProxyCodec.encodeSessionBecameInvalid(
                    new NsurlSessionProxyCodec.SessionBecameInvalid(sm, null));
            emitted = enqueueOutboundLocked(new OutboundMessage(
                    NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID,
                    false,
                    newMessageUuid(),
                    null,
                    false,
                    false,
                    usedRoute.laneName(),
                    usedRoute.protectionClass(),
                    (int) usedRoute.idsPriority(),
                    payload));
        }
        if (emitted) {
            log("NSURLSESSIONPROXY SessionBecameInvalid emitted " + session.sessionTag);
        }
    }

    private void emitSessionBecameInvalidForUnknown(
            NsurlSessionProxyCodec.SessionMessage incoming,
            SessionRoute route) {
        if (incoming == null || incoming.sessionIdentifier() == null) {
            return;
        }
        SessionRoute effectiveRoute = route != null
                ? route
                : new SessionRoute(
                        canonicalLaneForPriority(DEFAULT_IDS_PRIORITY),
                        DEFAULT_IDS_PRIORITY,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D);
        boolean emitted;
        synchronized (outboundLock) {
            if (closed.get()) {
                return;
            }
            if (outboundCount.get() >= MAX_OUTBOUND_QUEUE_SIZE) {
                log("NSURLSESSIONPROXY outbound queue full; dropped pbType="
                        + NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID);
                return;
            }
            NsurlSessionProxyCodec.SessionMessage sm = nextOutboundSessionMessageLocked(
                    incoming.sessionIdentifier(), incoming.uuidString(), effectiveRoute.idsPriority());
            byte[] payload = NsurlSessionProxyCodec.encodeSessionBecameInvalid(
                    new NsurlSessionProxyCodec.SessionBecameInvalid(sm, null));
            emitted = enqueueOutboundLocked(new OutboundMessage(
                    NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID,
                    false,
                    newMessageUuid(),
                    null,
                    false,
                    false,
                    effectiveRoute.laneName(),
                    effectiveRoute.protectionClass(),
                    (int) effectiveRoute.idsPriority(),
                    payload));
        }
        if (emitted) {
            log("NSURLSESSIONPROXY SessionBecameInvalid emitted (unknown session)");
        }
    }

    // -------------------------------------------------------------------------
    // launchUUID & per-priority sequence enforcement
    // -------------------------------------------------------------------------

    private boolean acceptInboundSessionMessage(
            NsurlSessionProxyCodec.SessionMessage sm, String laneName, int inboundPriority) {
        String msgLaunch = normalizeLaunchUuid(sm.launchUUID());
        long prio = resolveSessionRoute(
                laneName, sm.idsPriority(), inboundPriority, IdsControlChannelCrypto.PROTECTION_CLASS_D)
                .idsPriority();
        long seq = sm.sequenceNumber() != null ? sm.sequenceNumber() : 0L;

        List<ProxyTaskState> toCancel = Collections.emptyList();
        synchronized (stateLock) {
            if (msgLaunch != null) {
                if (staleRemoteLaunchUuids.contains(msgLaunch)) {
                    log("NSURLSESSIONPROXY dropped stale launchUUID message");
                    return false;
                }
                if (currentRemoteLaunchUuid == null) {
                    currentRemoteLaunchUuid = msgLaunch;
                    if (!sessionsById.isEmpty()) {
                        toCancel = resetAllSessionsLocked();
                    } else {
                        incomingSeqByPriority.clear();
                    }
                } else if (!currentRemoteLaunchUuid.equals(msgLaunch)) {
                    recordStaleLaunchUuidLocked(currentRemoteLaunchUuid);
                    currentRemoteLaunchUuid = msgLaunch;
                    toCancel = resetAllSessionsLocked();
                }
            }

            // Sequence 0 is always accepted per Apple's unsigned underflow behavior;
            // sequences >= 1 must strictly increase per idsPriority.
            if (seq != 0L) {
                Long last = incomingSeqByPriority.get(prio);
                if (last != null && Long.compareUnsigned(seq, last) <= 0) {
                    log("NSURLSESSIONPROXY dropped out-of-order sequence prio=" + prio);
                    return false;
                }
                incomingSeqByPriority.put(prio, seq);
            }
        }
        if (!toCancel.isEmpty()) {
            cancelTasksSilently(toCancel);
            log("NSURLSESSIONPROXY reset active state on new peer launchUUID (tasks=" + toCancel.size() + ")");
        }
        return true;
    }

    private List<ProxyTaskState> resetAllSessionsLocked() {
        List<ProxyTaskState> toCancel = new ArrayList<>();
        for (ProxySessionState s : sessionsById.values()) {
            s.invalidated = true;
            toCancel.addAll(s.tasksById.values());
            s.tasksById.clear();
        }
        sessionsById.clear();
        incomingSeqByPriority.clear();
        return toCancel;
    }

    private void recordStaleLaunchUuidLocked(String oldUuid) {
        staleRemoteLaunchUuids.add(oldUuid);
        while (staleRemoteLaunchUuids.size() > MAX_STALE_LAUNCH_UUIDS) {
            Iterator<String> it = staleRemoteLaunchUuids.iterator();
            it.next();
            it.remove();
        }
    }

    private void cancelTasksSilently(List<ProxyTaskState> tasks) {
        for (ProxyTaskState task : tasks) {
            task.cancelled = true;
            synchronized (outboundLock) {
                task.completedEmitted.set(true);
            }
            task.cancelActiveCall();
            task.abortActiveSpooler();
            task.cancelPendingCallbacks(pendingCallbacks);
            task.wakeSuspend();
        }
    }

    private NsurlSessionProxyCodec.SessionMessage nextOutboundSessionMessageLocked(
            String sessionIdentifier, String uuidString, long idsPriority) {
        long prev = outgoingSeqByPriority.getOrDefault(idsPriority, 0L);
        long nextSeq = prev + 1L;
        outgoingSeqByPriority.put(idsPriority, nextSeq);
        return new NsurlSessionProxyCodec.SessionMessage(
                sessionIdentifier, uuidString, nextSeq, idsPriority, localLaunchUuid);
    }

    private NsurlSessionProxyCodec.TaskMessage nextOutboundTaskMessageLocked(
            ProxySessionState session, long idsPriority, long taskId) {
        return new NsurlSessionProxyCodec.TaskMessage(
                nextOutboundSessionMessageLocked(
                        session.sessionIdentifier, session.uuidString, idsPriority),
                taskId);
    }

    private ProxySessionState findSession(String sessionIdentifier, String uuidString) {
        String normalizedUuid = normalizeSessionUuid(uuidString);
        synchronized (stateLock) {
            if (normalizedUuid != null) {
                ProxySessionState exact = sessionsById.get(new SessionKey(sessionIdentifier, normalizedUuid));
                return (exact != null && !exact.invalidated) ? exact : null;
            }
            ProxySessionState exactNull = sessionsById.get(new SessionKey(sessionIdentifier, null));
            if (exactNull != null && !exactNull.invalidated) {
                return exactNull;
            }
            ProxySessionState match = null;
            for (ProxySessionState candidate : sessionsById.values()) {
                if (!candidate.invalidated && Objects.equals(candidate.sessionIdentifier, sessionIdentifier)) {
                    if (match != null) {
                        return null;
                    }
                    match = candidate;
                }
            }
            return match;
        }
    }

    private void evictOneIdleSessionLocked() {
        for (Iterator<Map.Entry<SessionKey, ProxySessionState>> it = sessionsById.entrySet().iterator();
             it.hasNext(); ) {
            ProxySessionState candidate = it.next().getValue();
            if (candidate.tasksById.isEmpty()) {
                candidate.invalidated = true;
                it.remove();
                return;
            }
        }
    }

    private SessionRoute updateObservedRoute(
            ProxySessionState session,
            Long msgPriority,
            String laneName,
            int inboundPriority,
            int otrProtectionClass) {
        SessionRoute current = session.route;
        int effProt = isValidProtectionClass(otrProtectionClass)
                ? otrProtectionClass
                : current.protectionClass();
        String normalizedLane = normalizeLaneName(laneName);
        boolean hasExplicitPriority = isWireIdsPriority(msgPriority) || isWireIdsPriority((long) inboundPriority);
        long laneDerivedPrio = priorityForLaneName(normalizedLane);
        if (!hasExplicitPriority && laneDerivedPrio <= 0L) {
            if (effProt != current.protectionClass()) {
                SessionRoute updated = new SessionRoute(current.laneName(), current.idsPriority(), effProt);
                session.route = updated;
                return updated;
            }
            return current;
        }
        SessionRoute updated = resolveSessionRoute(normalizedLane, msgPriority, inboundPriority, effProt);
        session.route = updated;
        return updated;
    }

    private boolean enqueueOutbound(OutboundMessage message) {
        synchronized (outboundLock) {
            return enqueueOutboundLocked(message);
        }
    }

    private boolean enqueueOutboundLocked(OutboundMessage message) {
        if (closed.get()) {
            message.close();
            return false;
        }
        if (outboundCount.incrementAndGet() > MAX_OUTBOUND_QUEUE_SIZE) {
            outboundCount.decrementAndGet();
            message.close();
            log("NSURLSESSIONPROXY outbound queue full; dropped pbType=" + message.pbType());
            return false;
        }
        if (!outboundQueue.offer(message)) {
            outboundCount.decrementAndGet();
            message.close();
            return false;
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // HTTP Request/Response Builders & Redirect Logic
    // -------------------------------------------------------------------------

    private static Request buildOkHttpRequest(
            ProxySessionState session,
            NsurlSessionArchiveCodec.ArchivedRequest archivedReq,
            byte[] bodyBytes,
            boolean stripSensitiveSessionHeaders) {
        LinkedHashMap<String, String> mergedHeaders = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : session.config.httpAdditionalHeaders().entrySet()) {
            if (stripSensitiveSessionHeaders && isSensitiveAuthHeader(entry.getKey())) {
                continue;
            }
            putHeaderIfAllowed(mergedHeaders, entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, String> entry : archivedReq.headers().entrySet()) {
            removeCaseInsensitive(mergedHeaders, entry.getKey());
            putHeaderIfAllowed(mergedHeaders, entry.getKey(), entry.getValue());
        }

        String method = archivedReq.method();
        RequestBody requestBody;
        if ("GET".equals(method) || "HEAD".equals(method)) {
            requestBody = null;
        } else if (bodyBytes != null) {
            requestBody = RequestBody.create(bodyBytes, (MediaType) null);
        } else if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) {
            requestBody = RequestBody.create(new byte[0], (MediaType) null);
        } else {
            requestBody = null;
        }

        Request.Builder builder = new Request.Builder()
                .url(archivedReq.url().toASCIIString())
                .method(method, requestBody);
        for (Map.Entry<String, String> entry : mergedHeaders.entrySet()) {
            builder.addHeader(entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    private static boolean isSensitiveAuthHeader(String name) {
        return name != null && ("authorization".equalsIgnoreCase(name)
                || "proxy-authorization".equalsIgnoreCase(name)
                || "cookie".equalsIgnoreCase(name));
    }

    private static void putHeaderIfAllowed(Map<String, String> target, String name, String value) {
        if (name == null || value == null || name.isEmpty()) {
            return;
        }
        for (int i = 0; i < name.length(); i++) {
            if (!isHeaderTokenChar(name.charAt(i))) {
                return;
            }
        }
        if (!isValidOkHttpHeaderValue(value)) {
            return;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (HOP_BY_HOP_REQUEST_HEADERS.contains(lower) || lower.startsWith("x-android-")) {
            return;
        }
        if ("accept-encoding".equals(lower) && !"identity".equalsIgnoreCase(value.trim())) {
            return;
        }
        target.put(name, value);
    }

    private static boolean isValidOkHttpHeaderValue(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch != '\t' && (ch < 0x20 || ch > 0x7E)) {
                return false;
            }
        }
        return true;
    }

    private static NsurlSessionArchiveCodec.ArchivedHttpResponse toArchivedHttpResponse(
            URI requestUrl, Response response) {
        LinkedHashMap<String, String> flattened = new LinkedHashMap<>();
        Headers okHeaders = response.headers();
        int totalChars = 0;
        for (int i = 0; i < okHeaders.size(); i++) {
            String name = okHeaders.name(i);
            String value = okHeaders.value(i);
            if (!isSafeArchiveHeader(name, value)) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.startsWith("x-android-") || "__hhaa__".equals(name)) {
                continue;
            }
            String existingKey = findHeaderKeyIgnoreCase(flattened, name);
            if (existingKey == null) {
                if (flattened.size() >= MAX_RESPONSE_HEADERS) {
                    continue;
                }
                int delta = name.length() + value.length();
                if (totalChars + delta > MAX_TOTAL_RESPONSE_HEADER_CHARS) {
                    continue;
                }
                flattened.put(name, value);
                totalChars += delta;
            } else {
                String combined = flattened.get(existingKey) + ", " + value;
                if (combined.length() > MAX_RESPONSE_HEADER_COMPONENT_CHARS
                        || totalChars + 2 + value.length() > MAX_TOTAL_RESPONSE_HEADER_CHARS) {
                    continue;
                }
                flattened.put(existingKey, combined);
                totalChars += 2 + value.length();
            }
        }

        String contentTypeKey = findHeaderKeyIgnoreCase(flattened, "Content-Type");
        String contentType = contentTypeKey != null ? flattened.get(contentTypeKey) : null;
        String mimeType = contentType != null ? extractMimeType(contentType) : null;
        String charset = contentType != null ? extractCharset(contentType) : null;
        if (contentTypeKey != null && hasOverlongContentTypeToken(contentType)) {
            flattened.remove(contentTypeKey);
        }
        long expectedLen = parseContentLength(findHeaderIgnoreCase(flattened, "Content-Length"));
        int statusCode = Math.max(100, Math.min(599, response.code()));

        return new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                requestUrl,
                statusCode,
                "HTTP/1.1",
                flattened,
                mimeType,
                expectedLen,
                charset);
    }

    private static NsurlSessionArchiveCodec.ArchivedRequest buildRedirectRequest(
            NsurlSessionArchiveCodec.ArchivedRequest previous,
            int statusCode,
            URI nextUri) {
        LinkedHashMap<String, String> headers = new LinkedHashMap<>(previous.headers());
        removeCaseInsensitive(headers, "Host");
        if (!sameOrigin(previous.url(), nextUri)) {
            removeCaseInsensitive(headers, "Authorization");
            removeCaseInsensitive(headers, "Proxy-Authorization");
            removeCaseInsensitive(headers, "Cookie");
        }

        String method = previous.method();
        byte[] body = previous.body();
        boolean convertToGet = statusCode == 303
                ? (!"GET".equals(method) && !"HEAD".equals(method))
                : ((statusCode == 301 || statusCode == 302) && "POST".equals(method));
        if (convertToGet) {
            method = "GET";
            if (body != null) {
                Arrays.fill(body, (byte) 0);
                body = null;
            }
            removeCaseInsensitive(headers, "Content-Type");
            removeCaseInsensitive(headers, "Content-Length");
            removeCaseInsensitive(headers, "Transfer-Encoding");
        }

        return new NsurlSessionArchiveCodec.ArchivedRequest(
                nextUri,
                method,
                headers,
                body,
                previous.timeoutSeconds(),
                previous.cachePolicy());
    }

    private static URI resolveRedirectUri(URI current, String location) throws ProxyTaskException {
        try {
            URI resolved = current.resolve(new URI(location));
            if (!resolved.isAbsolute() || resolved.getScheme() == null) {
                throw new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", sanitizeOrigin(current));
            }
            return resolved;
        } catch (URISyntaxException | IllegalArgumentException badLoc) {
            throw new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", sanitizeOrigin(current));
        }
    }

    private static boolean isRedirectStatus(int statusCode) {
        return statusCode == 301
                || statusCode == 302
                || statusCode == 303
                || statusCode == 307
                || statusCode == 308;
    }

    static boolean sameOrigin(URI a, URI b) {
        if (a == null || b == null || a.getScheme() == null || b.getScheme() == null
                || a.getHost() == null || b.getHost() == null) {
            return false;
        }
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        int port = uri.getPort();
        if (port >= 0) {
            return port;
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    // -------------------------------------------------------------------------
    // Production SSRF, Scheme & Public-IP Validation
    // -------------------------------------------------------------------------

    static void validateProductionUrl(URI uri) throws ProxyTaskException {
        if (uri == null || !uri.isAbsolute() || uri.getScheme() == null) {
            throw new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", null);
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new ProxyTaskException(NSURL_ERROR_UNSUPPORTED_URL, "unsupported URL", null);
        }
        if (uri.getRawUserInfo() != null) {
            throw new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", null);
        }
        HttpUrl parsed = HttpUrl.parse(uri.toASCIIString());
        if (parsed == null) {
            throw new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", null);
        }
        String canonicalHost = parsed.host().toLowerCase(Locale.ROOT);
        if (canonicalHost.isEmpty()) {
            throw new ProxyTaskException(NSURL_ERROR_BAD_URL, "bad URL", null);
        }
        if ("http".equals(scheme) && !isAllowedAppleHttpHost(canonicalHost)) {
            throw new ProxyTaskException(
                    NSURL_ERROR_APP_TRANSPORT_SECURITY_REQUIRES_SECURE_CONNECTION,
                    "App Transport Security requires a secure connection",
                    sanitizeOrigin(uri));
        }
        if (isBlockedLocalHostname(canonicalHost)) {
            throw new ProxyTaskException(
                    NSURL_ERROR_CANNOT_CONNECT_TO_HOST,
                    "cannot connect to host",
                    null);
        }
        if (isCanonicalIpLiteral(canonicalHost)) {
            try {
                InetAddress addr = InetAddress.getByName(canonicalHost);
                if (!isSafePublicAddress(addr)) {
                    throw new ProxyTaskException(
                            NSURL_ERROR_CANNOT_CONNECT_TO_HOST,
                            "cannot connect to host",
                            null);
                }
            } catch (UnknownHostException malformedIp) {
                throw new ProxyTaskException(NSURL_ERROR_CANNOT_FIND_HOST, "cannot find host", null);
            }
        }
    }

    /**
     * Explicit Apple OTA/MobileAsset plaintext {@code http://} allowlist:
     * {@code apple.com}, {@code *.apple.com}, {@code cdn-apple.com}, and {@code *.cdn-apple.com}.
     */
    static boolean isAllowedAppleHttpHost(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty() || normalized.startsWith(".") || normalized.contains("..")) {
            return false;
        }
        return normalized.equals("apple.com")
                || normalized.endsWith(".apple.com")
                || normalized.equals("cdn-apple.com")
                || normalized.endsWith(".cdn-apple.com");
    }

    /**
     * Strict Apple-owned HTTPS host allowlist eligible for the bundled Apple Root CA trust store:
     * {@code apple.com}, {@code *.apple.com}, {@code cdn-apple.com}, {@code *.cdn-apple.com},
     * {@code icloud.com}, and {@code *.icloud.com}.
     */
    static boolean isAppleTrustedHttpHost(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        int end = host.endsWith(".") ? host.length() - 1 : host.length();
        if (end <= 0) {
            return false;
        }
        StringBuilder lower = new StringBuilder(end);
        for (int i = 0; i < end; i++) {
            char c = host.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                lower.append((char) (c + ('a' - 'A')));
            } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-') {
                lower.append(c);
            } else {
                return false;
            }
        }
        String normalized = lower.toString();
        if (normalized.isEmpty()
                || normalized.startsWith(".")
                || normalized.contains("..")
                || isBlockedLocalHostname(normalized)
                || isCanonicalIpLiteral(normalized)) {
            return false;
        }
        return normalized.equals("apple.com")
                || normalized.endsWith(".apple.com")
                || normalized.equals("cdn-apple.com")
                || normalized.endsWith(".cdn-apple.com")
                || normalized.equals("icloud.com")
                || normalized.endsWith(".icloud.com");
    }

    /**
     * Enforces {@link ShoesProxyCodec#isSafePublicTarget(InetAddress)} plus explicit rejection of
     * IPv6 NAT64 ({@code 64:ff9b::/96}, {@code 64:ff9b:1::/48}), IPv4-mapped/compatible/translated
     * addresses, 6to4 private embeddings, Teredo, discard-only, documentation, and scoped IPv6.
     */
    static boolean isSafePublicAddress(InetAddress address) {
        if (!ShoesProxyCodec.isSafePublicTarget(address)) {
            return false;
        }
        byte[] raw = address.getAddress();
        if (address instanceof Inet6Address v6 && raw.length == 16) {
            if (v6.getScopeId() != 0) {
                return false;
            }
            // NAT64 well-known prefix 64:ff9b::/96
            if (raw[0] == 0x00 && raw[1] == 0x64
                    && (raw[2] & 0xff) == 0xff && (raw[3] & 0xff) == 0x9b
                    && allZero(raw, 4, 12)) {
                return false;
            }
            // NAT64 local-use prefix 64:ff9b:1::/48 (RFC 8215)
            if (raw[0] == 0x00 && raw[1] == 0x64
                    && (raw[2] & 0xff) == 0xff && (raw[3] & 0xff) == 0x9b
                    && raw[4] == 0x00 && raw[5] == 0x01) {
                return false;
            }
            // IPv4-mapped ::ffff:0:0/96
            if (allZero(raw, 0, 10) && (raw[10] & 0xff) == 0xff && (raw[11] & 0xff) == 0xff) {
                return isEmbeddedIpv4Safe(raw, 12);
            }
            // IPv4-compatible ::/96 (deprecated)
            if (allZero(raw, 0, 12)) {
                return false;
            }
            // IPv4-translated ::ffff:0:0:0/96
            if (allZero(raw, 0, 8)
                    && (raw[8] & 0xff) == 0xff && (raw[9] & 0xff) == 0xff
                    && raw[10] == 0x00 && raw[11] == 0x00) {
                return false;
            }
            // Discard-only 100::/64
            if (raw[0] == 0x01 && raw[1] == 0x00 && allZero(raw, 2, 8)) {
                return false;
            }
            // 6to4 2002::/16 (embeds IPv4 in bytes 2..5)
            if (raw[0] == 0x20 && raw[1] == 0x02) {
                return isEmbeddedIpv4Safe(raw, 2);
            }
            // Teredo 2001:0000::/32
            if (raw[0] == 0x20 && raw[1] == 0x01 && raw[2] == 0x00 && raw[3] == 0x00) {
                return false;
            }
            // Documentation 2001:db8::/32
            if (raw[0] == 0x20 && raw[1] == 0x01 && raw[2] == 0x0d && (raw[3] & 0xff) == 0xb8) {
                return false;
            }
        }
        return true;
    }

    private static boolean isEmbeddedIpv4Safe(byte[] raw16, int offset) {
        try {
            InetAddress v4 = InetAddress.getByAddress(Arrays.copyOfRange(raw16, offset, offset + 4));
            return v4 instanceof Inet4Address && ShoesProxyCodec.isSafePublicTarget(v4);
        } catch (UnknownHostException impossible) {
            return false;
        }
    }

    private static boolean allZero(byte[] bytes, int fromInclusive, int toExclusive) {
        for (int i = fromInclusive; i < toExclusive; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    static boolean isBlockedLocalHostname(String host) {
        int end = host.length();
        while (end > 0 && host.charAt(end - 1) == '.') {
            end--;
        }
        String normalized = end == host.length() ? host : host.substring(0, end);
        return normalized.isEmpty()
                || normalized.equals("localhost")
                || normalized.endsWith(".localhost")
                || normalized.endsWith(".local")
                || normalized.endsWith(".internal");
    }

    private static boolean isCanonicalIpLiteral(String host) {
        if (host.indexOf(':') >= 0) {
            return true;
        }
        boolean hasDot = false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c == '.') {
                hasDot = true;
            } else if (c < '0' || c > '9') {
                return false;
            }
        }
        return hasDot;
    }

    // -------------------------------------------------------------------------
    // Utility & Archive Helpers
    // -------------------------------------------------------------------------

    static OkHttpClient productionHttpClient() {
        OkHttpClient existing = sharedProductionClient;
        if (existing != null) {
            return existing;
        }
        synchronized (NsurlSessionProxySession.class) {
            if (sharedProductionClient == null) {
                sharedProductionClient = new OkHttpClient.Builder()
                        .proxy(Proxy.NO_PROXY)
                        .dns(SAFE_PUBLIC_DNS)
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .connectTimeout(30, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .writeTimeout(60, TimeUnit.SECONDS)
                        .build();
            }
            return sharedProductionClient;
        }
    }

    static OkHttpClient appleTrustProductionHttpClient() {
        OkHttpClient existing = sharedAppleTrustProductionClient;
        if (existing != null) {
            return existing;
        }
        synchronized (NsurlSessionProxySession.class) {
            if (sharedAppleTrustProductionClient == null) {
                sharedAppleTrustProductionClient = AppleRootCaTrust
                        .configureSsl(productionHttpClient().newBuilder())
                        .build();
            }
            return sharedAppleTrustProductionClient;
        }
    }

    OkHttpClient selectHttpClientFor(HttpUrl url) {
        if (httpClient == sharedProductionClient
                && url != null
                && url.isHttps()
                && isAppleTrustedHttpHost(url.host())) {
            return appleTrustProductionHttpClient();
        }
        return httpClient;
    }

    private static ExecutorService createWorkerExecutor() {
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable, "nsurlsessionproxy-worker-" + WORKER_THREAD_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                MAX_CONCURRENT_TASKS,
                MAX_CONCURRENT_TASKS,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(MAX_EXECUTOR_QUEUE_SIZE),
                factory);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static ExecutorService createSpoolExecutor() {
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable, "nsurlsessionproxy-spool-" + SPOOL_THREAD_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                MAX_CONCURRENT_TASKS,
                MAX_CONCURRENT_TASKS,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(MAX_EXECUTOR_QUEUE_SIZE),
                factory);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private byte[] encodeTaskInfoSnapshot(
            ProxyTaskState task, NsurlSessionArchiveCodec.ArchivedError error) {
        NsurlSessionArchiveCodec.ArchivedTaskInfo info = new NsurlSessionArchiveCodec.ArchivedTaskInfo(
                task.taskId,
                NsurlSessionArchiveCodec.TASK_KIND_DATA,
                task.creationTime,
                task.state,
                task.suspendCount,
                task.taskDescription,
                task.originalRequest,
                task.currentRequest,
                task.response,
                error,
                null,
                task.session.sessionIdentifier,
                task.uniqueIdentifierUUID,
                task.countOfBytesReceived,
                task.countOfBytesSent,
                task.countOfBytesExpectedToSend,
                task.countOfBytesExpectedToReceive);
        return NsurlSessionArchiveCodec.encodeTaskInfo(info);
    }

    static long computeReplyTimeoutMs(long configuredIdsTimeoutSec) {
        long baseSec = configuredIdsTimeoutSec > 0L
                ? configuredIdsTimeoutSec
                : NsurlSessionArchiveCodec.DEFAULT_IDS_MESSAGE_TIMEOUT;
        // Apple nsurlsessiond internal reply timer: 2 * _IDSMessageTimeout + 5 seconds,
        // clamped to [15_000L, 180_000L].
        long cappedBaseSec = Math.min(baseSec, MAX_PRODUCTION_REPLY_TIMEOUT_MS / 1000L);
        long ms = ((cappedBaseSec * 2L) + 5L) * 1000L;
        return Math.max(MIN_PRODUCTION_REPLY_TIMEOUT_MS, Math.min(MAX_PRODUCTION_REPLY_TIMEOUT_MS, ms));
    }

    private long effectiveReplyTimeoutMs(ProxySessionState session) {
        if (replyTimeoutOverrideMs > 0L) {
            return replyTimeoutOverrideMs;
        }
        return computeReplyTimeoutMs(session.config.idsMessageTimeout());
    }

    private static ProxyTaskException mapIoException(IOException ex, String origin) {
        String ioCause = safeExceptionName(ex);
        if (ex instanceof SocketTimeoutException) {
            return new ProxyTaskException(NSURL_ERROR_TIMED_OUT, "timed out", origin, null, ioCause);
        }
        if (ex instanceof UnknownHostException) {
            return new ProxyTaskException(NSURL_ERROR_CANNOT_FIND_HOST, "cannot find host", origin, null, ioCause);
        }
        if (ex instanceof SSLException) {
            Throwable rootCause = ex;
            for (int depth = 0;
                    depth < 8 && rootCause.getCause() != null && rootCause.getCause() != rootCause;
                    depth++) {
                rootCause = rootCause.getCause();
            }
            String sslCause = rootCause != ex
                    ? ioCause + "/" + safeExceptionName(rootCause)
                    : ioCause;
            return new ProxyTaskException(
                    NSURL_ERROR_SECURE_CONNECTION_FAILED, "secure connection failed", origin, null, sslCause);
        }
        if (ex instanceof ConnectException) {
            return new ProxyTaskException(
                    NSURL_ERROR_CANNOT_CONNECT_TO_HOST, "cannot connect to host", origin, null, ioCause);
        }
        if (ex instanceof NoRouteToHostException) {
            return new ProxyTaskException(
                    NSURL_ERROR_NOT_CONNECTED_TO_INTERNET, "not connected to Internet", origin, null, ioCause);
        }
        if (ex instanceof ProtocolException) {
            return new ProxyTaskException(
                    NSURL_ERROR_BAD_SERVER_RESPONSE, "bad server response", origin, null, ioCause);
        }
        return new ProxyTaskException(
                NSURL_ERROR_NETWORK_CONNECTION_LOST, "network connection lost", origin, null, ioCause);
    }

    private static String safeExceptionName(Throwable ex) {
        if (ex == null) {
            return null;
        }
        String simple = ex.getClass().getSimpleName();
        if (simple.isEmpty()) {
            return "IOException";
        }
        StringBuilder sb = new StringBuilder(Math.min(simple.length(), 48));
        for (int i = 0; i < simple.length() && sb.length() < 48; i++) {
            char c = simple.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "IOException" : sb.toString();
    }

    /**
     * Strictly validates an RFC 9110 {@code Content-Range} byte-range header
     * ({@code bytes <start>-<end>/<total|*>} or {@code bytes *\/<total>}) and returns
     * the compact ASCII range token without the {@code bytes } prefix, or {@code null}.
     */
    static String sanitizeContentRange(String rawHeader) {
        if (rawHeader == null) {
            return null;
        }
        String trimmed = rawHeader.trim();
        if (trimmed.length() < 9 || trimmed.length() > 64) {
            return null;
        }
        if (!trimmed.regionMatches(true, 0, "bytes ", 0, 6)) {
            return null;
        }
        String spec = trimmed.substring(6).trim();
        int slash = spec.indexOf('/');
        if (slash <= 0 || slash >= spec.length() - 1 || spec.indexOf('/', slash + 1) >= 0) {
            return null;
        }
        String rangePart = spec.substring(0, slash);
        String totalPart = spec.substring(slash + 1);
        if ("*".equals(rangePart)) {
            if (!isAsciiDigits(totalPart)) {
                return null;
            }
            return "*/" + totalPart;
        }
        int dash = rangePart.indexOf('-');
        if (dash <= 0 || dash >= rangePart.length() - 1 || rangePart.indexOf('-', dash + 1) >= 0) {
            return null;
        }
        String start = rangePart.substring(0, dash);
        String end = rangePart.substring(dash + 1);
        if (!isAsciiDigits(start) || !isAsciiDigits(end)) {
            return null;
        }
        if (!"*".equals(totalPart) && !isAsciiDigits(totalPart)) {
            return null;
        }
        return start + "-" + end + "/" + totalPart;
    }

    private static boolean isAsciiDigits(String value) {
        if (value.isEmpty() || value.length() > 20) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException | RuntimeException ignored) {
            // Best-effort cleanup.
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) {
            // Best-effort cleanup.
        }
    }

    @FunctionalInterface
    interface TempFileSupplier {
        Path createTempFile() throws IOException;
    }

    /**
     * Bounded producer-consumer HTTP response body spooler.
     *
     * <p>Drains the upstream HTTPS {@link InputStream} at full Internet speed and closes the
     * upstream response immediately upon EOF, eliminating CDN idle-connection {@code -1005}
     * resets during slow Bluetooth delivery to the Apple Watch. Responses up to
     * {@code inMemoryLimitBytes} (256 KiB) stay purely in RAM; larger bodies spill lazily to
     * an owner-private temporary file (unlinked immediately on POSIX, {@code DELETE_ON_CLOSE}
     * + explicit delete on Windows) up to {@code maxResponseBytes} (64 MiB). If the temp
     * directory is unavailable, falls back cleanly to a bounded in-memory pipe.</p>
     */
    static final class ResponseBodySpooler implements AutoCloseable {
        private record SpillFileHandle(FileChannel channel, Path path) {
        }

        private final InputStream sourceStream;
        private final Closeable upstreamResponse;
        private final Runnable cancelUpstream;
        private final long maxResponseBytes;
        private final int inMemoryLimitBytes;
        private final String origin;
        private final BooleanSupplier cancelledCheck;
        private final AtomicBoolean sessionClosed;
        private final Consumer<String> logger;
        private final TempFileSupplier tempFileSupplier;
        private final Object lock = new Object();

        private byte[] memBuffer;
        private long memBaseOffset;
        private FileChannel spillChannel;
        private Path spillPath;
        private int activeChannelOps;
        private boolean channelClosePending;
        private boolean everSpilledToDisk;
        private boolean diskSpillFailed;
        private long writtenBytes;
        private long readPos;
        private boolean eof;
        private boolean overflow;
        private volatile boolean aborted;
        private boolean closed;
        private boolean sourceOwnedByProducer;
        private boolean sourceClosedByConsumer;
        private boolean producerFinished;
        private IOException networkError;
        private IOException spillWriteError;

        ResponseBodySpooler(
                InputStream sourceStream,
                Closeable upstreamResponse,
                Runnable cancelUpstream,
                long maxResponseBytes,
                int inMemoryLimitBytes,
                String origin,
                BooleanSupplier cancelledCheck,
                AtomicBoolean sessionClosed,
                Consumer<String> logger,
                TempFileSupplier tempFileSupplier) {
            this.sourceStream = sourceStream;
            this.upstreamResponse = upstreamResponse;
            this.cancelUpstream = cancelUpstream;
            this.maxResponseBytes = maxResponseBytes;
            this.inMemoryLimitBytes = Math.max(CHUNK_SIZE_BYTES, inMemoryLimitBytes);
            this.origin = origin;
            this.cancelledCheck = cancelledCheck;
            this.sessionClosed = sessionClosed;
            this.logger = logger;
            this.tempFileSupplier = tempFileSupplier;
        }

        void runProducer() {
            synchronized (lock) {
                if (aborted || closed || cancelledCheck.getAsBoolean()) {
                    producerFinished = true;
                    eof = true;
                    lock.notifyAll();
                    return;
                }
                sourceOwnedByProducer = true;
            }
            byte[] ioBuf = new byte[SPOOL_READ_BUFFER_BYTES];
            try {
                while (true) {
                    if (isCancelledOrClosed()) {
                        return;
                    }
                    int n = sourceStream.read(ioBuf, 0, ioBuf.length);
                    if (n < 0) {
                        return;
                    }
                    if (n == 0) {
                        continue;
                    }
                    if (!appendData(ioBuf, n)) {
                        return;
                    }
                }
            } catch (IOException ioEx) {
                synchronized (lock) {
                    if (!aborted && !closed && !cancelledCheck.getAsBoolean()) {
                        networkError = ioEx;
                    }
                }
            } catch (RuntimeException unexpected) {
                synchronized (lock) {
                    if (!aborted && !closed && !cancelledCheck.getAsBoolean()) {
                        networkError = new IOException("Spool producer failed", unexpected);
                    }
                }
            } finally {
                // Single-thread ownership: close sourceStream & upstreamResponse here BEFORE
                // notifying eof so Okio's non-thread-safe RealBufferedSource is never closed
                // concurrently from another thread.
                Arrays.fill(ioBuf, (byte) 0);
                closeQuietly(sourceStream);
                closeQuietly(upstreamResponse);
                synchronized (lock) {
                    producerFinished = true;
                    eof = true;
                    lock.notifyAll();
                }
            }
        }

        private boolean appendData(byte[] src, int len) {
            FileChannel existingChannel = null;
            long existingWritePos = 0L;
            byte[] spillPrefixSnapshot = null;
            long spillPrefixLen = 0L;
            boolean attemptSpill = false;

            synchronized (lock) {
                if (aborted || closed || cancelledCheck.getAsBoolean()) {
                    return false;
                }
                if (writtenBytes + len > maxResponseBytes) {
                    overflow = true;
                    return false;
                }
                if (spillChannel != null) {
                    existingChannel = spillChannel;
                    existingWritePos = writtenBytes;
                    activeChannelOps++;
                } else if (!diskSpillFailed) {
                    if (writtenBytes + len <= inMemoryLimitBytes) {
                        int newUsed = (int) (writtenBytes + len);
                        ensureMemCapacityLocked(newUsed);
                        System.arraycopy(src, 0, memBuffer, (int) writtenBytes, len);
                        writtenBytes += len;
                        lock.notifyAll();
                        return true;
                    }
                    spillPrefixLen = writtenBytes;
                    if (memBuffer != null && spillPrefixLen > 0L) {
                        spillPrefixSnapshot = Arrays.copyOf(memBuffer, (int) spillPrefixLen);
                    }
                    attemptSpill = true;
                } else {
                    return appendToPipeLocked(src, len);
                }
            }

            if (existingChannel != null) {
                // Disk write happens completely outside lock so abort() never stalls on disk I/O.
                IOException writeErr = null;
                try {
                    writeFully(existingChannel, src, 0, len, existingWritePos);
                } catch (IOException diskEx) {
                    writeErr = diskEx;
                }
                FileChannel deferredChannel = null;
                Path deferredPath = null;
                boolean ok = false;
                synchronized (lock) {
                    activeChannelOps--;
                    if (writeErr != null) {
                        if (!aborted && !closed && !cancelledCheck.getAsBoolean()) {
                            spillWriteError = writeErr;
                        }
                    } else if (!aborted && !closed && !cancelledCheck.getAsBoolean()) {
                        writtenBytes += len;
                        ok = true;
                    }
                    if (activeChannelOps == 0 && channelClosePending) {
                        deferredChannel = spillChannel;
                        spillChannel = null;
                        deferredPath = spillPath;
                        spillPath = null;
                    }
                    lock.notifyAll();
                }
                closeQuietly(deferredChannel);
                deleteQuietly(deferredPath);
                return ok;
            }

            if (attemptSpill) {
                // Atomic spill-to-disk outside lock: BOTH existing RAM prefix AND the first
                // overflow chunk must write cleanly before committing spillChannel and releasing
                // memBuffer — preventing any split-brain sparse hole on disk-full failure.
                SpillFileHandle opened = null;
                Throwable spillFailure = null;
                try {
                    opened = openAndPopulateSpillFile(spillPrefixSnapshot, spillPrefixLen, src, len);
                } catch (IOException | SecurityException | UnsupportedOperationException spillEx) {
                    spillFailure = spillEx;
                } finally {
                    if (spillPrefixSnapshot != null) {
                        Arrays.fill(spillPrefixSnapshot, (byte) 0);
                    }
                }

                if (opened != null) {
                    boolean discard = false;
                    synchronized (lock) {
                        if (aborted || closed || cancelledCheck.getAsBoolean()) {
                            discard = true;
                        } else {
                            spillChannel = opened.channel();
                            spillPath = opened.path();
                            everSpilledToDisk = true;
                            writtenBytes = spillPrefixLen + len;
                            if (memBuffer != null) {
                                Arrays.fill(memBuffer, (byte) 0);
                                memBuffer = null;
                            }
                            lock.notifyAll();
                        }
                    }
                    if (discard) {
                        closeQuietly(opened.channel());
                        deleteQuietly(opened.path());
                        return false;
                    }
                    return true;
                }

                synchronized (lock) {
                    if (aborted || closed || cancelledCheck.getAsBoolean()) {
                        return false;
                    }
                    diskSpillFailed = true;
                    if (logger != null) {
                        logger.accept("NSURLSESSIONPROXY spool disk fallback (in-memory pipe, cause="
                                + safeExceptionName(spillFailure) + ")");
                    }
                    return appendToPipeLocked(src, len);
                }
            }

            return false;
        }

        private boolean appendToPipeLocked(byte[] src, int len) {
            // Bounded in-memory pipe fallback: wait for consumer to drain whenever full.
            int offset = 0;
            while (offset < len) {
                if (aborted || closed || cancelledCheck.getAsBoolean()) {
                    return false;
                }
                compactMemBufferLocked();
                int used = (int) (writtenBytes - memBaseOffset);
                int free = inMemoryLimitBytes - used;
                if (free <= 0) {
                    lock.notifyAll();
                    try {
                        lock.wait(250L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                    continue;
                }
                int toCopy = Math.min(len - offset, free);
                ensureMemCapacityLocked(used + toCopy);
                System.arraycopy(src, offset, memBuffer, used, toCopy);
                writtenBytes += toCopy;
                offset += toCopy;
                lock.notifyAll();
            }
            return true;
        }

        private SpillFileHandle openAndPopulateSpillFile(
                byte[] prefixSnapshot,
                long prefixLen,
                byte[] firstOverflowSrc,
                int firstOverflowLen) throws IOException {
            Path path = tempFileSupplier.createTempFile();
            FileChannel channel = null;
            boolean unlinked = false;
            try {
                if (IS_WINDOWS) {
                    try {
                        channel = FileChannel.open(
                                path,
                                StandardOpenOption.READ,
                                StandardOpenOption.WRITE,
                                StandardOpenOption.DELETE_ON_CLOSE);
                    } catch (IOException | UnsupportedOperationException ignored) {
                        channel = FileChannel.open(
                                path,
                                StandardOpenOption.READ,
                                StandardOpenOption.WRITE);
                    }
                } else {
                    channel = FileChannel.open(
                            path,
                            StandardOpenOption.READ,
                            StandardOpenOption.WRITE);
                    try {
                        unlinked = Files.deleteIfExists(path);
                    } catch (IOException | SecurityException ignored) {
                        unlinked = false;
                    }
                }
                if (prefixSnapshot != null && prefixLen > 0L) {
                    writeFully(channel, prefixSnapshot, 0, (int) prefixLen, 0L);
                }
                if (firstOverflowLen > 0) {
                    writeFully(channel, firstOverflowSrc, 0, firstOverflowLen, prefixLen);
                }
                return new SpillFileHandle(channel, unlinked ? null : path);
            } catch (Throwable ex) {
                closeQuietly(channel);
                deleteQuietly(path);
                throw ex;
            }
        }

        private void ensureMemCapacityLocked(int requiredLen) {
            if (memBuffer != null && memBuffer.length >= requiredLen) {
                return;
            }
            int newCap = memBuffer == null
                    ? Math.min(inMemoryLimitBytes, Math.max(8_192, requiredLen))
                    : Math.min(inMemoryLimitBytes, Math.max(requiredLen, memBuffer.length * 2));
            byte[] grown = new byte[newCap];
            if (memBuffer != null) {
                int used = (int) (writtenBytes - memBaseOffset);
                if (used > 0) {
                    System.arraycopy(memBuffer, 0, grown, 0, used);
                }
                Arrays.fill(memBuffer, (byte) 0);
            }
            memBuffer = grown;
        }

        private void compactMemBufferLocked() {
            if (memBuffer == null) {
                memBaseOffset = readPos;
                return;
            }
            int consumed = (int) (readPos - memBaseOffset);
            if (consumed <= 0) {
                return;
            }
            int remaining = (int) (writtenBytes - readPos);
            if (remaining > 0) {
                System.arraycopy(memBuffer, consumed, memBuffer, 0, remaining);
            }
            Arrays.fill(memBuffer, remaining, consumed + remaining, (byte) 0);
            memBaseOffset = readPos;
        }

        int read(byte[] dst, int off, int len)
                throws IOException, ProxyTaskException, CancelledTaskException {
            while (true) {
                FileChannel channelToRead = null;
                long diskReadPos = 0L;
                int diskReadLen = 0;

                synchronized (lock) {
                    if (aborted || closed || cancelledCheck.getAsBoolean()) {
                        throw new CancelledTaskException();
                    }
                    if (overflow) {
                        throw new ProxyTaskException(
                                NSURL_ERROR_RESOURCE_UNAVAILABLE,
                                "response exceeds maximum size",
                                origin);
                    }
                    if (spillWriteError != null) {
                        throw new ProxyTaskException(
                                NSURL_ERROR_RESOURCE_UNAVAILABLE,
                                "spool write failed",
                                origin,
                                null,
                                safeExceptionName(spillWriteError));
                    }
                    long available = writtenBytes - readPos;
                    if (available > 0L) {
                        int toRead = (int) Math.min(len, available);
                        if (spillChannel != null) {
                            channelToRead = spillChannel;
                            diskReadPos = readPos;
                            diskReadLen = toRead;
                            activeChannelOps++;
                        } else {
                            int memOffset = (int) (readPos - memBaseOffset);
                            System.arraycopy(memBuffer, memOffset, dst, off, toRead);
                            readPos += toRead;
                            if (diskSpillFailed) {
                                compactMemBufferLocked();
                                lock.notifyAll();
                            }
                            return toRead;
                        }
                    } else if (networkError != null) {
                        throw networkError;
                    } else if (eof) {
                        return -1;
                    } else {
                        try {
                            lock.wait(250L);
                        } catch (InterruptedException interrupted) {
                            if (sessionClosed.get()) {
                                Thread.currentThread().interrupt();
                            }
                            throw new CancelledTaskException();
                        }
                        continue;
                    }
                }

                // Positional FileChannel read outside lock so abort() never blocks on disk I/O.
                int n = -1;
                IOException readErr = null;
                try {
                    n = readFully(channelToRead, dst, off, diskReadLen, diskReadPos);
                } catch (IOException ex) {
                    readErr = ex;
                }
                FileChannel deferredChannel = null;
                Path deferredPath = null;
                boolean cancelledAfterRead;
                synchronized (lock) {
                    activeChannelOps--;
                    cancelledAfterRead = aborted || closed || cancelledCheck.getAsBoolean();
                    if (!cancelledAfterRead && readErr == null && n > 0) {
                        readPos += n;
                    }
                    if (activeChannelOps == 0 && channelClosePending) {
                        deferredChannel = spillChannel;
                        spillChannel = null;
                        deferredPath = spillPath;
                        spillPath = null;
                    }
                    lock.notifyAll();
                }
                closeQuietly(deferredChannel);
                deleteQuietly(deferredPath);
                if (cancelledAfterRead) {
                    throw new CancelledTaskException();
                }
                if (readErr != null) {
                    throw readErr;
                }
                if (n <= 0) {
                    throw new IOException("Spool file truncated unexpectedly");
                }
                return n;
            }
        }

        void abort() {
            aborted = true;
            synchronized (lock) {
                lock.notifyAll();
            }
        }

        boolean isProducerFinished() {
            synchronized (lock) {
                return producerFinished;
            }
        }

        String mode() {
            synchronized (lock) {
                if (everSpilledToDisk) {
                    return "disk";
                }
                if (diskSpillFailed) {
                    return "pipe";
                }
                return "mem";
            }
        }

        Path spillPathForTest() {
            synchronized (lock) {
                return spillPath;
            }
        }

        private boolean isCancelledOrClosed() {
            if (aborted || cancelledCheck.getAsBoolean()) {
                return true;
            }
            synchronized (lock) {
                return closed;
            }
        }

        void closeWithoutClosingSource() {
            FileChannel channelToClose = null;
            Path pathToDelete = null;
            synchronized (lock) {
                aborted = true;
                closed = true;
                channelClosePending = true;
                if (activeChannelOps == 0) {
                    channelToClose = spillChannel;
                    spillChannel = null;
                    pathToDelete = spillPath;
                    spillPath = null;
                }
                if (memBuffer != null) {
                    Arrays.fill(memBuffer, (byte) 0);
                    memBuffer = null;
                }
                lock.notifyAll();
            }
            closeQuietly(channelToClose);
            deleteQuietly(pathToDelete);
        }

        @Override
        public void close() {
            FileChannel channelToClose = null;
            Path pathToDelete = null;
            boolean closeSourceHere;
            synchronized (lock) {
                aborted = true;
                closed = true;
                channelClosePending = true;
                closeSourceHere = !sourceOwnedByProducer && !sourceClosedByConsumer;
                if (closeSourceHere) {
                    sourceClosedByConsumer = true;
                }
                if (activeChannelOps == 0) {
                    channelToClose = spillChannel;
                    spillChannel = null;
                    pathToDelete = spillPath;
                    spillPath = null;
                }
                if (memBuffer != null) {
                    Arrays.fill(memBuffer, (byte) 0);
                    memBuffer = null;
                }
                lock.notifyAll();
            }
            if (cancelUpstream != null) {
                try {
                    cancelUpstream.run();
                } catch (RuntimeException ignored) {
                    // Best-effort thread-safe upstream cancel (e.g., OkHttp Call.cancel()).
                }
            }
            closeQuietly(channelToClose);
            deleteQuietly(pathToDelete);
            if (closeSourceHere) {
                closeQuietly(sourceStream);
                closeQuietly(upstreamResponse);
            }
        }

        static Path createPrivateTempFile() throws IOException {
            if (!IS_WINDOWS) {
                try {
                    return Files.createTempFile(
                            "watch-proxy-spool-",
                            ".tmp",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rw-------")));
                } catch (UnsupportedOperationException | IllegalArgumentException ignored) {
                    // Fall through for non-POSIX filesystems (e.g. Android FUSE/FAT).
                }
            }
            return Files.createTempFile("watch-proxy-spool-", ".tmp");
        }

        private static void writeFully(FileChannel ch, byte[] src, int off, int len, long filePos)
                throws IOException {
            ByteBuffer bb = ByteBuffer.wrap(src, off, len);
            long pos = filePos;
            while (bb.hasRemaining()) {
                int n = ch.write(bb, pos);
                if (n <= 0) {
                    throw new IOException("Short write to spool file");
                }
                pos += n;
            }
        }

        private static int readFully(FileChannel ch, byte[] dst, int off, int len, long filePos)
                throws IOException {
            ByteBuffer bb = ByteBuffer.wrap(dst, off, len);
            long pos = filePos;
            int total = 0;
            while (bb.hasRemaining()) {
                int n = ch.read(bb, pos);
                if (n < 0) {
                    break;
                }
                if (n == 0) {
                    throw new IOException("Zero-byte read from spool file");
                }
                pos += n;
                total += n;
            }
            return total;
        }
    }

    private static long classifyRequestDecodeError(IllegalArgumentException ex) {
        String msg = ex.getMessage();
        if (msg != null && msg.toLowerCase(Locale.ROOT).contains("scheme")) {
            return NSURL_ERROR_UNSUPPORTED_URL;
        }
        return NSURL_ERROR_BAD_URL;
    }

    private static NsurlSessionArchiveCodec.ArchivedSessionConfiguration defaultSessionConfig(
            String sessionIdentifier) {
        String safeId = (sessionIdentifier != null && sessionIdentifier.indexOf('\0') < 0
                && sessionIdentifier.length() <= 16_384)
                ? sessionIdentifier
                : null;
        return new NsurlSessionArchiveCodec.ArchivedSessionConfiguration(
                safeId,
                false,
                false,
                false,
                NsurlSessionArchiveCodec.DEFAULT_IDS_MESSAGE_TIMEOUT,
                NsurlSessionArchiveCodec.DEFAULT_TIMEOUT_FOR_REQUEST,
                NsurlSessionArchiveCodec.DEFAULT_TIMEOUT_FOR_RESOURCE,
                Map.of());
    }

    private static byte[] extractArchiveList(NsurlSessionProxyCodec.ProxyRequest req) {
        return req == null ? null : req.archiveList();
    }

    private static String sanitizeOrigin(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return null;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return null;
        }
        String host = uri.getHost();
        if (host.isEmpty() || containsControlChar(host)) {
            return null;
        }
        int port = uri.getPort();
        return port > 0 ? (scheme + "://" + host + ":" + port) : (scheme + "://" + host);
    }

    private static String sanitizeDescription(String value) {
        if (value == null || value.length() > 16_384 || value.indexOf('\0') >= 0) {
            return null;
        }
        return value;
    }

    private static boolean isSafeArchiveHeader(String name, String value) {
        if (name == null || value == null || name.isEmpty()
                || name.length() > MAX_RESPONSE_HEADER_COMPONENT_CHARS
                || value.length() > MAX_RESPONSE_HEADER_COMPONENT_CHARS) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            if (!isHeaderTokenChar(name.charAt(i))) {
                return false;
            }
        }
        return !containsControlChar(value);
    }

    private static boolean isHeaderTokenChar(char ch) {
        if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) {
            return true;
        }
        return switch (ch) {
            case '!', '#', '$', '%', '&', '\'', '*', '+', '-', '.', '^', '_', '`', '|', '~' -> true;
            default -> false;
        };
    }

    private static boolean containsControlChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\0' || (ch < 0x20 && ch != '\t')) {
                return true;
            }
        }
        return false;
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String name) {
        String key = findHeaderKeyIgnoreCase(headers, name);
        return key == null ? null : headers.get(key);
    }

    private static String findHeaderKeyIgnoreCase(Map<String, String> headers, String name) {
        for (String existing : headers.keySet()) {
            if (name.equalsIgnoreCase(existing)) {
                return existing;
            }
        }
        return null;
    }

    private static void removeCaseInsensitive(Map<String, String> headers, String name) {
        String key = findHeaderKeyIgnoreCase(headers, name);
        if (key != null) {
            headers.remove(key);
        }
    }

    private static long parseContentLength(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1L;
        }
        try {
            long parsed = Long.parseLong(raw.trim());
            return parsed >= 0L ? parsed : -1L;
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static String extractMimeType(String contentType) {
        int semi = contentType.indexOf(';');
        String base = (semi >= 0 ? contentType.substring(0, semi) : contentType).trim();
        if (base.isEmpty() || base.length() > MAX_PARSED_CONTENT_TYPE_TOKEN_CHARS || containsControlChar(base)) {
            return null;
        }
        return base;
    }

    private static String extractCharset(String contentType) {
        int semi = contentType.indexOf(';');
        while (semi >= 0) {
            int nextSemi = contentType.indexOf(';', semi + 1);
            String param = (nextSemi >= 0
                    ? contentType.substring(semi + 1, nextSemi)
                    : contentType.substring(semi + 1)).trim();
            int eq = param.indexOf('=');
            if (eq > 0 && "charset".equalsIgnoreCase(param.substring(0, eq).trim())) {
                String value = param.substring(eq + 1).trim();
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1).trim();
                }
                if (value.isEmpty()
                        || value.length() > MAX_PARSED_CONTENT_TYPE_TOKEN_CHARS
                        || containsControlChar(value)) {
                    return null;
                }
                return value;
            }
            semi = nextSemi;
        }
        return null;
    }

    private static boolean hasOverlongContentTypeToken(String contentType) {
        int semi = contentType.indexOf(';');
        String base = (semi >= 0 ? contentType.substring(0, semi) : contentType).trim();
        if (base.length() > MAX_PARSED_CONTENT_TYPE_TOKEN_CHARS) {
            return true;
        }
        while (semi >= 0) {
            int nextSemi = contentType.indexOf(';', semi + 1);
            String param = (nextSemi >= 0
                    ? contentType.substring(semi + 1, nextSemi)
                    : contentType.substring(semi + 1)).trim();
            int eq = param.indexOf('=');
            if (eq > 0 && "charset".equalsIgnoreCase(param.substring(0, eq).trim())) {
                String value = param.substring(eq + 1).trim();
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1).trim();
                }
                if (value.length() > MAX_PARSED_CONTENT_TYPE_TOKEN_CHARS) {
                    return true;
                }
            }
            semi = nextSemi;
        }
        return false;
    }

    private static String normalizeLaunchUuid(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normalizeResponseId(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normalizeLaneName(String laneName) {
        if (laneName == null) {
            return null;
        }
        String trimmed = laneName.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isValidProtectionClass(int protectionClass) {
        return protectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_C
                || protectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_A
                || protectionClass == IdsControlChannelCrypto.PROTECTION_CLASS_D;
    }

    private static int effectiveProtectionClass(int inboundProtectionClass) {
        return isValidProtectionClass(inboundProtectionClass)
                ? inboundProtectionClass
                : IdsControlChannelCrypto.PROTECTION_CLASS_D;
    }

    private static SessionKey sessionKey(String sessionIdentifier, String uuidString) {
        return new SessionKey(sessionIdentifier, normalizeSessionUuid(uuidString));
    }

    private static String normalizeSessionUuid(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isWireIdsPriority(Long value) {
        return value != null
                && (value == IdsUtunConnectionName.PRIORITY_SYNC
                        || value == IdsUtunConnectionName.PRIORITY_DEFAULT
                        || value == IdsUtunConnectionName.PRIORITY_URGENT);
    }

    static String canonicalLaneForPriority(long idsPriority) {
        if (idsPriority == IdsUtunConnectionName.PRIORITY_URGENT) {
            return "UTunDelivery-Default-Urgent";
        }
        if (idsPriority == IdsUtunConnectionName.PRIORITY_SYNC) {
            return "UTunDelivery-Default-Sync";
        }
        return "UTunDelivery-Default-Default";
    }

    private static long priorityForLaneName(String laneName) {
        if (laneName == null || laneName.isBlank()) {
            return -1L;
        }
        String lower = laneName.toLowerCase(Locale.ROOT);
        if (lower.contains("urgent")) {
            return IdsUtunConnectionName.PRIORITY_URGENT;
        }
        if (lower.contains("sync")) {
            return IdsUtunConnectionName.PRIORITY_SYNC;
        }
        if (lower.contains("-default") || lower.equals("default")) {
            return IdsUtunConnectionName.PRIORITY_DEFAULT;
        }
        return -1L;
    }

    private static SessionRoute resolveSessionRoute(
            String inboundLane, Long msgPriority, int inboundPriority, int protectionClass) {
        String normalizedLane = normalizeLaneName(inboundLane);
        long lanePrio = priorityForLaneName(normalizedLane);
        long wirePriority;
        if (isWireIdsPriority(msgPriority)) {
            wirePriority = msgPriority;
        } else if (isWireIdsPriority((long) inboundPriority)) {
            wirePriority = inboundPriority;
        } else if (lanePrio > 0L) {
            wirePriority = lanePrio;
        } else {
            wirePriority = DEFAULT_IDS_PRIORITY;
        }
        String matchedLane = (normalizedLane != null && lanePrio == wirePriority)
                ? normalizedLane
                : canonicalLaneForPriority(wirePriority);
        return new SessionRoute(matchedLane, wirePriority, protectionClass);
    }

    static String corrPrefix(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < uuid.length() && sb.length() < 8; i++) {
            char ch = uuid.charAt(i);
            if (ch >= 'a' && ch <= 'z') {
                ch = (char) (ch - ('a' - 'A'));
            }
            if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z') || ch == '-') {
                sb.append(ch);
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    private static String pbTypeStageName(int pbType) {
        return switch (pbType) {
            case NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST -> "WillSendRequest";
            case NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE -> "DidReceiveResponse";
            case NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA -> "DidReceiveData";
            case NsurlSessionProxyCodec.TYPE_WILL_PERFORM_REDIRECTION -> "WillPerformRedirection";
            default -> "pbType" + pbType;
        };
    }

    private static String protectionClassLabel(int protClass) {
        return switch (protClass) {
            case IdsControlChannelCrypto.PROTECTION_CLASS_C -> "C";
            case IdsControlChannelCrypto.PROTECTION_CLASS_A -> "A";
            case IdsControlChannelCrypto.PROTECTION_CLASS_D -> "D";
            default -> String.valueOf(protClass);
        };
    }

    private static String sanitizeShortReason(Throwable error) {
        if (error == null) {
            return "unknown";
        }
        String msg = error.getMessage();
        if (msg == null || msg.isBlank()) {
            return error.getClass().getSimpleName();
        }
        StringBuilder safe = new StringBuilder(Math.min(msg.length(), 80));
        for (int i = 0; i < msg.length() && safe.length() < 80; i++) {
            char ch = msg.charAt(i);
            if ((ch >= 'a' && ch <= 'z')
                    || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9')
                    || ch == ' ' || ch == '_' || ch == '-' || ch == '.') {
                safe.append(ch);
            }
        }
        String out = safe.toString().trim();
        return out.isEmpty() ? error.getClass().getSimpleName() : out;
    }

    private static String newMessageUuid() {
        return UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
    }

    private static double currentCocoaTime() {
        return (System.currentTimeMillis() - NsurlSessionArchiveCodec.COCOA_EPOCH_MS) / 1000.0;
    }

    private void log(String message) {
        Consumer<String> sink = logger;
        if (sink != null) {
            try {
                sink.accept(message);
            } catch (RuntimeException ignored) {
                // Diagnostic logging must never break proxy state machine.
            }
        }
    }
}
