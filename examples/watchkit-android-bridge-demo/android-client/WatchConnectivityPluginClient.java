package com.example.watchdemo;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * Minimal Android third-party plugin client for Apple Watch Bridge's isolated
 * WatchConnectivityPluginService (Messenger + Bundle + ParcelFileDescriptor).
 *
 * Security notes:
 * - Always bind with an explicit ComponentName targeting dev.applewatchandroid.bridge.
 * - Your APK package name and signing certificate SHA-256 must be explicitly approved
 *   by the device owner in Apple Watch Companion -> Installed Apps -> Plugin Connectivity.
 * - Apple system bundle IDs (com.apple.*) are never permitted.
 * - Every outgoing Bundle MUST include "version" = PROTOCOL_VERSION (1).
 */
public final class WatchConnectivityPluginClient {
    public static final String BRIDGE_PACKAGE = "dev.applewatchandroid.bridge";
    public static final String PLUGIN_SERVICE_CLASS =
            "dev.applewatchandroid.bridge.WatchConnectivityPluginService";

    public static final int PROTOCOL_VERSION = 1;

    // Client -> Service message codes (1:1 with WatchConnectivityPluginService)
    public static final int MSG_REGISTER = 1;
    public static final int MSG_UNREGISTER = 2;
    public static final int MSG_SEND_MESSAGE = 3;
    public static final int MSG_SEND_MESSAGE_DATA = 4;
    public static final int MSG_REPLY_MESSAGE = 5;
    public static final int MSG_UPDATE_APPLICATION_CONTEXT = 6;
    public static final int MSG_TRANSFER_USER_INFO = 7;
    public static final int MSG_TRANSFER_CURRENT_COMPLICATION_USER_INFO = 8;
    public static final int MSG_TRANSFER_FILE = 9;
    public static final int MSG_CANCEL_TRANSFER = 10;
    public static final int MSG_GET_SESSION_STATE = 11;

    // Service -> Client message codes (1:1 with WatchConnectivityPluginService)
    public static final int MSG_RESULT = 101;
    public static final int MSG_EVENT = 102;
    public static final int MSG_STATE = 103;

    public interface Listener {
        void onConnected();
        void onDisconnected();
        void onCommandResult(String requestId, String status, int errorCode, Bundle extras);
        void onWatchEvent(String channel, Bundle eventData);
        void onSessionState(
                String watchAppBundleId,
                boolean connected,
                boolean daemonReady,
                boolean reachable);
    }

    private final Context appContext;
    private final String requestedWatchAppBundleId;
    private final Listener listener;
    private final Messenger clientMessenger;
    private Messenger serviceMessenger;
    private boolean bound;

    public WatchConnectivityPluginClient(
            Context context,
            String watchAppBundleId,
            Listener listener) {
        this.appContext = context.getApplicationContext();
        this.requestedWatchAppBundleId = watchAppBundleId;
        this.listener = listener;
        this.clientMessenger = new Messenger(new IncomingHandler(Looper.getMainLooper()));
    }

    public boolean connect() {
        if (bound) {
            return true;
        }
        Intent intent = new Intent();
        intent.setComponent(new ComponentName(BRIDGE_PACKAGE, PLUGIN_SERVICE_CLASS));
        bound = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE);
        return bound;
    }

    public void disconnect() {
        if (serviceMessenger != null) {
            sendToService(MSG_UNREGISTER, newBaseBundle(null));
            serviceMessenger = null;
        }
        if (bound) {
            bound = false;
            appContext.unbindService(connection);
        }
    }

    /** Queries current WatchConnectivity session state (answered via MSG_RESULT). */
    public boolean getSessionState(String requestId) {
        return sendToService(MSG_GET_SESSION_STATE, newBaseBundle(requestId));
    }

    /** Sends a UTF-8 JSON dictionary message (<= 64 KiB) to the bound WatchKit app. */
    public boolean sendMessageJson(String jsonObject, boolean expectsReply, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("payloadJson", jsonObject);
        data.putBoolean("expectsReply", expectsReply);
        return sendToService(MSG_SEND_MESSAGE, data);
    }

    /** Sends raw binary message data (<= 64 KiB). */
    public boolean sendMessageData(byte[] rawBytes, boolean expectsReply, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putByteArray("payload", rawBytes);
        data.putBoolean("expectsReply", expectsReply);
        return sendToService(MSG_SEND_MESSAGE_DATA, data);
    }

    /** Replies with a JSON dictionary to an inbound Watch sendMessage request. */
    public boolean replyMessageJson(String replyToRequestId, String jsonObject, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("replyToRequestId", replyToRequestId);
        data.putBoolean("dictionaryMessage", true);
        data.putInt("errorCode", 0);
        data.putString("payloadJson", jsonObject);
        return sendToService(MSG_REPLY_MESSAGE, data);
    }

    /** Replies with raw binary bytes to an inbound Watch sendMessageData request. */
    public boolean replyMessageData(String replyToRequestId, byte[] rawBytes, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("replyToRequestId", replyToRequestId);
        data.putBoolean("dictionaryMessage", false);
        data.putInt("errorCode", 0);
        data.putByteArray("payload", rawBytes);
        return sendToService(MSG_REPLY_MESSAGE, data);
    }

    /** Replies with a WCErrorDomain error code (7001..7019) to an inbound Watch request. */
    public boolean replyMessageError(String replyToRequestId, int errorCode, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("replyToRequestId", replyToRequestId);
        data.putInt("errorCode", errorCode);
        return sendToService(MSG_REPLY_MESSAGE, data);
    }

    /** Updates latest coalesced applicationContext (<= 256 KiB UTF-8 JSON object). */
    public boolean updateApplicationContextJson(String jsonObject, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("payloadJson", jsonObject);
        return sendToService(MSG_UPDATE_APPLICATION_CONTEXT, data);
    }

    /** Queues a FIFO background userInfo transfer (<= 64 KiB UTF-8 JSON object). */
    public boolean transferUserInfoJson(String jsonObject, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("payloadJson", jsonObject);
        return sendToService(MSG_TRANSFER_USER_INFO, data);
    }

    /** Queues a high-priority current-complication userInfo transfer (<= 64 KiB UTF-8 JSON). */
    public boolean transferCurrentComplicationUserInfoJson(String jsonObject, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("payloadJson", jsonObject);
        return sendToService(MSG_TRANSFER_CURRENT_COMPLICATION_USER_INFO, data);
    }

    /** Transfers a regular local file (<= 16 MiB) via read-only ParcelFileDescriptor. */
    public boolean transferFile(File file, String metadataJson, String requestId)
            throws IOException {
        ParcelFileDescriptor pfd =
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        try {
            Bundle data = newBaseBundle(requestId);
            data.putParcelable("fileDescriptor", pfd);
            data.putString("fileName", file.getName());
            if (metadataJson != null) {
                data.putString("metadataJson", metadataJson);
            }
            return sendToService(MSG_TRANSFER_FILE, data);
        } finally {
            // Binder duplicates the FD during transact(); always close our local descriptor.
            pfd.close();
        }
    }

    /** Cancels an active outbound file transfer by canonical UUID. */
    public boolean cancelTransfer(String transferId, String requestId) {
        Bundle data = newBaseBundle(requestId);
        data.putString("transferId", transferId);
        return sendToService(MSG_CANCEL_TRANSFER, data);
    }

    /** Utility for reading bytes from a ParcelFileDescriptor attached to an inbound file/context event. */
    public static byte[] readAllFromPfd(ParcelFileDescriptor pfd, int maxBytes) throws IOException {
        try (ParcelFileDescriptor owned = pfd;
             FileInputStream in = new FileInputStream(owned.getFileDescriptor());
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16 * 1024];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("Inbound payload exceeds limit: " + maxBytes);
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private Bundle newBaseBundle(String requestId) {
        Bundle data = new Bundle();
        data.putInt("version", PROTOCOL_VERSION);
        if (requestedWatchAppBundleId != null && !requestedWatchAppBundleId.isEmpty()) {
            data.putString("watchAppBundleId", requestedWatchAppBundleId);
        }
        if (requestId != null && !requestId.isEmpty()) {
            data.putString("requestId", requestId);
        }
        return data;
    }

    private boolean sendToService(int what, Bundle data) {
        Messenger target = serviceMessenger;
        if (target == null) {
            return false;
        }
        data.putInt("version", PROTOCOL_VERSION);
        Message msg = Message.obtain(null, what);
        msg.replyTo = clientMessenger;
        msg.setData(data);
        try {
            target.send(msg);
            return true;
        } catch (RemoteException e) {
            return false;
        }
    }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            serviceMessenger = new Messenger(binder);
            sendToService(MSG_REGISTER, newBaseBundle(null));
            listener.onConnected();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            serviceMessenger = null;
            listener.onDisconnected();
        }
    };

    private final class IncomingHandler extends Handler {
        IncomingHandler(Looper looper) {
            super(looper);
        }

        @Override
        public void handleMessage(Message msg) {
            Bundle data = msg.getData();
            data.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
            if (msg.what == MSG_RESULT) {
                listener.onCommandResult(
                        data.getString("requestId"),
                        data.getString("status", ""),
                        data.getInt("errorCode", 0),
                        data);
            } else if (msg.what == MSG_EVENT) {
                String channel = data.getString("channel", "");
                listener.onWatchEvent(channel, data);
            } else if (msg.what == MSG_STATE) {
                listener.onSessionState(
                        data.getString("watchAppBundleId", ""),
                        data.getBoolean("connected", false),
                        data.getBoolean("daemonReady", false),
                        data.getBoolean("reachable", false));
            }
        }
    }
}
