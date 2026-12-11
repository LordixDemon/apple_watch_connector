package dev.applewatchandroid.bridge;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telecom.Call;
import android.telecom.TelecomManager;
import java.util.UUID;

/** Main-thread dial placement. Durable receipts precede Telecom side effects. */
final class BridgeOutgoingCalls {
    private static final String EXTRA="dev.applewatchandroid.bridge.WATCH_CALL_ID";
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static Pending pending;
    private static final class Pending {
        final CallRelayCodec.Dial dial;
        final UUID epoch;
        boolean cancelled;
        Pending(CallRelayCodec.Dial dial,UUID epoch) { this.dial=dial;this.epoch=epoch; }
    }
    record Claim(UUID call,boolean cancelled) { }

    static void place(Context context,byte[] payload,UUID epoch,boolean mediaPrepared) {
        final CallRelayCodec.Dial dial;
        try { dial=CallRelayCodec.dial(payload,System.currentTimeMillis()); }
        catch(IllegalArgumentException invalid) { return; }
        Context app=context.getApplicationContext();
        MAIN.post(()-> {
            if(epoch==null || !epoch.equals(OperationalWatchService.readyEpoch()))return;
            var receipts=app.getSharedPreferences("outgoing_call_receipts",Context.MODE_PRIVATE);
            String key=dial.call().toString();
            if(receipts.contains(key))return;
            var edit=receipts.edit();int retained=0;long now=System.currentTimeMillis();
            for(var entry:receipts.getAll().entrySet()) {
                if(entry.getValue() instanceof Long sent && sent<now-120_000)edit.remove(entry.getKey());
                else retained++;
            }
            if(!BridgeInCallService.enabled(app) || retained>=256 || !edit.putLong(key,dial.sent()).commit() || pending!=null
                    || (!dial.phoneAudio() && !mediaPrepared)
                    || app.checkSelfPermission(android.Manifest.permission.CALL_PHONE)!=PackageManager.PERMISSION_GRANTED) {
                BridgeInCallService.outgoingFailed(app,dial);return;
            }
            Pending attempt=new Pending(dial,epoch);pending=attempt;
            Bundle identity=new Bundle();identity.putString(EXTRA,key);
            Bundle extras=new Bundle();extras.putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS,identity);
            try {
                app.getSystemService(TelecomManager.class).placeCall(Uri.fromParts("tel",dial.number(),null),extras);
                MAIN.postDelayed(()-> {
                    if(pending==attempt) {
                        pending=null;
                        if(attempt.epoch.equals(OperationalWatchService.readyEpoch()))BridgeInCallService.outgoingFailed(app,dial);
                    }
                },30_000);
            } catch(RuntimeException unavailable) {
                pending=null;BridgeInCallService.outgoingFailed(app,dial);
            }
            android.util.Log.i("WatchCalls","CALL_DIAL placementAttempted=true; numberLogged=false.");
        });
    }

    static Claim claim(Call.Details details) {
        Pending attempt=pending;
        if(attempt==null || details.getCallDirection()!=Call.Details.DIRECTION_OUTGOING)return null;
        try {
            String id=identity(details.getIntentExtras());
            if(id==null)id=identity(details.getExtras());
            if(!attempt.dial.call().toString().equals(id))return null;
            pending=null;
            // If the saved transport changed while Telecom was adding this call, stop this attempt.
            return new Claim(attempt.dial.call(),attempt.cancelled
                    || !attempt.epoch.equals(OperationalWatchService.readyEpoch()));
        } catch(RuntimeException malformedExtras) { return null; }
    }
    static void cancel(UUID call) {
        if(pending!=null && pending.dial.call().equals(call))pending.cancelled=true;
    }
    private static String identity(Bundle extras) {
        if(extras==null)return null;
        String id=extras.getString(EXTRA);
        if(id==null) {
            Bundle outgoing=extras.getBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS);
            if(outgoing!=null)id=outgoing.getString(EXTRA);
        }
        return id;
    }
}
