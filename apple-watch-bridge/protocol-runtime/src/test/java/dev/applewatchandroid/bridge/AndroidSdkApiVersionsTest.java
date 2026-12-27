package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.junit.Assume;
import org.junit.Test;
import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Verifies every compiled production {@code .class} in {@code :core} and {@code :protocol-runtime}
 * against the installed Android SDK's {@code api-versions.xml} (v2/v3/v4) for {@code minSdk = 33}.
 *
 * <p>Unlike regex-based scanners, this parses XML properly, compares dotted v4 versions
 * ({@code 36.1}, {@code 37.0}, {@code 37.1}) numerically without falling back to API 1, handles
 * {@code sdks=}-only entries, respects {@code since}/{@code removed} on {@code <extends>} and
 * {@code <implements>}, allowlists D8-desugared Java 17 runtime symbols and API-1
 * {@code AbstractStringBuilder} methods omitted from {@code api-versions.xml}, and walks app
 * superclass/interface hierarchies to catch inherited API 34+ platform members.</p>
 */
public final class AndroidSdkApiVersionsTest {
    private static final ApiVersion MIN_SDK = new ApiVersion(33, 0);

    private static final String[] PLATFORM_PREFIXES = {
        "java/", "javax/", "android/", "dalvik/", "org/json/", "org/xml/", "org/w3c/"
    };

    /** Symbols rewritten by D8 desugaring for Java 17 records, lambdas, and string concat. */
    private static final Set<String> D8_DESUGARED_SYMBOLS = Set.of(
            "java/lang/Record",
            "java/lang/runtime/ObjectMethods",
            "java/lang/invoke/LambdaMetafactory",
            "java/lang/invoke/StringConcatFactory");

    /** Signature-polymorphic owners whose call-site descriptors are generated per invocation. */
    private static final Set<String> POLYMORPHIC_METHOD_OWNERS = Set.of(
            "java/lang/invoke/MethodHandle",
            "java/lang/invoke/VarHandle");

    /**
     * Public API-1 methods inherited by {@code StringBuilder} and {@code StringBuffer} from
     * package-private {@code java.lang.AbstractStringBuilder} (omitted by metalava in
     * {@code api-versions.xml}, while API 34+ methods like {@code compareTo}, {@code isEmpty},
     * and {@code repeat} remain checked strictly).
     */
    private static final Set<String> ABSTRACT_STRING_BUILDER_API1_METHODS = Set.of(
            "capacity()I",
            "ensureCapacity(I)V",
            "trimToSize()V",
            "setLength(I)V",
            "codePointAt(I)I",
            "codePointBefore(I)I",
            "codePointCount(II)I",
            "offsetByCodePoints(II)I",
            "getChars(II[CI)V",
            "setCharAt(IC)V",
            "substring(I)Ljava/lang/String;",
            "substring(II)Ljava/lang/String;",
            "indexOf(Ljava/lang/String;)I",
            "indexOf(Ljava/lang/String;I)I",
            "lastIndexOf(Ljava/lang/String;)I",
            "lastIndexOf(Ljava/lang/String;I)I");

    private static final Pattern PLATFORM_DIR_PATTERN =
            Pattern.compile("^android-(\\d+)(?:\\.(\\d+))?$");
    private static final Pattern VERSION_PATTERN =
            Pattern.compile("^(\\d+)(?:\\.(\\d+))?$");

    @Test
    public void allCompiledCoreAndRuntimeClassesMatchAndroidMinSdk33() throws Exception {
        Path bridgeRoot = locateBridgeRoot();
        Path apiXml = locateApiVersionsXml(bridgeRoot);
        Assume.assumeTrue("Android SDK api-versions.xml not installed; skipping SDK database check",
                apiXml != null);

        ApiDatabase db = parseApiDatabase(apiXml);
        assertTrue("Parsed api-versions.xml must contain core classes",
                db.classes.containsKey("java/lang/Object")
                        && db.classes.containsKey("java/lang/StringBuilder"));

        Map<String, ClassInfo> appClasses = new TreeMap<>();
        int coreCount = loadCompiledClasses(bridgeRoot.resolve("core/build/classes/java/main"), appClasses);
        int runtimeCount = loadCompiledClasses(
                bridgeRoot.resolve("protocol-runtime/build/classes/java/main"), appClasses);
        assertTrue("Expected >= 100 compiled :core classes, found " + coreCount, coreCount >= 100);
        assertTrue("Expected >= 50 compiled :protocol-runtime classes, found " + runtimeCount, runtimeCount >= 50);

        List<String> violations = checkClasses(db, appClasses, MIN_SDK);
        assertTrue(
                "Found Android API > " + MIN_SDK + " violations against " + apiXml + ":\n"
                        + String.join("\n", violations),
                violations.isEmpty());
    }

    @Test
    public void parsesDottedV4VersionsAndRejectsMalformedVersions() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <api version="4">
                  <class name="java/lang/Object" since="1"/>
                  <class name="java/lang/String" since="1">
                    <extends name="java/lang/Object"/>
                    <method name="splitWithDelimiters(Ljava/lang/String;I)[Ljava/lang/String;" since="37.0"/>
                    <method name="futureMinor()V" since="36.1"/>
                    <method name="futurePatch()V" since="37.1"/>
                    <method name="strip()Ljava/lang/String;" since="33"/>
                  </class>
                </api>
                """;
        ApiDatabase db = parseApiDatabase(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        byte[] badDotted = buildSyntheticClass("com/example/BadDotted", "java/lang/Object", List.of(), cp -> {
            cp.addMethodref("java/lang/String", "splitWithDelimiters", "(Ljava/lang/String;I)[Ljava/lang/String;");
            cp.addMethodref("java/lang/String", "futureMinor", "()V");
            cp.addMethodref("java/lang/String", "futurePatch", "()V");
            cp.addMethodref("java/lang/String", "strip", "()Ljava/lang/String;");
        });
        Map<String, ClassInfo> app = Map.of("com/example/BadDotted", parseClassFile(badDotted));
        List<String> violations = checkClasses(db, app, MIN_SDK);
        assertEquals("Expected exactly 3 dotted-version violations, got: " + violations, 3, violations.size());
        assertTrue(violations.stream().anyMatch(v -> v.contains("splitWithDelimiters") && v.contains("since 37")));
        assertTrue(violations.stream().anyMatch(v -> v.contains("futureMinor") && v.contains("since 36.1")));
        assertTrue(violations.stream().anyMatch(v -> v.contains("futurePatch") && v.contains("since 37.1")));

        assertEquals(new ApiVersion(36, 1), parseVersion("36.1"));
        assertTrue(parseVersion("36.1").compareTo(MIN_SDK) > 0);
        boolean rejected = false;
        try {
            parseVersion("bad-version");
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        assertTrue("Malformed version must never silently fall back to 1", rejected);
    }

    @Test
    public void resolvesSdksOnlyAttributesSafely() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <api version="4">
                  <class name="java/lang/Object" since="1"/>
                  <class name="android/example/Ext" since="33">
                    <extends name="java/lang/Object"/>
                    <method name="base33()V" sdks="1000000:3,0:33"/>
                    <method name="base34()V" sdks="1000000:6,0:34"/>
                    <method name="base36Minor()V" sdks="1000000:16,0:36.1"/>
                    <method name="extensionOnly()V" sdks="1000000:6"/>
                  </class>
                </api>
                """;
        ApiDatabase db = parseApiDatabase(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        byte[] cls = buildSyntheticClass("com/example/ExtCaller", "java/lang/Object", List.of(), cp -> {
            cp.addMethodref("android/example/Ext", "base33", "()V");
            cp.addMethodref("android/example/Ext", "base34", "()V");
            cp.addMethodref("android/example/Ext", "base36Minor", "()V");
            cp.addMethodref("android/example/Ext", "extensionOnly", "()V");
        });
        List<String> violations = checkClasses(db, Map.of("com/example/ExtCaller", parseClassFile(cls)), MIN_SDK);
        assertEquals("Expected 3 violations (base34, base36Minor, extensionOnly), got: " + violations,
                3, violations.size());
        assertFalse(violations.stream().anyMatch(v -> v.contains("base33")));
        assertTrue(violations.stream().anyMatch(v -> v.contains("base34") && v.contains("34")));
        assertTrue(violations.stream().anyMatch(v -> v.contains("base36Minor") && v.contains("36.1")));
        assertTrue(violations.stream().anyMatch(v -> v.contains("extensionOnly")));
    }

    @Test
    public void respectsSinceOnImplementsAndAllowsAbstractStringBuilderMethods() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <api version="4">
                  <class name="java/lang/Object" since="1">
                    <method name="toString()Ljava/lang/String;"/>
                  </class>
                  <class name="java/lang/CharSequence" since="1">
                    <extends name="java/lang/Object"/>
                    <method name="length()I"/>
                    <method name="isEmpty()Z" since="35"/>
                  </class>
                  <class name="java/lang/Comparable" since="1">
                    <extends name="java/lang/Object"/>
                    <method name="compareTo(Ljava/lang/Object;)I"/>
                  </class>
                  <class name="java/lang/StringBuilder" since="1">
                    <extends name="java/lang/Object"/>
                    <implements name="java/lang/CharSequence"/>
                    <implements name="java/lang/Comparable" since="34"/>
                    <method name="compareTo(Ljava/lang/StringBuilder;)I" since="34"/>
                    <method name="repeat(II)Ljava/lang/StringBuilder;" since="37.0"/>
                  </class>
                </api>
                """;
        ApiDatabase db = parseApiDatabase(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        byte[] safe = buildSyntheticClass("com/example/SafeSb", "java/lang/Object", List.of(), cp -> {
            cp.addMethodref("java/lang/StringBuilder", "substring", "(II)Ljava/lang/String;");
            cp.addMethodref("java/lang/StringBuilder", "setLength", "(I)V");
            cp.addMethodref("java/lang/StringBuilder", "length", "()I");
            cp.addMethodref("java/lang/StringBuilder", "toString", "()Ljava/lang/String;");
        });
        assertTrue("Safe StringBuilder methods must pass",
                checkClasses(db, Map.of("com/example/SafeSb", parseClassFile(safe)), MIN_SDK).isEmpty());

        byte[] unsafe = buildSyntheticClass("com/example/UnsafeSb", "java/lang/Object", List.of(), cp -> {
            cp.addMethodref("java/lang/StringBuilder", "compareTo", "(Ljava/lang/StringBuilder;)I");
            cp.addMethodref("java/lang/StringBuilder", "compareTo", "(Ljava/lang/Object;)I");
            cp.addMethodref("java/lang/StringBuilder", "isEmpty", "()Z");
            cp.addMethodref("java/lang/StringBuilder", "repeat", "(II)Ljava/lang/StringBuilder;");
        });
        List<String> violations = checkClasses(db, Map.of("com/example/UnsafeSb", parseClassFile(unsafe)), MIN_SDK);
        assertEquals("Expected all 4 API 34+ StringBuilder calls flagged: " + violations, 4, violations.size());
    }

    @Test
    public void allowsD8DesugaredJava17RuntimeSymbols() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <api version="4">
                  <class name="java/lang/Object" since="1"/>
                  <class name="java/lang/Record" since="34">
                    <extends name="java/lang/Object"/>
                    <method name="&lt;init&gt;()V"/>
                  </class>
                  <class name="java/lang/runtime/ObjectMethods" since="34">
                    <extends name="java/lang/Object"/>
                  </class>
                </api>
                """;
        ApiDatabase db = parseApiDatabase(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        byte[] rec = buildSyntheticClass("com/example/SampleRecord", "java/lang/Record", List.of(), cp -> {
            cp.addMethodref("java/lang/Record", "<init>", "()V");
            cp.addMethodref("java/lang/runtime/ObjectMethods", "bootstrap",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/TypeDescriptor;Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/invoke/MethodHandle;)Ljava/lang/Object;");
            cp.addClass("java/lang/invoke/LambdaMetafactory");
            cp.addClass("java/lang/invoke/StringConcatFactory");
        });
        List<String> violations = checkClasses(db, Map.of("com/example/SampleRecord", parseClassFile(rec)), MIN_SDK);
        assertTrue("D8-desugared Java 17 symbols must be allowed: " + violations, violations.isEmpty());
    }

    @Test
    public void catchesInheritedApi34PlatformMethodOnAppSubclass() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <api version="4">
                  <class name="java/lang/Object" since="1"/>
                  <class name="java/util/List" since="1">
                    <extends name="java/lang/Object"/>
                    <method name="size()I"/>
                    <method name="reversed()Ljava/util/List;" since="35"/>
                  </class>
                  <class name="java/util/ArrayList" since="1">
                    <extends name="java/lang/Object"/>
                    <implements name="java/util/List"/>
                    <method name="size()I"/>
                    <method name="reversed()Ljava/util/List;" since="35"/>
                  </class>
                </api>
                """;
        ApiDatabase db = parseApiDatabase(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        byte[] sub = buildSyntheticClass("com/example/MyList", "java/util/ArrayList", List.of(), cp -> { });
        byte[] caller = buildSyntheticClass("com/example/Caller", "java/lang/Object", List.of(), cp -> {
            cp.addMethodref("com/example/MyList", "size", "()I");
            cp.addMethodref("com/example/MyList", "reversed", "()Ljava/util/List;");
        });
        Map<String, ClassInfo> app = new LinkedHashMap<>();
        app.put("com/example/MyList", parseClassFile(sub));
        app.put("com/example/Caller", parseClassFile(caller));

        List<String> violations = checkClasses(db, app, MIN_SDK);
        assertEquals("Expected inherited MyList.reversed() to be flagged: " + violations, 1, violations.size());
        assertTrue(violations.get(0).contains("com/example/MyList.reversed()Ljava/util/List;")
                && violations.get(0).contains("35"));
    }

    @Test
    public void flagsRemovedClassesAndMembersIncludingDottedRemoved() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <api version="4">
                  <class name="java/lang/Object" since="1"/>
                  <class name="android/hardware/fingerprint/FingerprintManager" since="23" removed="37.0">
                    <extends name="java/lang/Object"/>
                  </class>
                  <class name="android/Manifest$permission" since="1">
                    <extends name="java/lang/Object"/>
                    <field name="ACCESS_MOCK_LOCATION" removed="23"/>
                    <field name="INTERNET"/>
                  </class>
                </api>
                """;
        ApiDatabase db = parseApiDatabase(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        byte[] cls = buildSyntheticClass("com/example/RemovedCaller", "java/lang/Object", List.of(), cp -> {
            cp.addClass("android/hardware/fingerprint/FingerprintManager");
            cp.addFieldref("android/Manifest$permission", "ACCESS_MOCK_LOCATION", "Ljava/lang/String;");
            cp.addFieldref("android/Manifest$permission", "INTERNET", "Ljava/lang/String;");
        });
        List<String> violations = checkClasses(db, Map.of("com/example/RemovedCaller", parseClassFile(cls)), MIN_SDK);
        assertEquals("Expected 2 removed-API violations, got: " + violations, 2, violations.size());
        assertTrue(violations.stream().anyMatch(v -> v.contains("FingerprintManager") && v.contains("removed in 37")));
        assertTrue(violations.stream().anyMatch(v -> v.contains("ACCESS_MOCK_LOCATION") && v.contains("removed in 23")));
    }

    @Test
    public void sortsAndroidPlatformDirectoriesNumerically() throws IOException {
        Path tmp = Files.createTempDirectory("sdk-sort-test-");
        try {
            Path platforms = tmp.resolve("platforms");
            for (String dir : List.of("android-9", "android-33", "android-36", "android-36.1",
                    "android-37.0", "android-37.1", "android-preview")) {
                Path xml = platforms.resolve(dir).resolve("data").resolve("api-versions.xml");
                Files.createDirectories(xml.getParent());
                Files.write(xml, "<api version=\"4\"/>".getBytes(StandardCharsets.UTF_8));
            }
            Path best = findNewestApiVersionsXml(tmp);
            assertNotNull(best);
            assertEquals("android-37.1", best.getParent().getParent().getFileName().toString());
        } finally {
            deleteTree(tmp);
        }
    }

    // ---- Core scanner & database implementation ----

    record ApiVersion(int major, int minor) implements Comparable<ApiVersion> {
        static final ApiVersion API_1 = new ApiVersion(1, 0);
        static final ApiVersion UNAVAILABLE = new ApiVersion(Integer.MAX_VALUE, 0);

        @Override
        public int compareTo(ApiVersion other) {
            int cmp = Integer.compare(major, other.major);
            return cmp != 0 ? cmp : Integer.compare(minor, other.minor);
        }

        static ApiVersion max(ApiVersion a, ApiVersion b) {
            return a.compareTo(b) >= 0 ? a : b;
        }

        @Override
        public String toString() {
            if (major == Integer.MAX_VALUE) {
                return "extension-only";
            }
            return minor == 0 ? Integer.toString(major) : major + "." + minor;
        }
    }

    record SuperEdge(String name, ApiVersion since, ApiVersion removed) { }

    record MemberEntry(String descriptorKey, ApiVersion since, ApiVersion removed) { }

    static final class ApiClass {
        final String name;
        final ApiVersion since;
        final ApiVersion removed;
        final List<SuperEdge> supers = new ArrayList<>();
        final Map<String, MemberEntry> exactMembers = new HashMap<>();
        final Map<String, List<MemberEntry>> methodsByNameAndParams = new HashMap<>();

        ApiClass(String name, ApiVersion since, ApiVersion removed) {
            this.name = name;
            this.since = since;
            this.removed = removed;
        }

        void addMember(MemberEntry entry) {
            exactMembers.put(entry.descriptorKey, entry);
            int closeParen = entry.descriptorKey.indexOf(')');
            if (closeParen > 0) {
                String prefix = entry.descriptorKey.substring(0, closeParen + 1);
                methodsByNameAndParams.computeIfAbsent(prefix, k -> new ArrayList<>()).add(entry);
            }
        }
    }

    static final class ApiDatabase {
        final Map<String, ApiClass> classes = new HashMap<>();
    }

    record MemberRef(int tag, String owner, String name, String desc) {
        boolean isField() {
            return tag == 9;
        }

        String memberKey() {
            return isField() ? name : name + desc;
        }
    }

    static final class ClassInfo {
        final String name;
        final String superName;
        final List<String> interfaces;
        final Set<String> declaredFields;
        final Set<String> declaredMethods;
        final Set<String> classRefs;
        final List<MemberRef> memberRefs;

        ClassInfo(
                String name,
                String superName,
                List<String> interfaces,
                Set<String> declaredFields,
                Set<String> declaredMethods,
                Set<String> classRefs,
                List<MemberRef> memberRefs) {
            this.name = name;
            this.superName = superName;
            this.interfaces = interfaces;
            this.declaredFields = declaredFields;
            this.declaredMethods = declaredMethods;
            this.classRefs = classRefs;
            this.memberRefs = memberRefs;
        }
    }

    record Resolution(ApiVersion since, ApiVersion removed) {
        boolean isAllowed(ApiVersion minSdk) {
            return removed == null && since != null && since.compareTo(minSdk) <= 0;
        }

        String describe() {
            if (removed != null) {
                return "removed in " + removed;
            }
            if (since == null) {
                return "not in SDK";
            }
            return "since " + since;
        }
    }

    static List<String> checkClasses(
            ApiDatabase db, Map<String, ClassInfo> appClasses, ApiVersion minSdk) {
        List<String> violations = new ArrayList<>();
        for (ClassInfo info : appClasses.values()) {
            Set<String> classFindings = new TreeSet<>();
            for (String rawRef : info.classRefs) {
                String internalName = unwrapElementClass(rawRef);
                if (internalName == null
                        || !isPlatformType(internalName)
                        || appClasses.containsKey(internalName)) {
                    continue;
                }
                ApiClass apiClass = db.classes.get(internalName);
                if (apiClass == null) {
                    classFindings.add("class " + internalName + " (not in SDK)");
                } else if (apiClass.removed != null) {
                    classFindings.add("class " + internalName + " (removed in " + apiClass.removed + ")");
                } else if (apiClass.since.compareTo(minSdk) > 0) {
                    classFindings.add("class " + internalName + " (since " + apiClass.since + ")");
                }
            }
            for (MemberRef ref : info.memberRefs) {
                if (ref.owner.startsWith("[")) {
                    continue; // array clone()/length
                }
                String key = ref.memberKey();
                if (isPlatformType(ref.owner) && !appClasses.containsKey(ref.owner)) {
                    if (!ref.isField() && POLYMORPHIC_METHOD_OWNERS.contains(ref.owner)) {
                        continue;
                    }
                    ApiClass ownerApi = db.classes.get(ref.owner);
                    if (ownerApi == null || ownerApi.removed != null) {
                        continue; // already flagged at class level
                    }
                    Resolution res = resolvePlatformMember(db, ref.owner, key, ref.isField(), new HashSet<>());
                    if (res == null) {
                        classFindings.add((ref.isField() ? "field " : "method ")
                                + ref.owner + "." + key + " (not in SDK)");
                    } else if (!res.isAllowed(minSdk)) {
                        classFindings.add((ref.isField() ? "field " : "method ")
                                + ref.owner + "." + key + " (" + res.describe() + ")");
                    }
                } else if (appClasses.containsKey(ref.owner)) {
                    if (!ref.isField() && ("<init>".equals(ref.name) || "<clinit>".equals(ref.name))) {
                        continue;
                    }
                    if (isDeclaredInAppHierarchy(appClasses, ref.owner, key, ref.isField(), new HashSet<>())) {
                        continue;
                    }
                    // Member is inherited from a supertype outside appClasses; check platform supertypes.
                    List<String> platformSupers = collectPlatformSupers(appClasses, ref.owner, db);
                    if (platformSupers.isEmpty()) {
                        continue;
                    }
                    Resolution best = null;
                    for (String platformSuper : platformSupers) {
                        Resolution candidate = resolvePlatformMember(
                                db, platformSuper, key, ref.isField(), new HashSet<>());
                        best = pickBetterResolution(best, candidate);
                    }
                    if (best != null && !best.isAllowed(minSdk)) {
                        classFindings.add("inherited " + (ref.isField() ? "field " : "method ")
                                + ref.owner + "." + key + " (" + best.describe() + ")");
                    }
                }
            }
            for (String finding : classFindings) {
                violations.add(info.name + ": " + finding);
            }
        }
        return violations;
    }

    private static boolean isDeclaredInAppHierarchy(
            Map<String, ClassInfo> appClasses,
            String owner,
            String key,
            boolean isField,
            Set<String> seen) {
        if (owner == null || !seen.add(owner)) {
            return false;
        }
        ClassInfo info = appClasses.get(owner);
        if (info == null) {
            return false;
        }
        if (isField ? info.declaredFields.contains(key) : info.declaredMethods.contains(key)) {
            return true;
        }
        if (info.superName != null
                && isDeclaredInAppHierarchy(appClasses, info.superName, key, isField, seen)) {
            return true;
        }
        for (String iface : info.interfaces) {
            if (isDeclaredInAppHierarchy(appClasses, iface, key, isField, seen)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> collectPlatformSupers(
            Map<String, ClassInfo> appClasses, String startOwner, ApiDatabase db) {
        List<String> out = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        collectPlatformSupersDfs(appClasses, startOwner, db, visited, out);
        return out;
    }

    private static void collectPlatformSupersDfs(
            Map<String, ClassInfo> appClasses,
            String current,
            ApiDatabase db,
            Set<String> visited,
            List<String> out) {
        if (current == null || !visited.add(current)) {
            return;
        }
        ClassInfo info = appClasses.get(current);
        if (info != null) {
            if (info.superName != null) {
                collectPlatformSupersDfs(appClasses, info.superName, db, visited, out);
            }
            for (String iface : info.interfaces) {
                collectPlatformSupersDfs(appClasses, iface, db, visited, out);
            }
        } else if (isPlatformType(current) && db.classes.containsKey(current)) {
            out.add(current);
        }
    }

    private static Resolution resolvePlatformMember(
            ApiDatabase db,
            String owner,
            String key,
            boolean isField,
            Set<String> pathVisited) {
        if (owner == null || !pathVisited.add(owner)) {
            return null;
        }
        if (!isField
                && ("java/lang/StringBuilder".equals(owner) || "java/lang/StringBuffer".equals(owner))
                && ABSTRACT_STRING_BUILDER_API1_METHODS.contains(key)) {
            return new Resolution(ApiVersion.API_1, null);
        }
        ApiClass apiClass = db.classes.get(owner);
        if (apiClass == null) {
            return null;
        }
        if (apiClass.removed != null) {
            return new Resolution(apiClass.since, apiClass.removed);
        }

        MemberEntry exact = apiClass.exactMembers.get(key);
        if (exact != null) {
            return new Resolution(ApiVersion.max(exact.since, apiClass.since), exact.removed);
        }
        if (!isField) {
            int closeParen = key.indexOf(')');
            if (closeParen > 0) {
                String prefix = key.substring(0, closeParen + 1);
                List<MemberEntry> covariantMatches = apiClass.methodsByNameAndParams.get(prefix);
                if (covariantMatches != null && !covariantMatches.isEmpty()) {
                    // Deterministic resolution across covariant return-type overrides.
                    Resolution bestCovariant = null;
                    List<MemberEntry> sorted = new ArrayList<>(covariantMatches);
                    sorted.sort(Comparator.comparing(MemberEntry::descriptorKey));
                    for (MemberEntry entry : sorted) {
                        Resolution candidate = new Resolution(
                                ApiVersion.max(entry.since, apiClass.since), entry.removed);
                        bestCovariant = pickBetterResolution(bestCovariant, candidate);
                    }
                    if (bestCovariant != null) {
                        return bestCovariant;
                    }
                }
            }
        }

        Resolution best = null;
        for (SuperEdge edge : apiClass.supers) {
            if (edge.removed != null) {
                continue;
            }
            Resolution superRes = resolvePlatformMember(
                    db, edge.name, key, isField, new HashSet<>(pathVisited));
            if (superRes != null) {
                ApiVersion effectiveSince = superRes.since == null
                        ? null
                        : ApiVersion.max(ApiVersion.max(superRes.since, edge.since), apiClass.since);
                Resolution combined = new Resolution(effectiveSince, superRes.removed);
                best = pickBetterResolution(best, combined);
            }
        }
        return best;
    }

    /** Prefers an active (non-removed) resolution with the lowest {@code since} version. */
    private static Resolution pickBetterResolution(Resolution current, Resolution candidate) {
        if (candidate == null) {
            return current;
        }
        if (current == null) {
            return candidate;
        }
        if (current.removed != null && candidate.removed == null) {
            return candidate;
        }
        if (current.removed == null && candidate.removed != null) {
            return current;
        }
        if (current.removed == null) {
            return candidate.since.compareTo(current.since) < 0 ? candidate : current;
        }
        return candidate.removed.compareTo(current.removed) > 0 ? candidate : current;
    }

    private static boolean isPlatformType(String internalName) {
        if (D8_DESUGARED_SYMBOLS.contains(internalName)) {
            return false;
        }
        for (String prefix : PLATFORM_PREFIXES) {
            if (internalName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String unwrapElementClass(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if (!raw.startsWith("[")) {
            return raw;
        }
        int i = 0;
        while (i < raw.length() && raw.charAt(i) == '[') {
            i++;
        }
        if (i < raw.length() && raw.charAt(i) == 'L' && raw.endsWith(";") && raw.length() > i + 2) {
            return raw.substring(i + 1, raw.length() - 1);
        }
        return null;
    }

    static ApiDatabase parseApiDatabase(Path xmlPath) throws Exception {
        try (InputStream in = Files.newInputStream(xmlPath)) {
            return parseApiDatabase(in);
        }
    }

    static ApiDatabase parseApiDatabase(InputStream in) throws Exception {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        SAXParser parser = factory.newSAXParser();

        ApiDatabase db = new ApiDatabase();
        parser.parse(in, new DefaultHandler() {
            private ApiClass current;

            @Override
            public void startElement(String uri, String localName, String qName, Attributes attrs) {
                if ("class".equals(qName)) {
                    String name = attrs.getValue("name");
                    if (name == null) {
                        current = null;
                        return;
                    }
                    ApiVersion since = extractSince(attrs, ApiVersion.API_1);
                    ApiVersion removed = extractRemoved(attrs);
                    current = new ApiClass(name, since, removed);
                    db.classes.put(name, current);
                } else if (current != null && ("extends".equals(qName) || "implements".equals(qName))) {
                    String name = attrs.getValue("name");
                    if (name != null) {
                        ApiVersion since = extractSince(attrs, ApiVersion.API_1);
                        ApiVersion removed = extractRemoved(attrs);
                        current.supers.add(new SuperEdge(name, since, removed));
                    }
                } else if (current != null && ("method".equals(qName) || "field".equals(qName))) {
                    String name = attrs.getValue("name");
                    if (name != null) {
                        ApiVersion since = extractSince(attrs, current.since);
                        ApiVersion removed = extractRemoved(attrs);
                        current.addMember(new MemberEntry(name, since, removed));
                    }
                }
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                if ("class".equals(qName)) {
                    current = null;
                }
            }
        });
        return db;
    }

    private static ApiVersion extractSince(Attributes attrs, ApiVersion inheritedDefault) {
        String sinceAttr = attrs.getValue("since");
        if (sinceAttr != null && !sinceAttr.isEmpty()) {
            return parseVersion(sinceAttr);
        }
        String sdksAttr = attrs.getValue("sdks");
        if (sdksAttr != null && !sdksAttr.isEmpty()) {
            return parseBaseAndroidSdkFromSdks(sdksAttr);
        }
        return inheritedDefault;
    }

    private static ApiVersion extractRemoved(Attributes attrs) {
        String removedAttr = attrs.getValue("removed");
        if (removedAttr == null || removedAttr.isEmpty()) {
            return null;
        }
        return parseVersion(removedAttr);
    }

    static ApiVersion parseVersion(String raw) {
        Matcher m = VERSION_PATTERN.matcher(raw.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("Unrecognized api-versions.xml version: " + raw);
        }
        int major = Integer.parseInt(m.group(1));
        int minor = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        return new ApiVersion(major, minor);
    }

    /** Parses {@code sdks="1000000:6,0:34"} for base Android SDK id {@code 0}. */
    private static ApiVersion parseBaseAndroidSdkFromSdks(String sdks) {
        for (String token : sdks.split(",")) {
            String trimmed = token.trim();
            int colon = trimmed.indexOf(':');
            if (colon <= 0 || colon >= trimmed.length() - 1) {
                continue;
            }
            String sdkId = trimmed.substring(0, colon).trim();
            if ("0".equals(sdkId)) {
                return parseVersion(trimmed.substring(colon + 1).trim());
            }
        }
        // Only available in an SDK extension (no base Android SDK id 0 entry).
        return ApiVersion.UNAVAILABLE;
    }

    private static int loadCompiledClasses(Path classesDir, Map<String, ClassInfo> out) throws IOException {
        assertTrue("Compiled classes directory must exist: " + classesDir, Files.isDirectory(classesDir));
        List<Path> classFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classesDir)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .forEach(classFiles::add);
        }
        for (Path classFile : classFiles) {
            ClassInfo info = parseClassFile(Files.readAllBytes(classFile));
            out.put(info.name, info);
        }
        return classFiles.size();
    }

    static ClassInfo parseClassFile(byte[] classBytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(classBytes));
        int magic = in.readInt();
        if (magic != 0xCAFEBABE) {
            throw new IOException("Invalid class file magic: 0x" + Integer.toHexString(magic));
        }
        in.readUnsignedShort(); // minor
        in.readUnsignedShort(); // major
        int cpCount = in.readUnsignedShort();
        String[] utf8 = new String[cpCount];
        int[] tag = new int[cpCount];
        int[] arg1 = new int[cpCount];
        int[] arg2 = new int[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int t = in.readUnsignedByte();
            tag[i] = t;
            switch (t) {
                case 1 -> utf8[i] = in.readUTF();
                case 3, 4 -> skipFully(in, 4);
                case 5, 6 -> {
                    skipFully(in, 8);
                    i++;
                }
                case 7, 8, 16, 19, 20 -> arg1[i] = in.readUnsignedShort();
                case 9, 10, 11, 12, 17, 18 -> {
                    arg1[i] = in.readUnsignedShort();
                    arg2[i] = in.readUnsignedShort();
                }
                case 15 -> skipFully(in, 3);
                default -> throw new IOException("Unsupported constant pool tag " + t);
            }
        }

        in.readUnsignedShort(); // access_flags
        int thisIdx = in.readUnsignedShort();
        int superIdx = in.readUnsignedShort();
        String className = utf8[arg1[thisIdx]];
        String superName = superIdx == 0 ? null : utf8[arg1[superIdx]];

        int ifaceCount = in.readUnsignedShort();
        List<String> interfaces = new ArrayList<>(ifaceCount);
        for (int i = 0; i < ifaceCount; i++) {
            interfaces.add(utf8[arg1[in.readUnsignedShort()]]);
        }

        Set<String> declaredFields = new HashSet<>();
        int fieldCount = in.readUnsignedShort();
        for (int i = 0; i < fieldCount; i++) {
            in.readUnsignedShort(); // access
            int nameIdx = in.readUnsignedShort();
            in.readUnsignedShort(); // desc
            declaredFields.add(utf8[nameIdx]);
            skipAttributes(in);
        }

        Set<String> declaredMethods = new HashSet<>();
        int methodCount = in.readUnsignedShort();
        for (int i = 0; i < methodCount; i++) {
            in.readUnsignedShort(); // access
            int nameIdx = in.readUnsignedShort();
            int descIdx = in.readUnsignedShort();
            declaredMethods.add(utf8[nameIdx] + utf8[descIdx]);
            skipAttributes(in);
        }

        Set<String> classRefs = new HashSet<>();
        List<MemberRef> memberRefs = new ArrayList<>();
        for (int i = 1; i < cpCount; i++) {
            if (tag[i] == 7) {
                String refName = utf8[arg1[i]];
                if (refName != null) {
                    classRefs.add(refName);
                }
            } else if (tag[i] == 9 || tag[i] == 10 || tag[i] == 11) {
                String owner = utf8[arg1[arg1[i]]];
                int nat = arg2[i];
                String name = utf8[arg1[nat]];
                String desc = utf8[arg2[nat]];
                if (owner != null && name != null && desc != null) {
                    memberRefs.add(new MemberRef(tag[i], owner, name, desc));
                }
            }
        }
        return new ClassInfo(
                className,
                superName,
                Collections.unmodifiableList(interfaces),
                declaredFields,
                declaredMethods,
                classRefs,
                memberRefs);
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        int attrCount = in.readUnsignedShort();
        for (int i = 0; i < attrCount; i++) {
            in.readUnsignedShort(); // attribute_name_index
            long len = Integer.toUnsignedLong(in.readInt());
            while (len > 0) {
                int chunk = (int) Math.min(Integer.MAX_VALUE, len);
                skipFully(in, chunk);
                len -= chunk;
            }
        }
    }

    private static void skipFully(DataInputStream in, int count) throws IOException {
        int remaining = count;
        while (remaining > 0) {
            int skipped = in.skipBytes(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new IOException("Unexpected EOF while reading class file");
                }
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
    }

    private static Path locateApiVersionsXml(Path bridgeRoot) throws IOException {
        List<Path> candidateRoots = new ArrayList<>();
        addCandidateSdkRoot(candidateRoots, System.getenv("ANDROID_HOME"));
        addCandidateSdkRoot(candidateRoots, System.getenv("ANDROID_SDK_ROOT"));
        Path localProps = bridgeRoot.resolve("local.properties");
        if (Files.isRegularFile(localProps)) {
            Properties props = new Properties();
            try (InputStream in = Files.newInputStream(localProps)) {
                props.load(in);
            }
            addCandidateSdkRoot(candidateRoots, props.getProperty("sdk.dir"));
        }
        for (Path sdkRoot : candidateRoots) {
            Path xml = findNewestApiVersionsXml(sdkRoot);
            if (xml != null) {
                return xml;
            }
        }
        return null;
    }

    private static void addCandidateSdkRoot(List<Path> out, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        Path path = Paths.get(value.trim());
        if (Files.isDirectory(path) && !out.contains(path)) {
            out.add(path);
        }
    }

    static Path findNewestApiVersionsXml(Path sdkRoot) throws IOException {
        Path platformsDir = sdkRoot.resolve("platforms");
        if (!Files.isDirectory(platformsDir)) {
            return null;
        }
        record PlatformXml(ApiVersion version, Path xml) { }
        List<PlatformXml> found = new ArrayList<>();
        try (Stream<Path> children = Files.list(platformsDir)) {
            for (Path child : children.toList()) {
                if (!Files.isDirectory(child)) {
                    continue;
                }
                Matcher m = PLATFORM_DIR_PATTERN.matcher(child.getFileName().toString());
                if (!m.matches()) {
                    continue;
                }
                Path xml = child.resolve("data").resolve("api-versions.xml");
                if (!Files.isRegularFile(xml)) {
                    continue;
                }
                int major = Integer.parseInt(m.group(1));
                int minor = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
                found.add(new PlatformXml(new ApiVersion(major, minor), xml));
            }
        }
        if (found.isEmpty()) {
            return null;
        }
        found.sort(Comparator.comparing(PlatformXml::version).reversed());
        return found.get(0).xml;
    }

    private static Path locateBridgeRoot() {
        Path cur = Paths.get("").toAbsolutePath();
        for (int depth = 0; depth < 6 && cur != null; depth++) {
            if (Files.isDirectory(cur.resolve("core/src/main/java"))
                    && Files.isDirectory(cur.resolve("protocol-runtime/src/main/java"))) {
                return cur;
            }
            Path nested = cur.resolve("apple-watch-bridge");
            if (Files.isDirectory(nested.resolve("core/src/main/java"))
                    && Files.isDirectory(nested.resolve("protocol-runtime/src/main/java"))) {
                return nested;
            }
            cur = cur.getParent();
        }
        throw new AssertionError("Could not locate apple-watch-bridge root from " + Paths.get("").toAbsolutePath());
    }

    private static void deleteTree(Path root) throws IOException {
        List<Path> paths = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.forEach(paths::add);
        }
        paths.sort(Comparator.reverseOrder());
        for (Path p : paths) {
            Files.deleteIfExists(p);
        }
    }

    // ---- Synthetic bytecode generator for self-tests ----

    private interface CpConsumer {
        void accept(ConstantPoolBuilder cp) throws IOException;
    }

    private static final class ConstantPoolBuilder {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        int count = 1;

        int addUtf8(String value) throws IOException {
            out.writeByte(1);
            out.writeUTF(value);
            return count++;
        }

        int addClass(String internalName) throws IOException {
            int utf8Idx = addUtf8(internalName);
            out.writeByte(7);
            out.writeShort(utf8Idx);
            return count++;
        }

        int addNameAndType(String name, String desc) throws IOException {
            int nameIdx = addUtf8(name);
            int descIdx = addUtf8(desc);
            out.writeByte(12);
            out.writeShort(nameIdx);
            out.writeShort(descIdx);
            return count++;
        }

        int addFieldref(String owner, String name, String desc) throws IOException {
            int ownerIdx = addClass(owner);
            int natIdx = addNameAndType(name, desc);
            out.writeByte(9);
            out.writeShort(ownerIdx);
            out.writeShort(natIdx);
            return count++;
        }

        int addMethodref(String owner, String name, String desc) throws IOException {
            int ownerIdx = addClass(owner);
            int natIdx = addNameAndType(name, desc);
            out.writeByte(10);
            out.writeShort(ownerIdx);
            out.writeShort(natIdx);
            return count++;
        }
    }

    private static byte[] buildSyntheticClass(
            String thisClass, String superClass, List<String> interfaces, CpConsumer consumer)
            throws IOException {
        ConstantPoolBuilder cp = new ConstantPoolBuilder();
        int thisIdx = cp.addClass(thisClass);
        int superIdx = superClass == null ? 0 : cp.addClass(superClass);
        int[] ifaceIndices = new int[interfaces.size()];
        for (int i = 0; i < interfaces.size(); i++) {
            ifaceIndices[i] = cp.addClass(interfaces.get(i));
        }
        consumer.accept(cp);
        cp.out.flush();

        ByteArrayOutputStream cls = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(cls);
        out.writeInt(0xCAFEBABE);
        out.writeShort(0);
        out.writeShort(61);
        out.writeShort(cp.count);
        out.write(cp.bytes.toByteArray());
        out.writeShort(0x0021); // public super
        out.writeShort(thisIdx);
        out.writeShort(superIdx);
        out.writeShort(ifaceIndices.length);
        for (int ifaceIdx : ifaceIndices) {
            out.writeShort(ifaceIdx);
        }
        out.writeShort(0); // fields_count
        out.writeShort(0); // methods_count
        out.writeShort(0); // attributes_count
        out.flush();
        return cls.toByteArray();
    }
}
