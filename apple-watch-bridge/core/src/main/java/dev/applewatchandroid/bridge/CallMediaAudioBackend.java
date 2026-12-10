package dev.applewatchandroid.bridge;

import java.util.List;

/** Android call-audio redirection lives in the APK; the portable transport owns RTP and ESP. */
interface CallMediaAudioBackend extends AutoCloseable {
    boolean start();
    void setMuted(boolean muted);
    void receive(CallMediaRtpCodec.Audio audio);
    List<CallMediaRtpCodec.Audio> poll();
    @Override void close();
}
