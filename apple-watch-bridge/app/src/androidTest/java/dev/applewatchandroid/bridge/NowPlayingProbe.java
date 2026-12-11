package dev.applewatchandroid.bridge;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.support.v4.media.MediaMetadataCompat;
import androidx.media.VolumeProviderCompat;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Inactive synthetic player only. No Watch commands, real player actions or pairing-file access. */
final class NowPlayingProbe {
    static void run(Instrumentation instrumentation) {
        Bundle result=new Bundle();MediaSessionCompat[] session=new MediaSessionCompat[1];MediaControllerCompat[] controller=new MediaControllerCompat[1];
        Bitmap source=Bitmap.createBitmap(1024,512,Bitmap.Config.ARGB_8888);source.eraseColor(Color.CYAN);
        try {
            CountDownLatch ready=new CountDownLatch(1),controls=new CountDownLatch(4),volume=new CountDownLatch(1);
            AtomicInteger played=new AtomicInteger(),paused=new AtomicInteger(),next=new AtomicInteger(),repeat=new AtomicInteger(-1),level=new AtomicInteger(-1);
            AtomicLong position=new AtomicLong(-1);
            instrumentation.runOnMainSync(()-> {
                var context=instrumentation.getTargetContext();session[0]=new MediaSessionCompat(context,"Watch synthetic media probe");
                session[0].setCallback(new MediaSessionCompat.Callback() {
                    @Override public void onPlay() { played.incrementAndGet(); }
                    @Override public void onPause() { paused.incrementAndGet();controls.countDown(); }
                    @Override public void onSkipToNext() { next.incrementAndGet();controls.countDown(); }
                    @Override public void onSeekTo(long value) { position.set(value);controls.countDown(); }
                    @Override public void onSetRepeatMode(int value) { repeat.set(value);controls.countDown(); }
                },new Handler(Looper.getMainLooper()));
                session[0].setPlaybackState(new PlaybackStateCompat.Builder().setState(PlaybackStateCompat.STATE_PLAYING,12000,1)
                        .setActions(PlaybackStateCompat.ACTION_PAUSE|PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                                |PlaybackStateCompat.ACTION_SEEK_TO|PlaybackStateCompat.ACTION_SET_REPEAT_MODE).build());
                session[0].setMetadata(new MediaMetadataCompat.Builder().putLong(MediaMetadataCompat.METADATA_KEY_DURATION,180000).build());
                session[0].setRepeatMode(0);
                session[0].setPlaybackToRemote(new VolumeProviderCompat(2,20,10) {
                    @Override public void onSetVolumeTo(int value) { level.set(value);setCurrentVolume(value);volume.countDown(); }
                });
                var token=((MediaSession)session[0].getMediaSession()).getSessionToken();
                controller[0]=new MediaControllerCompat(context,MediaSessionCompat.Token.fromToken(token));
                controller[0].registerCallback(new MediaControllerCompat.Callback() {
                    @Override public void onSessionReady() { ready.countDown(); }
                },new Handler(Looper.getMainLooper()));
                if(controller[0].isSessionReady())ready.countDown();
            });
            require(ready.await(5,TimeUnit.SECONDS));
            require(AndroidNowPlaying.execute(controller[0],1,0)); // Already playing, with no Play capability.
            require(AndroidNowPlaying.execute(controller[0],2,0));require(AndroidNowPlaying.execute(controller[0],5,0));
            require(AndroidNowPlaying.execute(controller[0],45,42));require(AndroidNowPlaying.execute(controller[0],46,3));
            require(controls.await(5,TimeUnit.SECONDS));require(played.get()==0 && paused.get()==1 && next.get()==1 && position.get()==42000 && repeat.get()==2);
            instrumentation.runOnMainSync(()->session[0].setPlaybackState(new PlaybackStateCompat.Builder()
                    .setState(PlaybackStateCompat.STATE_PAUSED,42000,0).setActions(PlaybackStateCompat.ACTION_PAUSE).build()));
            require(!AndroidNowPlaying.execute(controller[0],1,0));require(!AndroidNowPlaying.execute(controller[0],45,Double.NaN));
            require(AndroidNowPlaying.execute(controller[0],NowPlayingCodec.VOLUME,.75));
            require(volume.await(5,TimeUnit.SECONDS));require(level.get()==15);
            byte[] jpeg=AndroidNowPlaying.artwork(new MediaMetadataCompat.Builder().putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART,source).build());
            try {
                require(jpeg.length>0 && jpeg.length<=NowPlayingCodec.MAX_ARTWORK);
                Bitmap decoded=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
                try { require(decoded!=null && decoded.getWidth()==256 && decoded.getHeight()==128); }
                finally { if(decoded!=null)decoded.recycle(); }
                require(!source.isRecycled());
            } finally { Arrays.fill(jpeg,(byte)0); }
            result.putString("status","PASS");result.putInt("checks",8);instrumentation.finish(Activity.RESULT_OK,result);
        } catch(Exception | AssertionError failure) {
            result.putString("status","FAIL");result.putString("failureClass",failure.getClass().getSimpleName());
            instrumentation.finish(Activity.RESULT_CANCELED,result);
        } finally {
            instrumentation.runOnMainSync(()-> { if(session[0]!=null)session[0].release(); });
            source.recycle();
        }
    }
    private static void require(boolean condition) { if(!condition)throw new AssertionError("Synthetic media probe failed"); }
}
