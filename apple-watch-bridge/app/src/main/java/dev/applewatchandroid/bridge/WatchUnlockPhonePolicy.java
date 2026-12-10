package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

/** The native phone-unlock date comes only from Android credential verification. */
final class WatchUnlockPhonePolicy {
    private WatchUnlockPhonePolicy() { }
    static boolean credentialVerified(Context context) {
        int boot=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        if(boot<0)return false;
        return save(context,boot,SystemClock.elapsedRealtime(),System.currentTimeMillis());
    }
    static boolean requireCredential(Context context) {
        int boot=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        return context.getSharedPreferences("watch-unlock",Context.MODE_PRIVATE).edit().putBoolean("credentialRequired",true)
                .putInt("credentialCutoffBoot",boot).putLong("credentialCutoffElapsed",SystemClock.elapsedRealtime()).commit();
    }
    static boolean recoverCredential(Context context) {
        if(android.os.Build.VERSION.SDK_INT<35)return false;
        try {
            var manager=context.getSystemService(android.hardware.biometrics.BiometricManager.class);
            if(manager==null)return false;
            long at=manager.getLastAuthenticationTime(android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL);
            var prefs=context.getSharedPreferences("watch-unlock",Context.MODE_PRIVATE);
            int boot=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
            var proof=WatchUnlockCredentialHistory.verify(at,SystemClock.elapsedRealtime(),System.currentTimeMillis(),boot,
                    prefs.getBoolean("credentialRequired",true),prefs.getInt("credentialCutoffBoot",-1),prefs.getLong("credentialCutoffElapsed",-1));
            if(proof==null)return false;
            if(!prefs.getBoolean("credentialRequired",true) && prefs.getInt("credentialBoot",-1)==boot
                    && prefs.getLong("credentialElapsedTime",-1)==proof.elapsed() && credentialTime(context)!=0)return true;
            return save(context,boot,proof.elapsed(),proof.wall());
        }catch(RuntimeException unavailable) { return false; }
    }
    private static boolean save(Context context,int boot,long elapsed,long wall) {
        return context.getSharedPreferences("watch-unlock",Context.MODE_PRIVATE).edit()
                .putLong("credentialWallTime",wall).putLong("credentialElapsedTime",elapsed).putInt("credentialBoot",boot)
                .putBoolean("credentialRequired",false).remove("credentialCutoffBoot").remove("credentialCutoffElapsed").commit();
    }
    static long credentialTime(Context context) {
        var prefs=context.getSharedPreferences("watch-unlock",Context.MODE_PRIVATE);
        int boot=Settings.Global.getInt(context.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        long wall=prefs.getLong("credentialWallTime",0),elapsed=prefs.getLong("credentialElapsedTime",-1);
        long age=SystemClock.elapsedRealtime()-elapsed;
        return !prefs.getBoolean("credentialRequired",true) && boot>=0 && boot==prefs.getInt("credentialBoot",-1)
                && elapsed>=0 && age>=0 && age<WatchUnlockCredentialHistory.LIFETIME_MS
                && Math.abs(System.currentTimeMillis()-wall-age)<5000 ? wall:0;
    }
    static long credentialRemaining(Context context) {
        long wall=credentialTime(context);
        return wall==0?0:Math.max(0,Math.min(WatchUnlockCredentialHistory.LIFETIME_MS,WatchUnlockCredentialHistory.LIFETIME_MS-(System.currentTimeMillis()-wall)));
    }
}
