package dev.applewatchandroid.bridge;

import android.content.Context;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/** Read-only AOSP DeskClock city selection. Never changes its preferences or schedules. */
final class AndroidWorldClockSource {
    private static final int MAX_PREFS = WorldClockSourceIpc.MAX_XML;

    static List<NativeWorldClockCodec.City> decode(Context context, byte[] bytes) throws Exception {
        if (bytes == null || bytes.length > MAX_PREFS) throw new IOException("Clock source bounds");
        var parser = android.util.Xml.newPullParser();
        parser.setInput(new ByteArrayInputStream(bytes), "UTF-8");
        var selected = new HashMap<String, String>();
        int count = -1;
        while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
            if (parser.getEventType() == XmlPullParser.DOCDECL)
                throw new IOException("Clock source declaration refused");
            if (parser.getEventType() != XmlPullParser.START_TAG) continue;
            if (parser.getDepth() == 1 && !"map".equals(parser.getName()))
                throw new IOException("Clock source format");
            if (parser.getDepth() != 2) continue;
            String key = parser.getAttributeValue(null, "name");
            if ("number_of_cities".equals(key) && "int".equals(parser.getName()))
                count = Integer.parseInt(parser.getAttributeValue(null, "value"));
            else if (key != null
                    && key.matches("city_id_[0-9]{1,2}")
                    && "string".equals(parser.getName())) selected.put(key, parser.nextText());
        }
        if (count < 0 || count > NativeWorldClockCodec.MAX_CITIES)
            throw new IOException("Clock city count unavailable");
        String clockPackage = AospClockAppProvider.installedPackage(context);
        if (clockPackage == null) throw new IOException("Clock app unavailable");
        var resources = context.getPackageManager().getResourcesForApplication(clockPackage);
        var result = new ArrayList<NativeWorldClockCodec.City>();
        for (int index = 0; index < count; index++) {
            String id = selected.get("city_id_" + index);
            if (id == null || !id.matches("[a-zA-Z0-9_]{1,128}"))
                throw new IOException("Clock city unavailable");
            int resource = resources.getIdentifier(id, "string", clockPackage);
            if (resource == 0) throw new IOException("Clock city resource unavailable");
            String[] parts = resources.getString(resource).split("\\|", -1);
            if (parts.length != 2) throw new IOException("Clock city format unavailable");
            String name = parts[0];
            if (name.contains("=")) name = name.substring(name.indexOf('=') + 1);
            if (name.contains(":")) name = name.substring(0, name.indexOf(':'));
            String country = android.icu.util.TimeZone.getRegion(parts[1]);
            if (!country.matches("[A-Z]{2}")) country = "";
            String countryName =
                    country.isEmpty()
                            ? ""
                            : new Locale.Builder().setRegion(country).build().getDisplayCountry();
            result.add(new NativeWorldClockCodec.City(name, parts[1], country, countryName));
        }
        return List.copyOf(result);
    }
}
