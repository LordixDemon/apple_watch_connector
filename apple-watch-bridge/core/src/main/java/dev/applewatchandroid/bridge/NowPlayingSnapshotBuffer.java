package dev.applewatchandroid.bridge;

import java.util.Arrays;

/** Keep track text immediate; send only the latest artwork after a short stable interval. */
final class NowPlayingSnapshotBuffer {
    static final long ARTWORK_SETTLE_MS=750;
    private NowPlayingCodec.State latest,accepted;
    private long artworkDue;

    void update(NowPlayingCodec.State state,long now) {
        if(latest==null || !NowPlayingCodec.sameItem(latest,state) || !Arrays.equals(latest.artwork(),state.artwork()))
            artworkDue=now+ARTWORK_SETTLE_MS;
        latest=state;
    }
    NowPlayingCodec.State next(long now) {
        if(latest==null)return null;
        var state=latest;
        if(now<artworkDue && latest.artwork().length>0) {
            byte[] image=accepted!=null && NowPlayingCodec.sameItem(accepted,latest)?accepted.artwork():new byte[0];
            state=new NowPlayingCodec.State(latest.playerId(),latest.bundle(),latest.appName(),latest.title(),latest.artist(),latest.album(),
                    latest.durationMs(),latest.positionMs(),latest.rate(),latest.timestamp(),latest.commands(),latest.repeat(),latest.shuffle(),latest.volume(),image);
        }
        return NowPlayingCodec.samePlayback(accepted,state)?null:state;
    }
    // Local IPC acceptance only, never an assertion of Watch delivery.
    void accepted(NowPlayingCodec.State state) { accepted=state; }
    long artworkDelay(long now) {
        return latest!=null && latest.artwork().length>0 && now<artworkDue
                && (accepted==null || !NowPlayingCodec.sameItem(accepted,latest) || !Arrays.equals(accepted.artwork(),latest.artwork()))
                ?artworkDue-now:-1;
    }
    void reset() { latest=null;accepted=null;artworkDue=0; }
}
