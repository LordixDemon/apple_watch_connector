package dev.applewatchandroid.bridge;

import org.junit.Test;
import static org.junit.Assert.*;

public final class OperationalTcpRetryTest {
    @Test public void lostRequestRecoversWhileBackgroundFramesKeepTheLinkBusy() {
        byte[] phone=new byte[16],watch=new byte[16];phone[15]=1;watch[15]=2;
        try(var pipe=new L2capErtmSession(0x40,0x41,false);
                var sender=Ipv6TcpStream.passiveEstablished(phone,watch,49152,61314,1000,7000);
                var receiver=Ipv6TcpStream.passiveEstablished(watch,phone,61314,49152,7000,1000)) {
            byte[] request={8,1};
            // TCP was not acknowledged even though the lower transport kept progressing.
            for(byte[] packet:sender.send(request))java.util.Arrays.fill(packet,(byte)0);
            for(int i=0;i<6;i++)pipe.sendInformation(new byte[]{1});
            for(int i=1;i<=8;i++) {
                try(var ignored=pipe.accept(L2capErtmCodec.encodeSupervisoryFrame(
                        0x40,L2capErtmCodec.SUPERVISORY_RR,i,false,false,false))) { }
                pipe.sendInformation(new byte[]{1});
                assertEquals(6,pipe.outstandingCount());
            }
            assertTrue("Busy background traffic must not suppress the operational TCP timer",
                    ModernIdsSessionRunner.canRetryTcp(true,false,pipe.outstandingCount(),sender.unacknowledgedSendBytes()));
            var retry=sender.retransmitOutstanding();
            assertEquals(1,retry.size());
            byte[] framed=pipe.sendInformation(retry.get(0));
            var frame=L2capErtmCodec.decode(0x41,framed,false);
            try(var delivered=receiver.accept(frame.information)) {
                assertEquals(1,delivered.deliveredBytes().size());
                assertArrayEquals(request,delivered.deliveredBytes().get(0));
                for(byte[] ack:delivered.outboundPackets())try(var ignored=sender.accept(ack)) { }
                assertEquals(0,sender.unacknowledgedSendBytes());
            } finally {
                java.util.Arrays.fill(framed,(byte)0);java.util.Arrays.fill(frame.information,(byte)0);
                for(byte[] packet:retry)java.util.Arrays.fill(packet,(byte)0);
            }
        }
    }
    @Test public void setupAndBackpressureKeepTheirOriginalGates() {
        for(int outstanding=5;outstanding<=15;outstanding++)
            assertFalse(ModernIdsSessionRunner.canRetryTcp(false,false,outstanding,413));
        assertTrue(ModernIdsSessionRunner.canRetryTcp(false,false,1,413));
        assertFalse(ModernIdsSessionRunner.canRetryTcp(true,true,6,413));
        assertFalse(ModernIdsSessionRunner.canRetryTcp(true,false,6,0));
    }
}
