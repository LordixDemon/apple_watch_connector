package dev.applewatchandroid.bridge;

import java.math.BigInteger;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Reusable bounded {@code NSKeyedArchiver} ({@code bplist00}) builder and decoder.
 *
 * <p>Strictly data-only: never instantiates Objective-C classes named in an archive,
 * validates every class descriptor and UID graph edge, and enforces node/byte budgets.
 * Strictly Android API 33 compatible.</p>
 */
final class KeyedArchiverCodec {
    static final String ARCHIVER = "NSKeyedArchiver";
    static final long KEYED_ARCHIVE_VERSION = 100000L;
    static final String ROOT_KEY = "root";

    static final Set<String> DICTIONARY_CLASSES = Set.of("NSDictionary", "NSMutableDictionary");
    static final Set<String> ARRAY_CLASSES = Set.of("NSArray", "NSMutableArray");
    static final Set<String> SET_CLASSES = Set.of("NSSet", "NSMutableSet");
    static final Set<String> NSNULL_CLASSES = Set.of("NSNull");
    static final Set<String> NSSTRING_CLASSES = Set.of("NSString", "NSMutableString");
    static final Set<String> NSDATA_CLASSES = Set.of("NSData", "NSMutableData");
    static final Set<String> NSERROR_CLASSES = Set.of("NSError", "NSURLError");
    private static final int MAX_ERROR_DOMAIN_LEN = 128;

    static final int MAX_ARCHIVE_BYTES = 1024 * 1024;
    static final int MAX_BODY_BYTES = 768 * 1024;
    static final int MAX_GRAPH_DEPTH = 8;
    static final int MAX_DECODE_NODES = 1024;

    private static final int DEFAULT_MAX_PLIST_OBJECTS = 8192;

    private KeyedArchiverCodec() {
    }

    static final class Archive {
        final List<Object> objects;
        final AppleBinaryPropertyList.Uid topReference;

        Archive(List<Object> objects, AppleBinaryPropertyList.Uid topReference) {
            this.objects = Objects.requireNonNull(objects, "NSKeyedArchiver objects absent");
            this.topReference = Objects.requireNonNull(topReference, "NSKeyedArchiver top reference absent");
        }

        List<Object> objects() {
            return objects;
        }

        AppleBinaryPropertyList.Uid topReference() {
            return topReference;
        }

        void wipeByteArrays() {
            BoundedXmlPlistParser.wipeDecodedGraph(objects);
        }
    }

    static final class ArchiveBudgetException extends IllegalArgumentException {
        ArchiveBudgetException(String message) {
            super(message);
        }
    }

    static final class DecodeBudget {
        private final Set<Integer> activeUids = new HashSet<>();
        private int remainingNodes;
        private int remainingBytes;

        DecodeBudget() {
            this(MAX_DECODE_NODES, MAX_BODY_BYTES);
        }

        DecodeBudget(int maxNodes, int maxBytes) {
            if (maxNodes < 0 || maxBytes < 0) {
                throw new IllegalArgumentException("Invalid archive decode budget");
            }
            this.remainingNodes = maxNodes;
            this.remainingBytes = maxBytes;
        }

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

    static final class Builder implements AutoCloseable {
        private final List<Object> objects = new ArrayList<>();
        private final Map<String, AppleBinaryPropertyList.Uid> classCache = new HashMap<>();
        private AppleBinaryPropertyList.Uid nsNullUid;
        private boolean wiped;

        Builder() {
            objects.add("$null");
        }

        private void requireOpen() {
            if (wiped) {
                throw new IllegalStateException("KeyedArchiverCodec.Builder is closed");
            }
        }

        AppleBinaryPropertyList.Uid nullUid() {
            requireOpen();
            return new AppleBinaryPropertyList.Uid(0);
        }

        AppleBinaryPropertyList.Uid reserve() {
            requireOpen();
            int index = objects.size();
            objects.add(null);
            return new AppleBinaryPropertyList.Uid(index);
        }

        void set(AppleBinaryPropertyList.Uid uid, Object value) {
            requireOpen();
            objects.set(uid.value(), value);
        }

        AppleBinaryPropertyList.Uid add(Object value) {
            requireOpen();
            int index = objects.size();
            objects.add(value);
            return new AppleBinaryPropertyList.Uid(index);
        }

        AppleBinaryPropertyList.Uid addSecretUtf8(byte[] utf8) {
            requireOpen();
            return add(new AppleBinaryPropertyList.WipeableUtf8String(utf8));
        }

        AppleBinaryPropertyList.Uid addClass(String className, List<String> classes) {
            requireOpen();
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

        AppleBinaryPropertyList.Uid addUrl(URI uri) {
            requireOpen();
            AppleBinaryPropertyList.Uid uid = reserve();
            AppleBinaryPropertyList.Uid relativeUid = add(uri.toASCIIString());
            AppleBinaryPropertyList.Uid classUid = addClass("NSURL", List.of("NSURL", "NSObject"));
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("NS.base", nullUid());
            map.put("NS.relative", relativeUid);
            map.put("$class", classUid);
            set(uid, map);
            return uid;
        }

        AppleBinaryPropertyList.Uid addUuid(UUID uuid) {
            requireOpen();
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
            requireOpen();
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

        AppleBinaryPropertyList.Uid addObjectDictionary(Map<String, Object> source, boolean mutable) {
            requireOpen();
            List<Map.Entry<String, Object>> entries = sortedEntries(source);
            AppleBinaryPropertyList.Uid uid = reserve();
            List<Object> keyRefs = new ArrayList<>(entries.size());
            List<Object> valueRefs = new ArrayList<>(entries.size());
            for (Map.Entry<String, Object> entry : entries) {
                keyRefs.add(add(entry.getKey()));
            }
            for (Map.Entry<String, Object> entry : entries) {
                Object value = entry.getValue();
                if (value == null) {
                    valueRefs.add(nullUid());
                } else if (value instanceof AppleBinaryPropertyList.Uid existingUid) {
                    valueRefs.add(existingUid);
                } else {
                    valueRefs.add(add(value));
                }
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

        AppleBinaryPropertyList.Uid addSet(List<Object> elements, boolean mutable) {
            requireOpen();
            Objects.requireNonNull(elements, "NSSet elements absent");
            AppleBinaryPropertyList.Uid uid = reserve();
            List<Object> refs = new ArrayList<>(elements.size());
            for (int i = 0; i < elements.size(); i++) {
                Object element = elements.get(i);
                if (element == null) {
                    refs.add(nullUid());
                } else if (element instanceof AppleBinaryPropertyList.Uid existingUid) {
                    refs.add(existingUid);
                } else {
                    refs.add(add(element));
                }
            }
            AppleBinaryPropertyList.Uid classUid = mutable
                    ? addClass("NSMutableSet", List.of("NSMutableSet", "NSSet", "NSObject"))
                    : addClass("NSSet", List.of("NSSet", "NSObject"));
            LinkedHashMap<String, Object> setMap = new LinkedHashMap<>();
            setMap.put("NS.objects", refs);
            setMap.put("$class", classUid);
            set(uid, setMap);
            return uid;
        }

        AppleBinaryPropertyList.Uid addArray(List<Object> elements, boolean mutable) {
            requireOpen();
            Objects.requireNonNull(elements, "NSArray elements absent");
            AppleBinaryPropertyList.Uid uid = reserve();
            List<Object> refs = new ArrayList<>(elements.size());
            for (int i = 0; i < elements.size(); i++) {
                Object element = elements.get(i);
                if (element == null) {
                    refs.add(nullUid());
                } else if (element instanceof AppleBinaryPropertyList.Uid existingUid) {
                    refs.add(existingUid);
                } else {
                    refs.add(add(element));
                }
            }
            AppleBinaryPropertyList.Uid classUid = mutable
                    ? addClass("NSMutableArray", List.of("NSMutableArray", "NSArray", "NSObject"))
                    : addClass("NSArray", List.of("NSArray", "NSObject"));
            LinkedHashMap<String, Object> arrayMap = new LinkedHashMap<>();
            arrayMap.put("NS.objects", refs);
            arrayMap.put("$class", classUid);
            set(uid, arrayMap);
            return uid;
        }

        AppleBinaryPropertyList.Uid addNsNull() {
            requireOpen();
            if (nsNullUid != null) {
                return nsNullUid;
            }
            AppleBinaryPropertyList.Uid uid = reserve();
            AppleBinaryPropertyList.Uid classUid = addClass("NSNull", List.of("NSNull", "NSObject"));
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("$class", classUid);
            set(uid, map);
            nsNullUid = uid;
            return uid;
        }

        AppleBinaryPropertyList.Uid addError(String domain, long code, Map<String, Object> userInfo) {
            requireOpen();
            if (domain == null || domain.isEmpty()) {
                throw new IllegalArgumentException("NSError domain is absent");
            }
            AppleBinaryPropertyList.Uid uid = reserve();
            AppleBinaryPropertyList.Uid domainUid = add(domain);
            AppleBinaryPropertyList.Uid userInfoUid = (userInfo == null || userInfo.isEmpty())
                    ? nullUid()
                    : addObjectDictionary(userInfo, false);
            AppleBinaryPropertyList.Uid classUid = addClass("NSError", List.of("NSError", "NSObject"));
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("NSCode", Long.valueOf(code));
            map.put("NSDomain", domainUid);
            map.put("NSUserInfo", userInfoUid);
            map.put("$class", classUid);
            set(uid, map);
            return uid;
        }

        AppleBinaryPropertyList.Uid addDate(double cocoaTime) {
            requireOpen();
            if (!Double.isFinite(cocoaTime)) {
                throw new IllegalArgumentException("NSDate time is not finite");
            }
            AppleBinaryPropertyList.Uid uid = reserve();
            AppleBinaryPropertyList.Uid classUid = addClass("NSDate", List.of("NSDate", "NSObject"));
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            map.put("NS.time", Double.valueOf(cocoaTime));
            map.put("$class", classUid);
            set(uid, map);
            return uid;
        }

        byte[] finish(AppleBinaryPropertyList.Uid rootUid) {
            requireOpen();
            return AppleBinaryPropertyList.encode(buildArchiveRoot(rootUid));
        }

        byte[] finishBounded(AppleBinaryPropertyList.Uid rootUid, int maxBytes) {
            requireOpen();
            return AppleBinaryPropertyList.encodeBounded(buildArchiveRoot(rootUid), maxBytes);
        }

        void wipe() {
            wiped = true;
            nsNullUid = null;
            IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
            ArrayDeque<Object> stack = new ArrayDeque<>();
            stack.push(objects);
            while (!stack.isEmpty()) {
                Object cur = stack.pop();
                if (cur instanceof byte[] bytes) {
                    Arrays.fill(bytes, (byte) 0);
                } else if (cur instanceof AppleBinaryPropertyList.WipeableUtf8String secretString) {
                    secretString.destroy();
                } else if (cur instanceof Map<?, ?> map) {
                    if (visited.put(map, Boolean.TRUE) == null) {
                        for (Map.Entry<?, ?> entry : map.entrySet()) {
                            if (entry.getKey() != null) {
                                stack.push(entry.getKey());
                            }
                            if (entry.getValue() != null) {
                                stack.push(entry.getValue());
                            }
                        }
                    }
                } else if (cur instanceof List<?> list) {
                    if (visited.put(list, Boolean.TRUE) == null) {
                        for (int i = 0; i < list.size(); i++) {
                            Object item = list.get(i);
                            if (item != null) {
                                stack.push(item);
                            }
                        }
                    }
                }
            }
            objects.clear();
            classCache.clear();
        }

        @Override
        public void close() {
            wipe();
        }

        private Map<String, Object> buildArchiveRoot(AppleBinaryPropertyList.Uid rootUid) {
            Objects.requireNonNull(rootUid, "NSKeyedArchiver root UID absent");
            LinkedHashMap<String, Object> top = new LinkedHashMap<>();
            top.put(ROOT_KEY, rootUid);
            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("$version", Long.valueOf(KEYED_ARCHIVE_VERSION));
            root.put("$archiver", ARCHIVER);
            root.put("$top", top);
            root.put("$objects", objects);
            return root;
        }

        private static <V> List<Map.Entry<String, V>> sortedEntries(Map<String, V> map) {
            List<Map.Entry<String, V>> list = new ArrayList<>(map.entrySet());
            list.sort(Comparator.comparing(Map.Entry<String, V>::getKey, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(Map.Entry::getKey));
            return list;
        }
    }

    static Archive decodeArchive(byte[] encoded) {
        return decodeArchive(encoded, MAX_ARCHIVE_BYTES, DEFAULT_MAX_PLIST_OBJECTS, false);
    }

    static Archive decodeArchive(byte[] encoded, int maxBytes) {
        return decodeArchive(encoded, maxBytes, DEFAULT_MAX_PLIST_OBJECTS, false);
    }

    static Archive decodeArchive(byte[] encoded, int maxBytes, int maxObjects, boolean allowWideIntegers) {
        if (encoded == null || encoded.length == 0 || maxBytes <= 0 || encoded.length > maxBytes) {
            throw new IllegalArgumentException("Keyed archive length is invalid");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(
                encoded, maxBytes, maxObjects, allowWideIntegers);
        try {
            Map<String, Object> root = requireDictionary(decoded, "keyed archive root");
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
            AppleBinaryPropertyList.Uid topReference = requireUid(
                    top.get(ROOT_KEY), "NSKeyedArchiver top reference");
            requireObjectIndex(objects, topReference, "NSKeyedArchiver top reference");
            return new Archive(objects, topReference);
        } catch (RuntimeException | Error failure) {
            BoundedXmlPlistParser.wipeDecodedGraph(decoded);
            throw failure;
        }
    }

    static boolean isNullReference(List<Object> objects, Object reference) {
        if (reference == null) {
            return true;
        }
        if (reference instanceof AppleBinaryPropertyList.Uid uid) {
            requireObjectIndex(objects, uid, "object reference");
            return uid.value() == 0 || "$null".equals(objects.get(uid.value()));
        }
        return "$null".equals(reference);
    }

    static boolean isNsNullObject(List<Object> objects, Object value) {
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
        requireClass(objects, classRef, NSNULL_CLASSES, "NSNull");
        if (map.size() != 1) {
            throw new IllegalArgumentException("Archived NSNull object has unexpected keys");
        }
        return true;
    }

    static String readClassName(List<Object> objects, Object classRef) {
        Map<String, Object> descriptor = requireObjectDictionary(objects, classRef, "class descriptor");
        if (!(descriptor.get("$classname") instanceof String className)) {
            throw new IllegalArgumentException("NSKeyedArchiver class descriptor is missing classname");
        }
        return className;
    }

    static void requireClass(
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

    static void requireExactClass(List<Object> objects, Object reference, String className) {
        if (className == null || className.isEmpty()) {
            throw new IllegalArgumentException("Expected class name is absent");
        }
        Map<String, Object> descriptor = requireObjectDictionary(objects, reference, "class descriptor");
        if (descriptor.size() != 2 || !className.equals(descriptor.get("$classname"))) {
            throw new IllegalArgumentException("NSKeyedArchiver class descriptor is invalid");
        }
        List<Object> classes = requireList(descriptor.get("$classes"), "class hierarchy");
        if (classes.isEmpty() || !className.equals(classes.get(0)) || !classes.contains("NSObject")) {
            throw new IllegalArgumentException("NSKeyedArchiver class hierarchy is invalid");
        }
        for (Object item : classes) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException("NSKeyedArchiver class hierarchy is malformed");
            }
        }
    }

    static String optionalStringField(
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

    static String requireStringObject(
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

    static String unwrapStringWrapper(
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

    static byte[] requireDataObject(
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

    static byte[] unwrapDataWrapper(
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

    static double requireNumberObject(List<Object> objects, Object reference, String label) {
        Object value = resolveObject(objects, reference, label);
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue())) {
            throw new IllegalArgumentException(label + " is not a finite number");
        }
        return n.doubleValue();
    }

    static long requireIntegralObject(List<Object> objects, Object reference, String label) {
        Object value = resolveObject(objects, reference, label);
        if (!(value instanceof Long l)) {
            throw new IllegalArgumentException(label + " is not an integer");
        }
        return l;
    }

    static long requireIntegralScalar(Object value, String label) {
        if (!(value instanceof Long l)) {
            throw new IllegalArgumentException(label + " is not an integer");
        }
        return l;
    }

    static Boolean optionalBooleanField(List<Object> objects, Object valueOrUid, String label) {
        if (valueOrUid == null || isNullReference(objects, valueOrUid)) {
            return null;
        }
        Object resolved = valueOrUid instanceof AppleBinaryPropertyList.Uid
                ? resolveObject(objects, valueOrUid, label)
                : valueOrUid;
        if (isNsNullObject(objects, resolved)) {
            return null;
        }
        if (resolved instanceof Boolean flag) {
            return flag;
        }
        throw new IllegalArgumentException(label + " is not a boolean");
    }

    static Map<String, Object> decodeKeyedDictionary(
            List<Object> objects,
            Object ref,
            String label,
            DecodeBudget budget) {
        AppleBinaryPropertyList.Uid uid = requireUid(ref, label);
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> dictObj = requireObjectDictionary(objects, uid, label);
            requireClass(objects, dictObj.get("$class"), DICTIONARY_CLASSES, "NSDictionary");
            List<Object> keys = requireList(dictObj.get("NS.keys"), label + " keys");
            List<Object> values = requireList(dictObj.get("NS.objects"), label + " values");
            if (keys.size() != values.size()) {
                throw new IllegalArgumentException(label + " key/value count mismatch");
            }
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            for (int i = 0; i < keys.size(); i++) {
                budget.consumeNode();
                String key = requireStringObject(objects, keys.get(i), label + " key", budget);
                AppleBinaryPropertyList.Uid valueUid = requireUid(values.get(i), label + " value");
                requireObjectIndex(objects, valueUid, label + " value");
                if (result.containsKey(key)) {
                    throw new IllegalArgumentException(label + " duplicate key");
                }
                result.put(key, valueUid);
            }
            return result;
        } finally {
            budget.exitUid(uid.value());
        }
    }

    record ErrorInfo(String domain, Long code) { }

    static ErrorInfo decodeSanitizedError(
            List<Object> objects,
            Object ref,
            DecodeBudget budget) {
        if (ref == null || isNullReference(objects, ref)) {
            return null;
        }
        AppleBinaryPropertyList.Uid uid = requireUid(ref, "NSError");
        Object resolved = resolveObject(objects, uid, "NSError");
        if (isNsNullObject(objects, resolved)) {
            return null;
        }
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> errMap = requireDictionary(resolved, "NSError");
            requireClass(objects, errMap.get("$class"), NSERROR_CLASSES, "NSError");
            Long code = optionalIntegralField(objects, errMap.get("NSCode"), "NSError code");
            String domain = optionalStringField(objects, errMap, "NSDomain", "NSError domain", budget);
            if (domain != null && !isSafeErrorDomain(domain)) {
                throw new IllegalArgumentException("NSError domain is invalid");
            }
            return new ErrorInfo(domain, code);
        } finally {
            budget.exitUid(uid.value());
        }
    }

    static boolean isSafeErrorDomain(String domain) {
        if (domain == null || domain.isEmpty() || domain.length() > MAX_ERROR_DOMAIN_LEN) {
            return false;
        }
        for (int i = 0; i < domain.length(); i++) {
            char c = domain.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    static Long optionalIntegralField(List<Object> objects, Object valueOrUid, String label) {
        if (valueOrUid == null || isNullReference(objects, valueOrUid)) {
            return null;
        }
        Object resolved = valueOrUid instanceof AppleBinaryPropertyList.Uid
                ? resolveObject(objects, valueOrUid, label)
                : valueOrUid;
        if (isNsNullObject(objects, resolved)) {
            return null;
        }
        if (resolved instanceof Long l) {
            return l;
        }
        throw new IllegalArgumentException(label + " is not an integer");
    }

    static long requireUnsigned64(List<Object> objects, Object valueOrUid, String label) {
        if (valueOrUid == null || isNullReference(objects, valueOrUid)) {
            throw new IllegalArgumentException(label + " is absent");
        }
        Object resolved = valueOrUid instanceof AppleBinaryPropertyList.Uid
                ? resolveObject(objects, valueOrUid, label)
                : valueOrUid;
        if (resolved instanceof Long l) {
            return l;
        }
        if (resolved instanceof BigInteger bi) {
            if (bi.signum() < 0 || bi.bitLength() > 64) {
                throw new IllegalArgumentException(label + " is out of unsigned 64-bit range");
            }
            return bi.longValue();
        }
        throw new IllegalArgumentException(label + " is not an unsigned 64-bit integer");
    }

    static Map<String, Object> requireObjectDictionary(
            List<Object> objects, Object reference, String label) {
        return requireDictionary(resolveObject(objects, reference, label), label);
    }

    static Object resolveObject(List<Object> objects, Object reference, String label) {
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

    static int requireObjectIndex(
            List<Object> objects, AppleBinaryPropertyList.Uid uid, String label) {
        int index = uid.value();
        if (index < 0 || index >= objects.size()) {
            throw new IllegalArgumentException(label + " points outside the object table");
        }
        return index;
    }

    static AppleBinaryPropertyList.Uid requireUid(Object value, String label) {
        if (!(value instanceof AppleBinaryPropertyList.Uid uid)) {
            throw new IllegalArgumentException(label + " is not a UID reference");
        }
        return uid;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> requireDictionary(Object value, String label) {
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
    static List<Object> requireList(Object value, String label) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(label + " is not an array");
        }
        return (List<Object>) list;
    }
}
