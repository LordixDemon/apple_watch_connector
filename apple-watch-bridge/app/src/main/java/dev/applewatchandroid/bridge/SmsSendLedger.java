package dev.applewatchandroid.bridge;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Durable send claims and callback receipts. Stores identifiers/hashes, never addresses or message text. */
final class SmsSendLedger extends SQLiteOpenHelper {
    record Claim(boolean fresh, String token, String state) {}
    record Result(UUID identifier, boolean success) {}
    SmsSendLedger(Context context) { this(context, "watch-sms-sends-v1.db"); }
    SmsSendLedger(Context context, String name) { super(context, name, null, 1); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sends(pair TEXT NOT NULL,guid TEXT NOT NULL,digest TEXT NOT NULL,token TEXT UNIQUE NOT NULL,"
                + "parts INTEGER NOT NULL,seen INTEGER NOT NULL DEFAULT 0,failed INTEGER NOT NULL DEFAULT 0,"
                + "state TEXT NOT NULL,pending INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL,PRIMARY KEY(pair,guid))");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported SMS ledger schema");
    }

    synchronized Claim claim(String pair, UUID id, String digest, int parts) {
        if (parts < 1 || parts > 10 || pair == null || id == null || digest == null) throw new IllegalArgumentException("Invalid SMS claim");
        var db = getWritableDatabase(); db.beginTransaction();
        try {
            try (var row = db.rawQuery("SELECT digest,token,state FROM sends WHERE pair=? AND guid=?", new String[]{pair, id.toString()})) {
                if (row.moveToFirst()) {
                    if (!digest.equals(row.getString(0))) throw new IllegalArgumentException("Conflicting SMS identifier");
                    if (!"SENDING".equals(row.getString(2))) db.execSQL("UPDATE sends SET pending=1 WHERE pair=? AND guid=?", new Object[]{pair, id.toString()});
                    var result = new Claim(false, row.getString(1), row.getString(2)); db.setTransactionSuccessful(); return result;
                }
            }
            String token = UUID.randomUUID().toString(); var values = new ContentValues();
            values.put("pair", pair); values.put("guid", id.toString()); values.put("digest", digest);
            values.put("token", token); values.put("parts", parts); values.put("state", "SENDING");
            values.put("created", System.currentTimeMillis());
            db.insertOrThrow("sends", null, values); db.setTransactionSuccessful(); return new Claim(true, token, "SENDING");
        } finally { db.endTransaction(); }
    }

    synchronized void part(String token, int index, boolean success) {
        var db = getWritableDatabase(); db.beginTransaction();
        try (var row = db.rawQuery("SELECT parts,seen,failed,state FROM sends WHERE token=?", new String[]{token})) {
            if (!row.moveToFirst() || index < 0 || index >= row.getInt(0)) return;
            int bit = 1 << index, seen = row.getInt(1); if ((seen & bit) != 0) return;
            seen |= bit; boolean failed = row.getInt(2) != 0 || !success;
            String state = failed ? "FAILED" : seen == (1 << row.getInt(0)) - 1 ? "SENT" : "SENDING";
            var values = new ContentValues(); values.put("seen", seen); values.put("failed", failed ? 1 : 0);
            values.put("state", state); if (!"SENDING".equals(state)) values.put("pending", 1);
            db.update("sends", values, "token=?", new String[]{token}); db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    synchronized void fail(String token) {
        var values = new ContentValues(); values.put("failed", 1); values.put("state", "FAILED"); values.put("pending", 1);
        getWritableDatabase().update("sends", values, "token=? AND state='SENDING'", new String[]{token});
    }

    synchronized List<Result> pending(String pair) {
        var result = new ArrayList<Result>();
        getWritableDatabase().execSQL("UPDATE sends SET state='UNKNOWN',pending=1 WHERE pair=? AND state='SENDING' AND created<?",
                new Object[]{pair, System.currentTimeMillis() - 30 * 60 * 1000L});
        try (var row = getReadableDatabase().rawQuery("SELECT guid,state FROM sends WHERE pair=? AND pending=1 LIMIT 32", new String[]{pair})) {
            while (row.moveToNext()) result.add(new Result(UUID.fromString(row.getString(0)), "SENT".equals(row.getString(1))));
        }
        return result;
    }

    synchronized void acknowledged(String pair, UUID id, boolean success) {
        var values = new ContentValues(); values.put("pending", 0);
        getWritableDatabase().update("sends", values, "pair=? AND guid=? AND " + (success ? "state='SENT'" : "state IN ('FAILED','UNKNOWN')"), new String[]{pair, id.toString()});
    }
}
