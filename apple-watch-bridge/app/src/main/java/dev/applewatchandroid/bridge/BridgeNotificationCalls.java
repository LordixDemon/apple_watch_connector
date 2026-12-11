package dev.applewatchandroid.bridge;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.os.Build;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.telecom.TelecomManager;
import java.util.*;

/** Live CallStyle voice calls which the calling app does not publish through Telecom. */
final class BridgeNotificationCalls {
    private static final Map<String,Entry> calls=new LinkedHashMap<>();
    private static final class Entry {
        final UUID id;
        final String pkg;
        final long created;
        final boolean outgoing;
        long connected;
        int state;
        String name,number,app;
        PendingIntent answer,end;
        boolean answerSent,endSent,delegated;
        Entry(UUID id,String pkg,long created,boolean outgoing) { this.id=id;this.pkg=pkg;this.created=created;this.outgoing=outgoing; }
        CallRelayCodec.Call call() {
            return new CallRelayCodec.Call(id,state,name,number,pkg,app,outgoing,created,connected,false,false,false);
        }
    }
    static boolean posted(Context context,StatusBarNotification sbn) {
        if(Looper.myLooper()!=Looper.getMainLooper())throw new IllegalStateException("CallStyle state requires the main thread");
        var n=sbn.getNotification();var extras=n.extras;String pkg=sbn.getPackageName();
        int type=extras==null?0:extras.getInt("android.callType",0);
        boolean candidate=extras!=null && Notification.CallStyle.class.getName().equals(extras.getString(Notification.EXTRA_TEMPLATE))
                && !extras.getBoolean("android.callIsVideo",false) && (type==1 || type==2)
                && !"android".equals(pkg) && !"com.android.systemui".equals(pkg)
                && !pkg.equals(context.getSystemService(TelecomManager.class).getDefaultDialerPackage());
        PendingIntent answer=candidate?extras.getParcelable("android.answerIntent",PendingIntent.class):null;
        PendingIntent end=candidate?extras.getParcelable(type==1?"android.declineIntent":"android.hangUpIntent",PendingIntent.class):null;
        if(!candidate || !owned(end,sbn) || type==1 && !owned(answer,sbn)) { removed(context,sbn.getKey());return false; }
        var entry=calls.get(sbn.getKey());
        if(entry==null) {
            if(calls.size()>=16)return false;
            UUID telecom=BridgeInCallService.notificationCallId(pkg);
            entry=new Entry(telecom==null?UUID.randomUUID():telecom,pkg,sbn.getPostTime(),type==2);calls.put(sbn.getKey(),entry);
        }
        var person=extras.getParcelable("android.callPerson",Person.class);
        entry.name=limited(person==null?extras.getCharSequence(Notification.EXTRA_TITLE):person.getName());
        String uri=person==null?null:person.getUri();entry.number=uri!=null && uri.startsWith("tel:")?limited(uri.substring(4)):"";
        entry.app=limited(AppleWatchNotificationListenerService.resolveAppDisplayName(context,pkg));
        entry.state=type==1?CallRelayCodec.INCOMING:CallRelayCodec.ACTIVE;
        if(type==2 && entry.connected==0)entry.connected=System.currentTimeMillis();
        entry.answer=answer;entry.end=end;
        BridgeInCallService.notificationsChanged(context);
        return true;
    }
    private static boolean owned(PendingIntent action,StatusBarNotification sbn) {
        return action!=null && sbn.getPackageName().equals(action.getCreatorPackage()) && sbn.getUid()==action.getCreatorUid();
    }
    static UUID idForPackage(String pkg) {
        UUID found=null;
        for(var entry:calls.values())if(entry.pkg.equals(pkg)) { if(found!=null)return null;found=entry.id; }
        return found;
    }
    static CallRelayCodec.Snapshot merge(CallRelayCodec.Snapshot telecom) {
        var values=new ArrayList<>(telecom.calls());var providers=new HashSet<String>();
        for(var call:values)providers.add(call.provider());
        for(var entry:calls.values()) {
            if(providers.contains(entry.pkg))entry.delegated=true;
            if(!entry.delegated && values.size()<16)values.add(entry.call());
        }
        return new CallRelayCodec.Snapshot(telecom.available() || !values.isEmpty(),values);
    }
    static boolean control(CallRelayCodec.Control control) {
        for(var entry:calls.values())if(entry.id.equals(control.call()) && !entry.delegated) {
            PendingIntent action=null;
            if(control.type()==4 && entry.state==CallRelayCodec.INCOMING && !entry.answerSent) { entry.answerSent=true;action=entry.answer; }
            if(control.type()==9 && !entry.endSent) { entry.endSent=true;action=entry.end; }
            boolean sent=false;
            try { if(action!=null) {
                if(action.isActivity() && Build.VERSION.SDK_INT>=34) {
                    var options=ActivityOptions.makeBasic();
                    options.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT>=36
                            ?ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS:ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                    action.send(null,0,null,null,null,null,options.toBundle());
                } else action.send();
                sent=true;
            } }
            catch(PendingIntent.CanceledException cancelled) { /* Wait for the calling app's notification update/removal. */ }
            android.util.Log.i("WatchCalls","CALL_NOTIFICATION_CONTROL type="+control.type()+" dispatched="+sent+"; callDataLogged=false.");
            return sent;
        }
        return false;
    }
    static void removed(Context context,String key) {
        if(calls.remove(key)!=null)BridgeInCallService.notificationsChanged(context);
    }
    static Set<String> keys() { return Set.copyOf(calls.keySet()); }
    static void reconcile(Context context,Set<String> active) {
        if(calls.keySet().removeIf(key->!active.contains(key)))BridgeInCallService.notificationsChanged(context);
    }
    static void clear(Context context) { if(!calls.isEmpty()) { calls.clear();BridgeInCallService.notificationsChanged(context); } }
    private static String limited(CharSequence value) { return value==null?"":value.toString().substring(0,Math.min(256,value.length())); }
}
