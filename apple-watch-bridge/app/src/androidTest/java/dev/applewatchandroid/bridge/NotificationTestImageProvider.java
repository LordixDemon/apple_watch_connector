package dev.applewatchandroid.bridge;

import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;

/** Test APK only: generated solid-color images, no filesystem/user data access. */
public final class NotificationTestImageProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
        String path=uri.getLastPathSegment();if(!"r".equals(mode) || !("red".equals(path) || "blue".equals(path)))throw new FileNotFoundException("Synthetic missing image");
        try {
            var pipe=ParcelFileDescriptor.createPipe();
            new Thread(()-> {
                Bitmap image=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);image.eraseColor("red".equals(path) ? Color.RED : Color.BLUE);
                try(var output=new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) { image.compress(Bitmap.CompressFormat.PNG,100,output); }
                catch(IOException ignored) { }finally { image.recycle(); }
            },"synthetic-notification-image").start();return pipe[0];
        } catch(IOException unavailable) { throw new FileNotFoundException("Synthetic pipe unavailable"); }
    }
    @Override public String getType(Uri uri) { return "image/png"; }
    @Override public Cursor query(Uri uri,String[] p,String s,String[] a,String o) { return null; }
    @Override public Uri insert(Uri uri,ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri,String s,String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri,ContentValues values,String s,String[] a) { throw new UnsupportedOperationException(); }
}
