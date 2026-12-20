package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.Test;

public final class AndroidPathApiCompatibilityTest {
    @Test
    public void textPersistenceDoesNotLinkFilesWriteStringOnApi33() throws IOException {
        for (Class<?> owner : new Class<?>[] { SoftwareUpdateSession.class, PairingReplacementBackup.class }) {
            try (var bytes = owner.getResourceAsStream(owner.getSimpleName() + ".class")) {
                assertTrue("Compiled production class must be present: " + owner, bytes != null);
                String bytecode = new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
                assertFalse(owner.getSimpleName() + " must not reference Files.writeString on API 33",
                        bytecode.contains("writeString"));
            }
        }
    }

    @Test
    public void updateTermsRenderWithoutApi34MatcherOverloads() throws IOException {
        assertEquals("A $5 (https://example.test/a?x=1&y=2) & B!",
                SoftwareUpdateCodec.htmlToPlainText("<p>A <a href=\"https://example.test/a?x=1&amp;y=2\">$5</a> &amp; B&#33;</p>"));
        try (var bytes = SoftwareUpdateCodec.class.getResourceAsStream("SoftwareUpdateCodec.class")) {
            assertTrue("Compiled codec must be on the test classpath", bytes != null);
            String bytecode = new String(bytes.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertFalse("Matcher.appendReplacement(StringBuilder, String) requires API 34",
                    bytecode.contains("(Ljava/lang/StringBuilder;Ljava/lang/String;)Ljava/util/regex/Matcher;"));
            assertFalse("Matcher.appendTail(StringBuilder) requires API 34",
                    bytecode.contains("(Ljava/lang/StringBuilder;)Ljava/lang/StringBuilder;"));
        }
    }

    @Test
    public void productionStreamsAvoidStreamToListUnavailableOnApi33()
            throws IOException {
        assertNoApi34StreamToList(Paths.get(
                "../core/src/main/java/dev/applewatchandroid/bridge/ClockFaceSyncJournal.java"));
        assertNoApi34StreamToList(Paths.get(
                "../core/src/main/java/dev/applewatchandroid/bridge/WatchLocaleSnapshot.java"));
        assertNoApi34StreamToList(Paths.get(
                "src/main/java/dev/applewatchandroid/bridge/ModernIdsAppServiceBridge.java"));
    }

    @Test
    public void pathHelpersAvoidPathOfAndKeepConfiguredRoots() throws IOException {
        Path coreSource = Paths.get(
                "../core/src/main/java/dev/applewatchandroid/bridge/ProtocolPaths.java");
        Path runtimeSource = Paths.get(
                "src/main/java/dev/applewatchandroid/bridge/BridgePaths.java");
        assertAndroidCompatibleFactory(coreSource);
        assertAndroidCompatibleFactory(runtimeSource);

        String oldFiles = System.getProperty("watch.files");
        String oldTemporary = System.getProperty("watch.tmp");
        try {
            System.setProperty("watch.files", "/tmp/watch-path-api-files");
            System.setProperty("watch.tmp", "/tmp/watch-path-api-temporary");
            assertEquals(Paths.get("/tmp/watch-path-api-files"), ProtocolPaths.files());
            assertEquals(Paths.get("/tmp/watch-path-api-files"), BridgePaths.files());
            assertEquals(Paths.get("/tmp/watch-path-api-temporary"), BridgePaths.temporary());
        } finally {
            restoreProperty("watch.files", oldFiles);
            restoreProperty("watch.tmp", oldTemporary);
        }
    }

    private static void assertAndroidCompatibleFactory(Path source) throws IOException {
        assertTrue("Production source must exist: " + source, Files.isRegularFile(source));
        String contents = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(
                source + " must not call Path.of, which is absent on the target Android runtime",
                contents.contains("Path.of("));
        assertTrue(source + " must use Paths.get", contents.contains("Paths.get("));
    }

    private static void assertNoApi34StreamToList(Path source)
            throws IOException {
        assertTrue("Production source must exist: " + source, Files.isRegularFile(source));
        String contents = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(
                source + " must not call Stream.toList, which is unavailable on API 33",
                Pattern.compile("(?<!Collectors)\\.toList\\(\\)")
                        .matcher(contents)
                        .find());
    }

    @Test
    public void allProductionBridgeSourcesAvoidApi34PlusApis() throws IOException {
        Path bridgeRoot = locateBridgeRoot();
        List<String> sourceRoots = List.of(
                "core/src/main/java",
                "protocol-runtime/src/main/java",
                "hal/src/main/java",
                "app/src/main/java");
        List<String> violations = new ArrayList<>();
        for (String relativeRoot : sourceRoots) {
            Path dir = bridgeRoot.resolve(relativeRoot);
            assertTrue("Production source directory must exist: " + dir, Files.isDirectory(dir));
            List<Path> javaFiles = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                        .forEach(javaFiles::add);
            }
            assertFalse("Production source directory must not be empty: " + dir, javaFiles.isEmpty());
            for (Path javaFile : javaFiles) {
                String source = new String(Files.readAllBytes(javaFile), StandardCharsets.UTF_8);
                String stripped = stripJavaCommentsAndLiterals(source);
                List<String> hits = findForbiddenSourcePatterns(stripped);
                for (String hit : hits) {
                    violations.add(bridgeRoot.relativize(javaFile) + ": " + hit);
                }
            }
        }
        assertTrue("Found API 34+ source usages:\n" + String.join("\n", violations), violations.isEmpty());
    }

    @Test
    public void allCompiledCoreAndRuntimeBytecodeAvoidsApi34PlusStdlibSymbols() throws IOException {
        Path bridgeRoot = locateBridgeRoot();
        List<String> violations = new ArrayList<>();
        int coreCount = scanCompiledClasses(
                bridgeRoot, bridgeRoot.resolve("core/build/classes/java/main"), violations);
        int runtimeCount = scanCompiledClasses(
                bridgeRoot, bridgeRoot.resolve("protocol-runtime/build/classes/java/main"), violations);
        assertTrue("Expected >= 100 compiled core classes, found " + coreCount, coreCount >= 100);
        assertTrue("Expected >= 50 compiled protocol-runtime classes, found " + runtimeCount, runtimeCount >= 50);
        assertTrue("Found API 34+ bytecode stdlib references:\n" + String.join("\n", violations),
                violations.isEmpty());
    }

    @Test
    public void stripJavaCommentsAndLiteralsHandlesCommentsStringsTextBlocksAndEscapes() {
        String safe = String.join("\n",
                "// Path.of(\"a\") Files.readString(p) HexFormat",
                "/* Files.writeString(p)",
                " * Stream.toList() SequencedMap Math.clamp(1, 0, 2)",
                " */",
                "String a = \"Path.of(x) HexFormat \\\"still string\\\"\";",
                "char q = '\"'; char b = '\\\\'; char slash = '/';",
                "String tb = \"\"\"",
                "    Path.of(x) \\\"\\\"\\\" Files.writeString(p)",
                "    Math.absExact(-1) SequencedSet",
                "    \"\"\";");
        assertTrue(findForbiddenSourcePatterns(stripJavaCommentsAndLiterals(safe)).isEmpty());

        String afterCrLineComment = "// Path.of(a)\rFiles.readString(p);";
        List<String> crHits = findForbiddenSourcePatterns(stripJavaCommentsAndLiterals(afterCrLineComment));
        assertTrue("Expected Files.readString after \\r comment terminator, got: " + crHits,
                crHits.contains("Files\\.readString\\("));
        assertFalse("Line comment content must be ignored, got: " + crHits,
                crHits.contains("Path\\.of\\("));

        String afterUrlLiteral = "String u = \"https://example.test\"; Path.of(u);";
        List<String> urlHits = findForbiddenSourcePatterns(stripJavaCommentsAndLiterals(afterUrlLiteral));
        assertTrue("Expected Path.of after URL literal, got: " + urlHits,
                urlHits.contains("Path\\.of\\("));

        String afterEscapedBackslash = "String s = \"\\\\\"; Files.writeString(p, s);";
        List<String> escHits = findForbiddenSourcePatterns(stripJavaCommentsAndLiterals(afterEscapedBackslash));
        assertTrue("Expected Files.writeString after escaped backslash literal, got: " + escHits,
                escHits.contains("Files\\.writeString\\("));

        String afterTextBlockEscapedBackslash = "String t = \"\"\"a\\\\\"\"\"; Math.clamp(1, 0, 2);";
        List<String> tbHits = findForbiddenSourcePatterns(
                stripJavaCommentsAndLiterals(afterTextBlockEscapedBackslash));
        assertTrue("Expected Math.clamp after text block ending in \\\\, got: " + tbHits,
                tbHits.contains("Math\\.clamp\\("));

        String formattedOnLiteral = "String f = \"x\".formatted(1);";
        List<String> fmtHits = findForbiddenSourcePatterns(stripJavaCommentsAndLiterals(formattedOnLiteral));
        assertTrue("Expected .formatted( on string literal, got: " + fmtHits,
                fmtHits.contains("\\.formatted\\("));
    }

    @Test
    public void bytecodeConstantPoolCheckerFlagsBannedSymbolsAndAllowsSafeOnes() throws IOException {
        byte[] pathOfClass = buildSyntheticClass(cp -> {
            cp.addLong(0x0102030405060708L);
            cp.addDouble(3.14159);
            cp.addMethodref(
                    "java/nio/file/Path",
                    "of",
                    "(Ljava/lang/String;[Ljava/lang/String;)Ljava/nio/file/Path;");
        });
        assertFalse("Expected Path.of to be flagged", findApi34BytecodeViolations(pathOfClass).isEmpty());

        byte[] hexFormatClass = buildSyntheticClass(cp -> {
            cp.addClass("java/util/HexFormat");
            cp.addClass("[Ljava/util/HexFormat;");
        });
        List<String> hexHits = findApi34BytecodeViolations(hexFormatClass);
        assertEquals("Expected both HexFormat and [Ljava/util/HexFormat; to be flagged, got: " + hexHits,
                2, hexHits.size());

        byte[] streamToListClass = buildSyntheticClass(cp ->
                cp.addInterfaceMethodref("java/util/stream/Stream", "toList", "()Ljava/util/List;"));
        assertFalse("Expected Stream.toList() via InterfaceMethodref to be flagged",
                findApi34BytecodeViolations(streamToListClass).isEmpty());

        byte[] safeClass = buildSyntheticClass(cp -> {
            cp.addInterfaceMethodref("java/util/Comparator", "reversed", "()Ljava/util/Comparator;");
            cp.addMethodref(
                    "java/util/regex/Matcher",
                    "appendReplacement",
                    "(Ljava/lang/StringBuffer;Ljava/lang/String;)Ljava/util/regex/Matcher;");
        });
        List<String> safeHits = findApi34BytecodeViolations(safeClass);
        assertTrue("Safe Comparator.reversed and Matcher.appendReplacement(StringBuffer, ...) must be allowed: "
                + safeHits, safeHits.isEmpty());
    }

    private static final List<String> BANNED_SOURCE_REGEXES = List.of(
            "Path\\.of\\(",
            "Files\\.readString\\(",
            "Files\\.writeString\\(",
            "\\bHexFormat\\b",
            "\\bSequencedCollection\\b",
            "\\bSequencedSet\\b",
            "\\bSequencedMap\\b",
            "(?<!Collectors)\\.toList\\(\\)",
            "\\.formatted\\(",
            "Thread\\.currentThread\\(\\)\\.threadId\\(\\)",
            "\\.isPositive\\(\\)",
            "Collectors\\.teeing\\(",
            "Math\\.clamp\\(",
            "Math\\.absExact\\(",
            "LinkedHashMap\\.newLinkedHashMap\\(",
            "\\.asMatchPredicate\\(",
            "\\.skipNBytes\\(");

    private static final List<Pattern> BANNED_SOURCE_PATTERNS = buildBannedSourcePatterns();

    private static final Set<String> BANNED_CLASSES = Set.of(
            "java/util/HexFormat",
            "java/util/SequencedCollection",
            "java/util/SequencedSet",
            "java/util/SequencedMap",
            "java/security/DrbgParameters$Capability",
            "java/io/Serial");

    private static final Map<String, List<String>> BANNED_METHODS = buildBannedMethods();

    private static List<Pattern> buildBannedSourcePatterns() {
        List<Pattern> patterns = new ArrayList<>(BANNED_SOURCE_REGEXES.size());
        for (String regex : BANNED_SOURCE_REGEXES) {
            patterns.add(Pattern.compile(regex));
        }
        return patterns;
    }

    private static Map<String, List<String>> buildBannedMethods() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("java/nio/file/Path", List.of("of("));
        map.put("java/nio/file/Files", List.of("readString(", "writeString("));
        map.put("java/util/stream/Stream", List.of(
                "toList()", "takeWhile(", "dropWhile(", "ofNullable(",
                "mapMulti(", "mapMultiToInt(", "mapMultiToLong(", "mapMultiToDouble(", "gather("));
        map.put("java/util/regex/Matcher", List.of(
                "appendReplacement(Ljava/lang/StringBuilder;",
                "appendTail(Ljava/lang/StringBuilder;",
                "replaceAll(Ljava/util/function/Function;",
                "replaceFirst(Ljava/util/function/Function;",
                "results()"));
        map.put("java/util/regex/Pattern", List.of("asMatchPredicate()"));
        map.put("java/lang/String", List.of(
                "formatted(", "indent(", "transform(", "stripIndent()",
                "translateEscapes()", "splitWithDelimiters("));
        map.put("java/nio/ByteBuffer", List.of("slice(II)", "mismatch(", "get(I[B", "put(I[B"));
        map.put("java/io/InputStream", List.of("skipNBytes("));
        map.put("java/lang/CharSequence", List.of("isEmpty()", "compare("));
        map.put("java/lang/StringBuilder", List.of("isEmpty()", "compareTo(", "repeat("));
        map.put("java/lang/StringBuffer", List.of("isEmpty()", "compareTo(", "repeat("));
        List<String> listSeqMethods = List.of(
                "reversed()", "getFirst()", "getLast()",
                "addFirst(", "addLast(", "removeFirst()", "removeLast()");
        map.put("java/util/List", listSeqMethods);
        map.put("java/util/ArrayList", listSeqMethods);
        map.put("java/util/LinkedList", List.of("reversed()"));
        map.put("java/util/Deque", List.of("reversed()"));
        map.put("java/util/ArrayDeque", List.of("reversed()"));
        map.put("java/lang/Thread", List.of("threadId()J"));
        map.put("java/time/Duration", List.of("isPositive()Z"));
        map.put("java/util/stream/Collectors", List.of("teeing("));
        map.put("java/lang/Math", List.of("clamp(", "absExact("));
        map.put("java/lang/StrictMath", List.of("clamp(", "absExact("));
        map.put("java/lang/Character", List.of("toString(I)"));
        map.put("java/util/LinkedHashMap", List.of("newLinkedHashMap("));
        return map;
    }

    private static List<String> findForbiddenSourcePatterns(String strippedSource) {
        List<String> hits = new ArrayList<>();
        for (int i = 0; i < BANNED_SOURCE_PATTERNS.size(); i++) {
            if (BANNED_SOURCE_PATTERNS.get(i).matcher(strippedSource).find()) {
                hits.add(BANNED_SOURCE_REGEXES.get(i));
            }
        }
        return hits;
    }

    static String stripJavaCommentsAndLiterals(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int n = source.length();
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            char next = i + 1 < n ? source.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                out.append("  ");
                i += 2;
                while (i < n) {
                    char cc = source.charAt(i);
                    if (cc == '\n' || cc == '\r') {
                        break;
                    }
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && next == '*') {
                out.append("  ");
                i += 2;
                while (i < n) {
                    char cc = source.charAt(i);
                    if (cc == '*' && i + 1 < n && source.charAt(i + 1) == '/') {
                        out.append("  ");
                        i += 2;
                        break;
                    }
                    out.append(cc == '\n' || cc == '\r' ? cc : ' ');
                    i++;
                }
            } else if (c == '"' && next == '"' && i + 2 < n && source.charAt(i + 2) == '"') {
                out.append("\"\"\"");
                i += 3;
                while (i < n) {
                    char cc = source.charAt(i);
                    if (cc == '\\' && i + 1 < n) {
                        char esc = source.charAt(i + 1);
                        out.append(' ');
                        out.append(esc == '\n' || esc == '\r' ? esc : ' ');
                        i += 2;
                        continue;
                    }
                    if (cc == '"' && i + 2 < n
                            && source.charAt(i + 1) == '"'
                            && source.charAt(i + 2) == '"') {
                        out.append("\"\"\"");
                        i += 3;
                        break;
                    }
                    out.append(cc == '\n' || cc == '\r' ? cc : ' ');
                    i++;
                }
            } else if (c == '"') {
                out.append('"');
                i++;
                while (i < n) {
                    char cc = source.charAt(i);
                    if (cc == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                        continue;
                    }
                    if (cc == '"') {
                        out.append('"');
                        i++;
                        break;
                    }
                    if (cc == '\n' || cc == '\r') {
                        out.append(cc);
                        i++;
                        break;
                    }
                    out.append(' ');
                    i++;
                }
            } else if (c == '\'') {
                out.append('\'');
                i++;
                while (i < n) {
                    char cc = source.charAt(i);
                    if (cc == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                        continue;
                    }
                    if (cc == '\'') {
                        out.append('\'');
                        i++;
                        break;
                    }
                    if (cc == '\n' || cc == '\r') {
                        out.append(cc);
                        i++;
                        break;
                    }
                    out.append(' ');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static int scanCompiledClasses(Path bridgeRoot, Path classesDir, List<String> violations)
            throws IOException {
        assertTrue("Compiled classes directory must exist: " + classesDir, Files.isDirectory(classesDir));
        List<Path> classFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classesDir)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .forEach(classFiles::add);
        }
        for (Path classFile : classFiles) {
            byte[] bytes = Files.readAllBytes(classFile);
            for (String hit : findApi34BytecodeViolations(bytes)) {
                violations.add(bridgeRoot.relativize(classFile) + ": " + hit);
            }
        }
        return classFiles.size();
    }

    static List<String> findApi34BytecodeViolations(byte[] classBytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(classBytes));
        int magic = in.readInt();
        if (magic != 0xCAFEBABE) {
            throw new AssertionError("Invalid class file magic: 0x" + Integer.toHexString(magic));
        }
        in.readUnsignedShort(); // minor_version
        in.readUnsignedShort(); // major_version
        int cpCount = in.readUnsignedShort();
        String[] utf8 = new String[cpCount];
        int[] classNameIndices = new int[cpCount];
        int[] natNameIndices = new int[cpCount];
        int[] natDescIndices = new int[cpCount];
        List<int[]> methodRefs = new ArrayList<>();
        for (int i = 1; i < cpCount; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1: // CONSTANT_Utf8
                    utf8[i] = in.readUTF();
                    break;
                case 3: // CONSTANT_Integer
                case 4: // CONSTANT_Float
                case 9: // CONSTANT_Fieldref
                case 17: // CONSTANT_Dynamic
                case 18: // CONSTANT_InvokeDynamic
                    skipFully(in, 4);
                    break;
                case 5: // CONSTANT_Long (2 slots)
                case 6: // CONSTANT_Double (2 slots)
                    skipFully(in, 8);
                    i++;
                    break;
                case 7: // CONSTANT_Class
                    classNameIndices[i] = in.readUnsignedShort();
                    break;
                case 8: // CONSTANT_String
                case 16: // CONSTANT_MethodType
                case 19: // CONSTANT_Module
                case 20: // CONSTANT_Package
                    skipFully(in, 2);
                    break;
                case 10: // CONSTANT_Methodref
                case 11: // CONSTANT_InterfaceMethodref
                    methodRefs.add(new int[]{tag, in.readUnsignedShort(), in.readUnsignedShort()});
                    break;
                case 12: // CONSTANT_NameAndType
                    natNameIndices[i] = in.readUnsignedShort();
                    natDescIndices[i] = in.readUnsignedShort();
                    break;
                case 15: // CONSTANT_MethodHandle
                    skipFully(in, 3);
                    break;
                default:
                    throw new AssertionError("Unknown constant pool tag " + tag + " at index " + i);
            }
        }

        List<String> hits = new ArrayList<>();
        for (int i = 1; i < cpCount; i++) {
            int nameIdx = classNameIndices[i];
            if (nameIdx != 0) {
                String rawName = utf8[nameIdx];
                String unwrapped = unwrapClassDescriptor(rawName);
                if (BANNED_CLASSES.contains(unwrapped)) {
                    hits.add("CONSTANT_Class " + rawName);
                }
            }
        }
        for (int[] ref : methodRefs) {
            int tag = ref[0];
            int ownerIdx = classNameIndices[ref[1]];
            int natIdx = ref[2];
            String owner = ownerIdx == 0 ? null : utf8[ownerIdx];
            String name = utf8[natNameIndices[natIdx]];
            String desc = utf8[natDescIndices[natIdx]];
            if (owner == null || name == null || desc == null) {
                continue;
            }
            List<String> prefixes = BANNED_METHODS.get(owner);
            if (prefixes != null) {
                String signature = name + desc;
                for (String prefix : prefixes) {
                    if (signature.startsWith(prefix)) {
                        hits.add((tag == 11 ? "InterfaceMethodref " : "Methodref ")
                                + owner + "." + signature);
                        break;
                    }
                }
            }
        }
        return hits;
    }

    private static String unwrapClassDescriptor(String internalName) {
        if (internalName == null) {
            return null;
        }
        String s = internalName;
        while (s.startsWith("[")) {
            s = s.substring(1);
        }
        if (s.startsWith("L") && s.endsWith(";") && s.length() > 2) {
            s = s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static void skipFully(DataInputStream in, int count) throws IOException {
        int remaining = count;
        while (remaining > 0) {
            int skipped = in.skipBytes(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new IOException("Unexpected EOF while skipping constant pool bytes");
                }
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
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

    private interface CpBuilderConsumer {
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

        int addLong(long value) throws IOException {
            out.writeByte(5);
            out.writeLong(value);
            int idx = count;
            count += 2;
            return idx;
        }

        int addDouble(double value) throws IOException {
            out.writeByte(6);
            out.writeDouble(value);
            int idx = count;
            count += 2;
            return idx;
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

        int addMethodref(String owner, String name, String desc) throws IOException {
            int ownerIdx = addClass(owner);
            int natIdx = addNameAndType(name, desc);
            out.writeByte(10);
            out.writeShort(ownerIdx);
            out.writeShort(natIdx);
            return count++;
        }

        int addInterfaceMethodref(String owner, String name, String desc) throws IOException {
            int ownerIdx = addClass(owner);
            int natIdx = addNameAndType(name, desc);
            out.writeByte(11);
            out.writeShort(ownerIdx);
            out.writeShort(natIdx);
            return count++;
        }
    }

    private static byte[] buildSyntheticClass(CpBuilderConsumer consumer) throws IOException {
        ConstantPoolBuilder cp = new ConstantPoolBuilder();
        consumer.accept(cp);
        cp.out.flush();
        ByteArrayOutputStream cls = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(cls);
        out.writeInt(0xCAFEBABE);
        out.writeShort(0);
        out.writeShort(61);
        out.writeShort(cp.count);
        out.write(cp.bytes.toByteArray());
        out.flush();
        return cls.toByteArray();
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }
}
