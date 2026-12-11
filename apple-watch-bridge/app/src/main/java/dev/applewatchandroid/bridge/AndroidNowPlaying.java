package dev.applewatchandroid.bridge;

import android.content.ComponentName;
import android.graphics.Bitmap;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads players through the existing notification-listener grant, without root privileges. */
final class AndroidNowPlaying implements AutoCloseable {
    private final OperationalWatchService service;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MediaSessionManager manager;
    private final ComponentName listener;
    private final Map<MediaSession.Token, Player> players = new LinkedHashMap<>();
    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::sessionsChanged;
    private UUID epoch;
    private final NowPlayingSnapshotBuffer snapshots=new NowPlayingSnapshotBuffer();
    private int enqueueRetries;
    private Player selected;
    private boolean closed;
    private boolean listening;
    private final Runnable publish = this::publish;
    private final Runnable flush = this::flush;

    private final class Player {
        final MediaControllerCompat controller;
        final String id = UUID.randomUUID().toString();
        final MediaControllerCompat.Callback callback = new MediaControllerCompat.Callback() {
            @Override public void onMetadataChanged(MediaMetadataCompat metadata) { changed(); }
            @Override public void onPlaybackStateChanged(PlaybackStateCompat state) { changed(); }
            @Override public void onAudioInfoChanged(MediaControllerCompat.PlaybackInfo info) { changed(); }
            @Override public void onRepeatModeChanged(int mode) { changed(); }
            @Override public void onShuffleModeChanged(int mode) { changed(); }
            @Override public void onSessionReady() { changed(); }
            @Override public void onSessionDestroyed() { refresh(); }
        };
        Player(MediaController nativeController) {
            controller = new MediaControllerCompat(service, MediaSessionCompat.Token.fromToken(nativeController.getSessionToken()));
            controller.registerCallback(callback, main);
        }
        void close() { controller.unregisterCallback(callback); }
    }
    AndroidNowPlaying(OperationalWatchService service) {
        this.service=service;manager=service.getSystemService(MediaSessionManager.class);
        listener=new ComponentName(service,AppleWatchNotificationListenerService.class);
    }
    void transport(UUID nextEpoch) { main.post(() -> { if(!closed) {
        if(!java.util.Objects.equals(epoch,nextEpoch)) { snapshots.reset();main.removeCallbacks(flush); }
        if (nextEpoch == null && epoch != null && epoch.equals(OperationalWatchService.readyEpoch()))
            send(NowPlayingCodec.State.empty());
        epoch=nextEpoch;
        if (epoch != null) refresh();
        else stopListening();
    } }); }
    private void refresh() {
        if(closed || epoch == null || manager == null)return;
        try {
            if(!listening) { manager.addOnActiveSessionsChangedListener(sessions,listener,main);listening=true; }
            sessionsChanged(manager.getActiveSessions(listener));
        } catch (SecurityException denied) {
            service.log("NOW PLAYING Android access unavailable; notification access required; metadata logged=false.");
        }
    }
    private void sessionsChanged(List<MediaController> active) {
        if(closed || epoch == null)return;
        Map<MediaSession.Token,Player> ordered=new LinkedHashMap<>();
        if(active!=null)for(MediaController controller:active) {
            MediaSession.Token token=controller.getSessionToken();
            Player player=players.get(token);
            ordered.put(token,player==null?new Player(controller):player);
        }
        for(var entry:players.entrySet())if(!ordered.containsKey(entry.getKey()))entry.getValue().close();
        // MediaSessionManager supplies priority order, which can change without adding/removing a token.
        players.clear();players.putAll(ordered);
        changed();
    }
    private static boolean playing(PlaybackStateCompat state) {
        return state!=null && (state.getState()==PlaybackStateCompat.STATE_PLAYING
                || state.getState()==PlaybackStateCompat.STATE_FAST_FORWARDING || state.getState()==PlaybackStateCompat.STATE_REWINDING);
    }
    private void changed() { if(!main.hasCallbacks(publish))main.postDelayed(publish,150); }
    private void publish() {
        if(closed || epoch==null || !epoch.equals(OperationalWatchService.readyEpoch()))return;
        Player playing=null;
        for(Player player:players.values())if(playing(player.controller.getPlaybackState())) { playing=player;break; }
        if(playing!=null)selected=playing;
        else selected=players.values().stream().findFirst().orElse(null);
        NowPlayingCodec.State state=NowPlayingCodec.State.empty();
        if(selected!=null) {
            var c=selected.controller;var playback=c.getPlaybackState();var metadata=c.getMetadata();
            long duration=metadata==null?0:Math.max(0,metadata.getLong(MediaMetadataCompat.METADATA_KEY_DURATION));
            double rate=sanitizedRate(playback);
            long position=currentPositionMs(playback,SystemClock.elapsedRealtime());
            if(duration>0)position=Math.min(duration,position);
            long actions=playback==null?0:playback.getActions();List<Long> commands=new ArrayList<>();
            add(commands,actions,PlaybackStateCompat.ACTION_PLAY,1);add(commands,actions,PlaybackStateCompat.ACTION_PAUSE,2);
            add(commands,actions,PlaybackStateCompat.ACTION_PLAY_PAUSE,3);add(commands,actions,PlaybackStateCompat.ACTION_STOP,4);
            if(playing(playback) && !commands.contains(1L)
                    && (actions&(PlaybackStateCompat.ACTION_PAUSE|PlaybackStateCompat.ACTION_PLAY_PAUSE))!=0)commands.add(1L);
            add(commands,actions,PlaybackStateCompat.ACTION_SKIP_TO_NEXT,5);add(commands,actions,PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS,6);
            add(commands,actions,PlaybackStateCompat.ACTION_SEEK_TO,45);
            if(commands.contains(45L)) { commands.add(18L);commands.add(19L); }
            int repeat=repeat(c.getRepeatMode()),shuffle=shuffle(c.getShuffleMode());
            if(repeat!=0) { add(commands,actions,PlaybackStateCompat.ACTION_SET_REPEAT_MODE,46);if(commands.contains(46L))commands.add(8L); }
            if(shuffle!=0) { add(commands,actions,PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE,47);if(commands.contains(47L))commands.add(7L); }
            var audio=c.getPlaybackInfo();double volume=-1;
            if(audio!=null && audio.getVolumeControl()!=0 && audio.getMaxVolume()>0) {
                volume=Math.max(0,Math.min(1,(double)audio.getCurrentVolume()/audio.getMaxVolume()));commands.add((long)NowPlayingCodec.VOLUME);
            }
            String app=c.getPackageName();
            try { app=service.getPackageManager().getApplicationLabel(service.getPackageManager().getApplicationInfo(app,0)).toString(); }
            catch(android.content.pm.PackageManager.NameNotFoundException ignored) { }
            state=new NowPlayingCodec.State(selected.id,cut(c.getPackageName()),cut(app),text(metadata,MediaMetadataCompat.METADATA_KEY_TITLE),
                    text(metadata,MediaMetadataCompat.METADATA_KEY_ARTIST),text(metadata,MediaMetadataCompat.METADATA_KEY_ALBUM),
                    duration,position,rate,Math.max(0.0,System.currentTimeMillis()/1000.0-978307200.0),commands,repeat,shuffle,volume,artwork(metadata));
        }
        enqueueRetries = 0;
        snapshots.update(state,SystemClock.elapsedRealtime());flush();
    }
    private void flush() {
        if(closed || epoch==null || !epoch.equals(OperationalWatchService.readyEpoch()))return;
        long now=SystemClock.elapsedRealtime();var state=snapshots.next(now);boolean queued=true;
        if(state!=null)queued=send(state);
        main.removeCallbacks(flush);
        long delay = queued ? snapshots.artworkDelay(now) : enqueueRetries++ < 3 ? 150 : -1;
        if(delay>=0)main.postDelayed(flush,delay);
    }
    private boolean send(NowPlayingCodec.State state) {
        byte[] data=state.encode();
        try {
            boolean queued=OperationalWatchService.sendCommand(NowPlayingCodec.SNAPSHOT+Base64.encodeToString(data,Base64.NO_WRAP),UUID.randomUUID(),epoch);
            if(queued)snapshots.accepted(state);
            service.log("NOW PLAYING Android snapshot: player="+state.present()+" playing="+(state.rate()!=0)
                    +" controls="+state.commands().size()+" artwork="+(state.artwork().length>0)
                    +" title="+!state.title().isEmpty()+" artist="+!state.artist().isEmpty()
                    +" duration="+(state.durationMs()>0)+" artworkBytes="+state.artwork().length
                    +" snapshotBytes="+data.length+" queued="+queued+"; metadata logged=false.");
            return queued;
        } finally { Arrays.fill(data,(byte)0); }
    }
    void control(byte[] payload) {
        byte[] copy=payload.clone();
        main.post(() -> {
            try {
                Map<?,?> map=NowPlayingCodec.dictionary(copy);
                UUID requestedEpoch=UUID.fromString(NowPlayingCodec.string(map,"epoch"));
                if(!requestedEpoch.equals(epoch) || !requestedEpoch.equals(OperationalWatchService.readyEpoch()))return;
                boolean success=false;
                if(NowPlayingCodec.integer(map,"deadline")>SystemClock.elapsedRealtime() && selected!=null
                        && selected.id.equals(NowPlayingCodec.string(map,"player"))) {
                    int command=Math.toIntExact(NowPlayingCodec.integer(map,"command"));double argument=NowPlayingCodec.number(map,"argument");
                    success=execute(selected.controller,command,argument);
                }
                Object volume=map.get("volume");if(!(volume instanceof Boolean))throw NowPlayingCodec.malformed();
                byte[] result=AppleBinaryPropertyList.encode(Map.of("epoch",requestedEpoch.toString(),
                        "request",NowPlayingCodec.string(map,"request"),"success",success,"volume",volume));
                try { OperationalWatchService.sendCommand(NowPlayingCodec.RESULT+Base64.encodeToString(result,Base64.NO_WRAP),UUID.randomUUID(),requestedEpoch); }
                finally { Arrays.fill(result,(byte)0); }
                service.log("NOW PLAYING Android control dispatched="+success+"; metadata logged=false.");changed();
            } catch(IllegalArgumentException | SecurityException invalid) {
                service.log("NOW PLAYING Android control refused; metadata logged=false.");
            } finally { Arrays.fill(copy,(byte)0); }
        });
    }
    static boolean execute(MediaControllerCompat c,int command,double argument) {
        var state=c.getPlaybackState();if(state==null || !Double.isFinite(argument) || argument<0)return false;
        long actions=state.getActions();var controls=c.getTransportControls();
        switch(command) {
            case 1 -> {
                // Watch sends Play when selecting the phone, even when Android is already playing.
                if(playing(state) && (actions&(PlaybackStateCompat.ACTION_PLAY|PlaybackStateCompat.ACTION_PAUSE
                        |PlaybackStateCompat.ACTION_PLAY_PAUSE))!=0)return true;
                if((actions&PlaybackStateCompat.ACTION_PLAY)==0)return false;controls.play();
            }
            case 2 -> { if((actions&PlaybackStateCompat.ACTION_PAUSE)==0)return false;controls.pause(); }
            case 3 -> { if((actions&PlaybackStateCompat.ACTION_PLAY_PAUSE)==0)return false;if(playing(state))controls.pause();else controls.play(); }
            case 4 -> { if((actions&PlaybackStateCompat.ACTION_STOP)==0)return false;controls.stop(); }
            case 5 -> { if((actions&PlaybackStateCompat.ACTION_SKIP_TO_NEXT)==0)return false;controls.skipToNext(); }
            case 6 -> { if((actions&PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)==0)return false;controls.skipToPrevious(); }
            case 18,19,45 -> {
                if((actions&PlaybackStateCompat.ACTION_SEEK_TO)==0 || argument>Long.MAX_VALUE/1000.0)return false;
                long basePosition=currentPositionMs(state,SystemClock.elapsedRealtime());
                long position=command==45?(long)(argument*1000):Math.max(0,basePosition+(command==18?1:-1)*(long)(argument*1000));
                var metadata=c.getMetadata();long duration=metadata==null?0:metadata.getLong(MediaMetadataCompat.METADATA_KEY_DURATION);
                if(duration>0)position=Math.min(position,duration);controls.seekTo(position);
            }
            case 8,46 -> {
                if((actions&PlaybackStateCompat.ACTION_SET_REPEAT_MODE)==0)return false;
                int mode=command==8?((c.getRepeatMode()+1)%3):(int)argument-1;
                if(mode<0 || mode>2)return false;controls.setRepeatMode(mode);
            }
            case 7,47 -> {
                if((actions&PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE)==0)return false;
                int mode=command==7?(c.getShuffleMode()==PlaybackStateCompat.SHUFFLE_MODE_NONE
                        ?PlaybackStateCompat.SHUFFLE_MODE_ALL:PlaybackStateCompat.SHUFFLE_MODE_NONE)
                        :argument==1?PlaybackStateCompat.SHUFFLE_MODE_NONE
                        :argument==3?PlaybackStateCompat.SHUFFLE_MODE_ALL:PlaybackStateCompat.SHUFFLE_MODE_GROUP;
                controls.setShuffleMode(mode);
            }
            case NowPlayingCodec.VOLUME -> {
                var info=c.getPlaybackInfo();if(info==null || argument>1 || info.getVolumeControl()==0)return false;
                int volume=(int)Math.round(argument*info.getMaxVolume());
                if(info.getVolumeControl()==2)c.setVolumeTo(volume,0);
                else { int delta=volume-info.getCurrentVolume();if(Math.abs(delta)>100)return false;
                    for(int i=0;i<Math.abs(delta);i++)c.adjustVolume(Integer.signum(delta),0); }
            }
            default -> { return false; }
        }
        return true; // Android dispatch accepted; later player callbacks confirm resulting state.
    }
    private static void add(List<Long> out,long actions,long action,long command) { if((actions&action)!=0)out.add(command); }
    private static int repeat(int value) { return value>=0 && value<=2?value+1:0; }
    private static int shuffle(int value) { return value==0?1:value==1?3:value==2?2:0; }
    private static String text(MediaMetadataCompat metadata,String key) { return metadata==null?"":cut(metadata.getString(key)); }
    private static String cut(String text) { return text==null?"":text.replace("\0","").substring(0,Math.min(512,text.replace("\0","").length())); }
    private static double sanitizedRate(PlaybackStateCompat state) {
        if(!playing(state))return 0;
        double raw=state.getPlaybackSpeed();
        if(!Double.isFinite(raw))return 1.0;
        return Math.max(-32.0,Math.min(32.0,raw));
    }
    static long currentPositionMs(PlaybackStateCompat state,long nowElapsedMs) {
        if(state==null)return 0;
        long position=Math.max(0,state.getPosition());
        double rate=sanitizedRate(state);
        long updatedAt=state.getLastPositionUpdateTime();
        if(rate!=0 && updatedAt>0 && nowElapsedMs>=updatedAt) {
            position=Math.max(0,position+(long)((nowElapsedMs-updatedAt)*rate));
        }
        return position;
    }
    static byte[] artwork(MediaMetadataCompat metadata) {
        if(metadata==null)return new byte[0];
        try {
            Bitmap source=metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART);
            if(source==null)source=metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ART);
            if(source==null)source=metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON);
            if(source==null || source.isRecycled() || source.getWidth()<1 || source.getHeight()<1)return new byte[0];
            float scale=Math.min(1f,256f/Math.max(source.getWidth(),source.getHeight()));
            Bitmap image=Bitmap.createScaledBitmap(source,Math.max(1,Math.round(source.getWidth()*scale)),Math.max(1,Math.round(source.getHeight()*scale)),true);
            try {
                for(int quality:new int[]{85,65,45}) {
                    var output=new ByteArrayOutputStream();image.compress(Bitmap.CompressFormat.JPEG,quality,output);
                    byte[] bytes=output.toByteArray();if(bytes.length<=NowPlayingCodec.MAX_ARTWORK)return bytes;Arrays.fill(bytes,(byte)0);
                }
                return new byte[0];
            } finally { if(image!=source)image.recycle(); }
        } catch(RuntimeException | OutOfMemoryError unavailable) {
            return new byte[0];
        }
    }
    @Override public void close() {
        closed=true;main.removeCallbacks(publish);main.removeCallbacks(flush);snapshots.reset();
        stopListening();
    }
    private void stopListening() {
        main.removeCallbacks(publish);
        if(listening && manager!=null)manager.removeOnActiveSessionsChangedListener(sessions);
        listening = false;
        for(Player player:players.values())player.close();players.clear();selected=null;epoch=null;
    }
}
