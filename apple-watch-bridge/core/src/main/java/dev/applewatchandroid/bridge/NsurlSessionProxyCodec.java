package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * Pure Java 17 fail-closed protobuf codec for Apple's
 * {@code com.apple.private.alloy.nsurlsessionproxy} ({@code PDURLSessionProxy*})
 * wire protocol verified against {@code /usr/libexec/nsurlsessiond} across
 * watchOS 5.3 through iOS 26.2.
 *
 * <p>All messages use proto2 optional fields with wire type 0 (varint) or wire
 * type 2 (length-delimited). Unknown proto2 fields are skipped strictly by wire
 * type (0, 1, 2, 5); deprecated group/invalid wire types (3, 4, 6, 7),
 * truncated inputs, invalid UTF-8, and oversized messages fail closed. No
 * headers, URLs, bodies, cookies, tokens, or UUIDs are emitted in exception
 * messages or {@code toString()} representations.</p>
 */
public final class NsurlSessionProxyCodec {
    public static final String TOPIC = "com.apple.private.alloy.nsurlsessionproxy";

    // Watch -> Companion control / task commands
    public static final int TYPE_CREATE_SESSION = 1;
    public static final int TYPE_DATA_TASK_WITH_REQUEST = 2;
    public static final int TYPE_CANCEL_TASK = 3;
    public static final int TYPE_SUSPEND_TASK = 4;
    public static final int TYPE_RESUME_TASK = 5;
    public static final int TYPE_SET_TASK_DESCRIPTION = 6;
    public static final int TYPE_SET_TASK_PRIORITY = 7;
    public static final int TYPE_INVALIDATE_SESSION = 8;

    // Companion -> Watch delegate callbacks
    public static final int TYPE_DID_RECEIVE_CHALLENGE = 1001;
    public static final int TYPE_WILL_SEND_REQUEST = 1002;
    public static final int TYPE_DID_RECEIVE_RESPONSE = 1003;
    public static final int TYPE_DID_SEND_BODY_DATA = 1004;
    public static final int TYPE_TASK_COMPLETED = 1005;
    public static final int TYPE_DID_RECEIVE_DATA = 1006;
    public static final int TYPE_TASK_WILL_BE_RETRIED = 1007;
    public static final int TYPE_SESSION_BECAME_INVALID = 1008;
    public static final int TYPE_TASK_WAITING = 1009;
    public static final int TYPE_GET_AUTH_HEADERS = 1010;
    public static final int TYPE_OPEN_BODY_STREAM = 1011;
    public static final int TYPE_WILL_PERFORM_REDIRECTION = 1012;

    // Streaming body upload, socket tunnel, and daemon startup
    public static final int TYPE_UPLOAD_BODY_DATA = 2001;
    public static final int TYPE_OPEN_SOCKET = 3001;
    public static final int TYPE_STARTED_UP = 10000;

    // NSURLSessionResponseDisposition values in DidReceiveResponseReply.disposition
    public static final int DISPOSITION_CANCEL = 0;
    public static final int DISPOSITION_ALLOW = 1;
    public static final int DISPOSITION_BECOME_DOWNLOAD = 2;
    public static final int DISPOSITION_BECOME_STREAM = 3;

    static final int MAX_MESSAGE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_STRING_BYTES = 16 * 1024;
    private static final int MAX_FIELDS_PER_MESSAGE = 128;
    private static final int MAX_NESTING_DEPTH = 8;

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_LENGTH_DELIMITED = 2;
    private static final int WIRE_FIXED32 = 5;

    private NsurlSessionProxyCodec() {
    }

    /** Returns a non-sensitive diagnostic label for a {@code PDURLSessionProxy*} {@code pbType}. */
    public static String messageTypeName(int pbType) {
        return switch (pbType) {
            case TYPE_CREATE_SESSION -> "CreateSession";
            case TYPE_DATA_TASK_WITH_REQUEST -> "DataTaskWithRequest";
            case TYPE_CANCEL_TASK -> "CancelTask";
            case TYPE_SUSPEND_TASK -> "SuspendTask";
            case TYPE_RESUME_TASK -> "ResumeTask";
            case TYPE_SET_TASK_DESCRIPTION -> "SetTaskDescription";
            case TYPE_SET_TASK_PRIORITY -> "SetTaskPriority";
            case TYPE_INVALIDATE_SESSION -> "InvalidateSession";
            case TYPE_DID_RECEIVE_CHALLENGE -> "DidReceiveChallenge";
            case TYPE_WILL_SEND_REQUEST -> "WillSendRequest";
            case TYPE_DID_RECEIVE_RESPONSE -> "DidReceiveResponse";
            case TYPE_DID_SEND_BODY_DATA -> "DidSendBodyData";
            case TYPE_TASK_COMPLETED -> "TaskCompleted";
            case TYPE_DID_RECEIVE_DATA -> "DidReceiveData";
            case TYPE_TASK_WILL_BE_RETRIED -> "TaskWillBeRetried";
            case TYPE_SESSION_BECAME_INVALID -> "SessionBecameInvalid";
            case TYPE_TASK_WAITING -> "TaskWaiting";
            case TYPE_GET_AUTH_HEADERS -> "GetAuthHeaders";
            case TYPE_OPEN_BODY_STREAM -> "OpenBodyStream";
            case TYPE_WILL_PERFORM_REDIRECTION -> "WillPerformRedirection";
            case TYPE_UPLOAD_BODY_DATA -> "UploadBodyData";
            case TYPE_OPEN_SOCKET -> "OpenSocket";
            case TYPE_STARTED_UP -> "StartedUp";
            default -> "Unknown(" + pbType + ")";
        };
    }

    // -------------------------------------------------------------------------
    // Shared submessages
    // -------------------------------------------------------------------------

    public record SessionMessage(
            String sessionIdentifier,
            String uuidString,
            Long sequenceNumber,
            Long idsPriority,
            String launchUUID) {
        public SessionMessage {
            validateOptionalString(sessionIdentifier);
            validateOptionalString(uuidString);
            validateOptionalString(launchUUID);
        }

        @Override
        public String toString() {
            return "SessionMessage[hasSessionId=" + (sessionIdentifier != null)
                    + ", hasUuid=" + (uuidString != null)
                    + ", sequenceNumber=" + sequenceNumber
                    + ", idsPriority=" + idsPriority
                    + ", hasLaunchUuid=" + (launchUUID != null) + "]";
        }
    }

    public record TaskMessage(SessionMessage session, Long taskIdentifier) {
        @Override
        public String toString() {
            return "TaskMessage[session=" + session + ", taskIdentifier=" + taskIdentifier + "]";
        }
    }

    public static final class ProxyRequest {
        private final Integer version;
        private final byte[] archiveList;

        public ProxyRequest(byte[] archiveList) {
            this(null, archiveList);
        }

        public ProxyRequest(Integer version, byte[] archiveList) {
            validateOptionalBytes(archiveList);
            this.version = version;
            this.archiveList = cloneOrNull(archiveList);
        }

        public Integer version() {
            return version;
        }

        public byte[] archiveList() {
            return cloneOrNull(archiveList);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ProxyRequest that
                    && Objects.equals(version, that.version)
                    && Arrays.equals(archiveList, that.archiveList);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(version) + Arrays.hashCode(archiveList);
        }

        @Override
        public String toString() {
            return "ProxyRequest[version=" + version
                    + ", archiveListBytes=" + (archiveList == null ? -1 : archiveList.length) + "]";
        }
    }

    public static final class ProxyResponse {
        private final Integer version;
        private final byte[] archiveList;

        public ProxyResponse(byte[] archiveList) {
            this(null, archiveList);
        }

        public ProxyResponse(Integer version, byte[] archiveList) {
            validateOptionalBytes(archiveList);
            this.version = version;
            this.archiveList = cloneOrNull(archiveList);
        }

        public Integer version() {
            return version;
        }

        public byte[] archiveList() {
            return cloneOrNull(archiveList);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ProxyResponse that
                    && Objects.equals(version, that.version)
                    && Arrays.equals(archiveList, that.archiveList);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(version) + Arrays.hashCode(archiveList);
        }

        @Override
        public String toString() {
            return "ProxyResponse[version=" + version
                    + ", archiveListBytes=" + (archiveList == null ? -1 : archiveList.length) + "]";
        }
    }

    public static final class ProxyError {
        private final Integer version;
        private final String domain;
        private final Long code;
        private final byte[] userInfo;

        public ProxyError(String domain, Long code, byte[] userInfo) {
            this(null, domain, code, userInfo);
        }

        public ProxyError(Integer version, String domain, Long code, byte[] userInfo) {
            validateOptionalString(domain);
            validateOptionalBytes(userInfo);
            this.version = version;
            this.domain = domain;
            this.code = code;
            this.userInfo = cloneOrNull(userInfo);
        }

        public Integer version() {
            return version;
        }

        public String domain() {
            return domain;
        }

        public Long code() {
            return code;
        }

        public byte[] userInfo() {
            return cloneOrNull(userInfo);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ProxyError that
                    && Objects.equals(version, that.version)
                    && Objects.equals(domain, that.domain)
                    && Objects.equals(code, that.code)
                    && Arrays.equals(userInfo, that.userInfo);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(version, domain, code);
            return 31 * result + Arrays.hashCode(userInfo);
        }

        @Override
        public String toString() {
            return "ProxyError[version=" + version
                    + ", hasDomain=" + (domain != null)
                    + ", code=" + code
                    + ", userInfoBytes=" + (userInfo == null ? -1 : userInfo.length) + "]";
        }
    }

    // -------------------------------------------------------------------------
    // Top-level PDURLSessionProxy* message types
    // -------------------------------------------------------------------------

    /**
     * {@code PDURLSessionProxyCreateSession} ({@code pbType = 1}, request and
     * echoed reply).
     *
     * <p>Matches Apple's verified watchOS 5 defaults when fields 3..8 are
     * omitted: {@code supportsRedirects} defaults to {@code false}, while
     * {@code delegateImplements*} (fields 4..8) default to {@code true}. Raw
     * presence flags are preserved so echoing a decoded {@code CreateSession}
     * emits the exact incoming optional flags.</p>
     */
    public static final class CreateSession {
        private final SessionMessage session;
        private final byte[] configuration;
        private final Boolean rawSupportsRedirects;
        private final Boolean rawDelegateImplementsWillSendRequest;
        private final Boolean rawDelegateImplementsSessionAuthChallenge;
        private final Boolean rawDelegateImplementsTaskAuthChallenge;
        private final Boolean rawDelegateImplementsWillPerformRedirection;
        private final Boolean rawDelegateImplementsDidReceiveResponse;

        public CreateSession(
                SessionMessage session,
                byte[] configuration,
                Boolean rawSupportsRedirects,
                Boolean rawDelegateImplementsWillSendRequest,
                Boolean rawDelegateImplementsSessionAuthChallenge,
                Boolean rawDelegateImplementsTaskAuthChallenge,
                Boolean rawDelegateImplementsWillPerformRedirection,
                Boolean rawDelegateImplementsDidReceiveResponse) {
            validateOptionalBytes(configuration);
            this.session = session;
            this.configuration = cloneOrNull(configuration);
            this.rawSupportsRedirects = rawSupportsRedirects;
            this.rawDelegateImplementsWillSendRequest = rawDelegateImplementsWillSendRequest;
            this.rawDelegateImplementsSessionAuthChallenge = rawDelegateImplementsSessionAuthChallenge;
            this.rawDelegateImplementsTaskAuthChallenge = rawDelegateImplementsTaskAuthChallenge;
            this.rawDelegateImplementsWillPerformRedirection = rawDelegateImplementsWillPerformRedirection;
            this.rawDelegateImplementsDidReceiveResponse = rawDelegateImplementsDidReceiveResponse;
        }

        public static CreateSession of(
                SessionMessage session,
                byte[] configuration,
                boolean supportsRedirects,
                boolean delegateImplementsWillSendRequest,
                boolean delegateImplementsSessionAuthChallenge,
                boolean delegateImplementsTaskAuthChallenge,
                boolean delegateImplementsWillPerformRedirection,
                boolean delegateImplementsDidReceiveResponse) {
            return new CreateSession(
                    session,
                    configuration,
                    Boolean.valueOf(supportsRedirects),
                    Boolean.valueOf(delegateImplementsWillSendRequest),
                    Boolean.valueOf(delegateImplementsSessionAuthChallenge),
                    Boolean.valueOf(delegateImplementsTaskAuthChallenge),
                    Boolean.valueOf(delegateImplementsWillPerformRedirection),
                    Boolean.valueOf(delegateImplementsDidReceiveResponse));
        }

        public SessionMessage session() {
            return session;
        }

        public byte[] configuration() {
            return cloneOrNull(configuration);
        }

        public boolean supportsRedirects() {
            return rawSupportsRedirects != null && rawSupportsRedirects;
        }

        public boolean delegateImplementsWillSendRequest() {
            return rawDelegateImplementsWillSendRequest == null || rawDelegateImplementsWillSendRequest;
        }

        public boolean delegateImplementsSessionAuthChallenge() {
            return rawDelegateImplementsSessionAuthChallenge == null || rawDelegateImplementsSessionAuthChallenge;
        }

        public boolean delegateImplementsTaskAuthChallenge() {
            return rawDelegateImplementsTaskAuthChallenge == null || rawDelegateImplementsTaskAuthChallenge;
        }

        public boolean delegateImplementsWillPerformRedirection() {
            return rawDelegateImplementsWillPerformRedirection == null || rawDelegateImplementsWillPerformRedirection;
        }

        public boolean delegateImplementsDidReceiveResponse() {
            return rawDelegateImplementsDidReceiveResponse == null || rawDelegateImplementsDidReceiveResponse;
        }

        public boolean hasSupportsRedirects() {
            return rawSupportsRedirects != null;
        }

        public boolean hasDelegateImplementsWillSendRequest() {
            return rawDelegateImplementsWillSendRequest != null;
        }

        public boolean hasDelegateImplementsSessionAuthChallenge() {
            return rawDelegateImplementsSessionAuthChallenge != null;
        }

        public boolean hasDelegateImplementsTaskAuthChallenge() {
            return rawDelegateImplementsTaskAuthChallenge != null;
        }

        public boolean hasDelegateImplementsWillPerformRedirection() {
            return rawDelegateImplementsWillPerformRedirection != null;
        }

        public boolean hasDelegateImplementsDidReceiveResponse() {
            return rawDelegateImplementsDidReceiveResponse != null;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof CreateSession that
                    && Objects.equals(session, that.session)
                    && Arrays.equals(configuration, that.configuration)
                    && Objects.equals(rawSupportsRedirects, that.rawSupportsRedirects)
                    && Objects.equals(rawDelegateImplementsWillSendRequest, that.rawDelegateImplementsWillSendRequest)
                    && Objects.equals(
                            rawDelegateImplementsSessionAuthChallenge,
                            that.rawDelegateImplementsSessionAuthChallenge)
                    && Objects.equals(
                            rawDelegateImplementsTaskAuthChallenge,
                            that.rawDelegateImplementsTaskAuthChallenge)
                    && Objects.equals(
                            rawDelegateImplementsWillPerformRedirection,
                            that.rawDelegateImplementsWillPerformRedirection)
                    && Objects.equals(
                            rawDelegateImplementsDidReceiveResponse,
                            that.rawDelegateImplementsDidReceiveResponse);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(
                    session,
                    rawSupportsRedirects,
                    rawDelegateImplementsWillSendRequest,
                    rawDelegateImplementsSessionAuthChallenge,
                    rawDelegateImplementsTaskAuthChallenge,
                    rawDelegateImplementsWillPerformRedirection,
                    rawDelegateImplementsDidReceiveResponse);
            return 31 * result + Arrays.hashCode(configuration);
        }

        @Override
        public String toString() {
            return "CreateSession[session=" + session
                    + ", configurationBytes=" + (configuration == null ? -1 : configuration.length)
                    + ", supportsRedirects=" + supportsRedirects()
                    + ", willSendRequest=" + delegateImplementsWillSendRequest()
                    + ", sessionAuth=" + delegateImplementsSessionAuthChallenge()
                    + ", taskAuth=" + delegateImplementsTaskAuthChallenge()
                    + ", willRedirect=" + delegateImplementsWillPerformRedirection()
                    + ", didReceiveResponse=" + delegateImplementsDidReceiveResponse() + "]";
        }
    }

    public record DataTaskWithRequest(
            TaskMessage task,
            ProxyRequest originalRequest,
            ProxyRequest currentRequest,
            Long taskSequenceNumber) {
        @Override
        public String toString() {
            return "DataTaskWithRequest[task=" + task
                    + ", originalRequest=" + originalRequest
                    + ", currentRequest=" + currentRequest
                    + ", taskSequenceNumber=" + taskSequenceNumber + "]";
        }
    }

    public static final class DataTaskWithRequestReply {
        private final TaskMessage task;
        private final byte[] taskInfo;

        public DataTaskWithRequestReply(TaskMessage task, byte[] taskInfo) {
            validateOptionalBytes(taskInfo);
            this.task = task;
            this.taskInfo = cloneOrNull(taskInfo);
        }

        public TaskMessage task() {
            return task;
        }

        public byte[] taskInfo() {
            return cloneOrNull(taskInfo);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof DataTaskWithRequestReply that
                    && Objects.equals(task, that.task)
                    && Arrays.equals(taskInfo, that.taskInfo);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(task) + Arrays.hashCode(taskInfo);
        }

        @Override
        public String toString() {
            return "DataTaskWithRequestReply[task=" + task
                    + ", taskInfoBytes=" + (taskInfo == null ? -1 : taskInfo.length) + "]";
        }
    }

    public record CancelTask(TaskMessage task) {
        @Override
        public String toString() {
            return "CancelTask[task=" + task + "]";
        }
    }

    public record SuspendTask(TaskMessage task) {
        @Override
        public String toString() {
            return "SuspendTask[task=" + task + "]";
        }
    }

    public static final class ResumeTask {
        private final TaskMessage task;
        private final byte[] additionalProperties;

        public ResumeTask(TaskMessage task, byte[] additionalProperties) {
            validateOptionalBytes(additionalProperties);
            this.task = task;
            this.additionalProperties = cloneOrNull(additionalProperties);
        }

        public TaskMessage task() {
            return task;
        }

        public byte[] additionalProperties() {
            return cloneOrNull(additionalProperties);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ResumeTask that
                    && Objects.equals(task, that.task)
                    && Arrays.equals(additionalProperties, that.additionalProperties);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(task) + Arrays.hashCode(additionalProperties);
        }

        @Override
        public String toString() {
            return "ResumeTask[task=" + task
                    + ", additionalPropertiesBytes="
                    + (additionalProperties == null ? -1 : additionalProperties.length) + "]";
        }
    }

    public record SetTaskDescription(TaskMessage task, String taskDescription) {
        public SetTaskDescription {
            validateOptionalString(taskDescription);
        }

        @Override
        public String toString() {
            return "SetTaskDescription[task=" + task
                    + ", hasDescription=" + (taskDescription != null) + "]";
        }
    }

    public record SetTaskPriority(TaskMessage task, Integer priority) {
        @Override
        public String toString() {
            return "SetTaskPriority[task=" + task + ", priority=" + priority + "]";
        }
    }

    public record InvalidateSession(SessionMessage session, Boolean rawShouldCancel) {
        public boolean shouldCancel() {
            return rawShouldCancel != null && rawShouldCancel;
        }

        public boolean hasShouldCancel() {
            return rawShouldCancel != null;
        }

        @Override
        public String toString() {
            return "InvalidateSession[session=" + session + ", shouldCancel=" + shouldCancel() + "]";
        }
    }

    public record WillSendRequest(TaskMessage task, ProxyRequest request, Boolean rawHasBodyStream) {
        public boolean hasBodyStream() {
            return rawHasBodyStream != null && rawHasBodyStream;
        }

        public boolean hasBodyStreamPresent() {
            return rawHasBodyStream != null;
        }

        @Override
        public String toString() {
            return "WillSendRequest[task=" + task
                    + ", request=" + request
                    + ", hasBodyStream=" + hasBodyStream() + "]";
        }
    }

    public record DidReceiveResponse(TaskMessage task, ProxyResponse response) {
        @Override
        public String toString() {
            return "DidReceiveResponse[task=" + task + ", response=" + response + "]";
        }
    }

    public record DidReceiveResponseReply(TaskMessage task, Integer disposition) {
        @Override
        public String toString() {
            return "DidReceiveResponseReply[task=" + task + ", disposition=" + disposition + "]";
        }
    }

    public record DidSendBodyData(
            TaskMessage task,
            Long bytesSent,
            Long totalBytesSent,
            Long totalBytesExpectedToSend) {
        @Override
        public String toString() {
            return "DidSendBodyData[task=" + task
                    + ", bytesSent=" + bytesSent
                    + ", totalBytesSent=" + totalBytesSent
                    + ", totalBytesExpectedToSend=" + totalBytesExpectedToSend + "]";
        }
    }

    public static final class TaskCompleted {
        private final TaskMessage task;
        private final ProxyError error;
        private final byte[] taskInfo;

        public TaskCompleted(TaskMessage task, ProxyError error, byte[] taskInfo) {
            validateOptionalBytes(taskInfo);
            this.task = task;
            this.error = error;
            this.taskInfo = cloneOrNull(taskInfo);
        }

        public TaskMessage task() {
            return task;
        }

        public ProxyError error() {
            return error;
        }

        public byte[] taskInfo() {
            return cloneOrNull(taskInfo);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof TaskCompleted that
                    && Objects.equals(task, that.task)
                    && Objects.equals(error, that.error)
                    && Arrays.equals(taskInfo, that.taskInfo);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(task, error);
            return 31 * result + Arrays.hashCode(taskInfo);
        }

        @Override
        public String toString() {
            return "TaskCompleted[task=" + task
                    + ", error=" + error
                    + ", taskInfoBytes=" + (taskInfo == null ? -1 : taskInfo.length) + "]";
        }
    }

    public static final class DidReceiveData {
        private final TaskMessage task;
        private final byte[] receivedData;

        public DidReceiveData(TaskMessage task, byte[] receivedData) {
            validateOptionalBytes(receivedData);
            this.task = task;
            this.receivedData = cloneOrNull(receivedData);
        }

        public TaskMessage task() {
            return task;
        }

        public byte[] receivedData() {
            return cloneOrNull(receivedData);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof DidReceiveData that
                    && Objects.equals(task, that.task)
                    && Arrays.equals(receivedData, that.receivedData);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(task) + Arrays.hashCode(receivedData);
        }

        @Override
        public String toString() {
            return "DidReceiveData[task=" + task
                    + ", receivedDataBytes=" + (receivedData == null ? -1 : receivedData.length) + "]";
        }
    }

    public record DidReceiveDataReply(TaskMessage task) {
        @Override
        public String toString() {
            return "DidReceiveDataReply[task=" + task + "]";
        }
    }

    public record SessionBecameInvalid(SessionMessage session, ProxyError error) {
        @Override
        public String toString() {
            return "SessionBecameInvalid[session=" + session + ", error=" + error + "]";
        }
    }

    public record WillPerformRedirection(
            TaskMessage task,
            ProxyRequest request,
            ProxyResponse response) {
        @Override
        public String toString() {
            return "WillPerformRedirection[task=" + task
                    + ", request=" + request
                    + ", response=" + response + "]";
        }
    }

    public record WillPerformRedirectionReply(TaskMessage task, ProxyRequest request) {
        @Override
        public String toString() {
            return "WillPerformRedirectionReply[task=" + task + ", request=" + request + "]";
        }
    }

    public static final class UploadBodyData {
        private final TaskMessage task;
        private final byte[] bodyData;

        public UploadBodyData(TaskMessage task, byte[] bodyData) {
            validateOptionalBytes(bodyData);
            this.task = task;
            this.bodyData = cloneOrNull(bodyData);
        }

        public TaskMessage task() {
            return task;
        }

        public byte[] bodyData() {
            return cloneOrNull(bodyData);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof UploadBodyData that
                    && Objects.equals(task, that.task)
                    && Arrays.equals(bodyData, that.bodyData);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(task) + Arrays.hashCode(bodyData);
        }

        @Override
        public String toString() {
            return "UploadBodyData[task=" + task
                    + ", bodyDataBytes=" + (bodyData == null ? -1 : bodyData.length) + "]";
        }
    }

    public record StartedUp(Integer version, String launchUUID) {
        public StartedUp(String launchUUID) {
            this(null, launchUUID);
        }

        public StartedUp {
            validateOptionalString(launchUUID);
        }

        @Override
        public String toString() {
            return "StartedUp[version=" + version + ", hasLaunchUuid=" + (launchUUID != null) + "]";
        }
    }

    // -------------------------------------------------------------------------
    // Encoders
    // -------------------------------------------------------------------------

    public static byte[] encodeSessionMessage(SessionMessage message) {
        requireNonNull(message, "SessionMessage");
        Writer out = new Writer();
        if (message.sessionIdentifier() != null) {
            out.string(1, message.sessionIdentifier());
        }
        if (message.uuidString() != null) {
            out.string(2, message.uuidString());
        }
        if (message.sequenceNumber() != null) {
            out.varintField(3, message.sequenceNumber());
        }
        if (message.idsPriority() != null) {
            out.varintField(4, message.idsPriority());
        }
        if (message.launchUUID() != null) {
            out.string(5, message.launchUUID());
        }
        return out.toBytes();
    }

    public static byte[] encodeTaskMessage(TaskMessage message) {
        requireNonNull(message, "TaskMessage");
        Writer out = new Writer();
        if (message.session() != null) {
            out.bytes(1, encodeSessionMessage(message.session()));
        }
        if (message.taskIdentifier() != null) {
            out.varintField(2, message.taskIdentifier());
        }
        return out.toBytes();
    }

    public static byte[] encodeProxyRequest(ProxyRequest request) {
        requireNonNull(request, "ProxyRequest");
        Writer out = new Writer();
        // Field 1 (uint32 version) is deliberately omitted when encoding per Apple nsurlsessiond.
        if (request.archiveList != null) {
            out.bytes(2, request.archiveList);
        }
        return out.toBytes();
    }

    public static byte[] encodeProxyResponse(ProxyResponse response) {
        requireNonNull(response, "ProxyResponse");
        Writer out = new Writer();
        // Field 1 (uint32 version) is deliberately omitted when encoding per Apple nsurlsessiond.
        if (response.archiveList != null) {
            out.bytes(2, response.archiveList);
        }
        return out.toBytes();
    }

    public static byte[] encodeProxyError(ProxyError error) {
        requireNonNull(error, "ProxyError");
        Writer out = new Writer();
        // Field 1 (uint32 version) is deliberately omitted when encoding per Apple nsurlsessiond.
        if (error.domain != null) {
            out.string(2, error.domain);
        }
        if (error.code != null) {
            // Apple casts signed NSInteger (e.g. -999) to uint64_t: 10-byte two's-complement varint.
            out.varintField(3, error.code);
        }
        if (error.userInfo != null) {
            out.bytes(4, error.userInfo);
        }
        return out.toBytes();
    }

    public static byte[] encodeCreateSession(CreateSession message) {
        requireNonNull(message, "CreateSession");
        Writer out = new Writer();
        if (message.session != null) {
            out.bytes(1, encodeSessionMessage(message.session));
        }
        if (message.configuration != null) {
            out.bytes(2, message.configuration);
        }
        if (message.rawSupportsRedirects != null) {
            out.boolField(3, message.rawSupportsRedirects);
        }
        if (message.rawDelegateImplementsWillSendRequest != null) {
            out.boolField(4, message.rawDelegateImplementsWillSendRequest);
        }
        if (message.rawDelegateImplementsSessionAuthChallenge != null) {
            out.boolField(5, message.rawDelegateImplementsSessionAuthChallenge);
        }
        if (message.rawDelegateImplementsTaskAuthChallenge != null) {
            out.boolField(6, message.rawDelegateImplementsTaskAuthChallenge);
        }
        if (message.rawDelegateImplementsWillPerformRedirection != null) {
            out.boolField(7, message.rawDelegateImplementsWillPerformRedirection);
        }
        if (message.rawDelegateImplementsDidReceiveResponse != null) {
            out.boolField(8, message.rawDelegateImplementsDidReceiveResponse);
        }
        return out.toBytes();
    }

    public static byte[] encodeDataTaskWithRequest(DataTaskWithRequest message) {
        requireNonNull(message, "DataTaskWithRequest");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.originalRequest() != null) {
            out.bytes(2, encodeProxyRequest(message.originalRequest()));
        }
        if (message.currentRequest() != null) {
            out.bytes(3, encodeProxyRequest(message.currentRequest()));
        }
        if (message.taskSequenceNumber() != null) {
            out.varintField(4, message.taskSequenceNumber());
        }
        return out.toBytes();
    }

    public static byte[] encodeDataTaskWithRequestReply(DataTaskWithRequestReply message) {
        requireNonNull(message, "DataTaskWithRequestReply");
        Writer out = new Writer();
        if (message.task != null) {
            out.bytes(1, encodeTaskMessage(message.task));
        }
        if (message.taskInfo != null) {
            out.bytes(2, message.taskInfo);
        }
        return out.toBytes();
    }

    public static byte[] encodeCancelTask(CancelTask message) {
        requireNonNull(message, "CancelTask");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        return out.toBytes();
    }

    public static byte[] encodeSuspendTask(SuspendTask message) {
        requireNonNull(message, "SuspendTask");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        return out.toBytes();
    }

    public static byte[] encodeResumeTask(ResumeTask message) {
        requireNonNull(message, "ResumeTask");
        Writer out = new Writer();
        if (message.task != null) {
            out.bytes(1, encodeTaskMessage(message.task));
        }
        if (message.additionalProperties != null) {
            out.bytes(2, message.additionalProperties);
        }
        return out.toBytes();
    }

    public static byte[] encodeSetTaskDescription(SetTaskDescription message) {
        requireNonNull(message, "SetTaskDescription");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.taskDescription() != null) {
            out.string(2, message.taskDescription());
        }
        return out.toBytes();
    }

    public static byte[] encodeSetTaskPriority(SetTaskPriority message) {
        requireNonNull(message, "SetTaskPriority");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.priority() != null) {
            out.varintField(2, Integer.toUnsignedLong(message.priority()));
        }
        return out.toBytes();
    }

    public static byte[] encodeInvalidateSession(InvalidateSession message) {
        requireNonNull(message, "InvalidateSession");
        Writer out = new Writer();
        if (message.session() != null) {
            out.bytes(1, encodeSessionMessage(message.session()));
        }
        if (message.rawShouldCancel() != null) {
            out.boolField(2, message.rawShouldCancel());
        }
        return out.toBytes();
    }

    public static byte[] encodeWillSendRequest(WillSendRequest message) {
        requireNonNull(message, "WillSendRequest");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.request() != null) {
            out.bytes(2, encodeProxyRequest(message.request()));
        }
        if (message.rawHasBodyStream() != null) {
            out.boolField(3, message.rawHasBodyStream());
        }
        return out.toBytes();
    }

    public static byte[] encodeDidReceiveResponse(DidReceiveResponse message) {
        requireNonNull(message, "DidReceiveResponse");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.response() != null) {
            out.bytes(2, encodeProxyResponse(message.response()));
        }
        return out.toBytes();
    }

    public static byte[] encodeDidReceiveResponseReply(DidReceiveResponseReply message) {
        requireNonNull(message, "DidReceiveResponseReply");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.disposition() != null) {
            out.varintField(2, message.disposition().longValue());
        }
        return out.toBytes();
    }

    public static byte[] encodeDidSendBodyData(DidSendBodyData message) {
        requireNonNull(message, "DidSendBodyData");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.bytesSent() != null) {
            out.varintField(2, message.bytesSent());
        }
        if (message.totalBytesSent() != null) {
            out.varintField(3, message.totalBytesSent());
        }
        if (message.totalBytesExpectedToSend() != null) {
            out.varintField(4, message.totalBytesExpectedToSend());
        }
        return out.toBytes();
    }

    public static byte[] encodeTaskCompleted(TaskCompleted message) {
        requireNonNull(message, "TaskCompleted");
        Writer out = new Writer();
        if (message.task != null) {
            out.bytes(1, encodeTaskMessage(message.task));
        }
        if (message.error != null) {
            out.bytes(2, encodeProxyError(message.error));
        }
        if (message.taskInfo != null) {
            out.bytes(3, message.taskInfo);
        }
        return out.toBytes();
    }

    public static byte[] encodeDidReceiveData(DidReceiveData message) {
        requireNonNull(message, "DidReceiveData");
        Writer out = new Writer();
        if (message.task != null) {
            out.bytes(1, encodeTaskMessage(message.task));
        }
        if (message.receivedData != null) {
            out.bytes(2, message.receivedData);
        }
        return out.toBytes();
    }

    public static byte[] encodeDidReceiveDataReply(DidReceiveDataReply message) {
        requireNonNull(message, "DidReceiveDataReply");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        return out.toBytes();
    }

    public static byte[] encodeSessionBecameInvalid(SessionBecameInvalid message) {
        requireNonNull(message, "SessionBecameInvalid");
        Writer out = new Writer();
        if (message.session() != null) {
            out.bytes(1, encodeSessionMessage(message.session()));
        }
        if (message.error() != null) {
            out.bytes(2, encodeProxyError(message.error()));
        }
        return out.toBytes();
    }

    public static byte[] encodeWillPerformRedirection(WillPerformRedirection message) {
        requireNonNull(message, "WillPerformRedirection");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.request() != null) {
            out.bytes(2, encodeProxyRequest(message.request()));
        }
        if (message.response() != null) {
            out.bytes(3, encodeProxyResponse(message.response()));
        }
        return out.toBytes();
    }

    public static byte[] encodeWillPerformRedirectionReply(WillPerformRedirectionReply message) {
        requireNonNull(message, "WillPerformRedirectionReply");
        Writer out = new Writer();
        if (message.task() != null) {
            out.bytes(1, encodeTaskMessage(message.task()));
        }
        if (message.request() != null) {
            out.bytes(2, encodeProxyRequest(message.request()));
        }
        return out.toBytes();
    }

    public static byte[] encodeUploadBodyData(UploadBodyData message) {
        requireNonNull(message, "UploadBodyData");
        Writer out = new Writer();
        if (message.task != null) {
            out.bytes(1, encodeTaskMessage(message.task));
        }
        if (message.bodyData != null) {
            out.bytes(2, message.bodyData);
        }
        return out.toBytes();
    }

    public static byte[] encodeStartedUp(StartedUp message) {
        requireNonNull(message, "StartedUp");
        Writer out = new Writer();
        // Field 1 (uint32 version) is deliberately omitted when encoding per Apple nsurlsessiond.
        if (message.launchUUID() != null) {
            out.string(2, message.launchUUID());
        }
        return out.toBytes();
    }

    // -------------------------------------------------------------------------
    // Decoders (fail-closed, skip unknown proto2 fields cleanly by wireType)
    // -------------------------------------------------------------------------

    public static SessionMessage decodeSessionMessage(byte[] encoded) {
        return decodeSessionMessage(encoded, 0);
    }

    private static SessionMessage decodeSessionMessage(byte[] encoded, int depth) {
        Reader reader = new Reader(encoded, depth);
        String sessionIdentifier = null;
        String uuidString = null;
        Long sequenceNumber = null;
        Long idsPriority = null;
        String launchUUID = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    sessionIdentifier = reader.readString();
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    uuidString = reader.readString();
                }
                case 3 -> {
                    requireWire(wire, WIRE_VARINT);
                    sequenceNumber = reader.readVarint();
                }
                case 4 -> {
                    requireWire(wire, WIRE_VARINT);
                    idsPriority = reader.readVarint();
                }
                case 5 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    launchUUID = reader.readString();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new SessionMessage(sessionIdentifier, uuidString, sequenceNumber, idsPriority, launchUUID);
    }

    public static TaskMessage decodeTaskMessage(byte[] encoded) {
        return decodeTaskMessage(encoded, 0);
    }

    private static TaskMessage decodeTaskMessage(byte[] encoded, int depth) {
        Reader reader = new Reader(encoded, depth);
        SessionMessage session = null;
        Long taskIdentifier = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    session = decodeSessionMessage(reader.readBytes(), depth + 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_VARINT);
                    taskIdentifier = reader.readVarint();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new TaskMessage(session, taskIdentifier);
    }

    public static ProxyRequest decodeProxyRequest(byte[] encoded) {
        return decodeProxyRequest(encoded, 0);
    }

    private static ProxyRequest decodeProxyRequest(byte[] encoded, int depth) {
        Reader reader = new Reader(encoded, depth);
        Integer version = null;
        byte[] archiveList = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_VARINT);
                    version = reader.readUint32();
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    archiveList = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new ProxyRequest(version, archiveList);
    }

    public static ProxyResponse decodeProxyResponse(byte[] encoded) {
        return decodeProxyResponse(encoded, 0);
    }

    private static ProxyResponse decodeProxyResponse(byte[] encoded, int depth) {
        Reader reader = new Reader(encoded, depth);
        Integer version = null;
        byte[] archiveList = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_VARINT);
                    version = reader.readUint32();
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    archiveList = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new ProxyResponse(version, archiveList);
    }

    public static ProxyError decodeProxyError(byte[] encoded) {
        return decodeProxyError(encoded, 0);
    }

    private static ProxyError decodeProxyError(byte[] encoded, int depth) {
        Reader reader = new Reader(encoded, depth);
        Integer version = null;
        String domain = null;
        Long code = null;
        byte[] userInfo = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_VARINT);
                    version = reader.readUint32();
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    domain = reader.readString();
                }
                case 3 -> {
                    requireWire(wire, WIRE_VARINT);
                    code = reader.readVarint();
                }
                case 4 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    userInfo = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new ProxyError(version, domain, code, userInfo);
    }

    public static CreateSession decodeCreateSession(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        SessionMessage session = null;
        byte[] configuration = null;
        Boolean supportsRedirects = null;
        Boolean willSendRequest = null;
        Boolean sessionAuthChallenge = null;
        Boolean taskAuthChallenge = null;
        Boolean willPerformRedirection = null;
        Boolean didReceiveResponse = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    session = decodeSessionMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    configuration = reader.readBytes();
                }
                case 3 -> {
                    requireWire(wire, WIRE_VARINT);
                    supportsRedirects = reader.readBool();
                }
                case 4 -> {
                    requireWire(wire, WIRE_VARINT);
                    willSendRequest = reader.readBool();
                }
                case 5 -> {
                    requireWire(wire, WIRE_VARINT);
                    sessionAuthChallenge = reader.readBool();
                }
                case 6 -> {
                    requireWire(wire, WIRE_VARINT);
                    taskAuthChallenge = reader.readBool();
                }
                case 7 -> {
                    requireWire(wire, WIRE_VARINT);
                    willPerformRedirection = reader.readBool();
                }
                case 8 -> {
                    requireWire(wire, WIRE_VARINT);
                    didReceiveResponse = reader.readBool();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new CreateSession(
                session,
                configuration,
                supportsRedirects,
                willSendRequest,
                sessionAuthChallenge,
                taskAuthChallenge,
                willPerformRedirection,
                didReceiveResponse);
    }

    public static DataTaskWithRequest decodeDataTaskWithRequest(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        ProxyRequest originalRequest = null;
        ProxyRequest currentRequest = null;
        Long taskSequenceNumber = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    originalRequest = decodeProxyRequest(reader.readBytes(), 1);
                }
                case 3 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    currentRequest = decodeProxyRequest(reader.readBytes(), 1);
                }
                case 4 -> {
                    requireWire(wire, WIRE_VARINT);
                    taskSequenceNumber = reader.readVarint();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new DataTaskWithRequest(task, originalRequest, currentRequest, taskSequenceNumber);
    }

    public static DataTaskWithRequestReply decodeDataTaskWithRequestReply(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        byte[] taskInfo = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    taskInfo = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new DataTaskWithRequestReply(task, taskInfo);
    }

    public static CancelTask decodeCancelTask(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1) {
                requireWire(wire, WIRE_LENGTH_DELIMITED);
                task = decodeTaskMessage(reader.readBytes(), 1);
            } else {
                reader.skipUnknown(wire);
            }
        }
        return new CancelTask(task);
    }

    public static SuspendTask decodeSuspendTask(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1) {
                requireWire(wire, WIRE_LENGTH_DELIMITED);
                task = decodeTaskMessage(reader.readBytes(), 1);
            } else {
                reader.skipUnknown(wire);
            }
        }
        return new SuspendTask(task);
    }

    public static ResumeTask decodeResumeTask(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        byte[] additionalProperties = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    additionalProperties = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new ResumeTask(task, additionalProperties);
    }

    public static SetTaskDescription decodeSetTaskDescription(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        String taskDescription = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    taskDescription = reader.readString();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new SetTaskDescription(task, taskDescription);
    }

    public static SetTaskPriority decodeSetTaskPriority(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        Integer priority = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_VARINT);
                    priority = reader.readUint32();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new SetTaskPriority(task, priority);
    }

    public static InvalidateSession decodeInvalidateSession(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        SessionMessage session = null;
        Boolean shouldCancel = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    session = decodeSessionMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_VARINT);
                    shouldCancel = reader.readBool();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new InvalidateSession(session, shouldCancel);
    }

    public static WillSendRequest decodeWillSendRequest(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        ProxyRequest request = null;
        Boolean hasBodyStream = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    request = decodeProxyRequest(reader.readBytes(), 1);
                }
                case 3 -> {
                    requireWire(wire, WIRE_VARINT);
                    hasBodyStream = reader.readBool();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new WillSendRequest(task, request, hasBodyStream);
    }

    public static DidReceiveResponse decodeDidReceiveResponse(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        ProxyResponse response = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    response = decodeProxyResponse(reader.readBytes(), 1);
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new DidReceiveResponse(task, response);
    }

    public static DidReceiveResponseReply decodeDidReceiveResponseReply(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        Integer disposition = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_VARINT);
                    disposition = reader.readInt32();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new DidReceiveResponseReply(task, disposition);
    }

    public static DidSendBodyData decodeDidSendBodyData(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        Long bytesSent = null;
        Long totalBytesSent = null;
        Long totalBytesExpectedToSend = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_VARINT);
                    bytesSent = reader.readVarint();
                }
                case 3 -> {
                    requireWire(wire, WIRE_VARINT);
                    totalBytesSent = reader.readVarint();
                }
                case 4 -> {
                    requireWire(wire, WIRE_VARINT);
                    totalBytesExpectedToSend = reader.readVarint();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new DidSendBodyData(task, bytesSent, totalBytesSent, totalBytesExpectedToSend);
    }

    public static TaskCompleted decodeTaskCompleted(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        ProxyError error = null;
        byte[] taskInfo = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    error = decodeProxyError(reader.readBytes(), 1);
                }
                case 3 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    taskInfo = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new TaskCompleted(task, error, taskInfo);
    }

    public static DidReceiveData decodeDidReceiveData(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        byte[] receivedData = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    receivedData = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new DidReceiveData(task, receivedData);
    }

    public static DidReceiveDataReply decodeDidReceiveDataReply(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1) {
                requireWire(wire, WIRE_LENGTH_DELIMITED);
                task = decodeTaskMessage(reader.readBytes(), 1);
            } else {
                reader.skipUnknown(wire);
            }
        }
        return new DidReceiveDataReply(task);
    }

    public static SessionBecameInvalid decodeSessionBecameInvalid(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        SessionMessage session = null;
        ProxyError error = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    session = decodeSessionMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    error = decodeProxyError(reader.readBytes(), 1);
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new SessionBecameInvalid(session, error);
    }

    public static WillPerformRedirection decodeWillPerformRedirection(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        ProxyRequest request = null;
        ProxyResponse response = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    request = decodeProxyRequest(reader.readBytes(), 1);
                }
                case 3 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    response = decodeProxyResponse(reader.readBytes(), 1);
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new WillPerformRedirection(task, request, response);
    }

    public static WillPerformRedirectionReply decodeWillPerformRedirectionReply(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        ProxyRequest request = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    request = decodeProxyRequest(reader.readBytes(), 1);
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new WillPerformRedirectionReply(task, request);
    }

    public static UploadBodyData decodeUploadBodyData(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        TaskMessage task = null;
        byte[] bodyData = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    task = decodeTaskMessage(reader.readBytes(), 1);
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    bodyData = reader.readBytes();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new UploadBodyData(task, bodyData);
    }

    public static StartedUp decodeStartedUp(byte[] encoded) {
        Reader reader = new Reader(encoded, 0);
        Integer version = null;
        String launchUUID = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWire(wire, WIRE_VARINT);
                    version = reader.readUint32();
                }
                case 2 -> {
                    requireWire(wire, WIRE_LENGTH_DELIMITED);
                    launchUUID = reader.readString();
                }
                default -> reader.skipUnknown(wire);
            }
        }
        return new StartedUp(version, launchUUID);
    }

    // -------------------------------------------------------------------------
    // Internal protobuf reader / writer and validators
    // -------------------------------------------------------------------------

    private static void requireNonNull(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " must not be null");
        }
    }

    private static void requireWire(int actual, int expected) {
        if (actual != expected) {
            throw new IllegalArgumentException("Unexpected nsurlsessionproxy protobuf wire type");
        }
    }

    private static void validateOptionalString(String value) {
        if (value != null && value.getBytes(StandardCharsets.UTF_8).length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("nsurlsessionproxy protobuf string exceeds size limit");
        }
    }

    private static void validateOptionalBytes(byte[] value) {
        if (value != null && value.length > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("nsurlsessionproxy protobuf bytes exceed size limit");
        }
    }

    private static byte[] cloneOrNull(byte[] value) {
        return value == null ? null : value.clone();
    }

    private static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void varintField(int fieldNumber, long value) {
            writeVarint(((long) fieldNumber << 3) | WIRE_VARINT);
            writeVarint(value);
            checkBounds();
        }

        void boolField(int fieldNumber, boolean value) {
            varintField(fieldNumber, value ? 1L : 0L);
        }

        void string(int fieldNumber, String value) {
            byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
            if (utf8.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf string exceeds size limit");
            }
            bytes(fieldNumber, utf8);
        }

        void bytes(int fieldNumber, byte[] value) {
            if (value.length > MAX_MESSAGE_BYTES) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf bytes exceed size limit");
            }
            writeVarint(((long) fieldNumber << 3) | WIRE_LENGTH_DELIMITED);
            writeVarint(value.length);
            out.write(value, 0, value.length);
            checkBounds();
        }

        byte[] toBytes() {
            checkBounds();
            return out.toByteArray();
        }

        private void writeVarint(long value) {
            long remaining = value;
            do {
                int next = (int) (remaining & 0x7fL);
                remaining >>>= 7;
                out.write(remaining == 0L ? next : (next | 0x80));
            } while (remaining != 0L);
        }

        private void checkBounds() {
            if (out.size() > MAX_MESSAGE_BYTES) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf exceeds maximum encoded size");
            }
        }
    }

    private static final class Reader {
        private final byte[] data;
        private int offset;
        private int fieldCount;

        Reader(byte[] data, int depth) {
            if (data == null) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf payload is null");
            }
            if (data.length > MAX_MESSAGE_BYTES) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf payload exceeds maximum size");
            }
            if (depth > MAX_NESTING_DEPTH) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf nesting depth exceeded");
            }
            this.data = data;
        }

        boolean hasRemaining() {
            return offset < data.length;
        }

        int readTag() {
            if (++fieldCount > MAX_FIELDS_PER_MESSAGE) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf field count exceeded");
            }
            long tag = readVarint();
            if (tag < 8L || tag > 0xffffffffL) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf tag is invalid");
            }
            int wire = (int) (tag & 7L);
            if (wire != WIRE_VARINT
                    && wire != WIRE_FIXED64
                    && wire != WIRE_LENGTH_DELIMITED
                    && wire != WIRE_FIXED32) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf wire type is unsupported");
            }
            return (int) tag;
        }

        long readVarint() {
            long value = 0L;
            for (int shift = 0; shift < 64; shift += 7) {
                if (offset >= data.length) {
                    throw new IllegalArgumentException("nsurlsessionproxy protobuf varint is truncated");
                }
                int next = data[offset++] & 0xff;
                if (shift == 63 && next > 1) {
                    throw new IllegalArgumentException("nsurlsessionproxy protobuf varint overflows 64 bits");
                }
                value |= (long) (next & 0x7f) << shift;
                if ((next & 0x80) == 0) {
                    return value;
                }
            }
            throw new IllegalArgumentException("nsurlsessionproxy protobuf varint is malformed");
        }

        boolean readBool() {
            long value = readVarint();
            if (value == 0L) {
                return false;
            }
            if (value == 1L) {
                return true;
            }
            throw new IllegalArgumentException("nsurlsessionproxy protobuf bool value is invalid");
        }

        int readUint32() {
            long value = readVarint();
            if ((value & ~0xffffffffL) != 0L) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf uint32 value overflows");
            }
            return (int) value;
        }

        int readInt32() {
            long value = readVarint();
            int narrowed = (int) value;
            if ((long) narrowed != value) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf int32 value overflows");
            }
            return narrowed;
        }

        byte[] readBytes() {
            long length = readVarint();
            if (length < 0L || length > data.length - offset) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf length-delimited field is truncated");
            }
            int count = (int) length;
            byte[] slice = Arrays.copyOfRange(data, offset, offset + count);
            offset += count;
            return slice;
        }

        String readString() {
            long length = readVarint();
            if (length < 0L || length > MAX_STRING_BYTES || length > data.length - offset) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf string length is invalid");
            }
            int count = (int) length;
            int start = offset;
            offset += count;
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(data, start, count))
                        .toString();
            } catch (CharacterCodingException malformed) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf string is invalid UTF-8");
            }
        }

        void skipUnknown(int wire) {
            switch (wire) {
                case WIRE_VARINT -> readVarint();
                case WIRE_FIXED64 -> skipBytes(8);
                case WIRE_LENGTH_DELIMITED -> {
                    long length = readVarint();
                    if (length < 0L || length > data.length - offset) {
                        throw new IllegalArgumentException("nsurlsessionproxy protobuf skipped field is truncated");
                    }
                    offset += (int) length;
                }
                case WIRE_FIXED32 -> skipBytes(4);
                default -> throw new IllegalArgumentException(
                        "nsurlsessionproxy protobuf wire type is unsupported");
            }
        }

        private void skipBytes(int count) {
            if (count < 0 || data.length - offset < count) {
                throw new IllegalArgumentException("nsurlsessionproxy protobuf fixed field is truncated");
            }
            offset += count;
        }
    }
}
