package dev.applewatchandroid.bridge;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
import static dev.applewatchandroid.bridge.SharedHciAclBudget.Client.*;

public class SharedHciCommandQueueTest {
    private static byte[] command(int opcode) { return new byte[]{(byte)opcode,(byte)(opcode>>8),0}; }
    private static byte[] complete(int opcode,int credits) { return new byte[]{0x0e,4,(byte)credits,(byte)opcode,(byte)(opcode>>8),0}; }
    @Test public void sameOpcodeFromBothStacksIsSerializedAndRepliesCannotCross() {
        var queue=new SharedHciCommandQueue();
        byte[] input=command(0x1005);queue.offer(ANDROID,input);queue.offer(WATCH,input);Arrays.fill(input,(byte)0);
        var first=queue.next();assertEquals(ANDROID,first.client());assertEquals(0x1005,first.opcode());assertNull(queue.next());
        assertEquals(ANDROID,queue.response(complete(0x1005,4)));assertArrayEquals(new byte[3],first.bytes());
        assertEquals(WATCH,queue.next().client());assertNull(queue.next());
        assertEquals(WATCH,queue.response(complete(0x1005,1)));assertNull(queue.next());
    }
    @Test public void burstTrafficDoesNotStarveEitherStack() {
        var queue=new SharedHciCommandQueue();
        for(int i=0;i<64;i++) { queue.offer(ANDROID,command(0x1005));queue.offer(WATCH,command(0x2002)); }
        for(int i=0;i<128;i++) {
            var next=queue.next();assertEquals(i%2==0?ANDROID:WATCH,next.client());
            int opcode=next.opcode();assertEquals(next.client(),queue.response(complete(opcode,1)));
        }
        assertNull(queue.next());
    }
    @Test public void asynchronousStatusReleasesTheCommandSlotButZeroCreditsDoNot() {
        var queue=new SharedHciCommandQueue();queue.offer(WATCH,command(0x200d));queue.offer(ANDROID,command(0x1001));
        // Android is chosen first when both queues were initially nonempty.
        assertEquals(ANDROID,queue.next().client());queue.response(complete(0x1001,1));
        assertEquals(WATCH,queue.next().client());
        assertEquals(WATCH,queue.response(new byte[]{0x0f,4,0,0,0x0d,0x20}));
        queue.offer(ANDROID,command(0x1009));assertNull(queue.next());
        assertNull(queue.response(complete(0,1)));assertEquals(ANDROID,queue.next().client());
    }
    @Test public void mismatchedReplyAndMalformedInputDoNotConsumeThePendingCommand() {
        var queue=new SharedHciCommandQueue();queue.offer(WATCH,command(0x2019));queue.next();
        assertThrows(IllegalStateException.class,()->queue.response(complete(0x1005,1)));
        assertThrows(IllegalArgumentException.class,()->queue.response(new byte[]{0x0e,5,1,0x19,0x20,0}));
        assertEquals(WATCH,queue.response(complete(0x2019,1)));
        assertThrows(IllegalArgumentException.class,()->queue.offer(WATCH,new byte[]{1,0,2}));
    }
    @Test public void shutdownAndClientDetachWipeQueuedKeyBearingCommands() {
        var queue=new SharedHciCommandQueue();queue.offer(WATCH,command(0x2019));var inFlight=queue.next();
        queue.offer(ANDROID,command(0x1001));queue.offer(WATCH,command(0x200d));queue.removeQueued(WATCH);
        queue.response(complete(0x2019,1));assertEquals(ANDROID,queue.next().client());
        queue.close();assertArrayEquals(new byte[3],inFlight.bytes());assertNull(queue.next());
    }
    @Test public void radioControlCommandsDoNotBelongToOrGetCancelledWithEitherClient() {
        var queue=new SharedHciCommandQueue();queue.offer(ANDROID,command(0x1001));
        queue.offerInternal(command(0x2027));queue.offer(WATCH,command(0x200d));queue.removeQueued(WATCH);
        var control=queue.next();assertNull(control.client());assertEquals(0x2027,control.opcode());
        assertNull(queue.next());assertSame(control,queue.pending());
        assertNull(queue.response(complete(0x2027,1)));assertArrayEquals(new byte[3],control.bytes());
        assertEquals(ANDROID,queue.next().client());
    }
    @Test public void oneBlockedLeInitiationDoesNotBlockTheOtherClientsCancellation() {
        var queue=new SharedHciCommandQueue();queue.offer(ANDROID,command(0x200d));queue.offer(WATCH,command(0x200e));
        assertEquals(WATCH,queue.peek(c->c.opcode()!=0x200d).client());
        assertEquals(WATCH,queue.next(c->c.opcode()!=0x200d).client());queue.response(complete(0x200e,1));
        assertNull(queue.next(c->c.opcode()!=0x200d));assertEquals(ANDROID,queue.next().client());
    }
}
