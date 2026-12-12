package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.Test;

public final class NsurlSessionProxyCodecTest {

    @Test
    public void messageTypeConstantsAndNamesMatchVerifiedNsurlsessiondProtocol() {
        assertEquals("com.apple.private.alloy.nsurlsessionproxy", NsurlSessionProxyCodec.TOPIC);
        assertEquals(1, NsurlSessionProxyCodec.TYPE_CREATE_SESSION);
        assertEquals(2, NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST);
        assertEquals(3, NsurlSessionProxyCodec.TYPE_CANCEL_TASK);
        assertEquals(4, NsurlSessionProxyCodec.TYPE_SUSPEND_TASK);
        assertEquals(5, NsurlSessionProxyCodec.TYPE_RESUME_TASK);
        assertEquals(6, NsurlSessionProxyCodec.TYPE_SET_TASK_DESCRIPTION);
        assertEquals(7, NsurlSessionProxyCodec.TYPE_SET_TASK_PRIORITY);
        assertEquals(8, NsurlSessionProxyCodec.TYPE_INVALIDATE_SESSION);
        assertEquals(1001, NsurlSessionProxyCodec.TYPE_DID_RECEIVE_CHALLENGE);
        assertEquals(1002, NsurlSessionProxyCodec.TYPE_WILL_SEND_REQUEST);
        assertEquals(1003, NsurlSessionProxyCodec.TYPE_DID_RECEIVE_RESPONSE);
        assertEquals(1004, NsurlSessionProxyCodec.TYPE_DID_SEND_BODY_DATA);
        assertEquals(1005, NsurlSessionProxyCodec.TYPE_TASK_COMPLETED);
        assertEquals(1006, NsurlSessionProxyCodec.TYPE_DID_RECEIVE_DATA);
        assertEquals(1007, NsurlSessionProxyCodec.TYPE_TASK_WILL_BE_RETRIED);
        assertEquals(1008, NsurlSessionProxyCodec.TYPE_SESSION_BECAME_INVALID);
        assertEquals(1009, NsurlSessionProxyCodec.TYPE_TASK_WAITING);
        assertEquals(1010, NsurlSessionProxyCodec.TYPE_GET_AUTH_HEADERS);
        assertEquals(1011, NsurlSessionProxyCodec.TYPE_OPEN_BODY_STREAM);
        assertEquals(1012, NsurlSessionProxyCodec.TYPE_WILL_PERFORM_REDIRECTION);
        assertEquals(2001, NsurlSessionProxyCodec.TYPE_UPLOAD_BODY_DATA);
        assertEquals(3001, NsurlSessionProxyCodec.TYPE_OPEN_SOCKET);
        assertEquals(10000, NsurlSessionProxyCodec.TYPE_STARTED_UP);

        int[] allTypes = {
                1, 2, 3, 4, 5, 6, 7, 8,
                1001, 1002, 1003, 1004, 1005, 1006, 1007, 1008, 1009, 1010, 1011, 1012,
                2001, 3001, 10000
        };
        for (int type : allTypes) {
            String name = NsurlSessionProxyCodec.messageTypeName(type);
            assertFalse("Known pbType " + type + " should have a named label", name.startsWith("Unknown"));
        }
        assertEquals("Unknown(9999)", NsurlSessionProxyCodec.messageTypeName(9999));
    }

    @Test
    public void roundTripsSessionAndTaskSubmessages() {
        NsurlSessionProxyCodec.SessionMessage session = new NsurlSessionProxyCodec.SessionMessage(
                "com.apple.mobileassetd.background",
                "11111111-2222-3333-4444-555555555555",
                42L,
                200L,
                "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE");
        byte[] encodedSession = NsurlSessionProxyCodec.encodeSessionMessage(session);
        assertEquals(session, NsurlSessionProxyCodec.decodeSessionMessage(encodedSession));

        // Negative idsPriority (int64) must round-trip cleanly too.
        NsurlSessionProxyCodec.SessionMessage negPriority = new NsurlSessionProxyCodec.SessionMessage(
                "sess", null, 1L, -100L, "launch-uuid");
        assertEquals(
                negPriority,
                NsurlSessionProxyCodec.decodeSessionMessage(
                        NsurlSessionProxyCodec.encodeSessionMessage(negPriority)));

        NsurlSessionProxyCodec.TaskMessage task = new NsurlSessionProxyCodec.TaskMessage(session, 7L);
        byte[] encodedTask = NsurlSessionProxyCodec.encodeTaskMessage(task);
        assertEquals(task, NsurlSessionProxyCodec.decodeTaskMessage(encodedTask));
    }

    @Test
    public void createSessionAbsentFieldDefaultsAndLosslessEcho() {
        NsurlSessionProxyCodec.SessionMessage session = sampleSession(1L);
        byte[] config = new byte[] {1, 2, 3, 4};

        // Construct watchOS 5 style CreateSession where fields 3..8 are omitted on the wire.
        NsurlSessionProxyCodec.CreateSession watchMinimal = new NsurlSessionProxyCodec.CreateSession(
                session, config, null, null, null, null, null, null);
        byte[] encoded = NsurlSessionProxyCodec.encodeCreateSession(watchMinimal);
        NsurlSessionProxyCodec.CreateSession decoded = NsurlSessionProxyCodec.decodeCreateSession(encoded);

        assertEquals(session, decoded.session());
        assertArrayEquals(config, decoded.configuration());

        // Verified watchOS 5 defaults: field 3 -> false, fields 4..8 -> true.
        assertFalse(decoded.supportsRedirects());
        assertTrue(decoded.delegateImplementsWillSendRequest());
        assertTrue(decoded.delegateImplementsSessionAuthChallenge());
        assertTrue(decoded.delegateImplementsTaskAuthChallenge());
        assertTrue(decoded.delegateImplementsWillPerformRedirection());
        assertTrue(decoded.delegateImplementsDidReceiveResponse());

        // Raw presence flags remain false so echo reply mirrors the incoming wire payload identically.
        assertFalse(decoded.hasSupportsRedirects());
        assertFalse(decoded.hasDelegateImplementsWillSendRequest());
        assertFalse(decoded.hasDelegateImplementsSessionAuthChallenge());
        assertFalse(decoded.hasDelegateImplementsTaskAuthChallenge());
        assertFalse(decoded.hasDelegateImplementsWillPerformRedirection());
        assertFalse(decoded.hasDelegateImplementsDidReceiveResponse());
        assertArrayEquals(encoded, NsurlSessionProxyCodec.encodeCreateSession(decoded));

        // Explicit opposite flags override defaults cleanly and preserve has* == true.
        NsurlSessionProxyCodec.CreateSession explicit = NsurlSessionProxyCodec.CreateSession.of(
                session, config, true, false, false, false, false, false);
        NsurlSessionProxyCodec.CreateSession decodedExplicit =
                NsurlSessionProxyCodec.decodeCreateSession(NsurlSessionProxyCodec.encodeCreateSession(explicit));
        assertEquals(explicit, decodedExplicit);
        assertTrue(decodedExplicit.supportsRedirects());
        assertFalse(decodedExplicit.delegateImplementsWillSendRequest());
        assertFalse(decodedExplicit.delegateImplementsSessionAuthChallenge());
        assertFalse(decodedExplicit.delegateImplementsTaskAuthChallenge());
        assertFalse(decodedExplicit.delegateImplementsWillPerformRedirection());
        assertFalse(decodedExplicit.delegateImplementsDidReceiveResponse());
        assertTrue(decodedExplicit.hasSupportsRedirects());
        assertTrue(decodedExplicit.hasDelegateImplementsWillSendRequest());
        assertTrue(decodedExplicit.hasDelegateImplementsSessionAuthChallenge());
        assertTrue(decodedExplicit.hasDelegateImplementsTaskAuthChallenge());
        assertTrue(decodedExplicit.hasDelegateImplementsWillPerformRedirection());
        assertTrue(decodedExplicit.hasDelegateImplementsDidReceiveResponse());
    }

    @Test
    public void proxyErrorEncodesNegativeNsIntegerAsTenByteTwosComplementUint64Varint() {
        byte[] userInfo = new byte[] {0x62, 0x70, 0x6c, 0x69, 0x73, 0x74, 0x30, 0x30};
        for (long code : new long[] {-999L, -1009L, -1001L, Long.MIN_VALUE, 0L, 404L}) {
            NsurlSessionProxyCodec.ProxyError error = new NsurlSessionProxyCodec.ProxyError(
                    7, "NSURLErrorDomain", code, userInfo);
            byte[] encoded = NsurlSessionProxyCodec.encodeProxyError(error);

            // Field 1 (version) MUST be omitted when encoding.
            NsurlSessionProxyCodec.ProxyError decoded = NsurlSessionProxyCodec.decodeProxyError(encoded);
            assertNull(decoded.version());
            assertEquals("NSURLErrorDomain", decoded.domain());
            assertEquals(Long.valueOf(code), decoded.code());
            assertArrayEquals(userInfo, decoded.userInfo());
        }

        // Verify exact 10-byte varint wire encoding of -999L (0xfffffffffffffc19) on tag 3 (0x18).
        NsurlSessionProxyCodec.ProxyError cancelled =
                new NsurlSessionProxyCodec.ProxyError(null, -999L, null);
        byte[] wire = NsurlSessionProxyCodec.encodeProxyError(cancelled);
        assertEquals(11, wire.length); // 1 byte tag (0x18) + 10 bytes two's-complement uint64 varint
        assertEquals(0x18, wire[0] & 0xff);
        assertEquals(0x99, wire[1] & 0xff);
        assertEquals(0xf8, wire[2] & 0xff);
        for (int i = 3; i <= 9; i++) {
            assertEquals(0xff, wire[i] & 0xff);
        }
        assertEquals(0x01, wire[10] & 0xff);
        assertEquals(Long.valueOf(-999L), NsurlSessionProxyCodec.decodeProxyError(wire).code());
    }

    @Test
    public void omitsVersionWhenEncodingProxyRequestResponseErrorAndStartedUpButDecodesIncomingVersion() {
        // Incoming ProxyRequest with field 1 = 2, field 2 = [0xAA, 0xBB]
        byte[] rawReq = concat(tagVarint(1, 2L), tagBytes(2, new byte[] {(byte) 0xAA, (byte) 0xBB}));
        NsurlSessionProxyCodec.ProxyRequest req = NsurlSessionProxyCodec.decodeProxyRequest(rawReq);
        assertEquals(Integer.valueOf(2), req.version());
        assertArrayEquals(new byte[] {(byte) 0xAA, (byte) 0xBB}, req.archiveList());
        byte[] reencodedReq = NsurlSessionProxyCodec.encodeProxyRequest(req);
        assertNull(NsurlSessionProxyCodec.decodeProxyRequest(reencodedReq).version());
        assertArrayEquals(new byte[] {(byte) 0xAA, (byte) 0xBB},
                NsurlSessionProxyCodec.decodeProxyRequest(reencodedReq).archiveList());

        // Incoming ProxyResponse with field 1 = 3, field 2 = [0xCC]
        byte[] rawResp = concat(tagVarint(1, 3L), tagBytes(2, new byte[] {(byte) 0xCC}));
        NsurlSessionProxyCodec.ProxyResponse resp = NsurlSessionProxyCodec.decodeProxyResponse(rawResp);
        assertEquals(Integer.valueOf(3), resp.version());
        byte[] reencodedResp = NsurlSessionProxyCodec.encodeProxyResponse(resp);
        assertNull(NsurlSessionProxyCodec.decodeProxyResponse(reencodedResp).version());
        assertArrayEquals(new byte[] {(byte) 0xCC},
                NsurlSessionProxyCodec.decodeProxyResponse(reencodedResp).archiveList());

        // Incoming ProxyError with field 1 = 4
        byte[] rawErr = concat(tagVarint(1, 4L), tagString(2, "NSURLErrorDomain"), tagVarint(3, -1009L));
        NsurlSessionProxyCodec.ProxyError err = NsurlSessionProxyCodec.decodeProxyError(rawErr);
        assertEquals(Integer.valueOf(4), err.version());
        assertEquals(Long.valueOf(-1009L), err.code());
        assertNull(NsurlSessionProxyCodec.decodeProxyError(NsurlSessionProxyCodec.encodeProxyError(err)).version());

        // Incoming StartedUp with field 1 = 1, field 2 = launchUUID
        byte[] rawStarted = concat(tagVarint(1, 1L), tagString(2, "12345678-1234-1234-1234-1234567890AB"));
        NsurlSessionProxyCodec.StartedUp started = NsurlSessionProxyCodec.decodeStartedUp(rawStarted);
        assertEquals(Integer.valueOf(1), started.version());
        assertEquals("12345678-1234-1234-1234-1234567890AB", started.launchUUID());
        byte[] reencodedStarted = NsurlSessionProxyCodec.encodeStartedUp(started);
        NsurlSessionProxyCodec.StartedUp decodedStarted = NsurlSessionProxyCodec.decodeStartedUp(reencodedStarted);
        assertNull(decodedStarted.version());
        assertEquals("12345678-1234-1234-1234-1234567890AB", decodedStarted.launchUUID());
    }

    @Test
    public void roundTripsAllControlCallbackAndStreamingMessageTypes() {
        NsurlSessionProxyCodec.SessionMessage session = sampleSession(5L);
        NsurlSessionProxyCodec.TaskMessage task = new NsurlSessionProxyCodec.TaskMessage(session, 11L);
        NsurlSessionProxyCodec.ProxyRequest req1 = new NsurlSessionProxyCodec.ProxyRequest(new byte[] {10, 20});
        NsurlSessionProxyCodec.ProxyRequest req2 = new NsurlSessionProxyCodec.ProxyRequest(new byte[] {30, 40});
        NsurlSessionProxyCodec.ProxyResponse resp = new NsurlSessionProxyCodec.ProxyResponse(new byte[] {50, 60});
        NsurlSessionProxyCodec.ProxyError err = new NsurlSessionProxyCodec.ProxyError(
                "NSURLErrorDomain", -1009L, new byte[] {70, 80});

        // pbType=2 DataTaskWithRequest (req & resp)
        NsurlSessionProxyCodec.DataTaskWithRequest dataTask =
                new NsurlSessionProxyCodec.DataTaskWithRequest(task, req1, req2, 99L);
        assertEquals(dataTask, NsurlSessionProxyCodec.decodeDataTaskWithRequest(
                NsurlSessionProxyCodec.encodeDataTaskWithRequest(dataTask)));

        NsurlSessionProxyCodec.DataTaskWithRequestReply replyNoTask =
                new NsurlSessionProxyCodec.DataTaskWithRequestReply(null, new byte[] {1, 2, 3});
        assertEquals(replyNoTask, NsurlSessionProxyCodec.decodeDataTaskWithRequestReply(
                NsurlSessionProxyCodec.encodeDataTaskWithRequestReply(replyNoTask)));
        NsurlSessionProxyCodec.DataTaskWithRequestReply replyWithTask =
                new NsurlSessionProxyCodec.DataTaskWithRequestReply(task, new byte[] {4, 5, 6});
        assertEquals(replyWithTask, NsurlSessionProxyCodec.decodeDataTaskWithRequestReply(
                NsurlSessionProxyCodec.encodeDataTaskWithRequestReply(replyWithTask)));

        // pbType=3 CancelTask, pbType=4 SuspendTask
        NsurlSessionProxyCodec.CancelTask cancel = new NsurlSessionProxyCodec.CancelTask(task);
        assertEquals(cancel, NsurlSessionProxyCodec.decodeCancelTask(
                NsurlSessionProxyCodec.encodeCancelTask(cancel)));

        NsurlSessionProxyCodec.SuspendTask suspend = new NsurlSessionProxyCodec.SuspendTask(task);
        assertEquals(suspend, NsurlSessionProxyCodec.decodeSuspendTask(
                NsurlSessionProxyCodec.encodeSuspendTask(suspend)));

        // pbType=5 ResumeTask
        NsurlSessionProxyCodec.ResumeTask resume = new NsurlSessionProxyCodec.ResumeTask(task, new byte[] {9, 8});
        assertEquals(resume, NsurlSessionProxyCodec.decodeResumeTask(
                NsurlSessionProxyCodec.encodeResumeTask(resume)));

        // pbType=6 SetTaskDescription
        NsurlSessionProxyCodec.SetTaskDescription desc =
                new NsurlSessionProxyCodec.SetTaskDescription(task, "software update catalog");
        assertEquals(desc, NsurlSessionProxyCodec.decodeSetTaskDescription(
                NsurlSessionProxyCodec.encodeSetTaskDescription(desc)));

        // pbType=7 SetTaskPriority (including high-bit uint32)
        for (int prio : new int[] {0, 500, 1000, 0x80000000, 0xffffffff}) {
            NsurlSessionProxyCodec.SetTaskPriority setPrio =
                    new NsurlSessionProxyCodec.SetTaskPriority(task, prio);
            assertEquals(setPrio, NsurlSessionProxyCodec.decodeSetTaskPriority(
                    NsurlSessionProxyCodec.encodeSetTaskPriority(setPrio)));
        }

        // pbType=8 InvalidateSession
        NsurlSessionProxyCodec.InvalidateSession invTrue =
                new NsurlSessionProxyCodec.InvalidateSession(session, Boolean.TRUE);
        assertEquals(invTrue, NsurlSessionProxyCodec.decodeInvalidateSession(
                NsurlSessionProxyCodec.encodeInvalidateSession(invTrue)));
        NsurlSessionProxyCodec.InvalidateSession invAbsent =
                new NsurlSessionProxyCodec.InvalidateSession(session, null);
        NsurlSessionProxyCodec.InvalidateSession invAbsentDecoded =
                NsurlSessionProxyCodec.decodeInvalidateSession(
                        NsurlSessionProxyCodec.encodeInvalidateSession(invAbsent));
        assertFalse(invAbsentDecoded.shouldCancel());
        assertFalse(invAbsentDecoded.hasShouldCancel());

        // pbType=1002 WillSendRequest
        NsurlSessionProxyCodec.WillSendRequest willSend =
                new NsurlSessionProxyCodec.WillSendRequest(task, req1, Boolean.TRUE);
        assertEquals(willSend, NsurlSessionProxyCodec.decodeWillSendRequest(
                NsurlSessionProxyCodec.encodeWillSendRequest(willSend)));

        // pbType=1003 DidReceiveResponse & DidReceiveResponseReply
        NsurlSessionProxyCodec.DidReceiveResponse didResp =
                new NsurlSessionProxyCodec.DidReceiveResponse(task, resp);
        assertEquals(didResp, NsurlSessionProxyCodec.decodeDidReceiveResponse(
                NsurlSessionProxyCodec.encodeDidReceiveResponse(didResp)));
        for (int disposition : new int[] {
                NsurlSessionProxyCodec.DISPOSITION_CANCEL,
                NsurlSessionProxyCodec.DISPOSITION_ALLOW,
                NsurlSessionProxyCodec.DISPOSITION_BECOME_DOWNLOAD,
                NsurlSessionProxyCodec.DISPOSITION_BECOME_STREAM,
                -1
        }) {
            NsurlSessionProxyCodec.DidReceiveResponseReply respReply =
                    new NsurlSessionProxyCodec.DidReceiveResponseReply(task, disposition);
            assertEquals(respReply, NsurlSessionProxyCodec.decodeDidReceiveResponseReply(
                    NsurlSessionProxyCodec.encodeDidReceiveResponseReply(respReply)));
        }

        // pbType=1004 DidSendBodyData
        NsurlSessionProxyCodec.DidSendBodyData didSendBody =
                new NsurlSessionProxyCodec.DidSendBodyData(task, 512L, 1024L, 2048L);
        assertEquals(didSendBody, NsurlSessionProxyCodec.decodeDidSendBodyData(
                NsurlSessionProxyCodec.encodeDidSendBodyData(didSendBody)));

        // pbType=1005 TaskCompleted (success & error)
        NsurlSessionProxyCodec.TaskCompleted completedOk =
                new NsurlSessionProxyCodec.TaskCompleted(task, null, new byte[] {11, 22});
        assertEquals(completedOk, NsurlSessionProxyCodec.decodeTaskCompleted(
                NsurlSessionProxyCodec.encodeTaskCompleted(completedOk)));
        NsurlSessionProxyCodec.TaskCompleted completedErr =
                new NsurlSessionProxyCodec.TaskCompleted(task, err, new byte[] {33, 44});
        assertEquals(completedErr, NsurlSessionProxyCodec.decodeTaskCompleted(
                NsurlSessionProxyCodec.encodeTaskCompleted(completedErr)));

        // pbType=1006 DidReceiveData & DidReceiveDataReply
        NsurlSessionProxyCodec.DidReceiveData didData =
                new NsurlSessionProxyCodec.DidReceiveData(task, "chunk-payload".getBytes(StandardCharsets.UTF_8));
        assertEquals(didData, NsurlSessionProxyCodec.decodeDidReceiveData(
                NsurlSessionProxyCodec.encodeDidReceiveData(didData)));
        NsurlSessionProxyCodec.DidReceiveDataReply didDataReply =
                new NsurlSessionProxyCodec.DidReceiveDataReply(task);
        assertEquals(didDataReply, NsurlSessionProxyCodec.decodeDidReceiveDataReply(
                NsurlSessionProxyCodec.encodeDidReceiveDataReply(didDataReply)));

        // pbType=1008 SessionBecameInvalid (with & without error)
        NsurlSessionProxyCodec.SessionBecameInvalid invalidNoErr =
                new NsurlSessionProxyCodec.SessionBecameInvalid(session, null);
        assertEquals(invalidNoErr, NsurlSessionProxyCodec.decodeSessionBecameInvalid(
                NsurlSessionProxyCodec.encodeSessionBecameInvalid(invalidNoErr)));
        NsurlSessionProxyCodec.SessionBecameInvalid invalidWithErr =
                new NsurlSessionProxyCodec.SessionBecameInvalid(session, err);
        assertEquals(invalidWithErr, NsurlSessionProxyCodec.decodeSessionBecameInvalid(
                NsurlSessionProxyCodec.encodeSessionBecameInvalid(invalidWithErr)));

        // pbType=1012 WillPerformRedirection & Reply
        NsurlSessionProxyCodec.WillPerformRedirection redir =
                new NsurlSessionProxyCodec.WillPerformRedirection(task, req2, resp);
        assertEquals(redir, NsurlSessionProxyCodec.decodeWillPerformRedirection(
                NsurlSessionProxyCodec.encodeWillPerformRedirection(redir)));
        NsurlSessionProxyCodec.WillPerformRedirectionReply redirReply =
                new NsurlSessionProxyCodec.WillPerformRedirectionReply(task, req2);
        assertEquals(redirReply, NsurlSessionProxyCodec.decodeWillPerformRedirectionReply(
                NsurlSessionProxyCodec.encodeWillPerformRedirectionReply(redirReply)));

        // pbType=2001 UploadBodyData (non-empty req & empty resp)
        NsurlSessionProxyCodec.UploadBodyData upload =
                new NsurlSessionProxyCodec.UploadBodyData(task, new byte[] {1, 3, 5, 7});
        assertEquals(upload, NsurlSessionProxyCodec.decodeUploadBodyData(
                NsurlSessionProxyCodec.encodeUploadBodyData(upload)));
        NsurlSessionProxyCodec.UploadBodyData emptyUploadReply =
                new NsurlSessionProxyCodec.UploadBodyData(null, null);
        byte[] emptyBytes = NsurlSessionProxyCodec.encodeUploadBodyData(emptyUploadReply);
        assertEquals(0, emptyBytes.length);
        assertEquals(emptyUploadReply, NsurlSessionProxyCodec.decodeUploadBodyData(emptyBytes));

        // pbType=10000 StartedUp
        NsurlSessionProxyCodec.StartedUp startedUp =
                new NsurlSessionProxyCodec.StartedUp("99999999-8888-7777-6666-555555555555");
        assertEquals(startedUp, NsurlSessionProxyCodec.decodeStartedUp(
                NsurlSessionProxyCodec.encodeStartedUp(startedUp)));
    }

    @Test
    public void skipsUnknownProto2FieldsCleanlyAcrossAllValidWireTypes() {
        byte[] base = NsurlSessionProxyCodec.encodeStartedUp(
                new NsurlSessionProxyCodec.StartedUp("UUID-KNOWN"));
        byte[] unknownVarint = tagVarint(99, 123456789L);
        byte[] unknownFixed64 = tagFixed64(100, 0x0102030405060708L);
        byte[] unknownBytes = tagBytes(101, new byte[] {1, 2, 3, 4, 5});
        byte[] unknownFixed32 = tagFixed32(102, 0xAABBCCDD);
        // Valid high field number (> 2^28) exercising full uint32 tag range.
        byte[] highFieldVarint = tagVarint(300_000_000, 7L);

        byte[] combined = concat(unknownVarint, unknownFixed64, base, unknownBytes, unknownFixed32, highFieldVarint);
        NsurlSessionProxyCodec.StartedUp decoded = NsurlSessionProxyCodec.decodeStartedUp(combined);
        assertEquals("UUID-KNOWN", decoded.launchUUID());
        assertNull(decoded.version());
    }

    @Test
    public void rejectsMalformedTruncatedInvalidWireTypeAndOversizedInputs() {
        // Null & oversized
        assertThrows(IllegalArgumentException.class, () -> NsurlSessionProxyCodec.decodeStartedUp(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeDidReceiveData(
                        new byte[NsurlSessionProxyCodec.MAX_MESSAGE_BYTES + 1]));

        // Field number 0 (tag = 0 or tag = 2)
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(new byte[] {0x00}));
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(new byte[] {0x02, 0x00}));

        // Deprecated / invalid wire types 3 (start group), 4 (end group), 6, 7
        for (int badWire : Set.of(3, 4, 6, 7)) {
            byte tag = (byte) ((10 << 3) | badWire);
            assertThrows(
                    "Wire type " + badWire + " must fail closed",
                    IllegalArgumentException.class,
                    () -> NsurlSessionProxyCodec.decodeStartedUp(new byte[] {tag}));
        }

        // Wrong wire type for a known field (StartedUp field 2 expects length-delimited, not varint)
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(tagVarint(2, 42L)));
        // Wrong wire type for CreateSession field 3 (expects varint, not bytes)
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeCreateSession(tagBytes(3, new byte[] {1})));

        // Truncated varint
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(new byte[] {0x08, (byte) 0x80}));

        // Overflowing varint (> 64 bits: 10th byte = 0x02)
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeSessionMessage(new byte[] {
                        0x18,
                        (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff,
                        (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x02
                }));

        // Truncated length-delimited, fixed64, and fixed32 fields
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeDidReceiveData(new byte[] {0x12, 0x05, 0x01, 0x02}));
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(new byte[] {(byte) ((99 << 3) | 1), 1, 2, 3}));
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(new byte[] {(byte) ((99 << 3) | 5), 1, 2}));

        // Invalid boolean value (2)
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeCreateSession(tagVarint(3, 2L)));

        // uint32 overflow on SetTaskPriority.priority and int32 overflow on DidReceiveResponseReply.disposition
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeSetTaskPriority(tagVarint(2, 0x1_0000_0000L)));
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeDidReceiveResponseReply(tagVarint(2, 0x1_0000_0000L)));

        // Invalid UTF-8 in string field
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(
                        tagBytes(2, new byte[] {(byte) 0xff, (byte) 0xfe})));

        // Excessive field count (> 128 unknown fields)
        ByteArrayOutputStream manyFields = new ByteArrayOutputStream();
        byte[] oneField = tagVarint(50, 1L);
        for (int i = 0; i < 129; i++) {
            manyFields.writeBytes(oneField);
        }
        assertThrows(IllegalArgumentException.class,
                () -> NsurlSessionProxyCodec.decodeStartedUp(manyFields.toByteArray()));
    }

    @Test
    public void defensivelyClonesByteArraysAndRedactsSensitiveFieldsInToString() {
        byte[] mutable = new byte[] {1, 2, 3};
        NsurlSessionProxyCodec.DidReceiveData msg =
                new NsurlSessionProxyCodec.DidReceiveData(
                        new NsurlSessionProxyCodec.TaskMessage(sampleSession(1L), 9L),
                        mutable);
        mutable[0] = 99;
        byte[] readBack = msg.receivedData();
        assertNotNull(readBack);
        assertEquals(1, readBack[0]);
        readBack[0] = 77;
        assertEquals(1, msg.receivedData()[0]);

        String rendered = msg.toString();
        assertFalse(rendered.contains("com.apple.mobileassetd.background"));
        assertFalse(rendered.contains("11111111-2222-3333-4444-555555555555"));
        assertFalse(rendered.contains("AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"));
    }

    private static NsurlSessionProxyCodec.SessionMessage sampleSession(long seq) {
        return new NsurlSessionProxyCodec.SessionMessage(
                "com.apple.mobileassetd.background",
                "11111111-2222-3333-4444-555555555555",
                seq,
                200L,
                "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE");
    }

    private static byte[] tagVarint(int field, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
        return out.toByteArray();
    }

    private static byte[] tagBytes(int field, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, value.length);
        out.writeBytes(value);
        return out.toByteArray();
    }

    private static byte[] tagString(int field, String value) {
        return tagBytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] tagFixed64(int field, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 1L);
        for (int i = 0; i < 8; i++) {
            out.write((int) (value >>> (i * 8)) & 0xff);
        }
        return out.toByteArray();
    }

    private static byte[] tagFixed32(int field, int value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 5L);
        for (int i = 0; i < 4; i++) {
            out.write((value >>> (i * 8)) & 0xff);
        }
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        do {
            int next = (int) (v & 0x7fL);
            v >>>= 7;
            out.write(v == 0L ? next : (next | 0x80));
        } while (v != 0L);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }
}
