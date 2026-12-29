package dev.applewatchandroid.bridge;

import android.app.*;
import android.os.*;
import android.graphics.*;
import android.graphics.drawable.Icon;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.util.*;

/** Platform notification formats using synthetic local images; never posts a notification. */
final class NotificationImageFormatProbe {
    static void run(Instrumentation instrument) {
        var context=instrument.getTargetContext();var result=new Bundle();var failed=new ArrayList<String>();int passed=0;
        Bitmap red=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);red.eraseColor(Color.RED);
        Bitmap largeRed=Bitmap.createBitmap(160,120,Bitmap.Config.ARGB_8888);largeRed.eraseColor(Color.RED);
        Bitmap squareLogo=Bitmap.createBitmap(432,432,Bitmap.Config.ARGB_8888);squareLogo.eraseColor(Color.BLUE);
        try {
            Notification picture=new Notification.Builder(context,"synthetic").setStyle(new Notification.BigPictureStyle().bigPicture(red)).build();
            if(image(context,picture,Color.RED))passed++;else failed.add("BigPicture bitmap");
            Notification icon=new Notification.Builder(context,"synthetic").setStyle(new Notification.BigPictureStyle().bigPicture(Icon.createWithBitmap(red))).build();
            if(image(context,icon,Color.RED))passed++;else failed.add("BigPicture icon");
            byte[] redPng=png(red),largeRedPng=png(largeRed);
            Notification dataIcon=new Notification.Builder(context,"synthetic").setStyle(new Notification.BigPictureStyle().bigPicture(Icon.createWithData(redPng,0,redPng.length))).build();
            if(image(context,dataIcon,Color.RED))passed++;else failed.add("BigPicture data icon");
            Notification dataLarge=new Notification.Builder(context,"synthetic").setLargeIcon(Icon.createWithData(largeRedPng,0,largeRedPng.length)).build();
            if(image(context,dataLarge,Color.RED))passed++;else failed.add("Large icon data fallback");
            Notification uriPicture=new Notification.Builder(context,"synthetic").setStyle(new Notification.BigPictureStyle()
                    .bigPicture(Icon.createWithContentUri(Uri.parse("content://dev.applewatchandroid.bridge.test.images/red")))).build();
            if(image(context,uriPicture,Color.RED))passed++;else failed.add("BigPicture content URI");
            if(image(context,messages(context,message("image/png","red")),Color.RED))passed++;else failed.add("MessagingStyle content image");
            if(image(context,messages(context,message("image/png","red"),message("image/png","blue")),Color.BLUE))passed++;else failed.add("Newest attachment");
            if(NotificationImageExtractor.extract(context,messages(context,message("image/png","red"),message("image/png","missing")))==null)passed++;else failed.add("Missing newest URI does not fall back to older photo");
            if(NotificationImageExtractor.extract(context,messages(context,message("image/png","red"),new Notification.MessagingStyle.Message("new text",1000,(Person)null)))==null)passed++;else failed.add("Text after older photo does not re-attach stale photo");
            if(image(context,messages(context,message("IMAGE/PNG","red")),Color.RED))passed++;else failed.add("Case insensitive image MIME");
            if(NotificationImageExtractor.extract(context,messages(context,message("text/plain","red")))==null)passed++;else failed.add("Non-image ignored");
            var remote=new Notification.MessagingStyle.Message("synthetic",0,(Person)null).setData("image/png",Uri.parse("https://example.invalid/no-fetch.png"));
            if(NotificationImageExtractor.extract(context,messages(context,remote))==null)passed++;else failed.add("Remote URI ignored");
            Notification largeBody=new Notification.Builder(context,"synthetic").setLargeIcon(largeRed).build();
            if(image(context,largeBody,Color.RED))passed++;else failed.add("Large icon body fallback desc="+NotificationImageExtractor.describeImageSource(context,largeBody)+" code="+NotificationImageExtractor.extractResult(context,largeBody).diagnosticCode());
            Notification tinyLargeIcon=new Notification.Builder(context,"synthetic").setLargeIcon(red).build();
            if(NotificationImageExtractor.extract(context,tinyLargeIcon)==null)passed++;else failed.add("Tiny large icon ignored");
            Notification squareLargeIcon=new Notification.Builder(context,"synthetic").setLargeIcon(squareLogo).build();
            if(NotificationImageExtractor.extract(context,squareLargeIcon)==null && NotificationImageExtractor.describeImageSource(context,squareLargeIcon)==null)
                passed++;else failed.add("Square large icon rejected before media dispatch");
            Notification avatar=new Notification.Builder(context,"synthetic").setLargeIcon(largeRed).setCategory(Notification.CATEGORY_MESSAGE).build();
            if(NotificationImageExtractor.extract(context,avatar)==null)passed++;else failed.add("Communication avatar not body");
            var style=new Notification.MessagingStyle(new Person.Builder().setName("Synthetic").build()).addHistoricMessage(message("image/png","red"));
            if(NotificationImageExtractor.extract(context,new Notification.Builder(context,"synthetic").setStyle(style).build())==null)passed++;else failed.add("Historic-only image ignored");
            result.putString("stream","Notification image formats: passed="+passed+" failed="+failed+"; synthetic images only; no notifications posted.\n");
        } finally { red.recycle(); largeRed.recycle(); squareLogo.recycle(); }
        instrument.finish(failed.isEmpty() ? Activity.RESULT_OK : Activity.RESULT_CANCELED,result);
    }
    private static byte[] png(Bitmap bitmap) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
        return out.toByteArray();
    }
    private static Notification.MessagingStyle.Message message(String mime,String path) {
        return new Notification.MessagingStyle.Message("synthetic",0,(Person)null).setData(mime,Uri.parse("content://dev.applewatchandroid.bridge.test.images/"+path));
    }
    private static Notification messages(android.content.Context context,Notification.MessagingStyle.Message... messages) {
        var style=new Notification.MessagingStyle(new Person.Builder().setName("Synthetic").build());for(var message:messages)style.addMessage(message);
        return new Notification.Builder(context,"synthetic").setStyle(style).build();
    }
    private static boolean image(android.content.Context context,Notification notification,int expected) {
        byte[] bytes=NotificationImageExtractor.extract(context,notification);if(bytes==null)return false;
        try {
            Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length);if(image==null)return false;
            try { int actual=image.getPixel(image.getWidth()/2,image.getHeight()/2);return Math.abs(Color.red(actual)-Color.red(expected))<15 && Math.abs(Color.blue(actual)-Color.blue(expected))<15; }
            finally { image.recycle(); }
        } finally { Arrays.fill(bytes,(byte)0); }
    }
}
