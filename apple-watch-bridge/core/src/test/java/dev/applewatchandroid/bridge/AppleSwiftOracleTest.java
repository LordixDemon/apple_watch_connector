package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;

/**
 * Live macOS {@code /usr/bin/swift} oracle verification against Apple Foundation, CoreFoundation,
 * and CFNetwork ({@code PropertyListSerialization} and {@code NSKeyedUnarchiver}).
 */
public final class AppleSwiftOracleTest {

    @Test
    public void liveMacOsPropertyListSerializationVerifiesAllTypedRoots() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Assume.assumeTrue("Live Apple PropertyListSerialization verification runs on macOS", os.contains("mac"));
        Assume.assumeTrue("Swift toolchain required for live PropertyListSerialization check",
                new File("/usr/bin/swift").canExecute());

        Base64.Encoder b64 = Base64.getEncoder();
        String swiftScript = """
                import Foundation
                import CoreFoundation

                func require(_ cond: Bool, _ msg: String) {
                    if !cond {
                        fputs("FAIL: \\(msg)\\n", stderr)
                        exit(1)
                    }
                }

                func decodeRoot(_ b64: String) -> Any {
                    let data = Data(base64Encoded: b64)!
                    var format = PropertyListSerialization.PropertyListFormat.xml
                    let obj = try! PropertyListSerialization.propertyList(from: data, options: [], format: &format)
                    require(format == .binary, "Expected binary plist format")
                    return obj
                }

                func checkBool(_ b64: String, _ expected: Bool) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFBooleanGetTypeID(), "Expected CFBoolean for \\(expected)")
                    require((obj as! Bool) == expected, "Bool mismatch for \\(expected)")
                }

                func checkInt(_ b64: String, _ expected: Int64) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFNumberGetTypeID(), "Expected CFNumber for \\(expected)")
                    require(!CFNumberIsFloatType(obj as! CFNumber), "Expected integer CFNumber for \\(expected)")
                    let num = obj as! NSNumber
                    require(num.int64Value == expected, "Int64 mismatch: got \\(num.int64Value) expected \\(expected)")
                }

                func checkFloat(_ b64: String, _ expected: Float) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFNumberGetTypeID(), "Expected CFNumber float for \\(expected)")
                    require(CFNumberIsFloatType(obj as! CFNumber), "Expected float CFNumber for \\(expected)")
                    let num = obj as! NSNumber
                    require(num.floatValue == expected, "Float mismatch: got \\(num.floatValue) expected \\(expected)")
                }

                func checkDouble(_ b64: String, _ expected: Double) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFNumberGetTypeID(), "Expected CFNumber double for \\(expected)")
                    require(CFNumberIsFloatType(obj as! CFNumber), "Expected double CFNumber for \\(expected)")
                    let num = obj as! NSNumber
                    require(num.doubleValue == expected, "Double mismatch: got \\(num.doubleValue) expected \\(expected)")
                }

                func checkString(_ b64: String, _ expected: String) {
                    let obj = decodeRoot(b64) as AnyObject
                    require(CFGetTypeID(obj) == CFStringGetTypeID(), "Expected CFString for \\(expected)")
                    require((obj as! String) == expected, "String mismatch: got \\(obj) expected \\(expected)")
                }

                checkBool("%s", true)
                checkBool("%s", false)
                checkInt("%s", -1)
                checkInt("%s", -128)
                checkInt("%s", -32768)
                checkInt("%s", Int64.min)
                checkInt("%s", 0)
                checkInt("%s", 128)
                checkInt("%s", 255)
                checkInt("%s", 3600)
                checkInt("%s", 65535)
                checkInt("%s", 4294967295)
                checkInt("%s", Int64.max)
                checkFloat("%s", 0.75)
                checkDouble("%s", 0.5)
                checkString("%s", "UICTContentSizeCategoryXL")
                checkString("%s", "Celsius")
                checkString("%s", "Привет")

                func emitApple(_ name: String, _ value: Any) {
                    let data = try! PropertyListSerialization.data(fromPropertyList: value, format: .binary, options: 0)
                    print("APPLE_BPLIST:\\(name):\\(data.base64EncodedString())")
                }

                emitApple("boolTrue", true)
                emitApple("negOne", NSNumber(value: Int64(-1)))
                emitApple("u255", NSNumber(value: Int64(255)))
                emitApple("u3600", NSNumber(value: Int64(3600)))
                emitApple("float075", NSNumber(value: Float(0.75)))
                emitApple("double05", NSNumber(value: Double(0.5)))
                emitApple("stringSize", "UICTContentSizeCategoryXXL")
                print("PLIST_LIVE_MACOS_ALL_PASS")
                """.formatted(
                b64.encodeToString(BinaryPropertyListCodec.encodeBoolean(true)),
                b64.encodeToString(BinaryPropertyListCodec.encodeBoolean(false)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(-1L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(-128L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(-32768L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(Long.MIN_VALUE)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(0L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(128L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(255L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(3600L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(65535L)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(0xFFFF_FFFFL)),
                b64.encodeToString(BinaryPropertyListCodec.encodeIntegerRoot(Long.MAX_VALUE)),
                b64.encodeToString(BinaryPropertyListCodec.encodeFloatRoot(0.75f)),
                b64.encodeToString(BinaryPropertyListCodec.encodeDoubleRoot(0.5)),
                b64.encodeToString(BinaryPropertyListCodec.encodeStringRoot("UICTContentSizeCategoryXL")),
                b64.encodeToString(BinaryPropertyListCodec.encodeStringRoot("Celsius")),
                b64.encodeToString(BinaryPropertyListCodec.encodeStringRoot("Привет")));

        Process process = new ProcessBuilder("/usr/bin/swift", "-")
                .redirectErrorStream(true)
                .start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(swiftScript.getBytes(StandardCharsets.UTF_8));
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue("Swift PropertyListSerialization verifier timed out", process.waitFor(30, TimeUnit.SECONDS));
        assertEquals("Swift PropertyListSerialization verifier failed: " + output, 0, process.exitValue());
        assertTrue("Missing pass sentinel: " + output, output.contains("PLIST_LIVE_MACOS_ALL_PASS"));

        Map<String, byte[]> applePlists = new LinkedHashMap<>();
        for (String line : output.split("\\R")) {
            if (line.startsWith("APPLE_BPLIST:")) {
                String[] parts = line.split(":", 3);
                applePlists.put(parts[1], Base64.getDecoder().decode(parts[2]));
            }
        }
        assertEquals(7, applePlists.size());
        assertTrue(BinaryPropertyListCodec.decodeBoolean(applePlists.get("boolTrue")));
        assertEquals(-1L, BinaryPropertyListCodec.decodeIntegerRoot(applePlists.get("negOne")));
        assertEquals(255L, BinaryPropertyListCodec.decodeIntegerRoot(applePlists.get("u255")));
        assertEquals(3600L, BinaryPropertyListCodec.decodeIntegerRoot(applePlists.get("u3600")));
        assertEquals(0.75, BinaryPropertyListCodec.decodeRealRoot(applePlists.get("float075")), 0.0);
        assertEquals(0.5, BinaryPropertyListCodec.decodeRealRoot(applePlists.get("double05")), 0.0);
        assertEquals("UICTContentSizeCategoryXXL",
                BinaryPropertyListCodec.decodeStringRoot(applePlists.get("stringSize")));
    }

    @Test
    public void liveMacOsCfNetworkSecureUnarchiverVerifiesAllFourEncodedArchiveTypes() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Assume.assumeTrue("Live Apple CFNetwork verification runs on macOS", os.contains("mac"));
        Assume.assumeTrue("Swift toolchain required for live CFNetwork check", new File("/usr/bin/swift").canExecute());

        // 1. Encoded NSURLRequest variants (GET headers, plain GET, POST body, >64 KiB POST body with offsetSize==4)
        NsurlSessionArchiveCodec.ArchivedRequest reqGet = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://mesu.apple.com/assets/watch/catalog.xml"),
                "GET",
                Map.of("User-Agent", "MobileAsset/1.0", "Accept-Encoding", "gzip"),
                null,
                60.0,
                1);
        NsurlSessionArchiveCodec.ArchivedRequest reqPost = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/api/upload"),
                "POST",
                Map.of("Content-Type", "application/octet-stream", "X-Trace", "ok"),
                new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE},
                30.0,
                0);
        byte[] largeBody = new byte[70 * 1024];
        for (int i = 0; i < largeBody.length; i++) {
            largeBody[i] = (byte) ((i * 31 + 7) & 0xff);
        }
        NsurlSessionArchiveCodec.ArchivedRequest reqLargePost = new NsurlSessionArchiveCodec.ArchivedRequest(
                URI.create("https://example.invalid/api/upload-large"),
                "POST",
                Map.of("Content-Type", "application/octet-stream"),
                largeBody,
                45.0,
                0);
        byte[] encodedLargePost = NsurlSessionArchiveCodec.encodeRequest(reqLargePost);
        assertEquals(4, encodedLargePost[encodedLargePost.length - 32 + 6] & 0xff);

        // 2. Encoded NSHTTPURLResponse variants (200 full, 302 redirect, 404 empty, 200 unknown length)
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp200 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://mesu.apple.com/assets/watch/catalog.xml"),
                200,
                "HTTP/1.1",
                Map.of("Content-Type", "application/xml; charset=utf-8", "Content-Length", "1234", "ETag", "\"etag-1\""),
                "application/xml",
                1234L,
                "utf-8",
                818767000.5);
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp302 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://mesu.apple.com/old"),
                302,
                "HTTP/1.1",
                Map.of("Location", "https://cdn-apple.com/new", "Content-Length", "0"),
                null,
                0L,
                null,
                818767001.0);
        NsurlSessionArchiveCodec.ArchivedHttpResponse resp404 = new NsurlSessionArchiveCodec.ArchivedHttpResponse(
                URI.create("https://mesu.apple.com/missing"),
                404,
                "HTTP/1.1",
                Map.of(),
                null,
                -1L,
                null,
                818767002.0);

        // 3. Encoded __NSCFURLSessionTaskInfo (full completed with error AND running minimal)
        UUID taskUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        NsurlSessionArchiveCodec.ArchivedError err999 = new NsurlSessionArchiveCodec.ArchivedError(
                "NSURLErrorDomain",
                -999L,
                "cancelled",
                "https://mesu.apple.com/assets/watch/catalog.xml");
        NsurlSessionArchiveCodec.ArchivedTaskInfo taskCompleted = new NsurlSessionArchiveCodec.ArchivedTaskInfo(
                7L,
                NsurlSessionArchiveCodec.TASK_KIND_DATA,
                818767000.5,
                NsurlSessionArchiveCodec.TASK_STATE_COMPLETED,
                0L,
                "fetch catalog",
                reqGet,
                reqPost,
                resp200,
                err999,
                "com.apple.mobileassetd",
                "com.apple.mobileassetd.background",
                taskUuid,
                1234L,
                4L,
                4L,
                1234L);
        NsurlSessionArchiveCodec.ArchivedTaskInfo taskRunning = new NsurlSessionArchiveCodec.ArchivedTaskInfo(
                8L,
                NsurlSessionArchiveCodec.TASK_KIND_DATA,
                818767010.0,
                NsurlSessionArchiveCodec.TASK_STATE_RUNNING,
                1L,
                null,
                reqGet,
                reqGet,
                null,
                null,
                "com.apple.mobileassetd",
                "com.apple.mobileassetd.background",
                null,
                0L,
                0L,
                0L,
                -1L);

        // 4. Encoded ErrorUserInfo NSDictionary & standalone NSError (-1009)
        byte[] errUserInfoBytes = NsurlSessionArchiveCodec.encodeErrorUserInfo(
                "The Internet connection appears to be offline.",
                "https://mesu.apple.com/assets/watch/catalog.xml");
        byte[] err1009Bytes = NsurlSessionArchiveCodec.encodeError(
                new NsurlSessionArchiveCodec.ArchivedError(
                        "NSURLErrorDomain",
                        -1009L,
                        "The Internet connection appears to be offline.",
                        "https://mesu.apple.com/assets/watch/catalog.xml"));

        Base64.Encoder b64 = Base64.getEncoder();
        String swiftScript = """
                import Foundation

                func require(_ cond: Bool, _ msg: String) {
                    if !cond {
                        fputs("FAIL: \\(msg)\\n", stderr)
                        exit(1)
                    }
                }

                func unarchive<T: NSObject & NSSecureCoding>(_ cls: T.Type, _ b64: String) -> T {
                    let data = Data(base64Encoded: b64)!
                    let u = try! NSKeyedUnarchiver(forReadingFrom: data)
                    u.requiresSecureCoding = true
                    let obj = u.decodeObject(of: cls, forKey: NSKeyedArchiveRootObjectKey)
                    u.finishDecoding()
                    require(u.error == nil, "Unarchiver error for \\(cls): \\(String(describing: u.error))")
                    require(obj != nil, "Nil decoded object for \\(cls)")
                    return obj!
                }

                // 1a. NSURLRequest GET
                let reqGet = unarchive(NSURLRequest.self, "%s")
                require(reqGet.url?.absoluteString == "https://mesu.apple.com/assets/watch/catalog.xml", "reqGet url")
                require(reqGet.httpMethod == "GET", "reqGet method")
                require(reqGet.timeoutInterval == 60.0, "reqGet timeout")
                require(reqGet.cachePolicy == .reloadIgnoringLocalCacheData, "reqGet cachePolicy")
                require(reqGet.value(forHTTPHeaderField: "User-Agent") == "MobileAsset/1.0", "reqGet UA")
                require(reqGet.value(forHTTPHeaderField: "Accept-Encoding") == "gzip", "reqGet AE")
                require(reqGet.httpBody == nil, "reqGet body nil")

                // 1b. NSURLRequest POST with body
                let reqPost = unarchive(NSURLRequest.self, "%s")
                require(reqPost.url?.absoluteString == "https://example.invalid/api/upload", "reqPost url")
                require(reqPost.httpMethod == "POST", "reqPost method")
                require(reqPost.timeoutInterval == 30.0, "reqPost timeout")
                require(reqPost.cachePolicy == .useProtocolCachePolicy, "reqPost cachePolicy")
                require(reqPost.value(forHTTPHeaderField: "Content-Type") == "application/octet-stream", "reqPost CT")
                require(reqPost.value(forHTTPHeaderField: "X-Trace") == "ok", "reqPost X-Trace")
                require(reqPost.httpBody == Data([0xCA, 0xFE, 0xBA, 0xBE]), "reqPost body")

                // 1c. NSURLRequest > 64 KiB POST body (bplist offsetSize == 4)
                let reqLargePost = unarchive(NSURLRequest.self, "%s")
                require(reqLargePost.url?.absoluteString == "https://example.invalid/api/upload-large", "reqLargePost url")
                require(reqLargePost.httpMethod == "POST", "reqLargePost method")
                require(reqLargePost.httpBody?.count == 71680, "reqLargePost body count")
                require(reqLargePost.httpBody?[0] == 7 && reqLargePost.httpBody?[71679] == UInt8((71679 * 31 + 7) & 0xff), "reqLargePost body bytes")

                // 2a. NSHTTPURLResponse 200
                let resp200 = unarchive(HTTPURLResponse.self, "%s")
                require(resp200.url?.absoluteString == "https://mesu.apple.com/assets/watch/catalog.xml", "resp200 url")
                require(resp200.statusCode == 200, "resp200 status")
                require(resp200.mimeType == "application/xml", "resp200 mime")
                require(resp200.textEncodingName == "utf-8", "resp200 encoding")
                require(resp200.expectedContentLength == 1234, "resp200 expectedLen")
                require(resp200.value(forHTTPHeaderField: "ETag") == "\\"etag-1\\"", "resp200 ETag")

                // 2b. NSHTTPURLResponse 302
                let resp302 = unarchive(HTTPURLResponse.self, "%s")
                require(resp302.statusCode == 302, "resp302 status")
                require(resp302.value(forHTTPHeaderField: "Location") == "https://cdn-apple.com/new", "resp302 Location")
                require(resp302.expectedContentLength == 0, "resp302 expectedLen")

                // 2c. NSHTTPURLResponse 404 minimal
                let resp404 = unarchive(HTTPURLResponse.self, "%s")
                require(resp404.statusCode == 404, "resp404 status")
                require(resp404.expectedContentLength == -1, "resp404 expectedLen")
                require(resp404.allHeaderFields.isEmpty, "resp404 headers empty")

                // 3a. __NSCFURLSessionTaskInfo completed
                let tiCls = NSClassFromString("__NSCFURLSessionTaskInfo") as! NSObject.Type
                func unarchiveTaskInfo(_ b64: String) -> NSObject {
                    let data = Data(base64Encoded: b64)!
                    let u = try! NSKeyedUnarchiver(forReadingFrom: data)
                    u.requiresSecureCoding = true
                    let obj = u.decodeObject(of: [tiCls], forKey: NSKeyedArchiveRootObjectKey) as? NSObject
                    u.finishDecoding()
                    require(u.error == nil, "TaskInfo unarchiver error: \\(String(describing: u.error))")
                    require(obj != nil, "TaskInfo nil")
                    return obj!
                }
                let ti = unarchiveTaskInfo("%s")
                require((ti.value(forKey: "identifier") as! UInt) == 7, "ti identifier")
                require((ti.value(forKey: "taskKind") as! UInt) == 2, "ti taskKind")
                require((ti.value(forKey: "creationTime") as! Double) == 818767000.5, "ti creationTime")
                require((ti.value(forKey: "state") as! Int) == 3, "ti state")
                require((ti.value(forKey: "suspendCount") as! UInt) == 0, "ti suspendCount")
                require((ti.value(forKey: "taskDescription") as! String) == "fetch catalog", "ti desc")
                require((ti.value(forKey: "bundleID") as! String) == "com.apple.mobileassetd", "ti bundleID")
                require((ti.value(forKey: "sessionID") as! String) == "com.apple.mobileassetd.background", "ti sessionID")
                require((ti.value(forKey: "uniqueIdentifier") as! UUID).uuidString == "11111111-2222-3333-4444-555555555555", "ti uuid")
                require((ti.value(forKey: "countOfBytesReceived") as! Int64) == 1234, "ti rx")
                require((ti.value(forKey: "countOfBytesSent") as! Int64) == 4, "ti tx")
                require((ti.value(forKey: "countOfBytesExpectedToSend") as! Int64) == 4, "ti expTx")
                require((ti.value(forKey: "countOfBytesExpectedToReceive") as! Int64) == 1234, "ti expRx")
                require((ti.value(forKey: "originalRequest") as! URLRequest).url?.absoluteString == "https://mesu.apple.com/assets/watch/catalog.xml", "ti origReq")
                require((ti.value(forKey: "currentRequest") as! URLRequest).httpMethod == "POST", "ti currReq")
                require((ti.value(forKey: "response") as! HTTPURLResponse).statusCode == 200, "ti resp")
                let tiErr = ti.value(forKey: "error") as! NSError
                require(tiErr.domain == NSURLErrorDomain, "ti err domain")
                require(tiErr.code == -999, "ti err code")
                require(tiErr.localizedDescription == "cancelled", "ti err desc")
                require((tiErr.userInfo[NSURLErrorFailingURLStringErrorKey] as? String) == "https://mesu.apple.com/assets/watch/catalog.xml", "ti err failingUrl")

                // 3b. __NSCFURLSessionTaskInfo running (nullable response/error/uuid, expectedToReceive=-1)
                let tiRun = unarchiveTaskInfo("%s")
                require((tiRun.value(forKey: "identifier") as! UInt) == 8, "tiRun identifier")
                require((tiRun.value(forKey: "taskKind") as! UInt) == 2, "tiRun taskKind")
                require((tiRun.value(forKey: "state") as! Int) == 0, "tiRun state")
                require((tiRun.value(forKey: "suspendCount") as! UInt) == 1, "tiRun suspendCount")
                require((tiRun.value(forKey: "countOfBytesExpectedToReceive") as! Int64) == -1, "tiRun expRx -1")
                require(tiRun.value(forKey: "response") == nil, "tiRun resp nil")
                require(tiRun.value(forKey: "error") == nil, "tiRun err nil")

                // 4a. ErrorUserInfo NSDictionary
                let uiData = Data(base64Encoded: "%s")!
                let uiU = try! NSKeyedUnarchiver(forReadingFrom: uiData)
                uiU.requiresSecureCoding = true
                let ui = uiU.decodeObject(of: [NSDictionary.self, NSString.self], forKey: NSKeyedArchiveRootObjectKey) as? NSDictionary
                uiU.finishDecoding()
                require(uiU.error == nil, "userInfo error: \\(String(describing: uiU.error))")
                require(ui != nil, "userInfo nil")
                require((ui![NSLocalizedDescriptionKey] as? String) == "The Internet connection appears to be offline.", "ui desc")
                require((ui![NSURLErrorFailingURLStringErrorKey] as? String) == "https://mesu.apple.com/assets/watch/catalog.xml", "ui failingUrl")

                // 4b. Standalone NSError (-1009)
                let err1009 = unarchive(NSError.self, "%s")
                require(err1009.domain == NSURLErrorDomain, "err1009 domain")
                require(err1009.code == -1009, "err1009 code")
                require(err1009.localizedDescription == "The Internet connection appears to be offline.", "err1009 desc")
                require((err1009.userInfo[NSURLErrorFailingURLStringErrorKey] as? String) == "https://mesu.apple.com/assets/watch/catalog.xml", "err1009 failingUrl")

                print("CFNETWORK_SECURE_UNARCHIVE_ALL_PASS")
                """.formatted(
                b64.encodeToString(NsurlSessionArchiveCodec.encodeRequest(reqGet)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeRequest(reqPost)),
                b64.encodeToString(encodedLargePost),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeHttpResponse(resp200)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeHttpResponse(resp302)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeHttpResponse(resp404)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeTaskInfo(taskCompleted)),
                b64.encodeToString(NsurlSessionArchiveCodec.encodeTaskInfo(taskRunning)),
                b64.encodeToString(errUserInfoBytes),
                b64.encodeToString(err1009Bytes));

        Process process = new ProcessBuilder("/usr/bin/swift", "-")
                .redirectErrorStream(true)
                .start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(swiftScript.getBytes(StandardCharsets.UTF_8));
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue("Swift CFNetwork verifier timed out", process.waitFor(30, TimeUnit.SECONDS));
        assertEquals("Swift CFNetwork verifier failed: " + output, 0, process.exitValue());
        assertTrue("Expected pass marker in output: " + output, output.contains("CFNETWORK_SECURE_UNARCHIVE_ALL_PASS"));
    }
}
