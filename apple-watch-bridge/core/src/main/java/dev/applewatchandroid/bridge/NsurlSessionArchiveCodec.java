package dev.applewatchandroid.bridge;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure Java 17 {@code NSKeyedArchiver} ({@code bplist00}) codec for Apple's
 * {@code com.apple.private.alloy.nsurlsessionproxy} CFNetwork archives.
 *
 * <p>Built strictly on {@link AppleBinaryPropertyList}: no Objective-C class
 * named in an incoming archive is ever instantiated, every class descriptor and
 * graph edge is explicitly validated, and strict size/depth bounds are enforced.
 * Outgoing archives match CFNetwork's binary-verified layouts for
 * {@code NSURLRequest}, {@code NSHTTPURLResponse},
 * {@code __NSCFURLSessionTaskInfo}, {@code NSError}, and {@code NSDictionary}
 * under {@code NSKeyedUnarchiver(..., requiringSecureCoding: true)}.</p>
 *
 * <p>Zero URLs, headers, cookies, tokens, bodies, or UUIDs are included in
 * exception messages or {@code toString()} representations.</p>
 */
public final class NsurlSessionArchiveCodec {
    public static final int TASK_KIND_UPLOAD = 0;
    public static final int TASK_KIND_DOWNLOAD = 1;
    public static final int TASK_KIND_DATA = 2;

    public static final int TASK_STATE_RUNNING = 0;
    public static final int TASK_STATE_SUSPENDED = 1;
    public static final int TASK_STATE_CANCELING = 2;
    public static final int TASK_STATE_COMPLETED = 3;

    public static final double DEFAULT_TIMEOUT_FOR_REQUEST = 60.0;
    public static final double DEFAULT_TIMEOUT_FOR_RESOURCE = 604800.0;
    public static final long DEFAULT_IDS_MESSAGE_TIMEOUT = 50L;

    static final long COCOA_EPOCH_MS = 978307200000L;

    static final String ERROR_USER_INFO_LOCALIZED_DESCRIPTION_KEY = "NSLocalizedDescription";
    static final String ERROR_USER_INFO_FAILING_URL_STRING_KEY = "NSErrorFailingURLStringKey";

    private static final String ARCHIVER = "NSKeyedArchiver";
    private static final long KEYED_ARCHIVE_VERSION = 100000L;
    private static final String ROOT_KEY = "root";
    private static final String SHADOWED_HEADER_ARRAYS = "__hhaa__";

    // NSURLRequest CFNetwork archive layout (v9: 16 non-HTTP / 22 HTTP objects)
    private static final long URL_REQUEST_ENCODING_VERSION = 2L;
    private static final long URL_REQUEST_ARCHIVE_VERSION = 9L;
    private static final long URL_REQUEST_HTTP_OBJECT_COUNT = 22L;
    private static final int REQUEST_URL_INDEX = 1;
    private static final int REQUEST_TIMEOUT_INDEX = 2;
    private static final int REQUEST_CACHE_POLICY_INDEX = 3;

    // NSHTTPURLResponse CFNetwork archive layout (URLResponse v8 / HTTP v1, NSHTTPURLResponse v8
    // with $4 = false — verified against CFNetwork -[NSHTTPURLResponse initWithCoder:], where both
    // $3 == 8 and $3 == 9 decode $4 as a BOOL across watchOS 5.3 / iOS 12 through macOS 26 / watchOS 26)
    private static final long URL_RESPONSE_SUPER_VERSION = 8L;
    private static final long URL_RESPONSE_HTTP_ARCHIVE_VERSION = 1L;
    private static final long HTTP_URL_RESPONSE_SUBCLASS_VERSION = 8L;

    private static final Set<String> ALLOWED_HTTP_METHODS = Set.of(
            "GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS");
    private static final Set<String> ALLOWED_HTTP_VERSIONS = Set.of(
            "HTTP/1.0", "HTTP/1.1", "HTTP/2", "HTTP/2.0", "HTTP/3", "HTTP/3.0");
    private static final Set<String> URL_REQUEST_CLASSES = Set.of(
            "NSURLRequest", "NSMutableURLRequest");
    private static final Set<String> HTTP_RESPONSE_CLASSES = Set.of(
            "NSHTTPURLResponse");
    private static final Set<String> DICTIONARY_CLASSES = Set.of(
            "NSDictionary", "NSMutableDictionary");
    private static final Set<String> ARRAY_CLASSES = Set.of(
            "NSArray", "NSMutableArray");
    private static final Set<String> NSSTRING_CLASSES = Set.of(
            "NSString", "NSMutableString");
    private static final Set<String> NSDATA_CLASSES = Set.of(
            "NSData", "NSMutableData");
    private static final Set<String> NSERROR_CLASSES = Set.of(
            "NSError", "NSURLError");

    private static final int MAX_ARCHIVE_BYTES = 1024 * 1024;
    private static final int MAX_URL_LENGTH = 16 * 1024;
    private static final int MAX_HEADERS = 256;
    private static final int MAX_HEADER_COMPONENT_LENGTH = 64 * 1024;
    private static final int MAX_TOTAL_HEADER_LENGTH = 256 * 1024;
    private static final int MAX_BODY_BYTES = 768 * 1024;
    private static final int MAX_TEXT_LENGTH = 16 * 1024;
    private static final int MAX_PROPERTIES = 128;
    private static final int MAX_GRAPH_DEPTH = 8;
    private static final int MAX_DECODE_NODES = 1024;
    private static final double MAX_TIMEOUT_SECONDS = 365.0 * 86400.0;

    private NsurlSessionArchiveCodec() {
    }

    // -------------------------------------------------------------------------
    // Public immutable models
    // -------------------------------------------------------------------------

    public static final class ArchivedRequest {
        private final URI url;
        private final String method;
        private final Map<String, String> headers;
        private final byte[] body;
        private final double timeoutSeconds;
        private final int cachePolicy;

        public ArchivedRequest(
                URI url,
                String method,
                Map<String, String> headers,
                byte[] body,
                double timeoutSeconds,
                int cachePolicy) {
            validateHttpUri(url, "request URL");
            if (method == null || !ALLOWED_HTTP_METHODS.contains(method)) {
                throw new IllegalArgumentException("Unsupported archived HTTP request method");
            }
            if (!Double.isFinite(timeoutSeconds) || timeoutSeconds <= 0.0 || timeoutSeconds > MAX_TIMEOUT_SECONDS) {
                throw new IllegalArgumentException("Archived request timeout is invalid");
            }
            if (cachePolicy < 0 || cachePolicy > 5) {
                throw new IllegalArgumentException("Archived request cache policy is invalid");
            }
            if (body != null && body.length > MAX_BODY_BYTES) {
                throw new IllegalArgumentException("Archived request body exceeds size limit");
            }
            this.url = url;
            this.method = method;
            this.headers = validatedHeaderMap(headers == null ? Map.of() : headers, false);
            this.body = body == null ? null : body.clone();
            this.timeoutSeconds = timeoutSeconds;
            this.cachePolicy = cachePolicy;
        }

        public URI url() {
            return url;
        }

        public String method() {
            return method;
        }

        public Map<String, String> headers() {
            return headers;
        }

        public byte[] body() {
            return body == null ? null : body.clone();
        }

        public double timeoutSeconds() {
            return timeoutSeconds;
        }

        public int cachePolicy() {
            return cachePolicy;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ArchivedRequest that
                    && Objects.equals(url, that.url)
                    && Objects.equals(method, that.method)
                    && Objects.equals(headers, that.headers)
                    && Arrays.equals(body, that.body)
                    && Double.compare(timeoutSeconds, that.timeoutSeconds) == 0
                    && cachePolicy == that.cachePolicy;
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(url, method, headers, timeoutSeconds, cachePolicy);
            return 31 * result + Arrays.hashCode(body);
        }

        @Override
        public String toString() {
            return "ArchivedRequest[method=" + method
                    + ", headerCount=" + headers.size()
                    + ", bodyBytes=" + (body == null ? -1 : body.length)
                    + ", timeoutSeconds=" + timeoutSeconds
                    + ", cachePolicy=" + cachePolicy + "]";
        }
    }

    public static final class ArchivedSessionConfiguration {
        private final String identifier;
        private final boolean discretionary;
        private final boolean requiresSustainedDataDelivery;
        private final boolean ignoreDidReceiveResponseDisposition;
        private final long idsMessageTimeout;
        private final double timeoutIntervalForRequest;
        private final double timeoutIntervalForResource;
        private final Map<String, String> httpAdditionalHeaders;
        private final boolean allowsRetryForBackgroundDataTasks;
        private final boolean prefersInfraWiFi;
        private final boolean shouldPreserveBackgroundSessionDisposition;
        private final String archivedClassName;

        public ArchivedSessionConfiguration(
                String identifier,
                boolean discretionary,
                boolean requiresSustainedDataDelivery,
                boolean ignoreDidReceiveResponseDisposition,
                long idsMessageTimeout,
                double timeoutIntervalForRequest,
                double timeoutIntervalForResource,
                Map<String, String> httpAdditionalHeaders) {
            this(
                    identifier,
                    discretionary,
                    requiresSustainedDataDelivery,
                    ignoreDidReceiveResponseDisposition,
                    idsMessageTimeout,
                    timeoutIntervalForRequest,
                    timeoutIntervalForResource,
                    httpAdditionalHeaders,
                    false,
                    false,
                    false,
                    "NSURLSessionConfiguration");
        }

        public ArchivedSessionConfiguration(
                String identifier,
                boolean discretionary,
                boolean requiresSustainedDataDelivery,
                boolean ignoreDidReceiveResponseDisposition,
                long idsMessageTimeout,
                double timeoutIntervalForRequest,
                double timeoutIntervalForResource,
                Map<String, String> httpAdditionalHeaders,
                boolean allowsRetryForBackgroundDataTasks,
                boolean prefersInfraWiFi,
                boolean shouldPreserveBackgroundSessionDisposition,
                String archivedClassName) {
            if (identifier != null) {
                validateSafeString(identifier, MAX_TEXT_LENGTH, "session identifier");
            }
            if (idsMessageTimeout < 0L) {
                throw new IllegalArgumentException("Session IDS message timeout is negative");
            }
            if (!Double.isFinite(timeoutIntervalForRequest)
                    || timeoutIntervalForRequest <= 0.0
                    || timeoutIntervalForRequest > MAX_TIMEOUT_SECONDS) {
                throw new IllegalArgumentException("Session request timeout is invalid");
            }
            if (!Double.isFinite(timeoutIntervalForResource)
                    || timeoutIntervalForResource <= 0.0
                    || timeoutIntervalForResource > MAX_TIMEOUT_SECONDS) {
                throw new IllegalArgumentException("Session resource timeout is invalid");
            }
            String effectiveClassName = archivedClassName == null || archivedClassName.isEmpty()
                    ? "NSURLSessionConfiguration"
                    : archivedClassName;
            validateSafeObjcClassName(effectiveClassName);
            this.identifier = identifier;
            this.discretionary = discretionary;
            this.requiresSustainedDataDelivery = requiresSustainedDataDelivery;
            this.ignoreDidReceiveResponseDisposition = ignoreDidReceiveResponseDisposition;
            this.idsMessageTimeout = idsMessageTimeout;
            this.timeoutIntervalForRequest = timeoutIntervalForRequest;
            this.timeoutIntervalForResource = timeoutIntervalForResource;
            this.httpAdditionalHeaders = validatedHeaderMap(
                    httpAdditionalHeaders == null ? Map.of() : httpAdditionalHeaders, false);
            this.allowsRetryForBackgroundDataTasks = allowsRetryForBackgroundDataTasks;
            this.prefersInfraWiFi = prefersInfraWiFi;
            this.shouldPreserveBackgroundSessionDisposition = shouldPreserveBackgroundSessionDisposition;
            this.archivedClassName = effectiveClassName;
        }

        public String identifier() {
            return identifier;
        }

        public boolean discretionary() {
            return discretionary;
        }

        public boolean allowsRetryForBackgroundDataTasks() {
            return allowsRetryForBackgroundDataTasks;
        }

        public boolean prefersInfraWiFi() {
            return prefersInfraWiFi;
        }

        public boolean shouldPreserveBackgroundSessionDisposition() {
            return shouldPreserveBackgroundSessionDisposition;
        }

        public String archivedClassName() {
            return archivedClassName;
        }

        /**
         * Matches Apple {@code nsurlsessiond}'s
         * {@code -[NSURLSessionConfiguration _nsurlsessionproxy_requiresBackgroundSession]}:
         * returns {@code true} iff any of the four background-session proxy flags is enabled.
         */
        public boolean requiresBackgroundSession() {
            return discretionary
                    || allowsRetryForBackgroundDataTasks
                    || prefersInfraWiFi
                    || shouldPreserveBackgroundSessionDisposition;
        }

        public boolean requiresSustainedDataDelivery() {
            return requiresSustainedDataDelivery;
        }

        public boolean ignoreDidReceiveResponseDisposition() {
            return ignoreDidReceiveResponseDisposition;
        }

        public long idsMessageTimeout() {
            return idsMessageTimeout;
        }

        public double timeoutIntervalForRequest() {
            return timeoutIntervalForRequest;
        }

        public double timeoutIntervalForResource() {
            return timeoutIntervalForResource;
        }

        public Map<String, String> httpAdditionalHeaders() {
            return httpAdditionalHeaders;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ArchivedSessionConfiguration that
                    && Objects.equals(identifier, that.identifier)
                    && discretionary == that.discretionary
                    && requiresSustainedDataDelivery == that.requiresSustainedDataDelivery
                    && ignoreDidReceiveResponseDisposition == that.ignoreDidReceiveResponseDisposition
                    && idsMessageTimeout == that.idsMessageTimeout
                    && Double.compare(timeoutIntervalForRequest, that.timeoutIntervalForRequest) == 0
                    && Double.compare(timeoutIntervalForResource, that.timeoutIntervalForResource) == 0
                    && Objects.equals(httpAdditionalHeaders, that.httpAdditionalHeaders)
                    && allowsRetryForBackgroundDataTasks == that.allowsRetryForBackgroundDataTasks
                    && prefersInfraWiFi == that.prefersInfraWiFi
                    && shouldPreserveBackgroundSessionDisposition == that.shouldPreserveBackgroundSessionDisposition
                    && Objects.equals(archivedClassName, that.archivedClassName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    identifier,
                    discretionary,
                    requiresSustainedDataDelivery,
                    ignoreDidReceiveResponseDisposition,
                    idsMessageTimeout,
                    timeoutIntervalForRequest,
                    timeoutIntervalForResource,
                    httpAdditionalHeaders,
                    allowsRetryForBackgroundDataTasks,
                    prefersInfraWiFi,
                    shouldPreserveBackgroundSessionDisposition,
                    archivedClassName);
        }

        @Override
        public String toString() {
            return "ArchivedSessionConfiguration[class=" + archivedClassName
                    + ", hasIdentifier=" + (identifier != null)
                    + ", discretionary=" + discretionary
                    + ", allowsRetryBgData=" + allowsRetryForBackgroundDataTasks
                    + ", prefersInfraWiFi=" + prefersInfraWiFi
                    + ", preserveBgDisp=" + shouldPreserveBackgroundSessionDisposition
                    + ", requiresBackgroundSession=" + requiresBackgroundSession()
                    + ", requiresSustainedDataDelivery=" + requiresSustainedDataDelivery
                    + ", ignoreDidReceiveResponseDisposition=" + ignoreDidReceiveResponseDisposition
                    + ", idsMessageTimeout=" + idsMessageTimeout
                    + ", timeoutIntervalForRequest=" + timeoutIntervalForRequest
                    + ", timeoutIntervalForResource=" + timeoutIntervalForResource
                    + ", additionalHeaderCount=" + httpAdditionalHeaders.size() + "]";
        }
    }

    public static final class ArchivedHttpResponse {
        private final URI url;
        private final int statusCode;
        private final String httpVersion;
        private final Map<String, String> headers;
        private final String mimeType;
        private final long expectedContentLength;
        private final String textEncodingName;
        private final double creationTimeSecondsSince2001;

        public ArchivedHttpResponse(
                URI url,
                int statusCode,
                String httpVersion,
                Map<String, String> headers,
                String mimeType,
                long expectedContentLength,
                String textEncodingName) {
            this(
                    url,
                    statusCode,
                    httpVersion,
                    headers,
                    mimeType,
                    expectedContentLength,
                    textEncodingName,
                    currentCocoaTime());
        }

        public ArchivedHttpResponse(
                URI url,
                int statusCode,
                String httpVersion,
                Map<String, String> headers,
                String mimeType,
                long expectedContentLength,
                String textEncodingName,
                double creationTimeSecondsSince2001) {
            validateHttpUri(url, "response URL");
            if (statusCode < 100 || statusCode > 599) {
                throw new IllegalArgumentException("Archived HTTP status code is out of range");
            }
            String effectiveVersion = httpVersion == null || httpVersion.isEmpty() ? "HTTP/1.1" : httpVersion;
            if (!ALLOWED_HTTP_VERSIONS.contains(effectiveVersion)) {
                throw new IllegalArgumentException("Archived HTTP version is unsupported");
            }
            if (mimeType != null) {
                validateSafeHeaderValue(mimeType, "MIME type");
            }
            if (textEncodingName != null) {
                validateSafeHeaderValue(textEncodingName, "text encoding name");
            }
            if (expectedContentLength < -1L) {
                throw new IllegalArgumentException("Archived expectedContentLength is invalid");
            }
            if (!Double.isFinite(creationTimeSecondsSince2001)) {
                throw new IllegalArgumentException("Archived response creation time is not finite");
            }
            this.url = url;
            this.statusCode = statusCode;
            this.httpVersion = effectiveVersion;
            this.headers = validatedHeaderMap(headers == null ? Map.of() : headers, false);
            this.mimeType = mimeType;
            this.expectedContentLength = expectedContentLength;
            this.textEncodingName = textEncodingName;
            this.creationTimeSecondsSince2001 = creationTimeSecondsSince2001;
        }

        public URI url() {
            return url;
        }

        public int statusCode() {
            return statusCode;
        }

        public String httpVersion() {
            return httpVersion;
        }

        public Map<String, String> headers() {
            return headers;
        }

        public String mimeType() {
            return mimeType;
        }

        public long expectedContentLength() {
            return expectedContentLength;
        }

        public String textEncodingName() {
            return textEncodingName;
        }

        public double creationTimeSecondsSince2001() {
            return creationTimeSecondsSince2001;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ArchivedHttpResponse that
                    && Objects.equals(url, that.url)
                    && statusCode == that.statusCode
                    && Objects.equals(httpVersion, that.httpVersion)
                    && Objects.equals(headers, that.headers)
                    && Objects.equals(mimeType, that.mimeType)
                    && expectedContentLength == that.expectedContentLength
                    && Objects.equals(textEncodingName, that.textEncodingName)
                    && Double.compare(creationTimeSecondsSince2001, that.creationTimeSecondsSince2001) == 0;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    url,
                    statusCode,
                    httpVersion,
                    headers,
                    mimeType,
                    expectedContentLength,
                    textEncodingName,
                    creationTimeSecondsSince2001);
        }

        @Override
        public String toString() {
            return "ArchivedHttpResponse[statusCode=" + statusCode
                    + ", httpVersion=" + httpVersion
                    + ", headerCount=" + headers.size()
                    + ", expectedContentLength=" + expectedContentLength
                    + ", hasMimeType=" + (mimeType != null)
                    + ", hasTextEncoding=" + (textEncodingName != null) + "]";
        }
    }

    public static final class ArchivedError {
        private final String domain;
        private final long code;
        private final String localizedDescription;
        private final String failingUrl;

        public ArchivedError(
                String domain,
                long code,
                String localizedDescription,
                String failingUrl) {
            if (domain == null || domain.isEmpty()) {
                throw new IllegalArgumentException("Archived error domain is invalid");
            }
            validateSafeString(domain, 256, "error domain");
            if (localizedDescription != null) {
                validateSafeString(localizedDescription, MAX_TEXT_LENGTH, "error description");
            }
            if (failingUrl != null) {
                validateSafeHeaderValue(failingUrl, "failing URL");
            }
            this.domain = domain;
            this.code = code;
            this.localizedDescription = localizedDescription;
            this.failingUrl = failingUrl;
        }

        public String domain() {
            return domain;
        }

        public long code() {
            return code;
        }

        public String localizedDescription() {
            return localizedDescription;
        }

        public String failingUrl() {
            return failingUrl;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ArchivedError that
                    && Objects.equals(domain, that.domain)
                    && code == that.code
                    && Objects.equals(localizedDescription, that.localizedDescription)
                    && Objects.equals(failingUrl, that.failingUrl);
        }

        @Override
        public int hashCode() {
            return Objects.hash(domain, code, localizedDescription, failingUrl);
        }

        @Override
        public String toString() {
            return "ArchivedError[hasDomain=true, code=" + code
                    + ", hasDescription=" + (localizedDescription != null)
                    + ", hasFailingUrl=" + (failingUrl != null) + "]";
        }
    }

    public static final class ArchivedTaskInfo {
        private final long identifier;
        private final int taskKind;
        private final double creationTime;
        private final int state;
        private final long suspendCount;
        private final String taskDescription;
        private final ArchivedRequest originalRequest;
        private final ArchivedRequest currentRequest;
        private final ArchivedHttpResponse response;
        private final ArchivedError error;
        private final String bundleID;
        private final String sessionID;
        private final UUID uniqueIdentifierUUID;
        private final long countOfBytesReceived;
        private final long countOfBytesSent;
        private final long countOfBytesExpectedToSend;
        private final long countOfBytesExpectedToReceive;

        public ArchivedTaskInfo(
                long identifier,
                int taskKind,
                double creationTime,
                int state,
                long suspendCount,
                String taskDescription,
                ArchivedRequest originalRequest,
                ArchivedRequest currentRequest,
                ArchivedHttpResponse response,
                ArchivedError error,
                String bundleID,
                String sessionID,
                UUID uniqueIdentifierUUID,
                long countOfBytesReceived,
                long countOfBytesSent,
                long countOfBytesExpectedToSend,
                long countOfBytesExpectedToReceive) {
            if (identifier < 0L) {
                throw new IllegalArgumentException("Archived task identifier is negative");
            }
            if (taskKind < 0 || taskKind > 6) {
                throw new IllegalArgumentException("Archived task kind is invalid");
            }
            if (!Double.isFinite(creationTime)) {
                throw new IllegalArgumentException("Archived task creationTime is not finite");
            }
            if (state < 0 || state > 3) {
                throw new IllegalArgumentException("Archived task state is invalid");
            }
            if (suspendCount < 0L) {
                throw new IllegalArgumentException("Archived task suspendCount is negative");
            }
            if (taskDescription != null) {
                validateSafeString(taskDescription, MAX_TEXT_LENGTH, "task description");
            }
            if (bundleID != null) {
                validateSafeString(bundleID, 512, "bundle ID");
            }
            if (sessionID != null) {
                validateSafeString(sessionID, MAX_TEXT_LENGTH, "session ID");
            }
            if (countOfBytesReceived < 0L
                    || countOfBytesSent < 0L
                    || countOfBytesExpectedToSend < -1L
                    || countOfBytesExpectedToReceive < -1L) {
                throw new IllegalArgumentException("Archived task byte counter is invalid");
            }
            this.identifier = identifier;
            this.taskKind = taskKind;
            this.creationTime = creationTime;
            this.state = state;
            this.suspendCount = suspendCount;
            this.taskDescription = taskDescription;
            this.originalRequest = originalRequest;
            this.currentRequest = currentRequest;
            this.response = response;
            this.error = error;
            this.bundleID = bundleID;
            this.sessionID = sessionID;
            this.uniqueIdentifierUUID = uniqueIdentifierUUID;
            this.countOfBytesReceived = countOfBytesReceived;
            this.countOfBytesSent = countOfBytesSent;
            this.countOfBytesExpectedToSend = countOfBytesExpectedToSend;
            this.countOfBytesExpectedToReceive = countOfBytesExpectedToReceive;
        }

        public long identifier() {
            return identifier;
        }

        public int taskKind() {
            return taskKind;
        }

        public double creationTime() {
            return creationTime;
        }

        public int state() {
            return state;
        }

        public long suspendCount() {
            return suspendCount;
        }

        public String taskDescription() {
            return taskDescription;
        }

        public ArchivedRequest originalRequest() {
            return originalRequest;
        }

        public ArchivedRequest currentRequest() {
            return currentRequest;
        }

        public ArchivedHttpResponse response() {
            return response;
        }

        public ArchivedError error() {
            return error;
        }

        public String bundleID() {
            return bundleID;
        }

        public String sessionID() {
            return sessionID;
        }

        public UUID uniqueIdentifierUUID() {
            return uniqueIdentifierUUID;
        }

        public long countOfBytesReceived() {
            return countOfBytesReceived;
        }

        public long countOfBytesSent() {
            return countOfBytesSent;
        }

        public long countOfBytesExpectedToSend() {
            return countOfBytesExpectedToSend;
        }

        public long countOfBytesExpectedToReceive() {
            return countOfBytesExpectedToReceive;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ArchivedTaskInfo that
                    && identifier == that.identifier
                    && taskKind == that.taskKind
                    && Double.compare(creationTime, that.creationTime) == 0
                    && state == that.state
                    && suspendCount == that.suspendCount
                    && Objects.equals(taskDescription, that.taskDescription)
                    && Objects.equals(originalRequest, that.originalRequest)
                    && Objects.equals(currentRequest, that.currentRequest)
                    && Objects.equals(response, that.response)
                    && Objects.equals(error, that.error)
                    && Objects.equals(bundleID, that.bundleID)
                    && Objects.equals(sessionID, that.sessionID)
                    && Objects.equals(uniqueIdentifierUUID, that.uniqueIdentifierUUID)
                    && countOfBytesReceived == that.countOfBytesReceived
                    && countOfBytesSent == that.countOfBytesSent
                    && countOfBytesExpectedToSend == that.countOfBytesExpectedToSend
                    && countOfBytesExpectedToReceive == that.countOfBytesExpectedToReceive;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    identifier,
                    taskKind,
                    creationTime,
                    state,
                    suspendCount,
                    taskDescription,
                    originalRequest,
                    currentRequest,
                    response,
                    error,
                    bundleID,
                    sessionID,
                    uniqueIdentifierUUID,
                    countOfBytesReceived,
                    countOfBytesSent,
                    countOfBytesExpectedToSend,
                    countOfBytesExpectedToReceive);
        }

        @Override
        public String toString() {
            return "ArchivedTaskInfo[identifier=" + identifier
                    + ", taskKind=" + taskKind
                    + ", state=" + state
                    + ", suspendCount=" + suspendCount
                    + ", hasDescription=" + (taskDescription != null)
                    + ", hasOriginalRequest=" + (originalRequest != null)
                    + ", hasCurrentRequest=" + (currentRequest != null)
                    + ", hasResponse=" + (response != null)
                    + ", hasError=" + (error != null)
                    + ", hasBundleId=" + (bundleID != null)
                    + ", hasSessionId=" + (sessionID != null)
                    + ", hasUuid=" + (uniqueIdentifierUUID != null)
                    + ", rx=" + countOfBytesReceived
                    + ", tx=" + countOfBytesSent
                    + ", expTx=" + countOfBytesExpectedToSend
                    + ", expRx=" + countOfBytesExpectedToReceive + "]";
        }
    }

    // -------------------------------------------------------------------------
    // Public decode APIs
    // -------------------------------------------------------------------------

    /**
     * Decodes a CFNetwork {@code NSKeyedArchiver} {@code NSURLRequest} /
     * {@code NSMutableURLRequest} archive (supporting watchOS 5.x through
     * iOS/macOS 26.x, both non-HTTP plain GET and full HTTP layouts).
     */
    public static ArchivedRequest decodeRequest(byte[] archiveList) {
        Archive archive = decodeArchive(archiveList);
        return decodeRequestObject(archive.objects, archive.topReference, new DecodeBudget());
    }

    /**
     * Decodes a CFNetwork {@code NSKeyedArchiver}
     * {@code NSURLSessionConfiguration} archive (including watchOS 5.x through
     * iOS/macOS 26.x private subclasses), tolerating absent or out-of-range
     * non-critical fields so proxy-critical flags such as
     * {@code _ignoreDidReceiveResponseDisposition}, {@code _IDSMessageTimeout},
     * and background-session disposition flags are preserved.
     */
    public static ArchivedSessionConfiguration decodeSessionConfiguration(byte[] configuration) {
        Archive archive = decodeArchive(configuration);
        DecodeBudget budget = new DecodeBudget();
        budget.consumeNode();
        int rootUid = archive.topReference.value();
        budget.enterUid(rootUid);
        try {
            Map<String, Object> root = requireObjectDictionary(
                    archive.objects, archive.topReference, "session configuration");
            String className = requireSessionConfigClass(archive.objects, root.get("$class"));

            String identifier = optionalSafeStringFieldDefensively(
                    archive.objects, root, "identifier", MAX_TEXT_LENGTH, "session identifier", budget);
            boolean discretionary = optionalBoolFieldDefensively(root, "discretionary", null, false);
            boolean allowsRetryForBackgroundDataTasks = optionalBoolFieldDefensively(
                    root, "_allowsRetryForBackgroundDataTasks", "allowsRetryForBackgroundDataTasks", false);
            boolean prefersInfraWiFi = optionalBoolFieldDefensively(
                    root, "_prefersInfraWiFi", "prefersInfraWiFi", false);
            boolean shouldPreserveBackgroundSessionDisposition = optionalBoolFieldDefensively(
                    root,
                    "_shouldPreserveBackgroundSessionDisposition",
                    "shouldPreserveBackgroundSessionDisposition",
                    false);
            boolean requiresSustainedDataDelivery = optionalBoolFieldDefensively(
                    root, "_requiresSustainedDataDelivery", "requiresSustainedDataDelivery", false);
            boolean ignoreDidReceiveResponseDisposition = optionalBoolFieldDefensively(
                    root,
                    "_ignoreDidReceiveResponseDisposition",
                    "ignoreDidReceiveResponseDisposition",
                    false);
            long idsMessageTimeout = optionalNonNegativeLongFieldDefensively(
                    root, "_IDSMessageTimeout", DEFAULT_IDS_MESSAGE_TIMEOUT);
            double timeoutForRequest = optionalClampedTimeoutDoubleField(
                    root, "timeoutIntervalForRequest", DEFAULT_TIMEOUT_FOR_REQUEST);
            double timeoutForResource = optionalClampedTimeoutDoubleField(
                    root, "timeoutIntervalForResource", DEFAULT_TIMEOUT_FOR_RESOURCE);

            Map<String, String> additionalHeaders = Map.of();
            Object headersRef = root.get("HTTPAdditionalHeaders");
            if (headersRef != null && !isNullReference(archive.objects, headersRef)) {
                additionalHeaders = decodeSessionHeaderDictionaryDefensively(
                        archive.objects, headersRef, budget);
            }

            return new ArchivedSessionConfiguration(
                    identifier,
                    discretionary,
                    requiresSustainedDataDelivery,
                    ignoreDidReceiveResponseDisposition,
                    idsMessageTimeout,
                    timeoutForRequest,
                    timeoutForResource,
                    additionalHeaders,
                    allowsRetryForBackgroundDataTasks,
                    prefersInfraWiFi,
                    shouldPreserveBackgroundSessionDisposition,
                    className);
        } finally {
            budget.exitUid(rootUid);
        }
    }

    /**
     * Safely decodes an optional {@code NSKeyedArchiver} {@code NSDictionary}
     * from {@code ResumeTask.additionalProperties}. Returns an empty map if
     * {@code bytes} is null, empty, or archives {@code $null}/{@code NSNull}.
     */
    public static Map<String, Object> decodeAdditionalProperties(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return Map.of();
        }
        Archive archive = decodeArchive(bytes);
        if (isNullReference(archive.objects, archive.topReference)) {
            return Map.of();
        }
        Object top = resolveObject(archive.objects, archive.topReference, "additional properties");
        if (isNsNullObject(archive.objects, top)) {
            return Map.of();
        }
        return decodeSafePropertyDictionary(archive.objects, archive.topReference, 0, new DecodeBudget());
    }

    /**
     * Decodes a CFNetwork {@code NSKeyedArchiver} {@code NSHTTPURLResponse}
     * archive produced by Apple or {@link #encodeHttpResponse}.
     */
    public static ArchivedHttpResponse decodeHttpResponse(byte[] archiveList) {
        Archive archive = decodeArchive(archiveList);
        return decodeHttpResponseObject(archive.objects, archive.topReference, new DecodeBudget());
    }

    /**
     * Decodes a safe {@code NSKeyedArchiver} {@code NSError} archive produced
     * by Apple or {@link #encodeError}.
     */
    public static ArchivedError decodeError(byte[] bytes) {
        Archive archive = decodeArchive(bytes);
        return decodeErrorObject(archive.objects, archive.topReference, new DecodeBudget());
    }

    // -------------------------------------------------------------------------
    // Public encode APIs
    // -------------------------------------------------------------------------

    /**
     * Encodes an {@link ArchivedRequest} as an Apple {@code NSKeyedArchiver}
     * {@code NSURLRequest} ({@code bplist00}, archive version 9, 22 objects)
     * accepted by {@code NSKeyedUnarchiver(..., requiringSecureCoding: true)}.
     */
    public static byte[] encodeRequest(ArchivedRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("ArchivedRequest must not be null");
        }
        KeyedArchiverBuilder builder = new KeyedArchiverBuilder();
        AppleBinaryPropertyList.Uid rootUid = builder.addUrlRequest(request);
        return builder.finish(rootUid);
    }

    /**
     * Encodes an {@link ArchivedHttpResponse} as an Apple
     * {@code NSKeyedArchiver} {@code NSHTTPURLResponse} ({@code bplist00})
     * matching CFNetwork's {@code URLResponse::createArchiveList} layout.
     */
    public static byte[] encodeHttpResponse(ArchivedHttpResponse response) {
        if (response == null) {
            throw new IllegalArgumentException("ArchivedHttpResponse must not be null");
        }
        KeyedArchiverBuilder builder = new KeyedArchiverBuilder();
        AppleBinaryPropertyList.Uid rootUid = builder.addHttpResponse(response);
        return builder.finish(rootUid);
    }

    /**
     * Encodes an {@link ArchivedTaskInfo} as an Apple {@code NSKeyedArchiver}
     * {@code __NSCFURLSessionTaskInfo} ({@code bplist00}) accepted by
     * {@code NSKeyedUnarchiver(..., requiringSecureCoding: true)}.
     */
    public static byte[] encodeTaskInfo(ArchivedTaskInfo taskInfo) {
        if (taskInfo == null) {
            throw new IllegalArgumentException("ArchivedTaskInfo must not be null");
        }
        KeyedArchiverBuilder builder = new KeyedArchiverBuilder();
        AppleBinaryPropertyList.Uid rootUid = builder.addTaskInfo(taskInfo);
        return builder.finish(rootUid);
    }

    /**
     * Encodes a strict {@code NSSecureCoding}-safe {@code NSKeyedArchiver}
     * {@code NSDictionary} for {@code PDURLSessionProxyError.userInfo}
     * containing only string values for {@code NSLocalizedDescription} and
     * {@code NSErrorFailingURLStringKey}.
     */
    public static byte[] encodeErrorUserInfo(String localizedDescription, String failingUrl) {
        Map<String, String> entries = buildSafeErrorUserInfo(localizedDescription, failingUrl);
        KeyedArchiverBuilder builder = new KeyedArchiverBuilder();
        AppleBinaryPropertyList.Uid rootUid = builder.addStringDictionary(entries, false);
        return builder.finish(rootUid);
    }

    /**
     * Encodes an {@link ArchivedError} as an Apple {@code NSKeyedArchiver}
     * {@code NSError} ({@code bplist00}) with strict safe string-only
     * {@code NSUserInfo}.
     */
    public static byte[] encodeError(ArchivedError error) {
        if (error == null) {
            throw new IllegalArgumentException("ArchivedError must not be null");
        }
        KeyedArchiverBuilder builder = new KeyedArchiverBuilder();
        AppleBinaryPropertyList.Uid rootUid = builder.addError(error);
        return builder.finish(rootUid);
    }

    // -------------------------------------------------------------------------
    // Internal object decoders
    // -------------------------------------------------------------------------

    private static ArchivedRequest decodeRequestObject(
            List<Object> objects, Object reference, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, "NSURLRequest");
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> request = requireObjectDictionary(objects, uid, "NSURLRequest");
            requireClass(objects, request.get("$class"), URL_REQUEST_CLASSES, "NSURLRequest");

            long encodingVersion = requireIntegralScalar(request.get("$0"), "NSURLRequest encoding version");
            if (encodingVersion != URL_REQUEST_ENCODING_VERSION) {
                throw new IllegalArgumentException("NSURLRequest encoding version is unsupported");
            }
            long archiveVersion = requireIntegralScalar(request.get("$1"), "NSURLRequest archive version");
            long objectCount = requireIntegralScalar(request.get("$2"), "NSURLRequest object count");

            HttpRequestIndices indices = resolveHttpRequestIndices(archiveVersion, objectCount);
            for (int index : new int[] {REQUEST_URL_INDEX, REQUEST_TIMEOUT_INDEX, REQUEST_CACHE_POLICY_INDEX}) {
                if (!request.containsKey(protoPropKey(index))) {
                    throw new IllegalArgumentException("NSURLRequest core archive property is absent");
                }
            }

            URI url = decodeUrl(objects, request.get(protoPropKey(REQUEST_URL_INDEX)), 0, budget);
            double timeoutSeconds = requireNumberObject(
                    objects, request.get(protoPropKey(REQUEST_TIMEOUT_INDEX)), "request timeout");
            long cachePolicy = requireIntegralObject(
                    objects, request.get(protoPropKey(REQUEST_CACHE_POLICY_INDEX)), "request cache policy");
            if (cachePolicy < 0L || cachePolicy > 5L) {
                throw new IllegalArgumentException("NSURLRequest cache policy is invalid");
            }

            String method = "GET";
            Map<String, String> headers = Map.of();
            byte[] body = null;
            if (indices.hasHttpFields) {
                Object methodRef = request.get(protoPropKey(indices.methodIndex));
                if (methodRef != null && !isNullReference(objects, methodRef)) {
                    method = requireStringObject(objects, methodRef, "HTTP method", budget);
                }
                Object headersRef = request.get(protoPropKey(indices.headersIndex));
                if (headersRef != null && !isNullReference(objects, headersRef)) {
                    headers = decodeHeaderDictionary(objects, headersRef, DICTIONARY_CLASSES, false, budget);
                }
                Object bodyRef = request.get(protoPropKey(indices.bodyIndex));
                if (bodyRef != null && !isNullReference(objects, bodyRef)) {
                    body = requireDataObject(objects, bodyRef, "HTTP body", budget);
                }
            }

            try {
                return new ArchivedRequest(url, method, headers, body, timeoutSeconds, (int) cachePolicy);
            } catch (RuntimeException failure) {
                if (body != null) {
                    Arrays.fill(body, (byte) 0);
                }
                throw failure;
            }
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static HttpRequestIndices resolveHttpRequestIndices(long archiveVersion, long objectCount) {
        if (archiveVersion == 9L) {
            if (objectCount == 16L) {
                return HttpRequestIndices.NONE;
            }
            if (objectCount == 22L) {
                return new HttpRequestIndices(true, 18, 19, 20);
            }
            throw new IllegalArgumentException("NSURLRequest v9 object count is invalid");
        }
        if (archiveVersion == 8L) {
            if (objectCount == 15L) {
                return HttpRequestIndices.NONE;
            }
            if (objectCount == 21L) {
                return new HttpRequestIndices(true, 17, 18, 19);
            }
            throw new IllegalArgumentException("NSURLRequest v8 object count is invalid");
        }
        if (archiveVersion == 7L) {
            if (objectCount == 14L) {
                return HttpRequestIndices.NONE;
            }
            if (objectCount == 20L) {
                return new HttpRequestIndices(true, 16, 17, 18);
            }
            throw new IllegalArgumentException("NSURLRequest v7 object count is invalid");
        }
        if (archiveVersion == 6L) {
            if (objectCount == 14L) {
                return HttpRequestIndices.NONE;
            }
            if (objectCount == 19L) {
                return new HttpRequestIndices(true, 16, 17, 18);
            }
            throw new IllegalArgumentException("NSURLRequest v6 object count is invalid");
        }
        if (archiveVersion >= 10L && archiveVersion <= 20L) {
            long nonHttpCount = 16L + (archiveVersion - 9L);
            long httpCount = 22L + (archiveVersion - 9L);
            if (objectCount == nonHttpCount) {
                return HttpRequestIndices.NONE;
            }
            if (objectCount == httpCount) {
                int base = (int) (objectCount - 4L);
                return new HttpRequestIndices(true, base, base + 1, base + 2);
            }
        }
        throw new IllegalArgumentException("NSURLRequest archive version is unsupported");
    }

    private static ArchivedHttpResponse decodeHttpResponseObject(
            List<Object> objects, Object reference, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, "NSHTTPURLResponse");
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> response = requireObjectDictionary(objects, uid, "NSHTTPURLResponse");
            requireClass(objects, response.get("$class"), HTTP_RESPONSE_CLASSES, "NSURLResponse");

            long superVersion = requireIntegralScalar(response.get("$0"), "NSURLResponse version");
            long archiveVersion = requireIntegralScalar(response.get("$1"), "NSURLResponse archive version");
            long objectCount = requireIntegralScalar(response.get("$2"), "NSURLResponse object count");
            if (superVersion != URL_RESPONSE_SUPER_VERSION
                    || archiveVersion != URL_RESPONSE_HTTP_ARCHIVE_VERSION
                    || (objectCount != 5L && objectCount != 7L)) {
                throw new IllegalArgumentException("NSHTTPURLResponse archive layout is unsupported");
            }
            long subclassVersion = requireIntegralScalar(response.get("$3"), "NSHTTPURLResponse version");
            if (subclassVersion < 8L || subclassVersion > 9L) {
                throw new IllegalArgumentException("NSHTTPURLResponse subclass version is unsupported");
            }

            URI url = decodeUrl(objects, response.get(protoPropKey(0)), 0, budget);
            double creationTime = requireNumberObject(objects, response.get(protoPropKey(1)), "response creationTime");
            // obj_2 is cache storage policy (validated as integer)
            requireIntegralObject(objects, response.get(protoPropKey(2)), "response storagePolicy");
            long statusCode = requireIntegralObject(objects, response.get(protoPropKey(3)), "response statusCode");
            if (statusCode < 100L || statusCode > 599L) {
                throw new IllegalArgumentException("NSHTTPURLResponse status code is out of range");
            }

            Map<String, String> headers = Map.of();
            Object headersRef = response.get(protoPropKey(4));
            if (headersRef != null && !isNullReference(objects, headersRef)) {
                headers = decodeHeaderDictionary(objects, headersRef, DICTIONARY_CLASSES, false, budget);
            }

            long expectedContentLength = -1L;
            String mimeType = null;
            if (objectCount == 7L) {
                Object lengthRef = response.get(protoPropKey(5));
                if (lengthRef != null && !isNullReference(objects, lengthRef)) {
                    expectedContentLength = requireIntegralObject(objects, lengthRef, "expectedContentLength");
                }
                Object mimeRef = response.get(protoPropKey(6));
                if (mimeRef != null && !isNullReference(objects, mimeRef)) {
                    Object resolved = resolveObject(objects, mimeRef, "MIMEType");
                    if (!Boolean.FALSE.equals(resolved)) {
                        mimeType = requireStringObject(objects, mimeRef, "MIMEType", budget);
                    }
                }
            }
            if (expectedContentLength == -1L) {
                expectedContentLength = parseContentLengthHeader(headers);
            }
            String contentTypeHeader = findHeaderIgnoreCase(headers, "Content-Type");
            if (mimeType == null && contentTypeHeader != null) {
                mimeType = extractMimeType(contentTypeHeader);
            }
            String textEncodingName = contentTypeHeader != null ? extractCharset(contentTypeHeader) : null;

            return new ArchivedHttpResponse(
                    url,
                    (int) statusCode,
                    "HTTP/1.1",
                    headers,
                    mimeType,
                    expectedContentLength,
                    textEncodingName,
                    creationTime);
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static ArchivedError decodeErrorObject(
            List<Object> objects, Object reference, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, "NSError");
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> error = requireObjectDictionary(objects, uid, "NSError");
            requireClass(objects, error.get("$class"), NSERROR_CLASSES, "NSError");

            String domain = requireStringObject(objects, error.get("NSDomain"), "NSError domain", budget);
            long code = requireIntegralScalar(error.get("NSCode"), "NSError code");
            String localizedDescription = null;
            String failingUrl = null;
            Object userInfoRef = error.get("NSUserInfo");
            if (userInfoRef != null && !isNullReference(objects, userInfoRef)) {
                Map<String, Object> userInfo = decodeSafePropertyDictionary(objects, userInfoRef, 0, budget);
                if (userInfo.get(ERROR_USER_INFO_LOCALIZED_DESCRIPTION_KEY) instanceof String desc) {
                    localizedDescription = desc;
                }
                if (userInfo.get(ERROR_USER_INFO_FAILING_URL_STRING_KEY) instanceof String urlStr) {
                    failingUrl = urlStr;
                }
            }
            return new ArchivedError(domain, code, localizedDescription, failingUrl);
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static URI decodeUrl(
            List<Object> objects, Object reference, int depth, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, "NSURL");
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            if (depth > MAX_GRAPH_DEPTH) {
                throw new IllegalArgumentException("Archived NSURL nesting depth exceeded");
            }
            Map<String, Object> encodedUrl = requireObjectDictionary(objects, uid, "NSURL");
            requireClass(objects, encodedUrl.get("$class"), Set.of("NSURL"), "NSURL");

            String relative = requireStringObject(
                    objects, encodedUrl.get("NS.relative"), "NSURL relative string", budget);
            if (relative.isEmpty() || relative.length() > MAX_URL_LENGTH) {
                throw new IllegalArgumentException("Archived NSURL string length is invalid");
            }
            validateNoControlChars(relative, "NSURL string");

            URI baseUri = null;
            Object baseRef = encodedUrl.get("NS.base");
            if (baseRef != null && !isNullReference(objects, baseRef)) {
                baseUri = decodeUrl(objects, baseRef, depth + 1, budget);
            }
            URI resolved;
            try {
                resolved = baseUri == null ? new URI(relative) : baseUri.resolve(relative);
            } catch (URISyntaxException | IllegalArgumentException malformed) {
                throw new IllegalArgumentException("Archived NSURL is malformed");
            }
            validateHttpUri(resolved, "NSURL");
            return resolved;
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static Map<String, String> decodeHeaderDictionary(
            List<Object> objects,
            Object reference,
            Set<String> allowedClasses,
            boolean coerceNumericValues,
            DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, "header dictionary");
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> dict = requireObjectDictionary(objects, uid, "header dictionary");
            requireClass(objects, dict.get("$class"), allowedClasses, "NSDictionary");
            List<Object> keys = requireList(dict.get("NS.keys"), "header dictionary keys");
            List<Object> values = requireList(dict.get("NS.objects"), "header dictionary values");
            if (keys.size() != values.size() || keys.size() > MAX_HEADERS) {
                throw new IllegalArgumentException("Archived header dictionary size is invalid");
            }
            LinkedHashMap<String, String> result = new LinkedHashMap<>();
            Set<String> caseFolded = new HashSet<>();
            int totalLength = 0;
            for (int index = 0; index < keys.size(); index++) {
                budget.consumeNode();
                String key = requireStringObject(objects, keys.get(index), "header name", budget);
                String value = coerceNumericValues
                        ? requireHeaderStringOrNumber(objects, values.get(index), budget)
                        : requireStringObject(objects, values.get(index), "header value", budget);
                if (SHADOWED_HEADER_ARRAYS.equals(key)) {
                    validateShadowedHeaderMetadata(value);
                    continue;
                }
                validateHeaderComponent(key, true, "header name");
                validateHeaderComponent(value, false, "header value");
                String folded = key.toLowerCase(Locale.ROOT);
                if (!caseFolded.add(folded)) {
                    throw new IllegalArgumentException("Archived headers contain a duplicate name");
                }
                totalLength = Math.addExact(totalLength, Math.addExact(key.length(), value.length()));
                if (totalLength > MAX_TOTAL_HEADER_LENGTH) {
                    throw new IllegalArgumentException("Archived headers exceed maximum total size");
                }
                result.put(key, value);
            }
            return Collections.unmodifiableMap(result);
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static Map<String, Object> decodeSafePropertyDictionary(
            List<Object> objects, Object reference, int depth, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, "property dictionary");
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            if (depth > MAX_GRAPH_DEPTH) {
                throw new IllegalArgumentException("Archived property dictionary depth exceeded");
            }
            Map<String, Object> dict = requireObjectDictionary(objects, uid, "property dictionary");
            requireClass(objects, dict.get("$class"), DICTIONARY_CLASSES, "NSDictionary");
            List<Object> keys = requireList(dict.get("NS.keys"), "property dictionary keys");
            List<Object> values = requireList(dict.get("NS.objects"), "property dictionary values");
            if (keys.size() != values.size() || keys.size() > MAX_PROPERTIES) {
                throw new IllegalArgumentException("Archived property dictionary size is invalid");
            }
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            for (int index = 0; index < keys.size(); index++) {
                budget.consumeNode();
                String key = requireStringObject(objects, keys.get(index), "property key", budget);
                validateSafeString(key, 512, "property key");
                Object val = decodeSafePropertyValue(objects, values.get(index), depth + 1, budget);
                if (result.containsKey(key)) {
                    throw new IllegalArgumentException("Archived property dictionary contains duplicate key");
                }
                result.put(key, val);
            }
            return Collections.unmodifiableMap(result);
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static Object decodeSafePropertyValue(
            List<Object> objects, Object reference, int depth, DecodeBudget budget) {
        if (depth > MAX_GRAPH_DEPTH) {
            throw new IllegalArgumentException("Archived property value depth exceeded");
        }
        if (isNullReference(objects, reference)) {
            return null;
        }
        AppleBinaryPropertyList.Uid uid = requireUid(reference, "property value");
        Object raw = resolveObject(objects, uid, "property value");
        if (raw == null || "$null".equals(raw)) {
            return null;
        }
        if (raw instanceof String s) {
            validateSafeString(s, MAX_HEADER_COMPONENT_LENGTH, "property string");
            return s;
        }
        if (raw instanceof Boolean || raw instanceof Long || raw instanceof Double) {
            return raw;
        }
        if (raw instanceof byte[] bytes) {
            budget.consumeBytes(bytes.length);
            return bytes.clone();
        }
        if (raw instanceof AppleBinaryPropertyList.CocoaDate date) {
            return date.secondsSince2001();
        }
        if (raw instanceof Map<?, ?>) {
            Map<String, Object> map = requireDictionary(raw, "property object");
            String className = readClassName(objects, map.get("$class"));
            if (DICTIONARY_CLASSES.contains(className)) {
                return decodeSafePropertyDictionary(objects, uid, depth + 1, budget);
            }
            if ("NSURL".equals(className)) {
                return decodeUrl(objects, uid, depth + 1, budget);
            }
            budget.consumeNode();
            budget.enterUid(uid.value());
            try {
                if (NSSTRING_CLASSES.contains(className)) {
                    String unwrapped = unwrapStringWrapper(objects, map, "property string", budget);
                    validateSafeString(unwrapped, MAX_HEADER_COMPONENT_LENGTH, "property string");
                    return unwrapped;
                }
                if (NSDATA_CLASSES.contains(className)) {
                    return unwrapDataWrapper(objects, map, "property data", budget);
                }
                if ("NSNull".equals(className)) {
                    requireClass(objects, map.get("$class"), Set.of("NSNull"), "NSNull");
                    if (map.size() != 1) {
                        throw new IllegalArgumentException("Archived NSNull object has unexpected keys");
                    }
                    return null;
                }
                if (ARRAY_CLASSES.contains(className)) {
                    requireClass(objects, map.get("$class"), ARRAY_CLASSES, "NSArray");
                    List<Object> items = requireList(map.get("NS.objects"), "property array");
                    if (items.size() > MAX_PROPERTIES) {
                        throw new IllegalArgumentException("Archived property array is too large");
                    }
                    List<Object> out = new ArrayList<>(items.size());
                    for (Object item : items) {
                        budget.consumeNode();
                        out.add(decodeSafePropertyValue(objects, item, depth + 1, budget));
                    }
                    return Collections.unmodifiableList(out);
                }
                if ("NSDate".equals(className)) {
                    requireClass(objects, map.get("$class"), Set.of("NSDate"), "NSDate");
                    Object time = map.get("NS.time");
                    if (!(time instanceof Number n) || !Double.isFinite(n.doubleValue())) {
                        throw new IllegalArgumentException("Archived NSDate is invalid");
                    }
                    return n.doubleValue();
                }
                if ("NSUUID".equals(className)) {
                    requireClass(objects, map.get("$class"), Set.of("NSUUID"), "NSUUID");
                    Object uuidBytesObj = map.get("NS.uuidbytes");
                    if (uuidBytesObj instanceof AppleBinaryPropertyList.Uid rawUid) {
                        budget.enterUid(rawUid.value());
                        try {
                            uuidBytesObj = resolveObject(objects, rawUid, "NSUUID bytes");
                        } finally {
                            budget.exitUid(rawUid.value());
                        }
                    }
                    if (!(uuidBytesObj instanceof byte[] uuidBytes) || uuidBytes.length != 16) {
                        throw new IllegalArgumentException("Archived NSUUID is invalid");
                    }
                    ByteBuffer bb = ByteBuffer.wrap(uuidBytes);
                    return new UUID(bb.getLong(), bb.getLong());
                }
                throw new IllegalArgumentException("Unsupported class in archived property dictionary");
            } finally {
                budget.exitUid(uid.value());
            }
        }
        throw new IllegalArgumentException("Unsupported value type in archived property dictionary");
    }

    // -------------------------------------------------------------------------
    // Internal NSKeyedArchiver builder
    // -------------------------------------------------------------------------

    private static final class KeyedArchiverBuilder {
        private final List<Object> objects = new ArrayList<>();
        private final Map<String, AppleBinaryPropertyList.Uid> classCache = new HashMap<>();

        KeyedArchiverBuilder() {
            objects.add("$null");
        }

        private AppleBinaryPropertyList.Uid reserve() {
            int index = objects.size();
            objects.add(null);
            return new AppleBinaryPropertyList.Uid(index);
        }

        private void set(AppleBinaryPropertyList.Uid uid, Object value) {
            objects.set(uid.value(), value);
        }

        private AppleBinaryPropertyList.Uid add(Object value) {
            int index = objects.size();
            objects.add(value);
            return new AppleBinaryPropertyList.Uid(index);
        }

        private AppleBinaryPropertyList.Uid addClass(String className, List<String> classes) {
            String key = className + ":" + classes;
            AppleBinaryPropertyList.Uid cached = classCache.get(key);
            if (cached != null) {
                return cached;
            }
            LinkedHashMap<String, Object> descriptor = new LinkedHashMap<>();
            descriptor.put("$classname", className);
            descriptor.put("$classes", classes);
            AppleBinaryPropertyList.Uid uid = add(descriptor);
            classCache.put(key, uid);
            return uid;
        }

        private AppleBinaryPropertyList.Uid addUrl(URI uri) {
            AppleBinaryPropertyList.Uid uid = reserve();
            AppleBinaryPropertyList.Uid relativeUid = add(uri.toASCIIString());
            AppleBinaryPropertyList.Uid classUid = addClass("NSURL", List.of("NSURL", "NSObject"));
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("NS.base", new AppleBinaryPropertyList.Uid(0));
            map.put("NS.relative", relativeUid);
            map.put("$class", classUid);
            set(uid, map);
            return uid;
        }

        private AppleBinaryPropertyList.Uid addUuid(UUID uuid) {
            AppleBinaryPropertyList.Uid uid = reserve();
            byte[] raw = new byte[16];
            ByteBuffer.wrap(raw).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
            AppleBinaryPropertyList.Uid classUid = addClass("NSUUID", List.of("NSUUID", "NSObject"));
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("NS.uuidbytes", raw);
            map.put("$class", classUid);
            set(uid, map);
            return uid;
        }

        AppleBinaryPropertyList.Uid addStringDictionary(Map<String, String> source, boolean mutable) {
            List<Map.Entry<String, String>> entries = sortedEntries(source);
            AppleBinaryPropertyList.Uid uid = reserve();
            List<Object> keyRefs = new ArrayList<>(entries.size());
            List<Object> valueRefs = new ArrayList<>(entries.size());
            for (Map.Entry<String, String> entry : entries) {
                keyRefs.add(add(entry.getKey()));
            }
            for (Map.Entry<String, String> entry : entries) {
                valueRefs.add(add(entry.getValue()));
            }
            AppleBinaryPropertyList.Uid classUid = mutable
                    ? addClass("NSMutableDictionary", List.of("NSMutableDictionary", "NSDictionary", "NSObject"))
                    : addClass("NSDictionary", List.of("NSDictionary", "NSObject"));
            LinkedHashMap<String, Object> dict = new LinkedHashMap<>();
            dict.put("NS.keys", keyRefs);
            dict.put("NS.objects", valueRefs);
            dict.put("$class", classUid);
            set(uid, dict);
            return uid;
        }

        AppleBinaryPropertyList.Uid addUrlRequest(ArchivedRequest request) {
            AppleBinaryPropertyList.Uid rootUid = reserve();
            AppleBinaryPropertyList.Uid nullUid = new AppleBinaryPropertyList.Uid(0);
            AppleBinaryPropertyList.Uid trueUid = add(Boolean.TRUE);
            AppleBinaryPropertyList.Uid urlUid = addUrl(request.url());
            AppleBinaryPropertyList.Uid timeoutUid = add(Double.valueOf(request.timeoutSeconds()));
            AppleBinaryPropertyList.Uid cachePolicyUid = add(Long.valueOf(request.cachePolicy()));
            AppleBinaryPropertyList.Uid flagsUid = add(Long.valueOf(388L));
            AppleBinaryPropertyList.Uid falseUid = add(Boolean.FALSE);
            AppleBinaryPropertyList.Uid zeroIntUid = add(Long.valueOf(0L));
            AppleBinaryPropertyList.Uid zeroDoubleUid = add(Double.valueOf(0.0));
            AppleBinaryPropertyList.Uid negOneUid = add(Long.valueOf(-1L));
            AppleBinaryPropertyList.Uid twoUid = add(Long.valueOf(2L));
            AppleBinaryPropertyList.Uid methodUid = add(request.method());
            AppleBinaryPropertyList.Uid headersUid = request.headers().isEmpty()
                    ? nullUid
                    : addStringDictionary(request.headers(), true);
            byte[] bodyBytes = request.body();
            AppleBinaryPropertyList.Uid bodyUid = bodyBytes == null ? nullUid : add(bodyBytes);
            AppleBinaryPropertyList.Uid classUid = addClass(
                    "NSURLRequest", List.of("NSURLRequest", "NSObject"));

            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("$0", Long.valueOf(URL_REQUEST_ENCODING_VERSION));
            map.put("$1", Long.valueOf(URL_REQUEST_ARCHIVE_VERSION));
            map.put("$2", Long.valueOf(URL_REQUEST_HTTP_OBJECT_COUNT));
            map.put(protoPropKey(0), trueUid);
            map.put(protoPropKey(1), urlUid);
            map.put(protoPropKey(2), timeoutUid);
            map.put(protoPropKey(3), cachePolicyUid);
            map.put(protoPropKey(4), nullUid);
            map.put(protoPropKey(5), trueUid);
            map.put(protoPropKey(6), flagsUid);
            map.put(protoPropKey(7), nullUid);
            map.put(protoPropKey(8), nullUid);
            map.put(protoPropKey(9), trueUid);
            map.put(protoPropKey(10), falseUid);
            map.put(protoPropKey(11), zeroIntUid);
            map.put(protoPropKey(12), zeroDoubleUid);
            map.put(protoPropKey(13), zeroDoubleUid);
            map.put(protoPropKey(14), zeroIntUid);
            map.put(protoPropKey(15), negOneUid);
            map.put(protoPropKey(16), nullUid);
            map.put(protoPropKey(17), twoUid);
            map.put(protoPropKey(18), methodUid);
            map.put(protoPropKey(19), headersUid);
            map.put(protoPropKey(20), bodyUid);
            map.put(protoPropKey(21), nullUid);
            map.put("__nsurlrequest_proto_props", nullUid);
            map.put("$class", classUid);
            set(rootUid, map);
            return rootUid;
        }

        AppleBinaryPropertyList.Uid addHttpResponse(ArchivedHttpResponse response) {
            AppleBinaryPropertyList.Uid rootUid = reserve();
            AppleBinaryPropertyList.Uid nullUid = new AppleBinaryPropertyList.Uid(0);

            Map<String, String> effectiveHeaders = effectiveResponseHeaders(response);
            String effectiveMimeType = response.mimeType();
            if (effectiveMimeType == null) {
                String contentType = findHeaderIgnoreCase(effectiveHeaders, "Content-Type");
                if (contentType != null) {
                    effectiveMimeType = extractMimeType(contentType);
                }
            }
            boolean hasExtra = response.expectedContentLength() >= 0L || effectiveMimeType != null;

            AppleBinaryPropertyList.Uid urlUid = addUrl(response.url());
            AppleBinaryPropertyList.Uid creationTimeUid = add(Double.valueOf(response.creationTimeSecondsSince2001()));
            AppleBinaryPropertyList.Uid storagePolicyUid = add(Long.valueOf(0L));
            AppleBinaryPropertyList.Uid statusCodeUid = add(Long.valueOf(response.statusCode()));
            AppleBinaryPropertyList.Uid headersUid = addStringDictionary(effectiveHeaders, true);
            AppleBinaryPropertyList.Uid expectedLenUid = hasExtra && response.expectedContentLength() >= 0L
                    ? add(Long.valueOf(response.expectedContentLength()))
                    : nullUid;
            AppleBinaryPropertyList.Uid mimeUid = hasExtra && effectiveMimeType != null
                    ? add(effectiveMimeType)
                    : nullUid;
            AppleBinaryPropertyList.Uid classUid = addClass(
                    "NSHTTPURLResponse",
                    List.of("NSHTTPURLResponse", "NSURLResponse", "NSObject"));

            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("$0", Long.valueOf(URL_RESPONSE_SUPER_VERSION));
            map.put("$1", Long.valueOf(URL_RESPONSE_HTTP_ARCHIVE_VERSION));
            map.put("$2", Long.valueOf(hasExtra ? 7L : 5L));
            map.put("$3", Long.valueOf(HTTP_URL_RESPONSE_SUBCLASS_VERSION));
            map.put("$4", Boolean.FALSE);
            map.put(protoPropKey(0), urlUid);
            map.put(protoPropKey(1), creationTimeUid);
            map.put(protoPropKey(2), storagePolicyUid);
            map.put(protoPropKey(3), statusCodeUid);
            map.put(protoPropKey(4), headersUid);
            if (hasExtra) {
                map.put(protoPropKey(5), expectedLenUid);
                map.put(protoPropKey(6), mimeUid);
            }
            map.put("$class", classUid);
            set(rootUid, map);
            return rootUid;
        }

        AppleBinaryPropertyList.Uid addError(ArchivedError error) {
            AppleBinaryPropertyList.Uid rootUid = reserve();
            AppleBinaryPropertyList.Uid nullUid = new AppleBinaryPropertyList.Uid(0);
            AppleBinaryPropertyList.Uid domainUid = add(error.domain());
            Map<String, String> userInfo = buildSafeErrorUserInfo(
                    error.localizedDescription(), error.failingUrl());
            AppleBinaryPropertyList.Uid userInfoUid = userInfo.isEmpty()
                    ? nullUid
                    : addStringDictionary(userInfo, false);
            AppleBinaryPropertyList.Uid classUid = addClass("NSError", List.of("NSError", "NSObject"));

            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("NSCode", Long.valueOf(error.code()));
            map.put("NSDomain", domainUid);
            map.put("NSUserInfo", userInfoUid);
            map.put("$class", classUid);
            set(rootUid, map);
            return rootUid;
        }

        AppleBinaryPropertyList.Uid addTaskInfo(ArchivedTaskInfo info) {
            AppleBinaryPropertyList.Uid rootUid = reserve();
            AppleBinaryPropertyList.Uid nullUid = new AppleBinaryPropertyList.Uid(0);
            AppleBinaryPropertyList.Uid descUid = info.taskDescription() == null
                    ? nullUid
                    : add(info.taskDescription());
            AppleBinaryPropertyList.Uid origReqUid = info.originalRequest() == null
                    ? nullUid
                    : addUrlRequest(info.originalRequest());
            AppleBinaryPropertyList.Uid currReqUid = info.currentRequest() == null
                    ? nullUid
                    : addUrlRequest(info.currentRequest());
            AppleBinaryPropertyList.Uid respUid = info.response() == null
                    ? nullUid
                    : addHttpResponse(info.response());
            AppleBinaryPropertyList.Uid errUid = info.error() == null
                    ? nullUid
                    : addError(info.error());
            AppleBinaryPropertyList.Uid bundleUid = info.bundleID() == null
                    ? nullUid
                    : add(info.bundleID());
            AppleBinaryPropertyList.Uid sessionUid = info.sessionID() == null
                    ? nullUid
                    : add(info.sessionID());
            AppleBinaryPropertyList.Uid uuidUid = info.uniqueIdentifierUUID() == null
                    ? nullUid
                    : addUuid(info.uniqueIdentifierUUID());
            AppleBinaryPropertyList.Uid legacyUuidStrUid = info.uniqueIdentifierUUID() == null
                    ? nullUid
                    : add(info.uniqueIdentifierUUID().toString().toUpperCase(Locale.ROOT));
            AppleBinaryPropertyList.Uid classUid = addClass(
                    "__NSCFURLSessionTaskInfo",
                    List.of("__NSCFURLSessionTaskInfo", "NSObject"));

            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("identifier", Long.valueOf(info.identifier()));
            map.put("taskKind", Long.valueOf(info.taskKind()));
            map.put("creationTime", Double.valueOf(info.creationTime()));
            map.put("state", Long.valueOf(info.state()));
            map.put("suspendCount", Long.valueOf(info.suspendCount()));
            map.put("taskDescription", descUid);
            map.put("originalRequest", origReqUid);
            map.put("currentRequest", currReqUid);
            map.put("response", respUid);
            map.put("error", errUid);
            map.put("bundleID", bundleUid);
            map.put("sessionID", sessionUid);
            map.put("uniqueIdentifier", legacyUuidStrUid);
            map.put("uniqueIdentifierUUID", uuidUid);
            map.put("countOfBytesReceived", Long.valueOf(info.countOfBytesReceived()));
            map.put("countOfBytesSent", Long.valueOf(info.countOfBytesSent()));
            map.put("countOfBytesExpectedToSend", Long.valueOf(info.countOfBytesExpectedToSend()));
            map.put("countOfBytesExpectedToReceive", Long.valueOf(info.countOfBytesExpectedToReceive()));
            map.put("$class", classUid);
            set(rootUid, map);
            return rootUid;
        }

        byte[] finish(AppleBinaryPropertyList.Uid rootUid) {
            LinkedHashMap<String, Object> top = new LinkedHashMap<>();
            top.put(ROOT_KEY, rootUid);
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("$version", Long.valueOf(KEYED_ARCHIVE_VERSION));
            root.put("$archiver", ARCHIVER);
            root.put("$top", top);
            root.put("$objects", objects);
            return AppleBinaryPropertyList.encode(root);
        }
    }

    // -------------------------------------------------------------------------
    // Archive parsing and validation helpers
    // -------------------------------------------------------------------------

    private static Archive decodeArchive(byte[] encoded) {
        if (encoded == null || encoded.length == 0 || encoded.length > MAX_ARCHIVE_BYTES) {
            throw new IllegalArgumentException("Keyed archive length is invalid");
        }
        Map<String, Object> root = requireDictionary(
                AppleBinaryPropertyList.decode(encoded), "keyed archive root");
        if (root.size() != 4 || !ARCHIVER.equals(root.get("$archiver"))) {
            throw new IllegalArgumentException("NSKeyedArchiver root metadata is invalid");
        }
        Object version = root.get("$version");
        if (!(version instanceof Long v) || v != KEYED_ARCHIVE_VERSION) {
            throw new IllegalArgumentException("NSKeyedArchiver version is invalid");
        }
        List<Object> objects = requireList(root.get("$objects"), "NSKeyedArchiver objects");
        if (objects.isEmpty() || !"$null".equals(objects.get(0))) {
            throw new IllegalArgumentException("NSKeyedArchiver null object is invalid");
        }
        Map<String, Object> top = requireDictionary(root.get("$top"), "NSKeyedArchiver top");
        if (top.size() != 1 || !top.containsKey(ROOT_KEY)) {
            throw new IllegalArgumentException("NSKeyedArchiver top key is invalid");
        }
        AppleBinaryPropertyList.Uid topReference = requireUid(top.get(ROOT_KEY), "NSKeyedArchiver top reference");
        requireObjectIndex(objects, topReference, "NSKeyedArchiver top reference");
        return new Archive(objects, topReference);
    }

    private static boolean isNullReference(List<Object> objects, Object reference) {
        if (reference == null) {
            return true;
        }
        if (reference instanceof AppleBinaryPropertyList.Uid uid) {
            requireObjectIndex(objects, uid, "object reference");
            return uid.value() == 0 || "$null".equals(objects.get(uid.value()));
        }
        return "$null".equals(reference);
    }

    private static boolean isNsNullObject(List<Object> objects, Object value) {
        if (!(value instanceof Map<?, ?>)) {
            return false;
        }
        Map<String, Object> map = requireDictionary(value, "NSNull candidate");
        Object classRef = map.get("$class");
        if (!(classRef instanceof AppleBinaryPropertyList.Uid)) {
            return false;
        }
        Map<String, Object> descriptor = requireObjectDictionary(objects, classRef, "class descriptor");
        if (!"NSNull".equals(descriptor.get("$classname"))) {
            return false;
        }
        requireClass(objects, classRef, Set.of("NSNull"), "NSNull");
        if (map.size() != 1) {
            throw new IllegalArgumentException("Archived NSNull object has unexpected keys");
        }
        return true;
    }

    private static String readClassName(List<Object> objects, Object classRef) {
        Map<String, Object> descriptor = requireObjectDictionary(objects, classRef, "class descriptor");
        if (!(descriptor.get("$classname") instanceof String className)) {
            throw new IllegalArgumentException("NSKeyedArchiver class descriptor is missing classname");
        }
        return className;
    }

    private static void requireClass(
            List<Object> objects,
            Object reference,
            Set<String> allowedClassNames,
            String requiredBaseClass) {
        Map<String, Object> descriptor = requireObjectDictionary(objects, reference, "class descriptor");
        if (descriptor.size() != 2
                || !(descriptor.get("$classname") instanceof String className)
                || !allowedClassNames.contains(className)) {
            throw new IllegalArgumentException("NSKeyedArchiver class descriptor is invalid");
        }
        List<Object> classes = requireList(descriptor.get("$classes"), "class hierarchy");
        if (!classes.contains(requiredBaseClass) || !classes.contains("NSObject")) {
            throw new IllegalArgumentException("NSKeyedArchiver class hierarchy is invalid");
        }
        for (Object item : classes) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException("NSKeyedArchiver class hierarchy is malformed");
            }
        }
    }

    private static String requireSessionConfigClass(List<Object> objects, Object reference) {
        Map<String, Object> descriptor = requireObjectDictionary(objects, reference, "class descriptor");
        if (descriptor.size() != 2
                || !(descriptor.get("$classname") instanceof String className)) {
            throw new IllegalArgumentException("NSKeyedArchiver class descriptor is invalid");
        }
        validateSafeObjcClassName(className);
        List<Object> classes = requireList(descriptor.get("$classes"), "class hierarchy");
        for (Object item : classes) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException("NSKeyedArchiver class hierarchy is malformed");
            }
        }
        boolean inheritsSessionConfig = classes.contains("NSURLSessionConfiguration");
        if (!inheritsSessionConfig
                || classes.isEmpty()
                || !className.equals(classes.get(0))
                || !classes.contains("NSObject")) {
            throw new IllegalArgumentException("NSKeyedArchiver class hierarchy is invalid");
        }
        return className;
    }

    private static Map<String, String> decodeSessionHeaderDictionaryDefensively(
            List<Object> objects, Object reference, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid;
        try {
            uid = requireUid(reference, "header dictionary");
        } catch (IllegalArgumentException ignored) {
            return Map.of();
        }
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> dict;
            List<Object> keys;
            List<Object> values;
            try {
                dict = requireObjectDictionary(objects, uid, "header dictionary");
                requireClass(objects, dict.get("$class"), DICTIONARY_CLASSES, "NSDictionary");
                keys = requireList(dict.get("NS.keys"), "header dictionary keys");
                values = requireList(dict.get("NS.objects"), "header dictionary values");
            } catch (IllegalArgumentException ignored) {
                return Map.of();
            }
            if (keys.size() != values.size()) {
                return Map.of();
            }
            int limit = Math.min(keys.size(), MAX_HEADERS);
            LinkedHashMap<String, String> result = new LinkedHashMap<>();
            Set<String> caseFolded = new HashSet<>();
            int totalLength = 0;
            for (int index = 0; index < limit; index++) {
                budget.consumeNode();
                try {
                    Object keyRef = keys.get(index);
                    Object valRef = values.get(index);
                    if (isNullReference(objects, keyRef) || isNullReference(objects, valRef)) {
                        continue;
                    }
                    String key = requireStringObject(objects, keyRef, "header name", budget);
                    if (SHADOWED_HEADER_ARRAYS.equals(key)) {
                        continue;
                    }
                    String value = requireHeaderStringOrNumber(objects, valRef, budget);
                    validateHeaderComponent(key, true, "header name");
                    validateHeaderComponent(value, false, "header value");
                    String folded = key.toLowerCase(Locale.ROOT);
                    if (!caseFolded.add(folded)) {
                        continue;
                    }
                    int nextTotal = Math.addExact(totalLength, Math.addExact(key.length(), value.length()));
                    if (nextTotal > MAX_TOTAL_HEADER_LENGTH) {
                        continue;
                    }
                    totalLength = nextTotal;
                    result.put(key, value);
                } catch (ArchiveBudgetException budgetFailure) {
                    throw budgetFailure;
                } catch (RuntimeException ignoredBadEntry) {
                    // Skip single invalid/non-string header entry without discarding the whole configuration.
                }
            }
            return Collections.unmodifiableMap(result);
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static String optionalSafeStringFieldDefensively(
            List<Object> objects,
            Map<String, Object> root,
            String key,
            int maxLength,
            String label,
            DecodeBudget budget) {
        try {
            String value = optionalStringField(objects, root, key, label, budget);
            if (value == null) {
                return null;
            }
            validateSafeString(value, maxLength, label);
            return value;
        } catch (ArchiveBudgetException budgetFailure) {
            throw budgetFailure;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean optionalBoolFieldDefensively(
            Map<String, Object> root, String primaryKey, String fallbackKey, boolean defaultValue) {
        Object raw = root.get(primaryKey);
        if (raw == null && fallbackKey != null) {
            raw = root.get(fallbackKey);
        }
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof Long l) {
            if (l == 0L) {
                return false;
            }
            if (l == 1L) {
                return true;
            }
        }
        return defaultValue;
    }

    private static long optionalNonNegativeLongFieldDefensively(
            Map<String, Object> root, String key, long defaultValue) {
        Object raw = root.get(key);
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Long l) {
            return l >= 0L ? l : defaultValue;
        }
        if (raw instanceof Double d) {
            if (Double.isFinite(d) && d >= 0.0 && d <= Long.MAX_VALUE) {
                return Math.round(d);
            }
            return defaultValue;
        }
        return defaultValue;
    }

    private static double optionalClampedTimeoutDoubleField(
            Map<String, Object> root, String key, double defaultValue) {
        Object raw = root.get(key);
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Number n) {
            double val = n.doubleValue();
            if (!Double.isFinite(val) || val <= 0.0) {
                return defaultValue;
            }
            return Math.min(val, MAX_TIMEOUT_SECONDS);
        }
        return defaultValue;
    }

    private static void validateSafeObjcClassName(String className) {
        if (className == null || className.isEmpty() || className.length() > 128) {
            throw new IllegalArgumentException("NSKeyedArchiver class name is invalid");
        }
        for (int i = 0; i < className.length(); i++) {
            char ch = className.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z')
                    || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '_';
            if (!ok) {
                throw new IllegalArgumentException("NSKeyedArchiver class name contains forbidden characters");
            }
        }
    }

    private static String optionalStringField(
            List<Object> objects, Map<String, Object> root, String key, String label, DecodeBudget budget) {
        Object ref = root.get(key);
        if (ref == null || isNullReference(objects, ref)) {
            return null;
        }
        if (ref instanceof String s) {
            return s;
        }
        return requireStringObject(objects, ref, label, budget);
    }

    private static String requireHeaderStringOrNumber(
            List<Object> objects, Object reference, DecodeBudget budget) {
        Object resolved = resolveObject(objects, reference, "header value");
        if (resolved instanceof Long l) {
            return Long.toString(l);
        }
        if (resolved instanceof Double d && Double.isFinite(d)) {
            return Double.toString(d);
        }
        return requireStringObject(objects, reference, "header value", budget);
    }

    private static String requireStringObject(
            List<Object> objects, Object reference, String label, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, label);
        Object value = resolveObject(objects, uid, label);
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof Map<?, ?>) {
            budget.consumeNode();
            budget.enterUid(uid.value());
            try {
                return unwrapStringWrapper(objects, requireDictionary(value, label), label, budget);
            } finally {
                budget.exitUid(uid.value());
            }
        }
        throw new IllegalArgumentException(label + " is not a string");
    }

    private static String unwrapStringWrapper(
            List<Object> objects, Map<String, Object> dictionary, String label, DecodeBudget budget) {
        requireClass(objects, dictionary.get("$class"), NSSTRING_CLASSES, "NSString");
        if (dictionary.size() != 2 || !dictionary.containsKey("NS.string")) {
            throw new IllegalArgumentException(label + " NSString wrapper is invalid");
        }
        Object raw = dictionary.get("NS.string");
        if (raw instanceof AppleBinaryPropertyList.Uid rawUid) {
            budget.enterUid(rawUid.value());
            try {
                raw = resolveObject(objects, rawUid, label);
            } finally {
                budget.exitUid(rawUid.value());
            }
        }
        if (raw instanceof String s) {
            return s;
        }
        throw new IllegalArgumentException(label + " NSString wrapper value is invalid");
    }

    private static byte[] requireDataObject(
            List<Object> objects, Object reference, String label, DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, label);
        Object value = resolveObject(objects, uid, label);
        if (value instanceof byte[] bytes) {
            budget.consumeBytes(bytes.length);
            return bytes.clone();
        }
        if (value instanceof Map<?, ?>) {
            budget.consumeNode();
            budget.enterUid(uid.value());
            try {
                return unwrapDataWrapper(objects, requireDictionary(value, label), label, budget);
            } finally {
                budget.exitUid(uid.value());
            }
        }
        throw new IllegalArgumentException(label + " is not data");
    }

    private static byte[] unwrapDataWrapper(
            List<Object> objects, Map<String, Object> dictionary, String label, DecodeBudget budget) {
        requireClass(objects, dictionary.get("$class"), NSDATA_CLASSES, "NSData");
        if (dictionary.size() != 2 || !dictionary.containsKey("NS.data")) {
            throw new IllegalArgumentException(label + " NSData wrapper is invalid");
        }
        Object raw = dictionary.get("NS.data");
        if (raw instanceof AppleBinaryPropertyList.Uid rawUid) {
            budget.enterUid(rawUid.value());
            try {
                raw = resolveObject(objects, rawUid, label);
            } finally {
                budget.exitUid(rawUid.value());
            }
        }
        if (raw instanceof byte[] bytes) {
            budget.consumeBytes(bytes.length);
            return bytes.clone();
        }
        throw new IllegalArgumentException(label + " NSData wrapper value is invalid");
    }

    private static double requireNumberObject(List<Object> objects, Object reference, String label) {
        Object value = resolveObject(objects, reference, label);
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue())) {
            throw new IllegalArgumentException(label + " is not a finite number");
        }
        return n.doubleValue();
    }

    private static long requireIntegralObject(List<Object> objects, Object reference, String label) {
        Object value = resolveObject(objects, reference, label);
        if (!(value instanceof Long l)) {
            throw new IllegalArgumentException(label + " is not an integer");
        }
        return l;
    }

    private static long requireIntegralScalar(Object value, String label) {
        if (!(value instanceof Long l)) {
            throw new IllegalArgumentException(label + " is not an integer");
        }
        return l;
    }

    private static Map<String, Object> requireObjectDictionary(
            List<Object> objects, Object reference, String label) {
        return requireDictionary(resolveObject(objects, reference, label), label);
    }

    private static Object resolveObject(List<Object> objects, Object reference, String label) {
        AppleBinaryPropertyList.Uid uid = requireUid(reference, label);
        int index = requireObjectIndex(objects, uid, label);
        if (index == 0) {
            throw new IllegalArgumentException(label + " is null");
        }
        Object resolved = objects.get(index);
        if (resolved instanceof AppleBinaryPropertyList.Uid) {
            throw new IllegalArgumentException(label + " is an indirect UID reference");
        }
        return resolved;
    }

    private static int requireObjectIndex(
            List<Object> objects, AppleBinaryPropertyList.Uid uid, String label) {
        int index = uid.value();
        if (index < 0 || index >= objects.size()) {
            throw new IllegalArgumentException(label + " points outside the object table");
        }
        return index;
    }

    private static AppleBinaryPropertyList.Uid requireUid(Object value, String label) {
        if (!(value instanceof AppleBinaryPropertyList.Uid uid)) {
            throw new IllegalArgumentException(label + " is not a UID reference");
        }
        return uid;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireDictionary(Object value, String label) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(label + " is not a dictionary");
        }
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                throw new IllegalArgumentException(label + " contains a non-string key");
            }
        }
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> requireList(Object value, String label) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(label + " is not an array");
        }
        return (List<Object>) list;
    }

    private static Map<String, String> validatedHeaderMap(
            Map<String, String> source, boolean allowShadowMetadata) {
        if (source == null || source.size() > MAX_HEADERS) {
            throw new IllegalArgumentException("Header map size is invalid");
        }
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        Set<String> caseFolded = new HashSet<>();
        int totalLength = 0;
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (!allowShadowMetadata && SHADOWED_HEADER_ARRAYS.equals(key)) {
                throw new IllegalArgumentException("Reserved CFNetwork header metadata is forbidden");
            }
            validateHeaderComponent(key, true, "header name");
            validateHeaderComponent(value, false, "header value");
            String folded = key.toLowerCase(Locale.ROOT);
            if (!caseFolded.add(folded)) {
                throw new IllegalArgumentException("Headers contain a duplicate name");
            }
            totalLength = Math.addExact(totalLength, Math.addExact(key.length(), value.length()));
            if (totalLength > MAX_TOTAL_HEADER_LENGTH) {
                throw new IllegalArgumentException("Headers exceed maximum total size");
            }
            result.put(key, value);
        }
        return Collections.unmodifiableMap(result);
    }

    private static List<Map.Entry<String, String>> sortedEntries(Map<String, String> map) {
        List<Map.Entry<String, String>> list = new ArrayList<>(map.entrySet());
        list.sort(Comparator.comparing(Map.Entry<String, String>::getKey, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Map.Entry::getKey));
        return list;
    }

    private static Map<String, String> effectiveResponseHeaders(ArchivedHttpResponse response) {
        if (response.textEncodingName() == null || response.textEncodingName().isEmpty()) {
            return response.headers();
        }
        String existingKey = null;
        String existingValue = null;
        for (Map.Entry<String, String> entry : response.headers().entrySet()) {
            if ("Content-Type".equalsIgnoreCase(entry.getKey())) {
                existingKey = entry.getKey();
                existingValue = entry.getValue();
                break;
            }
        }
        if (existingValue != null && extractCharset(existingValue) != null) {
            return response.headers();
        }
        LinkedHashMap<String, String> updated = new LinkedHashMap<>(response.headers());
        if (existingKey != null) {
            updated.put(existingKey, existingValue + "; charset=" + response.textEncodingName());
        } else {
            String baseMime = response.mimeType() != null && !response.mimeType().isEmpty()
                    ? response.mimeType()
                    : "application/octet-stream";
            updated.put("Content-Type", baseMime + "; charset=" + response.textEncodingName());
        }
        return validatedHeaderMap(updated, false);
    }

    private static Map<String, String> buildSafeErrorUserInfo(
            String localizedDescription, String failingUrl) {
        LinkedHashMap<String, String> entries = new LinkedHashMap<>();
        if (localizedDescription != null && !localizedDescription.isEmpty()) {
            validateSafeString(localizedDescription, MAX_TEXT_LENGTH, "error description");
            entries.put(ERROR_USER_INFO_LOCALIZED_DESCRIPTION_KEY, localizedDescription);
        }
        if (failingUrl != null && !failingUrl.isEmpty()) {
            validateSafeHeaderValue(failingUrl, "failing URL");
            entries.put(ERROR_USER_INFO_FAILING_URL_STRING_KEY, failingUrl);
        }
        return entries;
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static long parseContentLengthHeader(Map<String, String> headers) {
        String raw = findHeaderIgnoreCase(headers, "Content-Length");
        if (raw == null) {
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
        return base.isEmpty() ? null : base;
    }

    private static String extractCharset(String contentType) {
        String[] parts = contentType.split(";");
        for (int i = 1; i < parts.length; i++) {
            String param = parts[i].trim();
            int eq = param.indexOf('=');
            if (eq > 0 && "charset".equalsIgnoreCase(param.substring(0, eq).trim())) {
                String value = param.substring(eq + 1).trim();
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1).trim();
                }
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    private static void validateHttpUri(URI uri, String label) {
        if (uri == null || !uri.isAbsolute()) {
            throw new IllegalArgumentException(label + " must be an absolute URI");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(label + " scheme must be http or https");
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new IllegalArgumentException(label + " must contain a host");
        }
        String ascii = uri.toASCIIString();
        if (ascii.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException(label + " exceeds maximum length");
        }
        validateNoControlChars(ascii, label);
    }

    private static void validateShadowedHeaderMetadata(String value) {
        if (value == null
                || value.isEmpty()
                || value.length() > MAX_HEADER_COMPONENT_LENGTH
                || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Shadowed CFNetwork header metadata is invalid");
        }
    }

    private static void validateHeaderComponent(String value, boolean name, String label) {
        if (value == null
                || (name && value.isEmpty())
                || value.length() > MAX_HEADER_COMPONENT_LENGTH) {
            throw new IllegalArgumentException(label + " is invalid");
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (name) {
                if (!isHeaderTokenCharacter(ch)) {
                    throw new IllegalArgumentException(label + " contains a forbidden character");
                }
            } else if (ch == '\r' || ch == '\n' || ch == '\0' || (ch < 0x20 && ch != '\t')) {
                throw new IllegalArgumentException(label + " contains a forbidden character");
            }
        }
    }

    private static void validateSafeHeaderValue(String value, String label) {
        if (value == null || value.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException(label + " is invalid");
        }
        validateNoControlChars(value, label);
    }

    private static void validateSafeString(String value, int maxLength, String label) {
        if (value == null || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(label + " is invalid");
        }
    }

    private static void validateNoControlChars(String value, String label) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\0' || (ch < 0x20 && ch != '\t')) {
                throw new IllegalArgumentException(label + " contains control characters");
            }
        }
    }

    private static boolean isHeaderTokenCharacter(char ch) {
        if ((ch >= '0' && ch <= '9')
                || (ch >= 'A' && ch <= 'Z')
                || (ch >= 'a' && ch <= 'z')) {
            return true;
        }
        return switch (ch) {
            case '!', '#', '$', '%', '&', '\'', '*', '+', '-', '.', '^',
                    '_', '`', '|', '~' -> true;
            default -> false;
        };
    }

    private static String protoPropKey(int index) {
        return "__nsurlrequest_proto_prop_obj_" + index;
    }

    private static double currentCocoaTime() {
        return (System.currentTimeMillis() - COCOA_EPOCH_MS) / 1000.0;
    }

    private record HttpRequestIndices(boolean hasHttpFields, int methodIndex, int headersIndex, int bodyIndex) {
        static final HttpRequestIndices NONE = new HttpRequestIndices(false, -1, -1, -1);
    }

    private record Archive(List<Object> objects, AppleBinaryPropertyList.Uid topReference) {
    }

    private static final class ArchiveBudgetException extends IllegalArgumentException {
        ArchiveBudgetException(String message) {
            super(message);
        }
    }

    private static final class DecodeBudget {
        private final Set<Integer> activeUids = new HashSet<>();
        private int remainingNodes = MAX_DECODE_NODES;
        private int remainingBytes = MAX_BODY_BYTES;

        void enterUid(int uid) {
            if (!activeUids.add(uid)) {
                throw new ArchiveBudgetException("Archived object graph contains a UID cycle");
            }
        }

        void exitUid(int uid) {
            activeUids.remove(uid);
        }

        void consumeNode() {
            if (--remainingNodes < 0) {
                throw new ArchiveBudgetException("Archived object graph exceeds node budget");
            }
        }

        void consumeBytes(int byteCount) {
            if (byteCount < 0 || byteCount > remainingBytes) {
                throw new ArchiveBudgetException("Archived object graph exceeds byte budget");
            }
            remainingBytes -= byteCount;
        }
    }
}
