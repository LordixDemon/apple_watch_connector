package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;

/** Signal-strength compatibility policy. This is not distance measurement or relay protection. */
final class BluetoothUnlockProximity {
    static final int READ_RSSI=0x1405,MIN_RSSI=-55;
    private final long startedAt;
    private long previousAt=-1,lastAt=-1;
    private int previousRssi=-127,lastRssi=-127;
    BluetoothUnlockProximity(long startedAt) { this.startedAt=startedAt; }

    /** Only the exact Watch connection's controller completion can produce a sample. */
    static byte[] sample(byte[] event,int handle,long now) {
        if(event==null || event.length!=9 || event[0]!=14 || event[1]!=7 || event[3]!=5 || event[4]!=20
                || event[5]!=0 || ((event[6]&255)|((event[7]&255)<<8))!=handle
                || event[8]==127 || event[8]>20 || now<=0)return null;
        return ByteBuffer.allocate(9).put(event[8]).putLong(now).array();
    }
    void receive(byte[] sample,long now) {
        if(sample==null || sample.length!=9)throw new IllegalArgumentException();
        var input=ByteBuffer.wrap(sample);int rssi=input.get();long at=input.getLong();
        if(rssi>20 || at<startedAt || at<=lastAt || at>now || now-at>=1000)return;
        previousAt=lastAt;previousRssi=lastRssi;lastAt=at;lastRssi=rssi;
    }
    boolean verified(long now) {
        return previousAt>=startedAt && lastAt-previousAt>=100 && now>=lastAt && now-lastAt<750
                && now-previousAt<1500 && previousRssi>=MIN_RSSI && lastRssi>=MIN_RSSI;
    }
}
