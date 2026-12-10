package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class NowPlayingSnapshotBufferTest {
    private static NowPlayingCodec.State state(int track,long position,double rate,int image) {
        return new NowPlayingCodec.State("40000000-0000-0000-0000-000000000004","test.player","Test player",
                "Fixture track "+track,"Fixture artist","Fixture album",180000,position,rate,700000000+position/1000.0,
                List.of(1L,2L,3L,5L,6L),0,0,.5,image<0?new byte[0]:new byte[]{(byte)image});
    }
    @Test public void hundredRapidSkipsPublishCurrentTextAndOnlyTheFinalImage() {
        var buffer=new NowPlayingSnapshotBuffer();
        for(int i=0;i<100;i++) {
            long now=i*200L;buffer.update(state(i,0,1,i),now);
            var next=buffer.next(now);assertEquals("Fixture track "+i,next.title());assertEquals(0,next.artwork().length);
            buffer.accepted(next);assertEquals(NowPlayingSnapshotBuffer.ARTWORK_SETTLE_MS,buffer.artworkDelay(now));
        }
        long due=99*200L+NowPlayingSnapshotBuffer.ARTWORK_SETTLE_MS;
        assertNull(buffer.next(due-1));var finalTrack=buffer.next(due);
        assertEquals("Fixture track 99",finalTrack.title());assertArrayEquals(new byte[]{99},finalTrack.artwork());
        buffer.accepted(finalTrack);assertNull(buffer.next(due+1));assertEquals(-1,buffer.artworkDelay(due+1));
    }
    @Test public void callbacksAndControlsDoNotPostponeArtworkOrClearAnExistingImage() {
        var buffer=new NowPlayingSnapshotBuffer();buffer.update(state(1,0,1,1),0);
        buffer.accepted(buffer.next(0));buffer.update(state(1,100,0,1),100);
        var paused=buffer.next(100);assertEquals(0,paused.rate(),0);buffer.accepted(paused);
        assertEquals(650,buffer.artworkDelay(100));
        buffer.update(state(1,200,0,1),700);var image=buffer.next(750);assertArrayEquals(new byte[]{1},image.artwork());buffer.accepted(image);
        buffer.update(state(1,200,1,1),800);assertArrayEquals(new byte[]{1},buffer.next(800).artwork());
    }
    @Test public void lateOrReplacedArtworkUsesNewestBytesAndRejectedSendRemainsPending() {
        var buffer=new NowPlayingSnapshotBuffer();buffer.update(state(1,0,1,-1),0);buffer.accepted(buffer.next(0));
        buffer.update(state(1,100,1,1),100);assertNull(buffer.next(100));
        buffer.update(state(1,200,1,2),200);assertNull(buffer.next(850));
        assertArrayEquals(new byte[]{2},buffer.next(950).artwork());
        assertArrayEquals(new byte[]{2},buffer.next(1000).artwork()); // No local acceptance: retry newest state.
        buffer.reset();assertNull(buffer.next(2000));assertEquals(-1,buffer.artworkDelay(2000));
    }
}
