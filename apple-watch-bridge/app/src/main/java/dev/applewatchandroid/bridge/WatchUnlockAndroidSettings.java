package dev.applewatchandroid.bridge;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import java.util.ArrayList;

/** Owner-confirmed setup of Android's biometric-failure trigger, preserving other trust agents. */
final class WatchUnlockAndroidSettings {
    private static final String AGENTS="enabled_trust_agents",FAIL="active_unlock_on_biometric_fail";
    private WatchUnlockAndroidSettings() { }
    static boolean configure(Context context,boolean enabled) {
        var prefs=context.getSharedPreferences("watch-unlock",Context.MODE_PRIVATE);
        if(!enabled && !prefs.getBoolean("androidSettingsApplied",false))return true;
        if(context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")!=PackageManager.PERMISSION_GRANTED)return false;
        var resolver=context.getContentResolver();
        var component=new ComponentName(context,AndroidWatchUnlockAgent.class);
        try {
            var agents=new ArrayList<String>();String raw=Settings.Secure.getString(resolver,AGENTS);
            if(raw!=null)for(String entry:raw.split(":"))if(!entry.isEmpty())agents.add(entry);
            boolean present=agents.stream().anyMatch(value->component.equals(ComponentName.unflattenFromString(value)));
            if(enabled) {
                if(!prefs.getBoolean("androidSettingsApplied",false) && !prefs.edit()
                        .putString("biometricFailBefore",Settings.Secure.getString(resolver,FAIL))
                        .putBoolean("trustAgentAdded",!present).putBoolean("androidSettingsApplied",true).commit())return false;
                if(!present)agents.add(component.flattenToShortString());
                if(!Settings.Secure.putString(resolver,FAIL,"1") || !Settings.Secure.putString(resolver,AGENTS,String.join(":",agents))) {
                    configure(context,false);return false;
                }
            }else {
                if(prefs.getBoolean("trustAgentAdded",false)) {
                    agents.removeIf(value->component.equals(ComponentName.unflattenFromString(value)));
                    if(!Settings.Secure.putString(resolver,AGENTS,String.join(":",agents)))return false;
                }
                if("1".equals(Settings.Secure.getString(resolver,FAIL))
                        && !Settings.Secure.putString(resolver,FAIL,prefs.getString("biometricFailBefore",null)))return false;
                if(!prefs.edit().remove("biometricFailBefore").remove("trustAgentAdded").remove("androidSettingsApplied").commit())return false;
            }
            return true;
        }catch(SecurityException unavailable) { return false; }
    }
}
