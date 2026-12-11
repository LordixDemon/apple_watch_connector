package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.provider.ContactsContract;
import android.util.Base64;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** One-way Contacts Provider mirror. Only this pair's previously imported GUIDs may be deleted. */
final class AndroidContactsSync implements AutoCloseable {
    private final OperationalSessionAccess session;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayBlockingQueue<ClockFaceDeltaProtocol.Response> replies = new ArrayBlockingQueue<>(8);
    private final AtomicBoolean running = new AtomicBoolean(), again = new AtomicBoolean();
    private boolean observing;
    private volatile boolean closed;
    private final Runnable changed = this::refresh;
    private final ContentObserver observer;
    private final BridgeIpcDispatcher.OnApplicationMessageListener listener = this::receive;

    AndroidContactsSync(OperationalSessionAccess session) {
        this.session = session;
        observer = new ContentObserver(session.handler()) {
            @Override public void onChange(boolean selfChange) {
                session.handler().removeCallbacks(changed);
                session.handler().postDelayed(changed, 3000);
            }
        };
        BridgeIpcDispatcher.getInstance().addApplicationListener(listener);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("watch-contacts-sync", Context.MODE_PRIVATE);
    }

    static void enabled(Context context, boolean value) {
        preferences(context).edit().putBoolean("enabled", value).apply();
    }

    static Bundle status(Context context) {
        var p = preferences(context);
        boolean enabled = p.getBoolean("enabled", false);
        String pair = OperationalWatchService.currentPairing();
        String key = pair == null ? p.getString("lastPair", "") : pair;
        String state = !enabled ? "OFF" : context.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED ? "PERMISSION_REQUIRED"
                : pair == null ? "WAITING_FOR_WATCH" : p.getString(key + ".status", "READY");
        Bundle result = new Bundle();
        result.putString("status", state);
        result.putBoolean("contactsEnabled", enabled);
        result.putInt("contactsCount", p.getInt(key + ".count", 0));
        result.putLong("contactsSyncedAt", p.getLong(key + ".syncedAt", 0));
        return result;
    }

    void refresh() {
        if (closed || !preferences(session.context()).getBoolean("enabled", false)
                || !session.connected() || session.epoch() == null) return;
        if (session.context().checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return;
        synchronized (this) {
            if (!observing) {
                try { session.context().getContentResolver().registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, observer); }
                catch (SecurityException permissionChanged) { return; }
                observing = true;
            }
        }
        again.set(true);
        if (!running.compareAndSet(false, true)) return;
        try { worker.execute(() -> {
            try {
                do { again.set(false); synchronize(); }
                while (!closed && again.get() && session.connected()
                        && preferences(session.context()).getBoolean("enabled", false));
            } finally {
                running.set(false);
                if (!closed && again.get()) session.handler().post(changed);
            }
        }); } catch (java.util.concurrent.RejectedExecutionException stopped) { running.set(false); }
    }

    private void receive(BridgeApplicationEventCodec.Event event) {
        if (!event.response || !NativeAddressBookSyncCodec.TOPIC.equals(event.topic) || !running.get()) return;
        byte[] payload = event.payload();
        try { replies.offer(ClockFaceDeltaProtocol.response(payload)); }
        catch (IllegalArgumentException invalid) { /* A malformed response cannot advance the checkpoint. */ }
        finally { Arrays.fill(payload, (byte) 0); }
    }

    private void synchronize() {
        UUID epoch = session.epoch();
        String pair = session.pairing();
        if (epoch == null || pair == null) return;
        var p = preferences(session.context());
        boolean ended = false;
        boolean[] started = {false};
        String transaction = "P" + DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS")
                .withZone(ZoneOffset.UTC).format(Instant.now());
        var pending = new ArrayList<byte[]>();
        try {
            check(pair, epoch);
            p.edit().putString("lastPair", pair).putString(pair + ".status", "SYNCING").apply();
            Map<String, String> old = checkpoint(p.getString(pair + ".records", "{}"));
            Map<String, String> next = new LinkedHashMap<>();
            replies.clear();
            // Delta sync: the native transaction opens only when a change exists (no radio when unchanged).
            int[] index = {0}, bytes = {0}, sequence = {0};
            AndroidContactsSource.read(session.context(), (id, vcard, modified) -> {
                check(pair, epoch);
                if (next.size() >= 20000) throw new IOException("Contact count exceeds sync bounds");
                String digest;
                try { digest = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(vcard), Base64.NO_WRAP); }
                catch (java.security.NoSuchAlgorithmException unavailable) { throw new IOException("Contact digest unavailable"); }
                if (next.put(id.toString(), digest) != null) throw new IOException("Duplicate source contact identifier");
                if (digest.equals(old.get(id.toString()))) return;
                byte[] change = NativeAddressBookSyncCodec.upsert(id, vcard, ++sequence[0], modified, old.containsKey(id.toString()));
                if (change.length > NativeAddressBookSyncCodec.MAX_BATCH_BYTES - 2048) {
                    Arrays.fill(change, (byte) 0); throw new IOException("Contact exceeds sync batch bounds");
                }
                if (pending.size() == 8 || bytes[0] + change.length > NativeAddressBookSyncCodec.MAX_BATCH_BYTES - 2048) {
                    begin(p, pair, epoch, transaction, started);
                    flush(p, pair, epoch, transaction, index[0]++, pending); bytes[0] = 0;
                }
                pending.add(change); bytes[0] += change.length;
            });
            for (String id : old.keySet()) {
                if (next.containsKey(id)) continue;
                // The durable checkpoint contains only GUIDs imported by this pair.
                if (pending.size() == 8) { begin(p, pair, epoch, transaction, started); flush(p, pair, epoch, transaction, index[0]++, pending); }
                pending.add(NativeAddressBookSyncCodec.delete(UUID.fromString(id), System.currentTimeMillis()));
            }
            if (!pending.isEmpty()) { begin(p, pair, epoch, transaction, started); flush(p, pair, epoch, transaction, index[0], pending); }
            if (started[0]) request(ClockFaceDeltaProtocol.end(header(p, pair), transaction), pair, epoch, transaction, 105, -1);
            ended = true;
            if (!p.edit().putString(pair + ".records", new JSONObject(next).toString())
                    .putInt(pair + ".count", next.size()).putLong(pair + ".syncedAt", System.currentTimeMillis())
                    .putString(pair + ".status", "UP_TO_DATE").commit()) throw new IOException("Contact checkpoint unavailable");
            session.log("CONTACTS SYNC: nativeCommit=" + started[0] + " unchanged=" + !started[0]
                    + " contacts=" + next.size() + "; contact details logged=false.");
        } catch (Exception incomplete) {
            p.edit().putString(pair + ".status", "RETRY_NEEDED").apply();
            session.log("CONTACTS SYNC: incomplete; errorClass=" + incomplete.getClass().getSimpleName() + "; contact details logged=false.");
        } finally {
            for (byte[] value : pending) Arrays.fill(value, (byte) 0);
            if (started[0] && !ended && current(pair, epoch)) {
                byte[] end = null;
                try {
                    end = ClockFaceDeltaProtocol.end(header(p, pair), transaction);
                    OperationalWatchService.sendCommand(NativeAddressBookSyncCodec.command(end), UUID.randomUUID(), epoch);
                } catch (Exception ignored) { /* Keep the prior checkpoint for an idempotent retry. */ }
                finally { if (end != null) Arrays.fill(end, (byte) 0); }
            }
        }
    }

    private void flush(SharedPreferences p, String pair, UUID epoch, String transaction, int index,
            ArrayList<byte[]> pending) throws IOException {
        try { request(NativeAddressBookSyncCodec.batch(header(p, pair), transaction, index, pending),
                pair, epoch, transaction, 103, index); }
        finally { for (byte[] value : pending) Arrays.fill(value, (byte) 0); pending.clear(); }
    }

    private void begin(SharedPreferences p, String pair, UUID epoch, String transaction, boolean[] started) throws IOException {
        if (started[0]) return;
        request(NativeAddressBookSyncCodec.start(header(p, pair), transaction), pair, epoch, transaction, 102, -1);
        started[0] = true;
    }

    private byte[] header(SharedPreferences p, String pair) throws IOException {
        String peer = p.getString(pair + ".peer", UUID.randomUUID().toString());
        String generation = p.getString(pair + ".generation", UUID.randomUUID().toString());
        long sequence = p.getLong(pair + ".sequence", 0) + 1;
        if (!p.edit().putString(pair + ".peer", peer).putString(pair + ".generation", generation)
                .putLong(pair + ".sequence", sequence).commit()) throw new IOException("Contact sequence unavailable");
        UUID id = UUID.fromString(peer);
        return ClockFaceSyncHeaderCodec.header(id, UUID.fromString(generation), sequence,
                System.currentTimeMillis(), Map.of(id, 1L));
    }

    private void request(byte[] payload, String pair, UUID epoch, String transaction, int type, long index) throws IOException {
        try {
            check(pair, epoch);
            if (!OperationalWatchService.sendCommand(NativeAddressBookSyncCodec.command(payload), UUID.randomUUID(), epoch))
                throw new IOException("Contact request not queued");
        } finally { Arrays.fill(payload, (byte) 0); }
        long deadline = android.os.SystemClock.elapsedRealtime() + 60000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            check(pair, epoch);
            ClockFaceDeltaProtocol.Response reply;
            try { reply = replies.poll(1, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("Contact sync interrupted"); }
            if (reply == null || !transaction.equals(reply.session()) || reply.type() != type
                    || type == 103 && reply.index() != index) continue;
            if (!reply.accepted() || reply.hasError() || reply.didRollback()) throw new IOException("Watch did not accept contact changes");
            return;
        }
        throw new IOException("Contact acknowledgment timed out");
    }

    private boolean current(String pair, UUID epoch) {
        return !closed && session.connected() && epoch.equals(session.epoch()) && pair.equals(session.pairing());
    }

    private void check(String pair, UUID epoch) throws IOException {
        if (!current(pair, epoch) || !preferences(session.context()).getBoolean("enabled", false)
                || session.context().checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            throw new IOException("Contact synchronization context changed");
    }

    private static Map<String, String> checkpoint(String json) throws org.json.JSONException {
        JSONObject object = new JSONObject(json);
        if (object.length() > 20000) throw new IllegalArgumentException("Contact checkpoint bounds");
        Map<String, String> result = new LinkedHashMap<>();
        var keys = object.keys();
        while (keys.hasNext()) { String key = keys.next(); UUID.fromString(key); result.put(key, object.getString(key)); }
        return result;
    }

    @Override public void close() {
        closed = true;
        session.handler().removeCallbacks(changed);
        BridgeIpcDispatcher.getInstance().removeApplicationListener(listener);
        synchronized (this) { if (observing) session.context().getContentResolver().unregisterContentObserver(observer); }
        worker.shutdownNow(); replies.clear();
    }
}
