package dev.applewatchandroid.bridge;

import java.io.File;
import java.util.concurrent.TimeUnit;

/** Fixed wake-only action on the existing private root channel; never dismisses keyguard. */
final class RootPhoneDisplayWake {
    static void submit(BridgeCommandCodec.Request request) {
        var worker=new Thread(()->execute(request,RootPhoneDisplayWake::wake),"WatchUnlockDisplayWake");
        worker.setDaemon(true);worker.start();
    }
    static void execute(BridgeCommandCodec.Request request,Runnable action) {
        long now=BridgeClock.elapsedRealtime();
        if(!WatchUnlockSession.WAKE_COMMAND.equals(request.command())
                || request.deadlineMs()-now>WatchUnlockSession.WAKE_TIMEOUT_MS
                || !ProtocolHost.OPERATIONAL_REQUESTS.canSend(request,now))return;
        try { action.run(); }
        finally { ProtocolHost.OPERATIONAL_REQUESTS.phoneWakeConsumed(request); }
    }
    private static void wake() {
        Process process=null;boolean dispatched=false;
        try {
            process=new ProcessBuilder("/system/bin/cmd","power","wakeup")
                    .redirectOutput(new File("/dev/null")).redirectError(new File("/dev/null")).start();
            dispatched=process.waitFor(1,TimeUnit.SECONDS)&&process.exitValue()==0;
        }catch(Exception unavailable) {
            if(unavailable instanceof InterruptedException)Thread.currentThread().interrupt();
        }finally {
            if(process!=null&&process.isAlive())process.destroyForcibly();
            ProtocolHost.log("WATCH UNLOCK display wake dispatched="+dispatched+"; phoneUnlockRequested=false.");
        }
    }
}
