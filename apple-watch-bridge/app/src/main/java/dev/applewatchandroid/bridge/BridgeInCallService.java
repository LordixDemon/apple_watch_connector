package dev.applewatchandroid.bridge;

import android.app.AppOpsManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.telecom.PhoneAccount;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import android.util.Base64;
import java.util.*;

/** Non-UI wearable call companion. The existing Android dialer retains its UI and audio. */
public final class BridgeInCallService extends InCallService {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static BridgeInCallService active;
    private static UUID epoch;
    private final Map<Call,UUID> calls=new LinkedHashMap<>();
    private boolean muted;
    private final Runnable publish=this::publish;
    private final Call.Callback callback=new Call.Callback() {
        @Override public void onStateChanged(Call call,int state) { publish(); }
        @Override public void onDetailsChanged(Call call,Call.Details details) {
            var claim=BridgeOutgoingCalls.claim(details);
            if(claim!=null) { calls.put(call,claim.call());if(claim.cancelled())call.disconnect(); }
            publish();
        }
    };

    static boolean enabled(Context context) {
        return context.getSharedPreferences("watch-calls-sync", Context.MODE_PRIVATE).getBoolean("enabled", false);
    }
    static void enabled(Context context, boolean value) {
        context.getSharedPreferences("watch-calls-sync", Context.MODE_PRIVATE).edit().putBoolean("enabled", value).commit();
    }
    static void transport(Context context,UUID readyEpoch) {
        Context app=context.getApplicationContext();
        MAIN.post(()-> {
            epoch=readyEpoch;
            if(!enabled(app)) {
                send(app,new CallRelayCodec.Snapshot(false,List.of()));
                return;
            }
            if(active!=null) { MAIN.removeCallbacks(active.publish);active.publish(); }
            else send(app,new CallRelayCodec.Snapshot(available(app),List.of()));
        });
    }
    static void notificationsChanged(Context context) {
        Context app=context.getApplicationContext();
        if(!enabled(app)) { send(app,new CallRelayCodec.Snapshot(false,List.of())); return; }
        if(active!=null)active.publish();
        else send(app,new CallRelayCodec.Snapshot(available(app),List.of()));
    }
    static UUID notificationCallId(String pkg) {
        if(active==null)return null;UUID found=null;
        for(var item:active.calls.entrySet()) {
            var account=item.getKey().getDetails().getAccountHandle();
            if(account!=null && pkg.equals(account.getComponentName().getPackageName())) {
                if(found!=null)return null;found=item.getValue();
            }
        }
        return found;
    }
    static boolean available(Context context) {
        var ops=context.getSystemService(AppOpsManager.class);
        String op=AppOpsManager.permissionToOp(android.Manifest.permission.MANAGE_ONGOING_CALLS);
        return op!=null && ops.unsafeCheckOpNoThrow(op,
                android.os.Process.myUid(),context.getPackageName())==AppOpsManager.MODE_ALLOWED;
    }
    @Override public void onCreate() { super.onCreate();active=this; }
    @Override public void onCallAdded(Call call) {
        if(call.getDetails().hasProperty(Call.Details.PROPERTY_IS_EXTERNAL_CALL))return;
        var claim=BridgeOutgoingCalls.claim(call.getDetails());
        var account=call.getDetails().getAccountHandle();
        UUID notification=account==null?null:BridgeNotificationCalls.idForPackage(account.getComponentName().getPackageName());
        calls.put(call,claim!=null?claim.call():notification!=null?notification:UUID.randomUUID());call.registerCallback(callback,MAIN);
        if(claim!=null && claim.cancelled())call.disconnect();
        publish();
    }
    @Override public void onCallRemoved(Call call) {
        call.unregisterCallback(callback);calls.remove(call);publish();
    }
    @Override public void onCallAudioStateChanged(CallAudioState state) {
        if(state!=null) { muted=state.isMuted();publish(); }
    }
    @Override public void onDestroy() {
        MAIN.removeCallbacks(publish);
        for(var call:calls.keySet())call.unregisterCallback(callback);
        calls.clear();if(active==this)active=null;
        send(this,new CallRelayCodec.Snapshot(enabled(this) && available(this),List.of()));
        super.onDestroy();
    }
    private void publish() {
        publish(null);
    }
    static void outgoingFailed(Context context,CallRelayCodec.Dial dial) {
        var failure=new CallRelayCodec.Call(dial.call(),CallRelayCodec.ENDED,"",dial.number(),CallRelayCodec.TELEPHONY_PROVIDER,
                "Android",true,Math.max(0,dial.sent()),0,false,false,false);
        if(!enabled(context))return;
        if(active!=null)active.publish(failure);
        else if(available(context))send(context,new CallRelayCodec.Snapshot(true,List.of(failure)));
    }
    private void publish(CallRelayCodec.Call failure) {
        MAIN.removeCallbacks(publish);
        if(active!=this || epoch==null || !epoch.equals(OperationalWatchService.readyEpoch()))return;
        if(!enabled(this)) { send(this,new CallRelayCodec.Snapshot(false,List.of())); return; }
        var values=new ArrayList<CallRelayCodec.Call>();
        if(failure!=null)values.add(failure);
        for(var entry:calls.entrySet()) {
            var details=entry.getKey().getDetails();int state=state(details.getState());
            if(state==0)continue;
            String number=details.getHandle()==null?"":details.getHandle().getSchemeSpecificPart();
            if(details.getHandlePresentation()!=TelecomManager.PRESENTATION_ALLOWED)number="";
            String name=details.getCallerDisplayNamePresentation()==TelecomManager.PRESENTATION_ALLOWED
                    ?details.getCallerDisplayName():"";
            String provider=CallRelayCodec.TELEPHONY_PROVIDER,app="Android";
            var account=details.getAccountHandle();
            if(account!=null) {
                PhoneAccount phoneAccount=null;
                try { phoneAccount=getSystemService(TelecomManager.class).getPhoneAccount(account); }
                catch(SecurityException unavailable) { /* Call details still identify self-managed calling apps. */ }
                if(details.hasProperty(Call.Details.PROPERTY_SELF_MANAGED)
                        || phoneAccount!=null && !phoneAccount.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION)) {
                    provider=account.getComponentName().getPackageName();
                    app=phoneAccount==null || phoneAccount.getLabel()==null?"Calling app":phoneAccount.getLabel().toString();
                }
            }
            values.add(new CallRelayCodec.Call(entry.getValue(),state,limited(name),limited(number),limited(provider),limited(app),
                    details.getCallDirection()==Call.Details.DIRECTION_OUTGOING,Math.max(0,details.getCreationTimeMillis()),
                    Math.max(0,details.getConnectTimeMillis()),details.can(Call.Details.CAPABILITY_HOLD),
                    !details.hasProperty(Call.Details.PROPERTY_SELF_MANAGED),muted));
        }
        if(!send(this,new CallRelayCodec.Snapshot(true,values)) && epoch!=null)MAIN.postDelayed(publish,300);
    }
    static void control(byte[] payload,UUID requestEpoch) {
        final CallRelayCodec.Control control;
        try { control=CallRelayCodec.control(payload); }
        catch(IllegalArgumentException invalid) { return; }
        MAIN.post(()-> {
            if(requestEpoch==null || !requestEpoch.equals(OperationalWatchService.readyEpoch()))return;
            var service=active;
            if(service!=null && !enabled(service))return;
            if(control.type()==9)BridgeOutgoingCalls.cancel(control.call());
            Call call=null;
            if(service!=null && requestEpoch.equals(epoch))
                for(var entry:service.calls.entrySet())if(entry.getValue().equals(control.call()))call=entry.getKey();
            if(call==null) { BridgeNotificationCalls.control(control);return; }
            int state=call.getDetails().getState();boolean dispatched=false;
            try {
                switch(control.type()) {
                    case 4 -> { if(state==Call.STATE_RINGING) { call.answer(VideoProfile.STATE_AUDIO_ONLY);dispatched=true; } }
                    case 9 -> {
                        if(state==Call.STATE_RINGING)call.reject(false,null);
                        else if(state!=Call.STATE_DISCONNECTED && state!=Call.STATE_DISCONNECTING)call.disconnect();
                        else break;
                        dispatched=true;
                    }
                    case 11 -> { if(state==Call.STATE_ACTIVE && call.getDetails().can(Call.Details.CAPABILITY_HOLD)) {call.hold();dispatched=true;} }
                    case 12 -> { if(state==Call.STATE_HOLDING) {call.unhold();dispatched=true;} }
                    case 38 -> { if(state==Call.STATE_ACTIVE || state==Call.STATE_HOLDING) {service.setMuted(control.muted());dispatched=true;} }
                    case 7 -> {
                        if(state==Call.STATE_ACTIVE) {
                            Call target=call;target.playDtmfTone(control.digit());MAIN.postDelayed(target::stopDtmfTone,150);dispatched=true;
                        }
                    }
                    default -> { }
                }
            } catch(RuntimeException rejected) { /* An observed Android state update remains authoritative. */ }
            android.util.Log.i("WatchCalls","CALL_CONTROL type="+control.type()+" dispatched="+dispatched+"; callDataLogged=false.");
            service.publish();
        });
    }
    private static boolean send(Context context,CallRelayCodec.Snapshot snapshot) {
        UUID current=epoch;
        if(current==null || !current.equals(OperationalWatchService.readyEpoch()))return false;
        snapshot=enabled(context)?BridgeNotificationCalls.merge(snapshot):new CallRelayCodec.Snapshot(false,List.of());
        byte[] payload=snapshot.encode();
        try {
            boolean queued=OperationalWatchService.sendCommand(CallRelayCodec.SNAPSHOT+Base64.encodeToString(payload,Base64.NO_WRAP),UUID.randomUUID(),current);
            android.util.Log.i("WatchCalls","CALL_STATE available="+snapshot.available()+" calls="+snapshot.calls().size()
                    +" incoming="+snapshot.calls().stream().filter(c->c.state()==CallRelayCodec.INCOMING).count()
                    +" dialing="+snapshot.calls().stream().filter(c->c.state()==CallRelayCodec.DIALING).count()
                    +" active="+snapshot.calls().stream().filter(c->c.state()==CallRelayCodec.ACTIVE).count()
                    +" outgoing="+snapshot.calls().stream().filter(CallRelayCodec.Call::outgoing).count()
                    +" queued="+queued+"; callDataLogged=false.");
            return queued;
        } finally { Arrays.fill(payload,(byte)0); }
    }
    private static int state(int state) {
        return switch(state) {
            case Call.STATE_ACTIVE -> CallRelayCodec.ACTIVE;
            case Call.STATE_HOLDING -> CallRelayCodec.HELD;
            case Call.STATE_CONNECTING,Call.STATE_DIALING -> CallRelayCodec.DIALING;
            case Call.STATE_RINGING -> CallRelayCodec.INCOMING;
            case Call.STATE_DISCONNECTING -> CallRelayCodec.DISCONNECTING;
            case Call.STATE_DISCONNECTED -> CallRelayCodec.ENDED;
            default -> 0;
        };
    }
    private static String limited(String value) { return value==null?"":value.substring(0,Math.min(256,value.length())); }
}
