package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

public final class DiagnosticLogPolicyTest {
    @After public void reset() { DiagnosticLogPolicy.setVerbose(false); }

    @Test public void releaseDefaultIsQuiet() {
        assertFalse(DiagnosticLogPolicy.verbose());
    }

    @Test public void perPacketTrafficIsRoutine() {
        for (String line : new String[]{
                "[ERTM TX] RR: reqSeq=12",
                "[ERTM RX cid=0x0041] iframe: txSeq=3 reqSeq=4 sduLen=10 expectedSeq=3 unacked=0 nextTx=4",
                "[ERTM ACK IGNORED cid=0x0041] reqSeq=1 base=2 dist=63 unacked=0 nextTx=2 lastInfoReqSeq=1",
                "NORMAL IDS RX 1/1 TX: cid=0x0041 fragment=1/1 aclBytes=27; bytes logged=false",
                "NORMAL ERTM KEEPALIVE RR TX: cid=0x0041 fragment=1/1 aclBytes=12; bytes logged=false",
                "NORMAL RX: cid=0x0041 payloadBytes=2; bytes logged=false",
                "HCI ACL CREDIT STATUS: used=1/4 sent=10953 completed=10952 reclaimed=0",
                "[TCP RX] port 61314->50281: seq=1 ack=2 len=0 flags=0x10",
                "[Lowpan OUT] src=a dst=b nextHdr=6 hopL=64 upLen=20",
                "[LiveIds] acceptFrame: rxPayload=12 -> ertmFrames=1 idsEvents=0 passthroughIp=0",
                "IDS EVENT: type=ACK_SENT service=nano-class-c topic=none protobufType=none",
                "IDS EVENT: type=PROTOBUF_RECEIVED service=nano-class-c topic=x",
        }) {
            assertTrue(line, DiagnosticLogPolicy.isRoutineTraffic(line));
            assertFalse(line, DiagnosticLogPolicy.shouldLog(line));
        }
    }

    @Test public void errorsRetransmissionsAndStateChangesAreAlwaysKept() {
        for (String line : new String[]{
                "[ERTM RX] REJ reqSeq=4 retransmitting 2 frames (unacked=2)",
                "[ERTM TX] timer retransmit: txSeq=5 frames=1 send=1",
                "[TCP TX RETRANSMIT] timer streams=C:61314->50281=741",
                "HCI ACL CREDIT WAIT: used=4/4 sent=10953 completed=10949 reclaimed=0",
                "IDS EVENT: type=CONTROL_HELLO_RECEIVED service=control",
                "IDS EVENT: type=SEND_FAILED service=nano-class-c",
                "LINK POWER: mode=IOS (configured=IOS)",
                "LE PARAMETERS: now interval=75.00ms latency=4 timeout=5000ms (idle).",
                "",
        }) assertTrue(line, DiagnosticLogPolicy.shouldLog(line));
        assertTrue(DiagnosticLogPolicy.shouldLog(null));
    }

    @Test public void verboseReEnablesEverything() {
        DiagnosticLogPolicy.setVerbose(true);
        assertTrue(DiagnosticLogPolicy.shouldLog("[ERTM TX] RR: reqSeq=12"));
        assertTrue(DiagnosticLogPolicy.isRoutineTraffic("[ERTM TX] RR: reqSeq=12"));
    }
}
