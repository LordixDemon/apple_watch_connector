package dev.applewatchandroid.bridge;

import android.content.Context;
import android.media.*;
import android.os.Looper;
import android.os.Process;
import java.nio.*;
import java.util.*;

/** Root-host call redirection. Never opens a microphone or stores call audio. */
public final class RootCallAudio implements CallMediaAudioBackend {
    private final AudioManager manager;
    private MediaCodec encoder,decoder;
    private AudioRecord downlink;
    private AudioTrack uplink;
    private final ArrayDeque<CallMediaRtpCodec.Audio> incoming=new ArrayDeque<>(),outgoing=new ArrayDeque<>();
    private volatile boolean stopped;
    private volatile boolean muted;
    private volatile String failure;
    private Thread worker;

    public static CallMediaAudioBackend open() throws Exception {
        if(Process.myUid()!=0)throw new IllegalStateException("Call audio requires the root transport host");
        if(Looper.getMainLooper()==null) {
            try { Looper.prepareMainLooper(); } catch(IllegalStateException ignored) { }
        }
        Class<?> type=Class.forName("android.app.ActivityThread");
        Object thread=type.getMethod("currentActivityThread").invoke(null);
        if(thread==null)thread=type.getMethod("systemMain").invoke(null);
        Context context=(Context)type.getMethod("getSystemContext").invoke(thread);
        AudioManager manager=context.getSystemService(AudioManager.class);
        AudioManager.class.getMethod("getCallDownlinkExtractionAudioRecord",AudioFormat.class);
        AudioManager.class.getMethod("getCallUplinkInjectionAudioTrack",AudioFormat.class);
        if(!Boolean.TRUE.equals(AudioManager.class.getMethod("isPstnCallAudioInterceptable").invoke(manager)))
            throw new IllegalStateException("Call redirection is unavailable");
        return new RootCallAudio(manager);
    }
    private RootCallAudio(AudioManager manager) throws Exception {
        this.manager = manager;
        try {
            MediaFormat encode=MediaFormat.createAudioFormat("audio/opus",24_000,1);
            encode.setInteger(MediaFormat.KEY_BIT_RATE,24_000);
            encoder=MediaCodec.createEncoderByType("audio/opus");encoder.configure(encode,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);encoder.start();
            // Android's Opus decoder outputs 48 kHz, independently of the encoder's 24 kHz PCM input.
            MediaFormat decode=MediaFormat.createAudioFormat("audio/opus",48_000,1);
            byte[] header=ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).put(new byte[]{79,112,117,115,72,101,97,100})
                    .put((byte)1).put((byte)1).putShort((short)0).putInt(24_000).putShort((short)0).put((byte)0).array();
            decode.setByteBuffer("csd-0",ByteBuffer.wrap(header));
            decode.setByteBuffer("csd-1",ByteBuffer.wrap(new byte[8]));
            decode.setByteBuffer("csd-2",ByteBuffer.wrap(ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000).array()));
            decoder=MediaCodec.createDecoderByType("audio/opus");decoder.configure(decode,null,null,0);decoder.start();
        } catch(Exception error) { release();throw error; }
    }
    private boolean callMode() { int mode=manager.getMode();return mode>=2 && mode<=6; }

    @Override public synchronized boolean start() {
        if(stopped)throw new IllegalStateException("Call audio is closed");
        if(worker!=null)return true;
        if(!callMode())return false;
        try {
            AudioFormat input=new AudioFormat.Builder().setSampleRate(24_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
            AudioFormat output=new AudioFormat.Builder().setSampleRate(48_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build();
            downlink=(AudioRecord)AudioManager.class.getMethod("getCallDownlinkExtractionAudioRecord",AudioFormat.class).invoke(manager,input);
            uplink=createUplink(output);
            uplink.play();downlink.startRecording();
            if(downlink.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IllegalStateException("Call extraction did not start");
            worker=new Thread(this::run,"WatchCallAudio");worker.setDaemon(true);worker.start();
            return true;
        } catch(Exception error) { close();throw new IllegalStateException("Call redirection could not start",error); }
    }
    private AudioTrack createUplink(AudioFormat format) throws Exception {
        int mode=manager.getMode();
        if(mode!=2 && mode!=4 && mode!=5)
            return (AudioTrack)AudioManager.class.getMethod("getCallUplinkInjectionAudioTrack",AudioFormat.class).invoke(manager,format);
        AudioDeviceInfo telephony=null;
        for(var device:manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            if(device.getType()==AudioDeviceInfo.TYPE_TELEPHONY) { telephony=device;break; }
        if(telephony==null)throw new IllegalStateException("Call uplink device is unavailable");
        // Explicit voice-communication routing selects Android's INCALL_MUSIC uplink, rather than voice_tx.
        AudioTrack track=new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(format).setTransferMode(AudioTrack.MODE_STREAM).build();
        if(!track.setPreferredDevice(telephony)) {
            track.release();throw new IllegalStateException("Call uplink routing was rejected");
        }
        return track;
    }
    @Override public void receive(CallMediaRtpCodec.Audio audio) {
        synchronized(incoming) {
            if(stopped)return;
            if(incoming.size()==8)incoming.removeFirst().close();
            incoming.addLast(new CallMediaRtpCodec.Audio(audio.bytes().clone(),audio.presentationUs()));
        }
    }
    @Override public void setMuted(boolean muted) { this.muted=muted; }
    @Override public List<CallMediaRtpCodec.Audio> poll() {
        if(failure!=null)throw new IllegalStateException("Call audio worker failed: "+failure);
        if(stopped && worker!=null)throw new IllegalStateException("Call audio redirection mode ended");
        synchronized(outgoing) { var result=new ArrayList<>(outgoing);outgoing.clear();return result; }
    }
    private void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        byte[] capture=new byte[960],playback=null;int captured=0,played=0;long samples=0;
        CallMediaRtpCodec.Audio queued=null;
        String stage="start";
        var encodedInfo=new MediaCodec.BufferInfo();var decodedInfo=new MediaCodec.BufferInfo();
        try {
            while(!stopped && callMode()) {
                if(captured<capture.length) {
                    stage="downlink-read";
                    int count=downlink.read(capture,captured,capture.length-captured,AudioRecord.READ_NON_BLOCKING);
                    if(count<0)throw new IllegalStateException("Call extraction stopped");captured+=count;
                }
                if(captured==capture.length) {
                    stage="opus-encode-input";
                    int index=encoder.dequeueInputBuffer(0);
                    if(index>=0) {
                        ByteBuffer buffer=encoder.getInputBuffer(index);buffer.clear();buffer.put(capture);
                        encoder.queueInputBuffer(index,0,captured,samples*1_000_000/24_000,0);
                        samples+=captured/2;captured=0;Arrays.fill(capture,(byte)0);
                    }
                }
                for(int n=0;n<8;n++) {
                    stage="opus-encode-output";
                    int index=encoder.dequeueOutputBuffer(encodedInfo,0);if(index<0)break;
                    try {
                        if(encodedInfo.size>0 && (encodedInfo.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0) {
                            if(encodedInfo.size>1188)throw new IllegalStateException("Opus packet exceeds call MTU");
                            ByteBuffer buffer=encoder.getOutputBuffer(index).duplicate();buffer.position(encodedInfo.offset);buffer.limit(encodedInfo.offset+encodedInfo.size);
                            byte[] bytes=new byte[encodedInfo.size];buffer.get(bytes);
                            synchronized(outgoing) {
                                if(outgoing.size()==8)outgoing.removeFirst().close();
                                outgoing.addLast(new CallMediaRtpCodec.Audio(bytes,Math.max(0,encodedInfo.presentationTimeUs)));
                            }
                        }
                    } finally { encoder.releaseOutputBuffer(index,false); }
                }
                if(queued==null)synchronized(incoming) { queued=incoming.pollFirst(); }
                if(queued!=null) {
                    stage="opus-decode-input";
                    int index=decoder.dequeueInputBuffer(0);
                    if(index>=0) {
                        ByteBuffer buffer=decoder.getInputBuffer(index);buffer.clear();buffer.put(queued.bytes());
                        decoder.queueInputBuffer(index,0,queued.bytes().length,queued.presentationUs(),0);queued.close();queued=null;
                    }
                }
                if(playback!=null) {
                    stage="uplink-write";
                    if(muted)Arrays.fill(playback,played,playback.length,(byte)0);
                    int count=uplink.write(playback,played,playback.length-played,AudioTrack.WRITE_NON_BLOCKING);
                    if(count<0)throw new IllegalStateException("Call injection stopped");played+=count;
                    if(played==playback.length) { Arrays.fill(playback,(byte)0);playback=null;played=0; }
                }
                if(playback==null) {
                    stage="opus-decode-output";
                    int index=decoder.dequeueOutputBuffer(decodedInfo,0);
                    if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        stage="opus-decode-format";
                        var format=decoder.getOutputFormat();
                        if(format.getInteger(MediaFormat.KEY_SAMPLE_RATE)!=48_000 || format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)!=1)
                            throw new IllegalStateException("Unexpected Opus PCM format");
                    } else if(index>=0) {
                        try {
                            if(decodedInfo.size>0) {
                                ByteBuffer buffer=decoder.getOutputBuffer(index).duplicate();buffer.position(decodedInfo.offset);buffer.limit(decodedInfo.offset+decodedInfo.size);
                                playback=new byte[decodedInfo.size];buffer.get(playback);
                            }
                        } finally { decoder.releaseOutputBuffer(index,false); }
                    }
                }
                Thread.sleep(3);
            }
        } catch(Exception error) {
            if(!stopped)failure=stage+"/"+error.getClass().getSimpleName()
                    +(error instanceof MediaCodec.CodecException codec?"/"+codec.getErrorCode():"");
        } finally {
            Arrays.fill(capture,(byte)0);
            if(playback!=null)Arrays.fill(playback,(byte)0);
            if(queued!=null)queued.close();
            stopped=true;
            release();
        }
    }
    private synchronized void release() {
        if(downlink!=null) {
            try { downlink.stop(); } catch(RuntimeException ignored) { }
            try { downlink.release(); } catch(RuntimeException ignored) { }
            downlink=null;
        }
        if(uplink!=null) {
            try { uplink.stop(); } catch(RuntimeException ignored) { }
            try { uplink.release(); } catch(RuntimeException ignored) { }
            uplink=null;
        }
        for(var codec:new MediaCodec[]{encoder,decoder})if(codec!=null) {
            try { codec.stop(); } catch(RuntimeException ignored) { }
            try { codec.release(); } catch(RuntimeException ignored) { }
        }
        encoder=null;decoder=null;
        synchronized(incoming) { incoming.forEach(CallMediaRtpCodec.Audio::close);incoming.clear(); }
        synchronized(outgoing) { outgoing.forEach(CallMediaRtpCodec.Audio::close);outgoing.clear(); }
    }
    @Override public synchronized void close() {
        stopped=true;
        if(worker!=null && worker!=Thread.currentThread()) {
            worker.interrupt();
            try { worker.join(500); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        if(worker==null || !worker.isAlive())release();
    }
}
